package pro.api4.jsonapi4j.instrumentation;

import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;

/**
 * One stage of request processing being observed - a span, a timer, a log line - from the moment a
 * {@link JsonApi4jInstrumentation} {@code begin*} method returns it until the framework {@link #close() closes} it.
 * <p>
 * The framework opens and closes an observation on the same thread, in a {@code try}-with-resources block, so an
 * implementation may bind thread-local state - make its span current, for instance - for the duration of the stage.
 * Stages started inside it, on this thread or on one a {@link ContextSnapshot} was restored on, nest under it.
 * <p>
 * Implementations must not throw: the framework guards every call, but a failing observation is logged and ignored
 * rather than allowed to fail the request.
 */
public interface StageObservation extends AutoCloseable {

    /**
     * Observes nothing - what every {@code begin*} method returns by default.
     */
    StageObservation NO_OP = new StageObservation() {
    };

    /**
     * How many items a stage's result holds - data items for a data retrieval, resources for an include fetch. An
     * {@code int}, reported once the stage returns.
     */
    String RESULT_COUNT_ATTRIBUTE = "result.count";

    /**
     * The HTTP status code another service answered a request with. An {@code int}, reported once it answers.
     */
    String STATUS_CODE_ATTRIBUTE = "status_code";

    /**
     * The continuation a plugin visitor returned - {@code DO_NOTHING}, {@code RETURN_DOC}, {@code MUTATE_REQUEST} or
     * {@code MUTATE_DOC}, as a {@code String}. Reported once the visitor returns.
     */
    String CONTINUATION_ATTRIBUTE = "continuation";

    /**
     * Records a fact about the stage learned while it ran - a result count, the continuation a plugin chose. Called
     * any number of times before {@link #close()}.
     *
     * @param key   the attribute name: {@link #RESULT_COUNT_ATTRIBUTE}, {@link #STATUS_CODE_ATTRIBUTE} or
     *              {@link #CONTINUATION_ATTRIBUTE}
     * @param value the value, never {@code null}
     */
    default void attribute(String key, Object value) {
    }

    /**
     * Records that the stage failed. Called at most once, before {@link #close()}, which is still called.
     *
     * @param error what the stage threw
     */
    default void error(Throwable error) {
    }

    /**
     * Ends the stage - whether it succeeded or not.
     */
    @Override
    default void close() {
    }

}
