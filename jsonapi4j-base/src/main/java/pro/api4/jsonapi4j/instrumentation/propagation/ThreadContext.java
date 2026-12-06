package pro.api4.jsonapi4j.instrumentation.propagation;

import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import org.slf4j.MDC;
import pro.api4.jsonapi4j.principal.AuthenticatedPrincipalContextHolder;
import pro.api4.jsonapi4j.principal.Principal;

import java.util.Map;
import java.util.function.Supplier;

/**
 * What a request thread knows about the request it serves - the authenticated {@link Principal}, the logging
 * {@link MDC} and the {@link ContextSnapshot} of the instrumentation - captured as work is handed to an executor, and
 * restored on the thread that runs it.
 * <p>
 * Restoring puts back what the running thread had before, rather than clearing it: an executor may run the work on
 * the calling thread itself, which must keep its own context afterwards.
 */
public final class ThreadContext {

    private final Principal principal;
    private final Map<String, String> mdc;
    private final ContextSnapshot snapshot;

    private ThreadContext(Principal principal, Map<String, String> mdc, ContextSnapshot snapshot) {
        this.principal = principal;
        this.mdc = mdc;
        this.snapshot = snapshot;
    }

    /**
     * @param instrumentation the instrumentation whose context to capture as well
     */
    public static ThreadContext capture(JsonApi4jInstrumentation instrumentation) {
        return new ThreadContext(
                AuthenticatedPrincipalContextHolder.copy(),
                MDC.getCopyOfContextMap(),
                instrumentation == null ? ContextSnapshot.NO_OP : instrumentation.captureForAnotherThread()
        );
    }

    /**
     * @return {@code supplier}, run with this context restored
     */
    public <RESULT> Supplier<RESULT> wrap(Supplier<RESULT> supplier) {
        return () -> {
            try (ContextSnapshot.Scope ignored = restore()) {
                return supplier.get();
            }
        };
    }

    /**
     * Makes this context current on the calling thread.
     *
     * @return the scope that puts back what the thread had before, once closed
     */
    public ContextSnapshot.Scope restore() {
        Principal previousPrincipal = AuthenticatedPrincipalContextHolder.getPrincipal().orElse(null);
        Map<String, String> previousMdc = MDC.getCopyOfContextMap();
        AuthenticatedPrincipalContextHolder.setAuthenticatedPrincipalContext(principal);
        setMdc(mdc);
        ContextSnapshot.Scope scope = snapshot.restore();
        return () -> {
            try {
                scope.close();
            } finally {
                setMdc(previousMdc);
                AuthenticatedPrincipalContextHolder.setAuthenticatedPrincipalContext(previousPrincipal);
            }
        };
    }

    private static void setMdc(Map<String, String> contextMap) {
        if (contextMap == null) {
            MDC.clear();
        } else {
            MDC.setContextMap(contextMap);
        }
    }

}
