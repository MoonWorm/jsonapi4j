package pro.api4.jsonapi4j.compound.docs.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import pro.api4.jsonapi4j.compound.docs.CompoundDocsRequest;
import pro.api4.jsonapi4j.compound.docs.Deadline;
import pro.api4.jsonapi4j.compound.docs.DomainSettings;
import pro.api4.jsonapi4j.compound.docs.config.CompoundDocsResolverConfig;
import pro.api4.jsonapi4j.compound.docs.config.Deduplication;
import pro.api4.jsonapi4j.compound.docs.config.ErrorStrategy;
import pro.api4.jsonapi4j.compound.docs.config.Propagation;
import pro.api4.jsonapi4j.compound.docs.config.UnsupportedIncludeStrategy;
import pro.api4.jsonapi4j.compound.docs.exception.DownstreamTimeoutException;
import pro.api4.jsonapi4j.compound.docs.exception.ErrorJsonApiResponseException;
import pro.api4.jsonapi4j.compound.docs.exception.RejectedIncludesException;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObservation;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class JsonApi4jCompoundDocsApiHttpClientTests {

    private static final CompoundDocsResolverConfig CONFIG = config(10_000);
    private static final CompoundDocsRequest REQUEST = new CompoundDocsRequest(
            "GET", List.of("placeOfBirth"), Map.of(), Map.of(), "/users/1", Map.of()
    );

    private static final String UNSUPPORTED_CURRENCIES =
            "{\"errors\":[{\"code\":\"UNSUPPORTED_INCLUDE\",\"meta\":{\"path\":\"currencies\"}}]}";

    private final JsonApi4jCompoundDocsApiHttpClient sut = new JsonApi4jCompoundDocsApiHttpClient(new ObjectMapper(), CONFIG);
    private HttpServer server;

    @AfterEach
    public void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Nested
    class Fetch {

        @Test
        public void fetch_successfulResponse_returnsResourcesAndDisablesCompoundDocsDownstream() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[{\"type\":\"countries\",\"id\":\"US\"}]}", 0, requestHeaders);

            FetchResult result = sut.fetch(batch(), REQUEST);

            assertThat(result.resources()).extracting(r -> r.idAndType().getId()).containsExactly("US");
            assertThat(result.incompleteReason()).isNull();
            assertThat(result.directives().getMaxAge()).isEqualTo(300L);
            assertThat(requestHeaders.get().getFirst("X-Disable-Compound-Docs")).isEqualTo("true");
        }

        @Test
        public void fetch_non200Response_throwsErrorJsonApiResponseException() throws IOException {
            startServer(503, "unavailable", 0, new AtomicReference<>());

            assertThatThrownBy(() -> sut.fetch(batch(), REQUEST))
                    .isExactlyInstanceOf(ErrorJsonApiResponseException.class)
                    .hasMessageContaining("503");
        }

        @Test
        public void fetch_badRequestRejectingRequestedIncludes_throwsRejectedIncludesException() throws IOException {
            startServer(400, UNSUPPORTED_CURRENCIES, 0, new AtomicReference<>());

            BatchFetch<DomainSettings.OverHttp> withIncludes = new BatchFetch<>(
                    batch().domainSettings(), "countries", Set.of("US"), Set.of("currencies", "economy")
            );

            assertThatThrownBy(() -> sut.fetch(withIncludes, REQUEST))
                    .isInstanceOfSatisfying(RejectedIncludesException.class, e -> {
                        assertThat(e.getResourceType()).isEqualTo("countries");
                        assertThat(e.getRelationshipNames()).containsExactly("currencies");
                    });
        }

        @Test
        public void fetch_badRequestRejectingIncludesNotRequested_throwsErrorJsonApiResponseException() throws IOException {
            startServer(400, UNSUPPORTED_CURRENCIES, 0, new AtomicReference<>());

            assertThatThrownBy(() -> sut.fetch(batch(), REQUEST))
                    .isExactlyInstanceOf(ErrorJsonApiResponseException.class)
                    .hasMessageContaining("400");
        }

        @Test
        public void fetch_responseSlowerThanRequestTimeout_throwsDownstreamTimeoutException() throws IOException {
            JsonApi4jCompoundDocsApiHttpClient impatient = new JsonApi4jCompoundDocsApiHttpClient(new ObjectMapper(), config(300));
            startServer(200, "{\"data\":[]}", 2000, new AtomicReference<>());

            assertThatThrownBy(() -> impatient.fetch(batch(), REQUEST))
                    .isInstanceOf(DownstreamTimeoutException.class);
        }

        @Test
        public void fetch_responseSlowerThanDeadline_throwsDownstreamTimeoutException() throws IOException {
            startServer(200, "{\"data\":[]}", 2000, new AtomicReference<>());
            BatchFetch<DomainSettings.OverHttp> withDeadline = new BatchFetch<>(
                    batch().domainSettings(), "countries", Set.of("US"), Set.of(), Deadline.after(300)
            );

            long start = System.nanoTime();
            assertThatThrownBy(() -> sut.fetch(withDeadline, REQUEST))
                    .isInstanceOf(DownstreamTimeoutException.class);
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(1500));
        }

        @Test
        public void fetch_deadlineAlreadyExpired_throwsWithoutSendingRequest() throws Exception {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);
            BatchFetch<DomainSettings.OverHttp> expired = new BatchFetch<>(
                    batch().domainSettings(), "countries", Set.of("US"), Set.of(), Deadline.after(1)
            );
            Thread.sleep(5);

            assertThatThrownBy(() -> sut.fetch(expired, REQUEST))
                    .isInstanceOf(DownstreamTimeoutException.class)
                    .hasMessageStartingWith("Includes deadline exceeded before GET");
            assertThat(requestHeaders.get()).isNull();
        }

        @Test
        public void fetch_bodyIsNotJson_throwsErrorJsonApiResponseException() throws IOException {
            startServer(200, "<html>oops</html>", 0, new AtomicReference<>());

            assertThatThrownBy(() -> sut.fetch(batch(), REQUEST))
                    .isExactlyInstanceOf(ErrorJsonApiResponseException.class);
        }

        @Test
        public void fetch_connectionRefused_throwsErrorJsonApiResponseException() {
            BatchFetch<DomainSettings.OverHttp> unreachable = new BatchFetch<>(
                    DomainSettings.overHttp(URI.create("http://127.0.0.1:1/jsonapi")), "countries", Set.of("US"), Set.of()
            );

            assertThatThrownBy(() -> sut.fetch(unreachable, REQUEST))
                    .isExactlyInstanceOf(ErrorJsonApiResponseException.class);
        }

    }

    @Nested
    class Instrumentation {

        private final List<Object> events = new ArrayList<>();

        private JsonApi4jCompoundDocsApiHttpClient instrumented(Map<String, String> headersToSet) {
            return new JsonApi4jCompoundDocsApiHttpClient(new ObjectMapper(), CONFIG, new JsonApi4jInstrumentation() {
                @Override
                public StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload stage) {
                    events.add(stage.method() + " " + stage.resourceType());
                    headersToSet.forEach(stage.headers()::set);
                    return new StageObservation() {
                        @Override
                        public void attribute(String key, Object value) {
                            events.add(key + "=" + value);
                        }
                    };
                }
            });
        }

        @Test
        public void fetch_instrumentationSetsAHeader_sendsIt() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);

            instrumented(Map.of("traceparent", "00-trace-span-01")).fetch(batch(), REQUEST);

            assertThat(requestHeaders.get().getFirst("traceparent")).isEqualTo("00-trace-span-01");
        }

        @Test
        public void fetch_instrumentationSetsAHeaderTheFrameworkControls_isIgnored() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);

            instrumented(Map.of("Accept", "text/html", "X-Forwarded-For", "10.0.0.1")).fetch(batch(), REQUEST);

            assertThat(requestHeaders.get().get("Accept")).containsExactly("application/vnd.api+json");
            assertThat(requestHeaders.get()).doesNotContainKey("X-forwarded-for");
        }

        @Test
        public void fetch_instrumented_reportsTheRequestAndItsStatusCode() throws IOException {
            startServer(200, "{\"data\":[]}", 0, new AtomicReference<>());

            instrumented(Map.of()).fetch(batch(), REQUEST);

            assertThat(events).containsExactly(
                    "GET countries",
                    StageObservation.STATUS_CODE_ATTRIBUTE + "=200"
            );
        }

    }

    private void startServer(int status,
                             String body,
                             long delayMs,
                             AtomicReference<Headers> requestHeaders) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/jsonapi/countries", exchange -> {
            requestHeaders.set(exchange.getRequestHeaders());
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Cache-Control", "max-age=300");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    private static CompoundDocsResolverConfig config(long httpRequestTimeoutMs) {
        return new CompoundDocsResolverConfig(
                true, 2, UnsupportedIncludeStrategy.FAIL, 100, ErrorStrategy.IGNORE, List.of(Propagation.HEADERS),
                Set.of("Authorization", "Cookie"), Deduplication.DATA_AND_INCLUDED, 1000, httpRequestTimeoutMs, 0, false, 1
        );
    }

    private BatchFetch<DomainSettings.OverHttp> batch() {
        return new BatchFetch<>(DomainSettings.overHttp(baseUrl()), "countries", Set.of("US"), Set.of());
    }

    private URI baseUrl() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/jsonapi");
    }

    @Nested
    class SharedClient {

        @Test
        public void constructor_newInstance_buildsNoHttpClientYet() {
            assertThat(sut).extracting("client").isNull();
        }

        @Test
        public void fetch_severalFetches_reuseOneHttpClient() throws IOException {
            startServer(200, "{\"data\":[]}", 0, new AtomicReference<>());

            sut.fetch(batch(), REQUEST);
            Object afterFirstFetch = assertThat(sut).extracting("client").isNotNull().actual();
            sut.fetch(batch(), REQUEST);

            assertThat(sut).extracting("client").isSameAs(afterFirstFetch);
        }

    }

    @Nested
    class HeaderPropagation {

        @Test
        public void fetch_headersShapingTheResponse_areReplacedByJsonApiDefaults() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);

            sut.fetch(batch(), requestWithHeaders(Map.of(
                    "Accept", List.of("text/html"),
                    "Accept-Encoding", List.of("gzip, br"),
                    "If-None-Match", List.of("\"v1\""),
                    "Range", List.of("bytes=0-10"),
                    "Accept-Language", List.of("de")
            )));

            Headers received = requestHeaders.get();
            assertThat(received.get("Accept")).containsExactly("application/vnd.api+json");
            assertThat(received).doesNotContainKeys("Accept-encoding", "If-none-match", "Range");
            assertThat(received.getFirst("Accept-Language")).isEqualTo("de");
        }

        @Test
        public void fetch_domainNotTrustedWithCredentials_leavesThemOut() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);

            sut.fetch(batch(), requestWithHeaders(Map.of(
                    "authorization", List.of("Bearer token"),
                    "Cookie", List.of("session=1"),
                    "X-Tenant", List.of("acme")
            )));

            assertThat(requestHeaders.get()).doesNotContainKeys("Authorization", "Cookie");
            assertThat(requestHeaders.get().getFirst("X-Tenant")).isEqualTo("acme");
        }

        @Test
        public void fetch_domainTrustedWithCredentials_sendsThemWithCookiesJoined() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);
            BatchFetch<DomainSettings.OverHttp> trusted = new BatchFetch<>(
                    DomainSettings.overHttp(baseUrl(), 20, true), "countries", Set.of("US"), Set.of()
            );

            sut.fetch(trusted, requestWithHeaders(Map.of(
                    "Authorization", List.of("Bearer token"),
                    "Cookie", List.of("session=1", "theme=dark")
            )));

            assertThat(requestHeaders.get().getFirst("Authorization")).isEqualTo("Bearer token");
            assertThat(requestHeaders.get().get("Cookie")).containsExactly("session=1; theme=dark");
        }

        @Test
        public void fetch_headerWithSeveralValues_sendsEachOfThem() throws IOException {
            AtomicReference<Headers> requestHeaders = new AtomicReference<>();
            startServer(200, "{\"data\":[]}", 0, requestHeaders);

            sut.fetch(batch(), requestWithHeaders(Map.of("X-Feature", List.of("a", "b"))));

            assertThat(requestHeaders.get().get("X-Feature")).containsExactly("a", "b");
        }

        private CompoundDocsRequest requestWithHeaders(Map<String, List<String>> headers) {
            return new CompoundDocsRequest("GET", List.of("placeOfBirth"), Map.of(), headers, "/users/1", Map.of());
        }

    }

    @Nested
    class IsPropagatable {

        @ParameterizedTest
        @ValueSource(strings = {
                "Accept", "Accept-Encoding", "Content-Type", "If-Match", "If-Modified-Since", "If-None-Match",
                "If-Range", "If-Unmodified-Since", "Range", "X-Disable-Compound-Docs"
        })
        public void isPropagatable_headerShapingTheResponse_returnsFalse(String header) {
            assertThat(JsonApi4jCompoundDocsApiHttpClient.isPropagatable(header)).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {"Keep-Alive", "Proxy-Connection", "TE", "Trailer", "Transfer-Encoding"})
        public void isPropagatable_hopByHopHeader_returnsFalse(String header) {
            assertThat(JsonApi4jCompoundDocsApiHttpClient.isPropagatable(header)).isFalse();
        }


        @ParameterizedTest
        @ValueSource(strings = {"Forwarded", "X-Forwarded-For", "x-forwarded-for", "X-Real-IP"})
        public void isPropagatable_clientAddressHeader_returnsFalse(String header) {
            assertThat(JsonApi4jCompoundDocsApiHttpClient.isPropagatable(header)).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {"Host", "Connection", "Content-Length", "Expect", "Upgrade"})
        public void isPropagatable_restrictedHeader_returnsFalse(String header) {
            assertThat(JsonApi4jCompoundDocsApiHttpClient.isPropagatable(header)).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "Authorization",
                "Accept-Language",
                "traceparent",
                "X-Forwarded-Proto",
                "X-Forwarded-Host",
                "X-Forwarded-User",
                "X-Forwarded-Client-Cert"
        })
        public void isPropagatable_regularHeader_returnsTrue(String header) {
            assertThat(JsonApi4jCompoundDocsApiHttpClient.isPropagatable(header)).isTrue();
        }

    }

}
