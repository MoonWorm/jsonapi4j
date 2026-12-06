package pro.api4.jsonapi4j.compound.docs.client;

import pro.api4.jsonapi4j.operation.OperationType.Method;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import pro.api4.jsonapi4j.compound.docs.CompoundDocsRequest;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.propagation.OutgoingHeaders;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObserver;
import pro.api4.jsonapi4j.compound.docs.DomainSettings;
import pro.api4.jsonapi4j.compound.docs.config.CompoundDocsResolverConfig;
import pro.api4.jsonapi4j.compound.docs.config.ErrorStrategy;
import pro.api4.jsonapi4j.compound.docs.config.Propagation;
import pro.api4.jsonapi4j.compound.docs.exception.DownstreamTimeoutException;
import pro.api4.jsonapi4j.compound.docs.exception.ErrorJsonApiResponseException;
import pro.api4.jsonapi4j.compound.docs.exception.RejectedIncludesException;
import pro.api4.jsonapi4j.compound.docs.json.JsonApiResponseParser;
import pro.api4.jsonapi4j.compound.docs.json.ParsedResource;
import pro.api4.jsonapi4j.http.cache.CacheControlParser;
import pro.api4.jsonapi4j.request.JsonApiMediaType;
import pro.api4.jsonapi4j.http.cache.CacheControlDirectives;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static pro.api4.jsonapi4j.http.HttpHeaders.ACCEPT;
import static pro.api4.jsonapi4j.http.HttpHeaders.CACHE_CONTROL;
import static pro.api4.jsonapi4j.http.HttpHeaders.X_DISABLE_COMPOUND_DOCS;
import static pro.api4.jsonapi4j.operation.ReadMultipleResourcesOperation.ID_FILTER_NAME;

@Slf4j
public class JsonApi4jCompoundDocsApiHttpClient implements BatchFetcher<DomainSettings.OverHttp> {

    /**
     * Headers the JDK client refuses, as it sets them itself.
     */
    private static final Set<String> DISALLOWED_HEADERS = Set.of(
            "connection",
            "content-length",
            "expect",
            "host",
            "upgrade"
    );

    /**
     * Hop-by-hop headers describe the client's connection to this server, not the next one.
     */
    private static final Set<String> HOP_BY_HOP_HEADERS = Set.of(
            "keep-alive",
            "proxy-connection",
            "te",
            "trailer",
            "transfer-encoding"
    );

    /**
     * Headers that would change the response away from a complete, plain JSON:API document: a compressed body the JDK
     * client does not decompress, a {@code 304} or a {@code 206}, or another media type. The resolver asks for what it
     * needs itself, and so it does with {@code X-Disable-Compound-Docs}.
     */
    private static final Set<String> RESPONSE_SHAPING_HEADERS = Set.of(
            "accept",
            "accept-encoding",
            "content-type",
            "if-match",
            "if-modified-since",
            "if-none-match",
            "if-range",
            "if-unmodified-since",
            "range",
            X_DISABLE_COMPOUND_DOCS.getName().toLowerCase(Locale.ROOT)
    );

    /**
     * Headers that claim a client address are never propagated. An include call is the app calling a service directly -
     * possibly itself, at {@code mapping.default.url} - and a service that trusts the app as a proxy (e.g. through
     * Tomcat's {@code RemoteIpValve}) would otherwise take the caller's own, unverified claim as the remote address.
     */
    private static final Set<String> CLIENT_ADDRESS_HEADERS = Set.of(
            "forwarded",
            "x-forwarded-for",
            "x-real-ip"
    );

    private static final String COOKIE_HEADER = "Cookie";

    private final ObjectMapper objectMapper;
    private final JsonApiResponseParser responseParser;
    private final CompoundDocsResolverConfig config;
    private final Set<String> credentialHeaders;
    /**
     * One {@code HttpClient} is shared by every fetch, deliberately not built per fetch: it owns a connection pool and a
     * selector thread, so a per-fetch instance gives up connection reuse across the chunks a single request fans out
     * into, and only becomes reclaimable once the garbage collector notices it. It also cannot be closed here - the
     * framework targets Java 17, where {@code HttpClient} is not {@link AutoCloseable}.
     *
     * <p>It is built on the first fetch, not in the constructor: Quarkus creates the compound docs filter - and with it
     * this client - while building a native image, and a live {@code HttpClient} must not end up in the image heap.
     * See {@link #client()}.
     */
    private volatile HttpClient client;

