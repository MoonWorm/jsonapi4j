package pro.api4.jsonapi4j.plugin.otel;

import io.opentelemetry.api.OpenTelemetry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import io.opentelemetry.api.common.AttributesBuilder;
import io.opentelemetry.api.metrics.DoubleHistogram;
import io.opentelemetry.api.metrics.DoubleHistogramBuilder;
import io.opentelemetry.api.metrics.Meter;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import io.opentelemetry.context.Context;
import io.opentelemetry.context.Scope;
import io.opentelemetry.context.propagation.TextMapPropagator;
import io.opentelemetry.context.propagation.TextMapSetter;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import pro.api4.jsonapi4j.instrumentation.propagation.OutgoingHeaders;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObservation;
import pro.api4.jsonapi4j.plugin.otel.config.OtelProperties;

import java.util.List;

/**
 * Records each stage of request processing as a span, made current while the stage runs, and its duration in a
 * histogram. Stages are {@link SpanKind#INTERNAL INTERNAL} spans, except requests to other services: those are
 * {@link SpanKind#CLIENT CLIENT} spans, and their context is what reaches the other service in its headers.
 * <p>
 * Span attributes may carry what is specific to one request - the include paths, how many ids were fetched. Histogram
 * attributes carry only what has a small, fixed set of values - resource types, operation types, relationship and
 * plugin names - so the number of time series stays bounded by the domain, never by the traffic.
 */
final class OtelInstrumentation implements JsonApi4jInstrumentation {

    static final String INSTRUMENTATION_SCOPE = "pro.api4.jsonapi4j";

    static final AttributeKey<String> OPERATION_TYPE = AttributeKey.stringKey("jsonapi4j.operation.type");
    static final AttributeKey<String> RESOURCE_TYPE = AttributeKey.stringKey("jsonapi4j.resource.type");
    static final AttributeKey<String> RELATIONSHIP_NAME = AttributeKey.stringKey("jsonapi4j.relationship.name");
    static final AttributeKey<Boolean> RELATIONSHIP_BATCH = AttributeKey.booleanKey("jsonapi4j.relationship.batch");
    static final AttributeKey<Long> RELATIONSHIP_PARENT_RESOURCE_COUNT =
            AttributeKey.longKey("jsonapi4j.relationship.parent_resource_count");
    static final AttributeKey<String> PLUGIN_NAME = AttributeKey.stringKey("jsonapi4j.plugin.name");
    static final AttributeKey<String> PLUGIN_PHASE = AttributeKey.stringKey("jsonapi4j.plugin.phase");
    static final AttributeKey<List<String>> INCLUDES = AttributeKey.stringArrayKey("jsonapi4j.includes");
    static final AttributeKey<String> INCLUDE_RESOURCE_TYPE = AttributeKey.stringKey("jsonapi4j.include.resource_type");
    static final AttributeKey<String> INCLUDE_TRANSPORT = AttributeKey.stringKey("jsonapi4j.include.transport");
    static final AttributeKey<Long> INCLUDE_IDS_COUNT = AttributeKey.longKey("jsonapi4j.include.ids_count");
    static final AttributeKey<String> HTTP_REQUEST_METHOD = AttributeKey.stringKey("http.request.method");
    static final AttributeKey<String> URL_FULL = AttributeKey.stringKey("url.full");
    static final String HTTP_RESPONSE_PREFIX = "http.response.";

    /**
     * Bucket boundaries, in seconds, advised for every stage duration histogram. Without advice the SDK applies its
     * default boundaries - meant for milliseconds - so every stage under 5 seconds would land in one bucket. Stages run
     * mostly in-process, often well under a millisecond, so the boundaries start at half of one; the upper ones cover
     * include fetches made over HTTP. An SDK view configured by the application still takes precedence.
     */
    static final List<Double> DURATION_BUCKET_BOUNDARIES = List.of(
            0.0005, 0.001, 0.0025, 0.005, 0.01, 0.025, 0.05, 0.075, 0.1, 0.25, 0.5, 0.75, 1d, 2.5, 5d, 7.5, 10d
    );
    static final String HTTP_RESPONSE_STATUS_CODE =
            HTTP_RESPONSE_PREFIX + StageObservation.STATUS_CODE_ATTRIBUTE;
    static final AttributeKey<String> ERROR_TYPE = AttributeKey.stringKey("error.type");

