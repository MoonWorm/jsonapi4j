package pro.api4.jsonapi4j.instrumentation.propagation;

import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;

/**
 * The thread-bound state of an instrumentation - a trace context, typically - captured on the thread that hands work
 * to an executor, so it can be {@link #restore() restored} on the thread that runs it. That is what keeps the spans
 * of relationships and includes, which are resolved in parallel, in the trace of the request they belong to.
 *
 * @see JsonApi4jInstrumentation#captureForAnotherThread()
 */
@FunctionalInterface
public interface ContextSnapshot {

    /**
     * Captures nothing and restores nothing.
     */
    ContextSnapshot NO_OP = () -> Scope.NO_OP;

    /**
     * Makes the captured state current on this thread.
     *
     * @return the scope to close once the work is done, which puts back what was current before
     */
    Scope restore();

    /**
     * The captured state being current on a thread, until closed.
     */
    @FunctionalInterface
    interface Scope extends AutoCloseable {

        Scope NO_OP = () -> {
        };

        @Override
        void close();

    }

}
