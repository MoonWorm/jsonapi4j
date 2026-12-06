package pro.api4.jsonapi4j.instrumentation;

import pro.api4.jsonapi4j.instrumentation.propagation.OutgoingHeaders;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import pro.api4.jsonapi4j.compound.docs.transport.IncludeTransport;
import pro.api4.jsonapi4j.operation.OperationType.Method;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import pro.api4.jsonapi4j.domain.RelationshipName;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.operation.OperationType;
import pro.api4.jsonapi4j.plugin.SingleResourceVisitors.DataPreRetrievalPhase;
import pro.api4.jsonapi4j.plugin.VisitorPhase;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class StageObserverTests {

    private static final ResourceType USERS = new ResourceType("users");
    private static final OperationMeta READ_USER = OperationMeta.builder()
            .resourceType(USERS)
            .operationType(OperationType.READ_RESOURCE_BY_ID)
            .pluginInfo(Map.of())
            .build();

    private static final OperationObservationPayload READ_USER_PAYLOAD =
            new OperationObservationPayload(OperationType.READ_RESOURCE_BY_ID, USERS, null);

    private final List<Object> events = new ArrayList<>();
    private final StageObserver sut = StageObserver.of(new Recording());

    @Nested
    class NoInstrumentation {

        @Test
        public void of_null_runsTheStageDirectly() {
            String result = StageObserver.of(null)
                    .operation(READ_USER_PAYLOAD)
                    .call(() -> "doc")
                    .run();

            assertThat(result).isEqualTo("doc");
        }

        @Test
        public void of_noOp_returnsTheSameObserverAsForNull() {
            StageObserver observer = StageObserver.of(JsonApi4jInstrumentation.NO_OP);

            assertThat(observer).isSameAs(StageObserver.of(null));
        }

    }

    @Nested
    class Lifecycle {

        @Test
        public void operation_stageReturns_beginsThenCloses() {
            String result = sut.operation(READ_USER_PAYLOAD).call(() -> "doc").run();

            assertThat(result).isEqualTo("doc");
            assertThat(events).containsExactly(
                    READ_USER_PAYLOAD,
                    "close"
            );
        }

        @Test
        public void operation_stageThrows_reportsTheErrorClosesAndRethrows() {
            assertThatThrownBy(() -> sut.operation(READ_USER_PAYLOAD).call(() -> {
                throw new IllegalStateException("boom");
            }).run()).isInstanceOf(IllegalStateException.class).hasMessage("boom");

            assertThat(events).containsExactly(
                    READ_USER_PAYLOAD,
                    "error:boom",
                    "close"
            );
        }

    }

    @Nested
    class Reporting {

        @Test
        public void dataRetrieval_forOperation_reportsTheOperationAndResultCount() {
            sut.dataRetrieval(new DataRetrievalObservationPayload(READ_USER))
                    .call(() -> List.of("a", "b"))
                    .reportingResultCount(List::size)
                    .run();

            assertThat(events).containsExactly(
                    new DataRetrievalObservationPayload(READ_USER),
                    StageObservation.RESULT_COUNT_ATTRIBUTE + "=2",
                    "close"
            );
        }

        @Test
        public void dataRetrieval_nullResult_reportsZero() {
            sut.dataRetrieval(new DataRetrievalObservationPayload(null))
                    .call(() -> (List<String>) null)
                    .reportingResultCount(List::size)
                    .run();

            assertThat(events).contains(StageObservation.RESULT_COUNT_ATTRIBUTE + "=0");
        }

        @Test
        public void pluginPhase_visitorReturns_reportsItsContinuation() {
            sut.pluginPhase(new PluginPhaseObservationPayload(READ_USER, "SomePlugin", VisitorPhase.DATA_PRE_RETRIEVAL))
                    .call(DataPreRetrievalPhase::doNothing)
                    .reportingContinuation(DataPreRetrievalPhase::getContinuation)
                    .run();

            assertThat(events).containsExactly(
                    new PluginPhaseObservationPayload(READ_USER, "SomePlugin", VisitorPhase.DATA_PRE_RETRIEVAL),
                    StageObservation.CONTINUATION_ATTRIBUTE + "=DO_NOTHING",
                    "close"
            );
        }

        @Test
        public void relationship_forOperation_reportsTheRelationship() {
            RelationshipName relatives = new RelationshipName("relatives");

            sut.relationship(new RelationshipObservationPayload(READ_USER, relatives, true, 3))
                    .call(() -> "linkage")
                    .run();

            assertThat(events).containsExactly(
                    new RelationshipObservationPayload(READ_USER, relatives, true, 3),
                    "close"
            );
        }

        @Test
        public void includes_nullIncludes_reportsNone() {
            sut.includes(new IncludesObservationPayload((List<String>) null)).call(() -> "doc").run();

            assertThat(events).containsExactly(new IncludesObservationPayload(List.of()), "close");
        }

        @Test
        public void includeFetch_fetchReturns_reportsTheResultCount() {
            sut.includeFetch(new IncludeFetchObservationPayload("countries", 3, IncludeTransport.HTTP))
                    .call(() -> List.of("NO", "FI"))
                    .reportingResultCount(List::size)
                    .run();

            assertThat(events).containsExactly(
                    new IncludeFetchObservationPayload("countries", 3, IncludeTransport.HTTP),
                    StageObservation.RESULT_COUNT_ATTRIBUTE + "=2",
                    "close"
            );
        }

    }

    @Nested
    class OutgoingRequest {

        private static final URI COUNTRIES_URI = URI.create("http://countries/jsonapi/countries");
        private static final OutgoingRequestObservationPayload COUNTRIES_REQUEST =
                new OutgoingRequestObservationPayload(Method.GET, COUNTRIES_URI, "countries", null);

        @Test
        public void outgoingRequest_responds_reportsTheStatusCode() throws IOException {
            int status = sut.outgoingRequest(COUNTRIES_REQUEST)
                    .call(() -> 200)
                    .reportingStatusCode(s -> s)
                    .run();

            assertThat(status).isEqualTo(200);
            assertThat(events).containsExactly(
                    new OutgoingRequestObservationPayload(Method.GET, COUNTRIES_URI, "countries", OutgoingHeaders.NO_OP),
                    StageObservation.STATUS_CODE_ATTRIBUTE + "=200",
                    "close"
            );
        }

        @Test
        public void outgoingRequest_requestThrowsACheckedException_reportsAndRethrowsItUnchanged() {
            assertThatThrownBy(() -> sut.outgoingRequest(COUNTRIES_REQUEST)
                    .call(() -> {
                        throw new IOException("connection refused");
                    })
                    .run()
            ).isInstanceOf(IOException.class).hasMessage("connection refused");

            assertThat(events).containsSubsequence("error:connection refused", "close");
        }

    }

    private class Recording implements JsonApi4jInstrumentation {

        @Override
        public StageObservation beginOperation(OperationObservationPayload stage) {
            return observation(stage);
        }

        @Override
        public StageObservation beginDataRetrieval(DataRetrievalObservationPayload stage) {
            return observation(stage);
        }

        @Override
        public StageObservation beginRelationship(RelationshipObservationPayload stage) {
            return observation(stage);
        }

        @Override
        public StageObservation beginPluginPhase(PluginPhaseObservationPayload stage) {
            return observation(stage);
        }

        @Override
        public StageObservation beginIncludes(IncludesObservationPayload stage) {
            return observation(stage);
        }

        @Override
        public StageObservation beginIncludeFetch(IncludeFetchObservationPayload stage) {
            return observation(stage);
        }

        @Override
        public StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload stage) {
            return observation(stage);
        }

        private StageObservation observation(Object stage) {
            events.add(stage);
            return new StageObservation() {
                @Override
                public void attribute(String key, Object value) {
                    events.add(key + "=" + value);
                }

                @Override
                public void error(Throwable error) {
                    events.add("error:" + error.getMessage());
                }

                @Override
                public void close() {
                    events.add("close");
                }
            };
        }

    }

}