    static final String DATA_RETRIEVAL_PREFIX = "jsonapi4j.data_retrieval.";
    static final String PLUGIN_PREFIX = "jsonapi4j.plugin.";
    static final String INCLUDE_PREFIX = "jsonapi4j.include.";

    private static final TextMapSetter<OutgoingHeaders> HEADER_SETTER =
            (headers, name, value) -> {
                if (headers != null) {
                    headers.set(name, value);
                }
            };

    private final Tracer tracer;
    private final TextMapPropagator propagator;
    private final boolean tracesEnabled;
    private final boolean pluginPhasesEnabled;

    private final DoubleHistogram operationDuration;
    private final DoubleHistogram dataRetrievalDuration;
    private final DoubleHistogram relationshipDuration;
    private final DoubleHistogram pluginPhaseDuration;
    private final DoubleHistogram includesDuration;
    private final DoubleHistogram includeFetchDuration;
    private final DoubleHistogram outgoingRequestDuration;

    OtelInstrumentation(OpenTelemetry openTelemetry, OtelProperties properties) {
        this.tracer = openTelemetry.getTracer(INSTRUMENTATION_SCOPE);
        this.propagator = openTelemetry.getPropagators().getTextMapPropagator();
        this.tracesEnabled = properties.tracesEnabled();
        this.pluginPhasesEnabled = properties.pluginPhasesEnabled();

        Meter meter = properties.metricsEnabled() ? openTelemetry.getMeter(INSTRUMENTATION_SCOPE) : null;
        this.operationDuration = histogram(meter, "jsonapi4j.operation.duration",
                "Duration of JSON:API operations, from validating the request to the finished document");
        this.dataRetrievalDuration = histogram(meter, "jsonapi4j.data_retrieval.duration",
                "Duration of the application's operation calls");
        this.relationshipDuration = histogram(meter, "jsonapi4j.relationship.duration",
                "Duration of resolving one relationship of the primary data");
        this.pluginPhaseDuration = histogram(meter, "jsonapi4j.plugin.phase.duration",
                "Duration of one plugin visiting one phase of the pipeline");
        this.includesDuration = histogram(meter, "jsonapi4j.includes.duration",
                "Duration of resolving the include query of a request");
        this.includeFetchDuration = histogram(meter, "jsonapi4j.include.fetch.duration",
                "Duration of one fetch of included resources of a single type");
        this.outgoingRequestDuration = histogram(meter, "jsonapi4j.outgoing_request.duration",
                "Duration of one request to another service, such as fetching included resources over HTTP");
    }

    @Override
    public StageObservation beginOperation(OperationObservationPayload payload) {
        AttributesBuilder attributes = Attributes.builder()
                .put(OPERATION_TYPE, String.valueOf(payload.operationType()))
                .put(RESOURCE_TYPE, String.valueOf(payload.resourceType()));
        if (payload.relationshipName() != null) {
            attributes.put(RELATIONSHIP_NAME, payload.relationshipName().getName());
        }
        Attributes metricAttributes = attributes.build();
        String target = payload.relationshipName() == null
                ? String.valueOf(payload.resourceType())
                : payload.resourceType() + "." + payload.relationshipName().getName();
        return begin(
                payload.operationType() + " " + target,
                metricAttributes,
                Attributes.empty(),
                operationDuration,
                metricAttributes,
                "jsonapi4j.operation."
        );
    }

    @Override
    public StageObservation beginDataRetrieval(DataRetrievalObservationPayload payload) {
        Attributes metricAttributes = operationAttributes(payload.operationMeta());
        return begin(
                "data retrieval " + target(payload.operationMeta()),
                metricAttributes,
                Attributes.empty(),
                dataRetrievalDuration,
                metricAttributes,
                DATA_RETRIEVAL_PREFIX
        );
    }

