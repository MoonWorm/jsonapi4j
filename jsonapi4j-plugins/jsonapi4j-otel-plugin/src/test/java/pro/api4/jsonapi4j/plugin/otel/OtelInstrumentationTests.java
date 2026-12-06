package pro.api4.jsonapi4j.plugin.otel;

import pro.api4.jsonapi4j.compound.docs.transport.IncludeTransport;
import pro.api4.jsonapi4j.operation.OperationType.Method;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.propagation.W3CTraceContextPropagator;
import io.opentelemetry.context.propagation.ContextPropagators;
import io.opentelemetry.sdk.OpenTelemetrySdk;
import io.opentelemetry.sdk.metrics.SdkMeterProvider;
import io.opentelemetry.sdk.metrics.data.HistogramPointData;
import io.opentelemetry.sdk.metrics.data.MetricData;
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import pro.api4.jsonapi4j.domain.RelationshipName;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.operation.OperationType;
import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.plugin.VisitorPhase;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObservation;
import pro.api4.jsonapi4j.plugin.otel.config.DefaultOtelProperties;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

public class OtelInstrumentationTests {

    private static final ResourceType USERS = new ResourceType("users");
    private static final URI COUNTRIES_URI = URI.create("http://countries/jsonapi/countries");
    private static final OperationMeta READ_USER = OperationMeta.builder()
            .resourceType(USERS)
            .operationType(OperationType.READ_RESOURCE_BY_ID)
            .pluginInfo(Map.of())
            .build();

    private final InMemorySpanExporter spans = InMemorySpanExporter.create();
    private final InMemoryMetricReader metrics = InMemoryMetricReader.create();
    private final OpenTelemetrySdk openTelemetry = OpenTelemetrySdk.builder()
            .setTracerProvider(SdkTracerProvider.builder().addSpanProcessor(SimpleSpanProcessor.create(spans)).build())
            .setMeterProvider(SdkMeterProvider.builder().registerMetricReader(metrics).build())
            .setPropagators(ContextPropagators.create(W3CTraceContextPropagator.getInstance()))
            .build();

    @AfterEach
    void shutDown() {
        openTelemetry.close();
    }

    @Nested
    class Tracing {

        private final OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, new DefaultOtelProperties());

        @Test
        public void beginOperation_closed_exportsAnInternalSpanWithTheOperation() {
            sut.beginOperation(readUserStage()).close();

            SpanData span = single(spans.getFinishedSpanItems());
            assertThat(span.getName()).isEqualTo("READ_RESOURCE_BY_ID users");
            assertThat(span.getKind()).isEqualTo(SpanKind.INTERNAL);
            assertThat(span.getAttributes().get(OtelInstrumentation.RESOURCE_TYPE)).isEqualTo("users");
            assertThat(span.getAttributes().get(OtelInstrumentation.OPERATION_TYPE)).isEqualTo("READ_RESOURCE_BY_ID");
        }

        @Test
        public void beginDataRetrieval_insideOperation_isItsChild() {
            try (StageObservation ignored = sut.beginOperation(readUserStage())) {
                sut.beginDataRetrieval(new DataRetrievalObservationPayload(READ_USER)).close();
            }

            SpanData dataRetrieval = spanNamed("data retrieval users");
            SpanData operation = spanNamed("READ_RESOURCE_BY_ID users");
            assertThat(dataRetrieval.getParentSpanId()).isEqualTo(operation.getSpanId());
        }

        @Test
        public void attribute_resultCount_isRecordedUnderTheStagePrefix() {
            DataRetrievalObservationPayload payload = new DataRetrievalObservationPayload(READ_USER);
            try (StageObservation observation = sut.beginDataRetrieval(payload)) {
                observation.attribute(StageObservation.RESULT_COUNT_ATTRIBUTE, 3);
            }

            SpanData span = single(spans.getFinishedSpanItems());
            assertThat(span.getAttributes().asMap())
                    .anySatisfy((key, value) -> {
                        assertThat(key.getKey()).isEqualTo("jsonapi4j.data_retrieval.result.count");
                        assertThat(value).isEqualTo(3L);
                    });
        }

