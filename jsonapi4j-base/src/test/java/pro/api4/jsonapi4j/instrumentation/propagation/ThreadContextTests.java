package pro.api4.jsonapi4j.instrumentation.propagation;

import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import pro.api4.jsonapi4j.principal.AuthenticatedPrincipalContextHolder;
import pro.api4.jsonapi4j.principal.Principal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

public class ThreadContextTests {

    private final List<String> events = new ArrayList<>();

    @AfterEach
    void cleanUp() {
        AuthenticatedPrincipalContextHolder.clear();
        MDC.clear();
    }

    @Nested
    class OtherThread {

        private final ExecutorService executor = Executors.newSingleThreadExecutor();

        @AfterEach
        void shutDown() {
            executor.shutdownNow();
        }

        @Test
        public void wrap_principalSet_isSeenOnTheWorkerThread() {
            AuthenticatedPrincipalContextHolder.setAuthenticatedPrincipalContext(principal("user-1"));
            ThreadContext sut = ThreadContext.capture(JsonApi4jInstrumentation.NO_OP);

            String seen = CompletableFuture.supplyAsync(
                    sut.wrap(() -> AuthenticatedPrincipalContextHolder.getAuthenticatedUserId().orElse(null)),
                    executor
            ).join();

            assertThat(seen).isEqualTo("user-1");
        }

        @Test
        public void wrap_mdcSet_isSeenOnTheWorkerThread() {
            MDC.put("traceId", "abc");
            ThreadContext sut = ThreadContext.capture(JsonApi4jInstrumentation.NO_OP);

            String seen = CompletableFuture.supplyAsync(sut.wrap(() -> MDC.get("traceId")), executor).join();

            assertThat(seen).isEqualTo("abc");
        }

        @Test
        public void wrap_afterRun_leavesTheWorkerThreadClean() {
            AuthenticatedPrincipalContextHolder.setAuthenticatedPrincipalContext(principal("user-1"));
            MDC.put("traceId", "abc");
            ThreadContext sut = ThreadContext.capture(JsonApi4jInstrumentation.NO_OP);
            CompletableFuture.supplyAsync(sut.wrap(() -> null), executor).join();

            List<Object> leftovers = CompletableFuture.supplyAsync(
                    () -> List.<Object>of(
                            AuthenticatedPrincipalContextHolder.getPrincipal().isPresent(),
                            MDC.getCopyOfContextMap() == null || MDC.getCopyOfContextMap().isEmpty()
                    ),
                    executor
            ).join();

            assertThat(leftovers).containsExactly(false, true);
        }

        @Test
        public void wrap_instrumentationCaptures_restoresAndClosesItsSnapshot() {
            ThreadContext sut = ThreadContext.capture(new JsonApi4jInstrumentation() {
                @Override
                public ContextSnapshot captureForAnotherThread() {
                    return () -> {
                        events.add("restore");
                        return () -> events.add("close");
                    };
                }
            });

            CompletableFuture.supplyAsync(sut.wrap(() -> events.add("run")), executor).join();

            assertThat(events).containsExactly("restore", "run", "close");
        }

    }

    @Nested
    class SameThread {

        @Test
        public void restore_onTheCapturingThread_putsBackItsOwnContext() {
            AuthenticatedPrincipalContextHolder.setAuthenticatedPrincipalContext(principal("user-1"));
            MDC.put("traceId", "abc");
            ThreadContext sut = ThreadContext.capture(JsonApi4jInstrumentation.NO_OP);

            sut.wrap(() -> null).get();

            assertThat(AuthenticatedPrincipalContextHolder.getAuthenticatedUserId()).contains("user-1");
            assertThat(MDC.get("traceId")).isEqualTo("abc");
        }

        @Test
        public void restore_differentPrincipalOnTheThread_putsTheThreadsOneBack() {
            ThreadContext sut = ThreadContext.capture(JsonApi4jInstrumentation.NO_OP);
            AuthenticatedPrincipalContextHolder.setAuthenticatedPrincipalContext(principal("user-2"));

            sut.wrap(() -> null).get();

            assertThat(AuthenticatedPrincipalContextHolder.getAuthenticatedUserId()).contains("user-2");
        }

    }

    private static Principal principal(String userId) {
        return new Principal() {
            @Override
            public String authenticatedUserId() {
                return userId;
            }

            @Override
            public List<String> authenticatedClientEntitlements() {
                return List.of();
            }

            @Override
            public Set<String> authenticatedClientScopes() {
                return Set.of();
            }

            @Override
            public Map<String, Object> attributes() {
                return Map.of();
            }
        };
    }

}