    @Override
    public StageObservation beginRelationship(RelationshipObservationPayload payload) {
        AttributesBuilder attributes = operationAttributes(payload.parentOperationMeta()).toBuilder()
                .put(RELATIONSHIP_NAME, payload.relationshipName().getName())
                .put(RELATIONSHIP_BATCH, payload.batch());
        Attributes metricAttributes = attributes.build();
        String resourceType = payload.parentOperationMeta() == null
                ? null
                : String.valueOf(payload.parentOperationMeta().getResourceType());
        return begin(
                "relationship " + (resourceType == null ? "" : resourceType + ".")
                        + payload.relationshipName().getName(),
                metricAttributes,
                Attributes.of(RELATIONSHIP_PARENT_RESOURCE_COUNT, (long) payload.parentResourceCount()),
                relationshipDuration,
                metricAttributes,
                "jsonapi4j.relationship."
        );
    }

    @Override
    public StageObservation beginPluginPhase(PluginPhaseObservationPayload payload) {
        if (!pluginPhasesEnabled || JsonApiOtelPlugin.NAME.equals(payload.pluginName())) {
            return StageObservation.NO_OP;
        }
        Attributes metricAttributes = operationAttributes(payload.operationMeta()).toBuilder()
                .put(PLUGIN_NAME, payload.pluginName())
                .put(PLUGIN_PHASE, payload.phase().name())
                .build();
        return begin(
                "plugin " + payload.pluginName() + " " + payload.phase().name(),
                metricAttributes,
                Attributes.empty(),
                pluginPhaseDuration,
                metricAttributes,
                PLUGIN_PREFIX
        );
    }

    @Override
    public StageObservation beginIncludes(IncludesObservationPayload payload) {
        return begin(
                "includes",
                Attributes.of(INCLUDES, payload.includes().stream().sorted().toList()),
                Attributes.empty(),
                includesDuration,
                Attributes.empty(),
                "jsonapi4j.includes."
        );
    }

    @Override
    public StageObservation beginIncludeFetch(IncludeFetchObservationPayload payload) {
        Attributes metricAttributes = Attributes.of(
                INCLUDE_RESOURCE_TYPE, payload.resourceType(),
                INCLUDE_TRANSPORT, payload.transport().name()
        );
        return begin(
                "include fetch " + payload.resourceType(),
                metricAttributes,
                Attributes.of(INCLUDE_IDS_COUNT, (long) payload.idsCount()),
                includeFetchDuration,
                metricAttributes,
                INCLUDE_PREFIX
        );
    }

    @Override
    public ContextSnapshot captureForAnotherThread() {
        Context captured = Context.current();
        return () -> {
            Scope scope = captured.makeCurrent();
            return scope::close;
        };
    }