    private final StageObserver observer;

    public JsonApi4jCompoundDocsApiHttpClient(ObjectMapper objectMapper,
                                              CompoundDocsResolverConfig config) {
        this(objectMapper, config, JsonApi4jInstrumentation.NO_OP);
    }

    /**
     * @param instrumentation observes every request - see {@link OutgoingRequestObservationPayload} - and may add the
     *                        headers that carry its context, a trace context, to it
     */
    public JsonApi4jCompoundDocsApiHttpClient(ObjectMapper objectMapper,
                                              CompoundDocsResolverConfig config,
                                              JsonApi4jInstrumentation instrumentation) {
        this.observer = StageObserver.of(instrumentation);
        this.objectMapper = objectMapper;
        this.responseParser = new JsonApiResponseParser(objectMapper);
        this.config = config;
        this.credentialHeaders = config.getCredentialHeaders()
                .stream()
                .map(header -> header.toLowerCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }

    /**
     * Builds the shared client on first use. Concurrent first fetches must not each build one - every instance owns a
     * selector thread that lives until it is garbage collected - so the check is repeated under a lock.
     */
        private HttpClient client() {
        HttpClient result = client;
        if (result == null) {
            synchronized (this) {
                result = client;
                if (result == null) {
                    result = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofMillis(config.getHttpConnectTimeoutMs()))
                            .build();
                    client = result;
                }
            }
        }
        return result;
    }

