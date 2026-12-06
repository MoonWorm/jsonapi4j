package pro.api4.jsonapi4j.instrumentation;

import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.ToIntFunction;

/**
 * The one way the framework runs a stage of request processing under a {@link JsonApi4jInstrumentation}, called where
 * the stage happens. Every call reads in the order the stage goes through:
 * <pre>{@code
 * observer.outgoingRequest(new OutgoingRequestObservationPayload(GET, uri, "countries", headers)) // what it is
 *         .call(() -> client.send(request))                                                       // the work
 *         .reportingStatusCode(HttpResponse::statusCode)                                          // what to report
 *         .run();
 *
 * observer.includes(new IncludesObservationPayload(includes))
 *         .call(() -> resolve(includes))                                                          // nothing to report
 *         .run();
 * }</pre>
 * Each stage offers only the {@code reporting...} method that fits it - {@code reportingResultCount},
 * {@code reportingStatusCode} or {@code reportingContinuation} - each taking how to read the value from the result.
 * Running begins the stage's observation, runs the stage, reports what it returned, and closes the observation - also
 * when the stage throws, which is reported first. The stage may throw the checked exceptions of what it calls; they
 * reach the caller unchanged. With {@link JsonApi4jInstrumentation#NO_OP} the stage simply runs.
 * <p>
 * Each stage method takes the stage's observation payload - what the instrumentation is told about the stage. Bound to
 * an instrumentation; immutable, so one instance may be shared.
 */
public final class StageObserver {

    private static final StageObserver NO_OP = new StageObserver(JsonApi4jInstrumentation.NO_OP);

    private final JsonApi4jInstrumentation instrumentation;

    private StageObserver(JsonApi4jInstrumentation instrumentation) {
        this.instrumentation = instrumentation;
    }

    /**
     * @param instrumentation what observes the stages, {@code null} for nothing
     */
    public static StageObserver of(JsonApi4jInstrumentation instrumentation) {
        return instrumentation == null || instrumentation == JsonApi4jInstrumentation.NO_OP
                ? NO_OP
                : new StageObserver(instrumentation);
    }

    public PendingStage operation(OperationObservationPayload payload) {
        return new PendingStage(instrumentation(), i -> i.beginOperation(payload));
    }

    /**
     * Reports the count of data items a result holds - see {@link ResultCountCall#reportingResultCount}.
     */
    public PendingResultCountStage dataRetrieval(DataRetrievalObservationPayload payload) {
        return new PendingResultCountStage(instrumentation(), i -> i.beginDataRetrieval(payload));
    }

    /**
     * Reports the continuation the visitor returns - see {@link ContinuationCall#reportingContinuation}.
     */
    public PendingContinuationStage pluginPhase(PluginPhaseObservationPayload payload) {
        return new PendingContinuationStage(instrumentation(), i -> i.beginPluginPhase(payload));
    }

    public PendingStage relationship(RelationshipObservationPayload payload) {
        return new PendingStage(instrumentation(), i -> i.beginRelationship(payload));
    }

    public PendingStage includes(IncludesObservationPayload payload) {
        return new PendingStage(instrumentation(), i -> i.beginIncludes(payload));
    }

    /**
     * Reports the count of resources a result holds - see {@link ResultCountCall#reportingResultCount}.
     */
    public PendingResultCountStage includeFetch(IncludeFetchObservationPayload payload) {
        return new PendingResultCountStage(instrumentation(), i -> i.beginIncludeFetch(payload));
    }

    /**
     * Reports the HTTP status code of a response - see {@link StatusCodeCall#reportingStatusCode}.
     */
    public PendingStatusCodeStage outgoingRequest(OutgoingRequestObservationPayload payload) {
        return new PendingStatusCodeStage(instrumentation(), i -> i.beginOutgoingRequest(payload));
    }

    /**
     * @return the instrumentation stages are observed by, {@code null} when none is - then stages simply run
     */
    private JsonApi4jInstrumentation instrumentation() {
        return this == NO_OP ? null : instrumentation;
    }