        @Test
        public void error_reported_marksTheSpanFailed() {
            try (StageObservation observation = sut.beginOperation(readUserStage())) {
                observation.error(new IllegalStateException("down"));
            }

            SpanData span = single(spans.getFinishedSpanItems());
            assertThat(span.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(span.getAttributes().get(OtelInstrumentation.ERROR_TYPE))
                    .isEqualTo(IllegalStateException.class.getName());
            assertThat(span.getEvents()).extracting(event -> event.getName()).contains("exception");
        }

        @Test
        public void captureForAnotherThread_restoredOnAnotherThread_parentsTheSpansStartedThere() {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try (StageObservation ignored = sut.beginOperation(readUserStage())) {
                ContextSnapshot snapshot = sut.captureForAnotherThread();
                CompletableFuture.runAsync(() -> {
                    try (ContextSnapshot.Scope scope = snapshot.restore()) {
                        sut.beginRelationship(relationshipStage()).close();
                    }
                }, executor).join();
            } finally {
                executor.shutdownNow();
            }

            SpanData relationship = spanNamed("relationship users.relatives");
            SpanData operation = spanNamed("READ_RESOURCE_BY_ID users");
            assertThat(relationship.getTraceId()).isEqualTo(operation.getTraceId());
            assertThat(relationship.getParentSpanId()).isEqualTo(operation.getSpanId());
        }

        @Test
        public void beginOutgoingRequest_insideOperation_isAClientSpanUnderIt() {
            try (StageObservation ignored = sut.beginOperation(readUserStage())) {
                sut.beginOutgoingRequest(outgoingRequestStage(new HashMap<>())).close();
            }

            SpanData request = spanNamed("GET countries");
            assertThat(request.getKind()).isEqualTo(SpanKind.CLIENT);
            assertThat(request.getParentSpanId()).isEqualTo(spanNamed("READ_RESOURCE_BY_ID users").getSpanId());
            assertThat(request.getAttributes().get(OtelInstrumentation.URL_FULL)).isEqualTo(COUNTRIES_URI.toString());
        }

        @Test
        public void beginOutgoingRequest_begun_injectsTheContextOfItsOwnSpan() {
            Map<String, String> headers = new HashMap<>();

            sut.beginOutgoingRequest(outgoingRequestStage(headers)).close();

            SpanData request = single(spans.getFinishedSpanItems());
            assertThat(headers.get("traceparent")).contains(request.getTraceId()).contains(request.getSpanId());
        }

        @Test
        public void attribute_errorStatusCode_marksTheRequestFailed() {
            try (StageObservation observation = sut.beginOutgoingRequest(outgoingRequestStage(new HashMap<>()))) {
                observation.attribute(StageObservation.STATUS_CODE_ATTRIBUTE, 503);
            }

            SpanData request = single(spans.getFinishedSpanItems());
            assertThat(request.getStatus().getStatusCode()).isEqualTo(StatusCode.ERROR);
            assertThat(request.getAttributes().get(OtelInstrumentation.ERROR_TYPE)).isEqualTo("503");
            assertThat(request.getAttributes().asMap())
                    .anySatisfy((key, value) -> {
                        assertThat(key.getKey()).isEqualTo(OtelInstrumentation.HTTP_RESPONSE_STATUS_CODE);
                        assertThat(value).isEqualTo(503L);
                    });
        }

        @Test
        public void beginIncludeFetch_closed_carriesTheTypeTransportAndIdsCount() {
            sut.beginIncludeFetch(new IncludeFetchObservationPayload("countries", 5, IncludeTransport.HTTP)).close();

            SpanData span = single(spans.getFinishedSpanItems());
            assertThat(span.getName()).isEqualTo("include fetch countries");
            assertThat(span.getAttributes().get(OtelInstrumentation.INCLUDE_TRANSPORT)).isEqualTo("HTTP");
            assertThat(span.getAttributes().get(OtelInstrumentation.INCLUDE_IDS_COUNT)).isEqualTo(5L);
        }

    }

    @Nested
    class PluginPhases {

        @Test
        public void beginPluginPhase_disabledByDefault_recordsNothing() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, new DefaultOtelProperties());

            sut.beginPluginPhase(phaseOf("JsonApiAccessControlPlugin")).close();

