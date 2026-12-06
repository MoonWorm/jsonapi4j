package pro.api4.jsonapi4j.instrumentation;

import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import pro.api4.jsonapi4j.operation.OperationType.Method;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class CompositeInstrumentationTests {

    private final List<String> events = new ArrayList<>();

    @Nested
    class Of {

        @Test
        public void of_noInstrumentations_returnsNoop() {
            assertThat(CompositeInstrumentation.of(List.of())).isSameAs(JsonApi4jInstrumentation.NO_OP);
        }

        @Test
        public void of_onlyNullsAndNoops_returnsNoop() {
            List<JsonApi4jInstrumentation> instrumentations = Arrays.asList(null, JsonApi4jInstrumentation.NO_OP);

            assertThat(CompositeInstrumentation.of(instrumentations)).isSameAs(JsonApi4jInstrumentation.NO_OP);
        }

        @Test
        public void of_singleInstrumentation_wrapsItToIsolateFailures() {
            JsonApi4jInstrumentation sut = CompositeInstrumentation.of(List.of(new Recording("a")));

            assertThat(sut).isInstanceOf(CompositeInstrumentation.class);
        }

    }

    @Nested
    class Stages {

        private final JsonApi4jInstrumentation sut = CompositeInstrumentation.of(
                List.of(new Recording("a"), new Recording("b"))
        );

        @Test
        public void beginOperation_twoInstrumentations_beginInOrderAndCloseInReverse() {
            sut.beginOperation(new OperationObservationPayload(null, null, null)).close();

            assertThat(events).containsExactly("a:begin", "b:begin", "b:close", "a:close");
        }

        @Test
        public void error_twoInstrumentations_reachesBoth() {
            StageObservation observation = sut.beginDataRetrieval(new DataRetrievalObservationPayload(null));

            observation.error(new IllegalStateException());

            assertThat(events).contains("a:error", "b:error");
        }

        @Test
        public void attribute_twoInstrumentations_reachesBoth() {
            StageObservation observation = sut.beginDataRetrieval(new DataRetrievalObservationPayload(null));

            observation.attribute(StageObservation.RESULT_COUNT_ATTRIBUTE, 3);

            assertThat(events).contains("a:result.count=3", "b:result.count=3");
        }

    }

    @Nested
    class FailureIsolation {

        @Test
        public void beginOperation_firstInstrumentationThrows_secondStillObserves() {
            JsonApi4jInstrumentation sut = CompositeInstrumentation.of(List.of(new Throwing(), new Recording("b")));

            sut.beginOperation(new OperationObservationPayload(null, null, null)).close();

            assertThat(events).containsExactly("b:begin", "b:close");
        }

        @Test
        public void close_firstObservationThrows_secondStillCloses() {
            JsonApi4jInstrumentation sut = CompositeInstrumentation.of(
                    List.of(new Recording("a"), new ThrowingOnClose())
            );

            sut.beginOperation(new OperationObservationPayload(null, null, null)).close();

            assertThat(events).containsExactly("a:begin", "a:close");
        }

        @Test
        public void beginOutgoingRequest_firstInstrumentationThrows_secondStillSetsItsHeader() {
            JsonApi4jInstrumentation sut = CompositeInstrumentation.of(List.of(new Throwing(), new Recording("b")));
            Map<String, String> headers = new HashMap<>();

            sut.beginOutgoingRequest(
                    new OutgoingRequestObservationPayload(Method.GET, null, "countries", headers::put)
            ).close();

            assertThat(headers).containsEntry("x-b", "b");
        }

    }

    @Nested
    class Context {

        @Test
        public void captureForAnotherThread_noInstrumentationCaptures_returnsNoop() {
            JsonApi4jInstrumentation sut = CompositeInstrumentation.of(List.of(new Throwing()));

            assertThat(sut.captureForAnotherThread()).isSameAs(ContextSnapshot.NO_OP);
        }

        @Test
        public void captureForAnotherThread_twoInstrumentations_restoresInOrderAndClosesInReverse() {
            JsonApi4jInstrumentation sut = CompositeInstrumentation.of(
                    List.of(new Recording("a"), new Recording("b"))
            );

            sut.captureForAnotherThread().restore().close();

            assertThat(events).containsExactly("a:restore", "b:restore", "b:unrestore", "a:unrestore");
        }

    }

    private class Recording implements JsonApi4jInstrumentation {

        private final String name;

        private Recording(String name) {
            this.name = name;
        }

        @Override
        public StageObservation beginOperation(OperationObservationPayload stage) {
            return observation();
        }

        @Override
        public StageObservation beginDataRetrieval(DataRetrievalObservationPayload stage) {
            return observation();
        }

        @Override
        public ContextSnapshot captureForAnotherThread() {
            return () -> {
                events.add(name + ":restore");
                return () -> events.add(name + ":unrestore");
            };
        }

        @Override
        public StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload stage) {
            stage.headers().set("x-" + name, name);
            return observation();
        }

        private StageObservation observation() {
            events.add(name + ":begin");
            return new StageObservation() {
                @Override
                public void attribute(String key, Object value) {
                    events.add(name + ":" + key + "=" + value);
                }

                @Override
                public void error(Throwable error) {
                    events.add(name + ":error");
                }

                @Override
                public void close() {
                    events.add(name + ":close");
                }
            };
        }

    }

    private static class Throwing implements JsonApi4jInstrumentation {

        @Override
        public StageObservation beginOperation(OperationObservationPayload stage) {
            throw new IllegalStateException("broken instrumentation");
        }

        @Override
        public ContextSnapshot captureForAnotherThread() {
            throw new IllegalStateException("broken instrumentation");
        }

        @Override
        public StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload stage) {
            throw new IllegalStateException("broken instrumentation");
        }

    }

    private static class ThrowingOnClose implements JsonApi4jInstrumentation {

        @Override
        public StageObservation beginOperation(OperationObservationPayload stage) {
            return new StageObservation() {
                @Override
                public void close() {
                    throw new IllegalStateException("broken observation");
                }
            };
        }

    }

}
