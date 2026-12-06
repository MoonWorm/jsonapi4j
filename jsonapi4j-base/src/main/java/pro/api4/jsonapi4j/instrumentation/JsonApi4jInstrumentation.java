package pro.api4.jsonapi4j.instrumentation;

import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;

/**
 * Observes the stages of request processing - to trace, measure or log them - without taking part in it. Contributed
 * by a plugin through {@link pro.api4.jsonapi4j.plugin.JsonApi4jPlugin#instrumentation()}.
 * <p>
 * Unlike the plugin visitors, which are called at points of the pipeline and may change its course, an
 * instrumentation wraps each stage: a {@code begin*} method is called as the stage starts, and the
 * {@link StageObservation} it returns is closed as the stage ends - also when the stage throws, which is reported to
 * {@link StageObservation#error(Throwable)} first. Stages nest: an operation contains its data retrieval, the plugin
 * phases and the relationships resolved for it; the includes of a request contain their fetches, and an in-process
 * fetch contains the operation it executes.
 * <p>
 * Every method has a default that observes nothing, so an implementation overrides only the stages it cares for, and
 * a stage added in a later version is never a breaking change. Implementations must be thread-safe - stages of one
 * request run on several threads - and must not throw: a failure is logged and ignored, never allowed to fail the
 * request.
 */
public interface JsonApi4jInstrumentation {

    /**
     * Observes nothing - what the framework uses when no plugin contributes an instrumentation. The framework checks
     * for it, so a request costs nothing extra without one.
     */
    JsonApi4jInstrumentation NO_OP = new JsonApi4jInstrumentation() {
    };

    /**
     * Begins a JSON:API operation - validating the request, retrieving its data, running plugin phases and resolving
     * relationships, all of which nest inside it. Called on the thread that executes the request: the request thread,
     * or an executor thread for an in-process include fetch.
     *
     * @see OperationObservationPayload
     */
    default StageObservation beginOperation(OperationObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Begins the application's operation call alone - {@code readById}, {@code readPage}, {@code create} and the
     * like. Called on the thread running the pipeline: the request thread for the primary data, an executor thread for
     * a relationship's data. Reports {@link StageObservation#RESULT_COUNT_ATTRIBUTE} once the call
     * returns.
     *
     * @see DataRetrievalObservationPayload
     */
    default StageObservation beginDataRetrieval(DataRetrievalObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Begins resolving one relationship of the primary data, its own data retrieval and plugin phases nested inside.
     * Called on the executor thread the relationship is resolved on, once the submitting thread's state is restored
     * there - see {@link #captureForAnotherThread()}.
     *
     * @see RelationshipObservationPayload
     */
    default StageObservation beginRelationship(RelationshipObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Begins one plugin visiting one phase of the pipeline. Called on the thread running the pipeline. Reports
     * {@link StageObservation#CONTINUATION_ATTRIBUTE} once the visitor returns.
     *
     * @see PluginPhaseObservationPayload
     */
    default StageObservation beginPluginPhase(PluginPhaseObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Begins resolving the {@code include} query of a request, every fetch made for it nested inside. Called on the
     * thread serving the request, once its primary document is ready.
     *
     * @see IncludesObservationPayload
     */
    default StageObservation beginIncludes(IncludesObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Begins one fetch of included resources of a single type - the requests to another service, or the in-process
     * operation, it makes nested inside. Called on the executor thread the fetch runs on, once the submitting thread's
     * state is restored there. Reports {@link StageObservation#RESULT_COUNT_ATTRIBUTE} once the fetch
     * returns.
     *
     * @see IncludeFetchObservationPayload
     */
    default StageObservation beginIncludeFetch(IncludeFetchObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Begins a request to another service, before it is sent - see {@link OutgoingRequestObservationPayload}. The
     * place to add the headers that carry this instrumentation's context there.
     */
    default StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload payload) {
        return StageObservation.NO_OP;
    }

    /**
     * Captures this instrumentation's thread-bound state - its current span, say - for work that is about to continue
     * on another thread: relationships and include fetches resolved in parallel. Called on the submitting thread; the
     * thread that runs the work {@link ContextSnapshot#restore() restores} the snapshot.
     * <p>
     * Not a {@code begin*} stage: a stage is one interval on one thread, while this spans two moments on two threads.
     * <ul>
     *   <li>Called once per piece of work handed off - possibly many times per request - so keep it cheap.</li>
     *   <li>The work may run on the submitting thread itself, when the executor runs tasks inline; the scope returned
     *       by {@code restore()} must then put back that thread's own state, not clear it.</li>
     *   <li>A snapshot is restored at most once, and its scope closed exactly once, on the restoring thread.</li>
     *   <li>Executors may already propagate the same state - the OpenTelemetry Java agent instruments them -
     *       so restoring what is already current must be harmless.</li>
     * </ul>
     */
    default ContextSnapshot captureForAnotherThread() {
        return ContextSnapshot.NO_OP;
    }

}