    /**
     * A stage about to run, given its work with {@link #call}.
     */
    public static final class PendingStage {

        private final JsonApi4jInstrumentation instrumentation;
        private final Function<JsonApi4jInstrumentation, StageObservation> begin;

        private PendingStage(JsonApi4jInstrumentation instrumentation,
                             Function<JsonApi4jInstrumentation, StageObservation> begin) {
            this.instrumentation = instrumentation;
            this.begin = begin;
        }

        /**
         * @param work the stage itself, not run yet
         */
        public <RESULT, E extends Exception> ObservedCall<RESULT, E> call(ThrowingSupplier<RESULT, E> work) {
            return new ObservedCall<>(instrumentation, begin, work);
        }

    }

    /**
     * A stage about to run that reports how many items its result holds, given its work with {@link #call}.
     */
    public static final class PendingResultCountStage {

        private final JsonApi4jInstrumentation instrumentation;
        private final Function<JsonApi4jInstrumentation, StageObservation> begin;

        private PendingResultCountStage(JsonApi4jInstrumentation instrumentation,
                                        Function<JsonApi4jInstrumentation, StageObservation> begin) {
            this.instrumentation = instrumentation;
            this.begin = begin;
        }

        /**
         * @param work the stage itself, not run yet
         */
        public <RESULT, E extends Exception> ResultCountCall<RESULT, E> call(ThrowingSupplier<RESULT, E> work) {
            return new ResultCountCall<>(instrumentation, begin, work);
        }

    }

    /**
     * A stage about to run that reports the HTTP status code of its response, given its work with {@link #call}.
     */
    public static final class PendingStatusCodeStage {

        private final JsonApi4jInstrumentation instrumentation;
        private final Function<JsonApi4jInstrumentation, StageObservation> begin;

        private PendingStatusCodeStage(JsonApi4jInstrumentation instrumentation,
                                       Function<JsonApi4jInstrumentation, StageObservation> begin) {
            this.instrumentation = instrumentation;
            this.begin = begin;
        }

        /**
         * @param work the stage itself, not run yet
         */
        public <RESULT, E extends Exception> StatusCodeCall<RESULT, E> call(ThrowingSupplier<RESULT, E> work) {
            return new StatusCodeCall<>(instrumentation, begin, work);
        }

    }

    /**
     * A plugin phase about to run that reports the continuation its visitor returns, given the visitor call with
     * {@link #call}.
     */
    public static final class PendingContinuationStage {

        private final JsonApi4jInstrumentation instrumentation;
        private final Function<JsonApi4jInstrumentation, StageObservation> begin;

        private PendingContinuationStage(JsonApi4jInstrumentation instrumentation,
                                         Function<JsonApi4jInstrumentation, StageObservation> begin) {
            this.instrumentation = instrumentation;
            this.begin = begin;
        }

        /**
         * @param work calls the visitor method of the phase, not run yet
         */
        public <RESULT, E extends Exception> ContinuationCall<RESULT, E> call(ThrowingSupplier<RESULT, E> work) {
            return new ContinuationCall<>(instrumentation, begin, work);
        }

    }

    /**
     * A stage given its work, ready to {@link #run}.
     */
    public static class ObservedCall<RESULT, E extends Exception> {

        private final JsonApi4jInstrumentation instrumentation;
        private final Function<JsonApi4jInstrumentation, StageObservation> begin;
        private final ThrowingSupplier<RESULT, E> work;
        private BiConsumer<StageObservation, RESULT> report = (observation, result) -> {
        };

        private ObservedCall(JsonApi4jInstrumentation instrumentation,
                             Function<JsonApi4jInstrumentation, StageObservation> begin,
                             ThrowingSupplier<RESULT, E> work) {
            this.instrumentation = instrumentation;
            this.begin = begin;
            this.work = work;
        }