            assertThat(spans.getFinishedSpanItems()).isEmpty();
        }

        @Test
        public void beginPluginPhase_enabled_recordsASpanPerPluginAndPhase() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, pluginPhasesEnabled());

            sut.beginPluginPhase(phaseOf("JsonApiAccessControlPlugin")).close();

            assertThat(single(spans.getFinishedSpanItems()).getName())
                    .isEqualTo("plugin JsonApiAccessControlPlugin DATA_POST_RETRIEVAL");
        }

        @Test
        public void beginPluginPhase_ofTheOtelPluginItself_recordsNothing() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, pluginPhasesEnabled());

            sut.beginPluginPhase(phaseOf(JsonApiOtelPlugin.NAME)).close();

            assertThat(spans.getFinishedSpanItems()).isEmpty();
        }

        private DefaultOtelProperties pluginPhasesEnabled() {
            DefaultOtelProperties properties = new DefaultOtelProperties();
            properties.setPluginPhasesEnabled(true);
            return properties;
        }

        private PluginPhaseObservationPayload phaseOf(String pluginName) {
            return new PluginPhaseObservationPayload(READ_USER, pluginName, VisitorPhase.DATA_POST_RETRIEVAL);
        }

    }

    @Nested
    class Metrics {

        @Test
        public void beginOperation_closed_recordsItsDurationByOperationAndResourceType() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, new DefaultOtelProperties());

            sut.beginOperation(readUserStage()).close();

            HistogramPointData point = singlePoint("jsonapi4j.operation.duration");
            assertThat(point.getCount()).isEqualTo(1);
            assertThat(point.getAttributes().get(OtelInstrumentation.RESOURCE_TYPE)).isEqualTo("users");
            assertThat(point.getAttributes().get(OtelInstrumentation.ERROR_TYPE)).isNull();
        }

        @Test
        public void beginOperation_closed_recordsIntoSubMillisecondToSecondsBuckets() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, new DefaultOtelProperties());

            sut.beginOperation(readUserStage()).close();

            assertThat(singlePoint("jsonapi4j.operation.duration").getBoundaries())
                    .isEqualTo(OtelInstrumentation.DURATION_BUCKET_BOUNDARIES)
                    .startsWith(0.0005)
                    .endsWith(10d);
        }

        @Test
        public void beginOperation_failed_recordsTheErrorType() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, new DefaultOtelProperties());

            try (StageObservation observation = sut.beginOperation(readUserStage())) {
                observation.error(new IllegalStateException());
            }

            assertThat(singlePoint("jsonapi4j.operation.duration").getAttributes().get(OtelInstrumentation.ERROR_TYPE))
                    .isEqualTo(IllegalStateException.class.getName());
        }

        @Test
        public void beginRelationship_closed_neverRecordsTheParentResourceCount() {
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, new DefaultOtelProperties());

            sut.beginRelationship(relationshipStage()).close();

            assertThat(singlePoint("jsonapi4j.relationship.duration").getAttributes()
                    .get(OtelInstrumentation.RELATIONSHIP_PARENT_RESOURCE_COUNT)).isNull();
        }

        @Test
        public void beginOperation_metricsDisabled_recordsNoMetric() {
            DefaultOtelProperties properties = new DefaultOtelProperties();
            properties.setMetricsEnabled(false);
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, properties);

            sut.beginOperation(readUserStage()).close();

            assertThat(metrics.collectAllMetrics()).isEmpty();
            assertThat(spans.getFinishedSpanItems()).hasSize(1);
        }

        @Test
        public void beginOperation_tracesDisabled_recordsNoSpan() {
            DefaultOtelProperties properties = new DefaultOtelProperties();
            properties.setTracesEnabled(false);
            OtelInstrumentation sut = new OtelInstrumentation(openTelemetry, properties);

            sut.beginOperation(readUserStage()).close();

            assertThat(spans.getFinishedSpanItems()).isEmpty();
            assertThat(singlePoint("jsonapi4j.operation.duration").getCount()).isEqualTo(1);
        }

        private HistogramPointData singlePoint(String metricName) {
            MetricData metric = metrics.collectAllMetrics().stream()
                    .filter(data -> data.getName().equals(metricName))
                    .findFirst()
                    .orElseThrow();
            return single(List.copyOf(metric.getHistogramData().getPoints()));
        }

    }

    private static OperationObservationPayload readUserStage() {
        return new OperationObservationPayload(OperationType.READ_RESOURCE_BY_ID, USERS, null);
    }

    private static OutgoingRequestObservationPayload outgoingRequestStage(Map<String, String> headers) {
        return new OutgoingRequestObservationPayload(Method.GET, COUNTRIES_URI, "countries", headers::put);
    }

    private static RelationshipObservationPayload relationshipStage() {
        return new RelationshipObservationPayload(READ_USER, new RelationshipName("relatives"), false, 7);
    }

    private SpanData spanNamed(String name) {
        return spans.getFinishedSpanItems().stream()
                .filter(span -> span.getName().equals(name))
                .findFirst()
                .orElseThrow();
    }

    private static <T> T single(List<T> items) {
        assertThat(items).hasSize(1);
        return items.get(0);
    }

}