    /**
     * Fetches one batch. The request always carries {@code X-Disable-Compound-Docs: true}, since the resolver assembles
     * {@code included} itself and the downstream must not do it again. It waits for the response for
     * {@code httpRequestTimeoutMs}, or only as long as the batch's {@link BatchFetch#deadline() deadline} leaves.
     *
     * <p>Every failure is thrown, whatever the {@link ErrorStrategy}:
     * deciding whether it may be ignored is up to the caller.
     *
     * @throws DownstreamTimeoutException    when connecting or waiting for the response times out, or the deadline has
     *                                       already passed - then without sending the request
     * @throws ErrorJsonApiResponseException on any other failure - a non-200 response, a connection error, or a body
     *                                       that is not a JSON:API document
     */
    @Override
    public FetchResult fetch(BatchFetch<DomainSettings.OverHttp> batch, CompoundDocsRequest originalRequest) {
        DomainSettings.OverHttp route = batch.domainSettings();
        String uri = null;
        try {
            JsonApiUrlBuilder urlBuilder = JsonApiUrlBuilder.from(route.url())
                    .resourceType(batch.resourceType())
                    .filterParam(ID_FILTER_NAME, batch.ids().stream().sorted().toList())
                    .includeParam(batch.includes());

            if (config.getPropagation().contains(Propagation.FIELDS)) {
                urlBuilder.fieldsParams(originalRequest.getFieldSets());
            }
            if (config.getPropagation().contains(Propagation.CUSTOM_QUERY_PARAMS)) {
                urlBuilder.queryParams(originalRequest.getCustomQueryParams());
            }

            uri = urlBuilder.build();
            if (batch.deadline().isExpired()) {
                throw new DownstreamTimeoutException(String.format("Includes deadline exceeded before GET %s", uri), null);
            }
            log.debug("Compound docs HTTP request: GET {}", uri);

            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder();
            requestBuilder.timeout(batch.deadline().cap(Duration.ofMillis(config.getHttpRequestTimeoutMs())));
            if (config.getPropagation().contains(Propagation.HEADERS)) {
                originalRequest.getHeaders().forEach((header, values) -> {
                    if (isPropagatable(header) && (route.propagateCredentials() || !isCredential(header))) {
                        propagate(requestBuilder, header, values);
                    }
                });
            }

            requestBuilder.header(ACCEPT.getName(), JsonApiMediaType.MEDIA_TYPE);
            requestBuilder.header(X_DISABLE_COMPOUND_DOCS.getName(), String.valueOf(true));

            URI requestUri = URI.create(uri);
            OutgoingHeaders headers = (name, value) -> setInstrumentationHeader(requestBuilder, name, value);
            HttpResponse<String> response = observer
                    .outgoingRequest(
                            new OutgoingRequestObservationPayload(Method.GET, requestUri, batch.resourceType(), headers)
                    )
                    .call(() -> client().send(
                            requestBuilder.uri(requestUri).GET().build(),
                            HttpResponse.BodyHandlers.ofString()
                    ))
                    .reportingStatusCode(HttpResponse::statusCode)
                    .run();
            if (response.statusCode() == 400) {
                checkRejectedIncludes(batch, response.body());
            }
            if (response.statusCode() != 200) {
                throw new ErrorJsonApiResponseException(String.format(
                        "Got %d from a downstream service on GET %s", response.statusCode(), uri
                ));
            }
            List<ParsedResource> resources = parseResponse(response);
            log.debug("Compound docs HTTP response: status={}, resources={}", response.statusCode(), resources.size());
            CacheControlDirectives directives = CacheControlParser.parse(response.headers()
                    .firstValue(CACHE_CONTROL.getName()).orElse(null));
            return new FetchResult(resources, directives);
        } catch (ErrorJsonApiResponseException | RejectedIncludesException e) {
            throw e;
        } catch (HttpTimeoutException e) {
            throw new DownstreamTimeoutException(String.format("Timed out on GET %s", uri), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ErrorJsonApiResponseException(String.format("Interrupted on GET %s", uri), e);
        } catch (Exception e) {
            throw new ErrorJsonApiResponseException(String.format("Failed on GET %s: %s", uri, e.getMessage()), e);
        }
    }

    /**
     * Throws when a {@code 400} rejects some of the includes this fetch asked for - so the resolver can drop them
     * rather than treat the whole fetch as failed. Any other {@code 400} is left to fail the fetch.
     */
    private void checkRejectedIncludes(BatchFetch<DomainSettings.OverHttp> batch, String errorsDoc) {
        Set<String> rejected = new HashSet<>(responseParser.parseUnsupportedIncludes(errorsDoc));
        rejected.retainAll(batch.includes());
        if (!rejected.isEmpty()) {
            throw new RejectedIncludesException(batch.resourceType(), rejected);
        }
    }

    /**
     * Instrumentations follow the rules propagated headers do: a header the framework controls itself is not theirs
     * to set.
     */
    private static void setInstrumentationHeader(HttpRequest.Builder requestBuilder, String name, String value) {
        if (!isPropagatable(name)) {
            log.warn("Ignoring header '{}' set by an instrumentation: the framework controls it itself", name);
            return;
        }
        requestBuilder.setHeader(name, value);
    }

    /**
     * @return whether {@code header} may be propagated at all - to a domain trusted with credentials, that is
     */
    static boolean isPropagatable(String header) {
        String name = header.toLowerCase(Locale.ROOT);
        return !DISALLOWED_HEADERS.contains(name)
                && !HOP_BY_HOP_HEADERS.contains(name)
                && !RESPONSE_SHAPING_HEADERS.contains(name)
                && !CLIENT_ADDRESS_HEADERS.contains(name);
    }

    private boolean isCredential(String header) {
        return credentialHeaders.contains(header.toLowerCase(Locale.ROOT));
    }

    /**
     * Sends every value of {@code header}. Cookies are joined into one {@code Cookie} header, as HTTP/1.1 allows only
     * one - an HTTP/2 client may have split them into several.
     */
    private static void propagate(HttpRequest.Builder requestBuilder, String header, List<String> values) {
        if (COOKIE_HEADER.equalsIgnoreCase(header)) {
            requestBuilder.header(header, String.join("; ", values));
        } else {
            values.forEach(value -> requestBuilder.header(header, value));
        }
    }

    private List<ParsedResource> parseResponse(HttpResponse<String> response) throws IOException {
        return responseParser.parseResourceObjects(objectMapper.readTree(response.body()));
    }

}