    @Override
    public StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload payload) {
        Attributes metricAttributes = Attributes.of(
                HTTP_REQUEST_METHOD, payload.method().name(),
                INCLUDE_RESOURCE_TYPE, payload.resourceType()
        );
        StageObservation observation = begin(
                SpanKind.CLIENT,
                payload.method() + " " + payload.resourceType(),
                metricAttributes,
                Attributes.of(URL_FULL, String.valueOf(payload.uri())),
                outgoingRequestDuration,
                metricAttributes,
                HTTP_RESPONSE_PREFIX
        );
        propagator.inject(Context.current(), payload.headers(), HEADER_SETTER);
        return observation;
    }

    private StageObservation begin(String spanName,
                                   Attributes spanAttributes,
                                   Attributes spanOnlyAttributes,
                                   DoubleHistogram histogram,
                                   Attributes metricAttributes,
                                   String lateAttributePrefix) {
        return begin(
                SpanKind.INTERNAL,
                spanName,
                spanAttributes,
                spanOnlyAttributes,
                histogram,
                metricAttributes,
                lateAttributePrefix
        );
    }

    private StageObservation begin(SpanKind spanKind,
                                   String spanName,
                                   Attributes spanAttributes,
                                   Attributes spanOnlyAttributes,
                                   DoubleHistogram histogram,
                                   Attributes metricAttributes,
                                   String lateAttributePrefix) {
        if (!tracesEnabled && histogram == null) {
            return StageObservation.NO_OP;
        }
        Span span = null;
        Scope scope = null;
        if (tracesEnabled) {
            span = tracer.spanBuilder(spanName)
                    .setSpanKind(spanKind)
                    .setAllAttributes(spanAttributes)
                    .setAllAttributes(spanOnlyAttributes)
                    .startSpan();
            scope = span.makeCurrent();
        }
        return new OtelObservation(span, scope, histogram, metricAttributes, lateAttributePrefix, System.nanoTime());
    }

    private static Attributes operationAttributes(OperationMeta operationMeta) {
        if (operationMeta == null) {
            return Attributes.empty();
        }
        AttributesBuilder attributes = Attributes.builder()
                .put(OPERATION_TYPE, String.valueOf(operationMeta.getOperationType()))
                .put(RESOURCE_TYPE, String.valueOf(operationMeta.getResourceType()));
        if (operationMeta.getRelationshipName() != null) {
            attributes.put(RELATIONSHIP_NAME, operationMeta.getRelationshipName().getName());
        }
        return attributes.build();
    }

    private static String target(OperationMeta operationMeta) {
        if (operationMeta == null) {
            return "";
        }
        return operationMeta.getRelationshipName() == null
                ? String.valueOf(operationMeta.getResourceType())
                : operationMeta.getResourceType() + "." + operationMeta.getRelationshipName().getName();
    }

    /**
     * Builds a duration histogram, advising {@link #DURATION_BUCKET_BOUNDARIES} where the API can carry the advice.
     * {@code setExplicitBucketBoundariesAdvice} arrived in OpenTelemetry API 1.32.0, while host BOMs in the supported
     * range resolve older versions (Spring Boot 3.0 brings 1.19.0, Spring Boot 3.2 brings 1.31.0). There the histogram
     * is built without the advice and falls back to the SDK's default boundaries, or to an SDK view if one is
     * configured, rather than failing application startup.
     */
    private static DoubleHistogram histogram(Meter meter, String name, String description) {
        if (meter == null) {
            return null;
        }
        DoubleHistogramBuilder builder = meter.histogramBuilder(name)
                .setDescription(description)
                .setUnit("s");
        try {
            builder = builder.setExplicitBucketBoundariesAdvice(DURATION_BUCKET_BOUNDARIES);
        } catch (NoSuchMethodError apiOlderThan1_32) {
        }
        return builder.build();
    }

    private static final class OtelObservation implements StageObservation {

        private final Span span;
        private final Scope scope;
        private final DoubleHistogram histogram;
        private final Attributes metricAttributes;
        private final String lateAttributePrefix;
        private final long startedAtNanos;
        private String errorType;

        private OtelObservation(Span span,
                                Scope scope,
                                DoubleHistogram histogram,
                                Attributes metricAttributes,
                                String lateAttributePrefix,
                                long startedAtNanos) {
            this.span = span;
            this.scope = scope;
            this.histogram = histogram;
            this.metricAttributes = metricAttributes;
            this.lateAttributePrefix = lateAttributePrefix;
            this.startedAtNanos = startedAtNanos;
        }

        @Override
        public void attribute(String key, Object value) {
            if (value == null) {
                return;
            }
            String name = lateAttributePrefix + key;
            if (HTTP_RESPONSE_STATUS_CODE.equals(name) && value instanceof Number status && status.intValue() >= 400) {
                errorType = String.valueOf(status.intValue());
                if (span != null) {
                    span.setStatus(StatusCode.ERROR);
                    span.setAttribute(ERROR_TYPE, errorType);
                }
            }
            if (span == null) {
                return;
            }
            if (value instanceof Number number) {
                span.setAttribute(name, number.longValue());
            } else if (value instanceof Boolean bool) {
                span.setAttribute(name, bool);
            } else {
                span.setAttribute(name, String.valueOf(value));
            }
        }

        @Override
        public void error(Throwable error) {
            errorType = error.getClass().getName();
            if (span != null) {
                span.recordException(error);
                span.setStatus(StatusCode.ERROR);
                span.setAttribute(ERROR_TYPE, errorType);
            }
        }

        @Override
        public void close() {
            double seconds = (System.nanoTime() - startedAtNanos) / 1_000_000_000.0;
            if (scope != null) {
                scope.close();
            }
            if (span != null) {
                span.end();
            }
            if (histogram != null) {
                histogram.record(
                        seconds,
                        errorType == null
                                ? metricAttributes
                                : metricAttributes.toBuilder().put(ERROR_TYPE, errorType).build()
                );
            }
        }

    }

}