        void report(BiConsumer<StageObservation, RESULT> report) {
            this.report = report;
        }

        /**
         * Runs the stage under observation: begins it, runs the work, reports what it returned and closes it - also
         * when the work throws, which is reported first and then rethrown unchanged.
         *
         * @return what the work returned
         */
        public RESULT run() throws E {
            if (instrumentation == null) {
                return work.get();
            }
            try (StageObservation observation = begin.apply(instrumentation)) {
                RESULT result;
                try {
                    result = work.get();
                } catch (Exception | Error e) {
                    observation.error(e);
                    throw e;
                }
                report.accept(observation, result);
                return result;
            }
        }

    }

    /**
     * A stage given its work, that can report how many items the result holds.
     */
    public static final class ResultCountCall<RESULT, E extends Exception> extends ObservedCall<RESULT, E> {

        private ResultCountCall(JsonApi4jInstrumentation instrumentation,
                                Function<JsonApi4jInstrumentation, StageObservation> begin,
                                ThrowingSupplier<RESULT, E> work) {
            super(instrumentation, begin, work);
        }

        /**
         * @param resultCount how many items a result holds - data items, resources. Not called for a {@code null}
         *                    result, which counts as {@code 0}.
         */
        public ResultCountCall<RESULT, E> reportingResultCount(ToIntFunction<RESULT> resultCount) {
            report((observation, result) -> observation.attribute(
                    StageObservation.RESULT_COUNT_ATTRIBUTE,
                    result == null ? 0 : resultCount.applyAsInt(result)
            ));
            return this;
        }

    }

    /**
     * A stage given its work, that can report the HTTP status code of its response.
     */
    public static final class StatusCodeCall<RESULT, E extends Exception> extends ObservedCall<RESULT, E> {

        private StatusCodeCall(JsonApi4jInstrumentation instrumentation,
                               Function<JsonApi4jInstrumentation, StageObservation> begin,
                               ThrowingSupplier<RESULT, E> work) {
            super(instrumentation, begin, work);
        }

        /**
         * @param statusCode the HTTP status code of a response. Not called for a {@code null} response, which reports
         *                   nothing.
         */
        public StatusCodeCall<RESULT, E> reportingStatusCode(ToIntFunction<RESULT> statusCode) {
            report((observation, result) -> {
                if (result != null) {
                    observation.attribute(
                            StageObservation.STATUS_CODE_ATTRIBUTE,
                            statusCode.applyAsInt(result)
                    );
                }
            });
            return this;
        }

    }

    /**
     * A plugin phase given its visitor call, that can report the continuation the visitor returns.
     */
    public static final class ContinuationCall<RESULT, E extends Exception> extends ObservedCall<RESULT, E> {

        private ContinuationCall(JsonApi4jInstrumentation instrumentation,
                                 Function<JsonApi4jInstrumentation, StageObservation> begin,
                                 ThrowingSupplier<RESULT, E> work) {
            super(instrumentation, begin, work);
        }

        /**
         * @param continuation the continuation a visitor's result holds - {@code DO_NOTHING}, {@code RETURN_DOC},
         *                     {@code MUTATE_REQUEST} or {@code MUTATE_DOC}. Not called for a {@code null} result,
         *                     which reports nothing.
         */
        public ContinuationCall<RESULT, E> reportingContinuation(Function<RESULT, ? extends Enum<?>> continuation) {
            report((observation, result) -> {
                if (result != null) {
                    observation.attribute(
                            StageObservation.CONTINUATION_ATTRIBUTE,
                            String.valueOf(continuation.apply(result))
                    );
                }
            });
            return this;
        }

    }

    /**
     * A stage that may throw the checked exceptions of what it calls.
     *
     * @param <E> the checked exception it throws, {@link RuntimeException} for none
     */
    @FunctionalInterface
    public interface ThrowingSupplier<RESULT, E extends Exception> {

        RESULT get() throws E;

    }

}
