package pro.api4.jsonapi4j.compound.docs;

import pro.api4.jsonapi4j.compound.docs.transport.IncludeTransport;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.ListUtils;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.http.cache.CacheControlAggregator;
import pro.api4.jsonapi4j.http.cache.CacheControlDirectives;
import pro.api4.jsonapi4j.compound.docs.cache.CompoundDocsResourceCache;
import pro.api4.jsonapi4j.compound.docs.client.BatchFetch;
import pro.api4.jsonapi4j.compound.docs.client.BatchFetcher;
import pro.api4.jsonapi4j.compound.docs.client.FetchResult;
import pro.api4.jsonapi4j.compound.docs.client.JsonApi4jCompoundDocsApiHttpClient;
import pro.api4.jsonapi4j.compound.docs.client.RoutingBatchFetcher;
import pro.api4.jsonapi4j.compound.docs.config.CompoundDocsResolverConfig;
import pro.api4.jsonapi4j.compound.docs.config.Deduplication;
import pro.api4.jsonapi4j.compound.docs.config.ErrorStrategy;
import pro.api4.jsonapi4j.compound.docs.config.UnsupportedIncludeStrategy;
import pro.api4.jsonapi4j.compound.docs.exception.DomainResolutionException;
import pro.api4.jsonapi4j.compound.docs.exception.DownstreamTimeoutException;
import pro.api4.jsonapi4j.compound.docs.exception.ErrorJsonApiResponseException;
import pro.api4.jsonapi4j.compound.docs.exception.RejectedIncludesException;
import pro.api4.jsonapi4j.compound.docs.json.JsonApiResponseParser;
import pro.api4.jsonapi4j.compound.docs.json.JsonApiResponseWriter;
import pro.api4.jsonapi4j.compound.docs.json.ParseResult;
import pro.api4.jsonapi4j.compound.docs.json.ParsedResource;
import pro.api4.jsonapi4j.compound.docs.json.ResourceLinkage;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.exception.UnsupportedIncludeException;
import pro.api4.jsonapi4j.exception.UnsupportedIncludeException.UnsupportedInclude;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObserver;
import pro.api4.jsonapi4j.instrumentation.propagation.ThreadContext;
import pro.api4.jsonapi4j.processor.IdAndType;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Resolves the {@code included} member of a JSON:API document hop by hop.
 *
 * <p>Every resource reached during resolution remembers the include paths it was reached through, and only the
 * relationships continuing one of those paths are followed. Resources of the same type are still fetched in one batch
 * per hop, with the union of the includes their paths need - so a relationship requested on one path never pulls
 * unrequested resources into {@code included} for another path that reaches the same type.
 */
@Slf4j
public class CompoundDocsResolver {

    private final CompoundDocsResolverConfig config;
    private final IncludesChecker includesChecker;

    private final RoutingBatchFetcher fetcher;

    private final JsonApiResponseParser jsonApiResponseParser;
    private final JsonApiResponseWriter jsonApiResponseWriter;

    private final Executor executor;
    private final JsonApi4jInstrumentation instrumentation;
    private final StageObserver observer;

    private CompoundDocsResolver(CompoundDocsResolverBuilder builder) {
        this.config = builder.config;
        this.includesChecker = IncludesChecker.from(builder.config);
        this.jsonApiResponseParser = new JsonApiResponseParser(builder.objectMapper);
        this.jsonApiResponseWriter = new JsonApiResponseWriter(builder.objectMapper);
        this.executor = builder.executor;
        this.instrumentation = builder.instrumentation;
        this.observer = StageObserver.of(builder.instrumentation);
        this.fetcher = builder.fetcher != null
                ? builder.fetcher
                : RoutingBatchFetcher.compose(
                        new JsonApi4jCompoundDocsApiHttpClient(
                                builder.objectMapper,
                                builder.config,
                                builder.instrumentation
                        ),
                        builder.inProcessFetcher,
                        builder.cache,
                        jsonApiResponseParser,
                        builder.executor,
                        builder.config,
                        builder.instrumentation
                );
    }

    /**
     * Starts a resolver with what it can't run without. Everything else is optional and off until set - see
     * {@link CompoundDocsResolverBuilder}.
     *
     * @param config       how includes are resolved
     * @param objectMapper reads the documents fetched and writes the enriched one
     * @param executor     runs fetches in parallel - one per resource type, and per chunk of ids. It is also what lets
     *                     resolution stop waiting for a fetch at the includes deadline, so it should not run tasks on
     *                     the calling thread. The caller owns it and shuts it down.
     */
    public static CompoundDocsResolverBuilder builder(CompoundDocsResolverConfig config,
                                                      ObjectMapper objectMapper,
                                                      Executor executor) {
        return new CompoundDocsResolverBuilder(
                Validate.notNull(config, "CompoundDocsResolverConfig must not be null"),
                Validate.notNull(objectMapper, "ObjectMapper must not be null"),
                Validate.notNull(executor, "Executor must not be null")
        );
    }

    /**
     * Builds a {@link CompoundDocsResolver}. The optional parts default to off: no caching, no types served in-process,
     * nothing observed.
     */
    public static final class CompoundDocsResolverBuilder {

        private final CompoundDocsResolverConfig config;
        private final ObjectMapper objectMapper;
        private final Executor executor;
        private CompoundDocsResourceCache cache;
        private BatchFetcher<DomainSettings.InProcess> inProcessFetcher;
        private JsonApi4jInstrumentation instrumentation = JsonApi4jInstrumentation.NO_OP;
        private RoutingBatchFetcher fetcher;

        private CompoundDocsResolverBuilder(CompoundDocsResolverConfig config,
                                            ObjectMapper objectMapper,
                                            Executor executor) {
            this.config = config;
            this.objectMapper = objectMapper;
            this.executor = executor;
        }

        /**
         * @param cache caches resources fetched over HTTP; {@code null}, the default, fetches them every time
         */
        public CompoundDocsResolverBuilder cache(CompoundDocsResourceCache cache) {
            this.cache = cache;
            return this;
        }

        /**
         * @param inProcessFetcher fetches the resource types the app serves itself - those routed with
         *                         {@link DomainSettings#inProcess(int)}; {@code null}, the default, rejects such routes
         */
        public CompoundDocsResolverBuilder inProcessFetcher(BatchFetcher<DomainSettings.InProcess> inProcessFetcher) {
            this.inProcessFetcher = inProcessFetcher;
            return this;
        }

        /**
         * @param instrumentation observes the includes and every fetch made for them, and carries its context to the
         *                        threads and services fetches reach; {@code null} or the default observes nothing
         */
        public CompoundDocsResolverBuilder instrumentation(JsonApi4jInstrumentation instrumentation) {
            this.instrumentation = instrumentation == null ? JsonApi4jInstrumentation.NO_OP : instrumentation;
            return this;
        }

        /**
         * Replaces the fetcher composed from the parts above - for tests.
         */
        CompoundDocsResolverBuilder fetcher(RoutingBatchFetcher fetcher) {
            this.fetcher = fetcher;
            return this;
        }

        public CompoundDocsResolver build() {
            return new CompoundDocsResolver(this);
        }

    }

    /**
     * Enriches {@code originalJsonApiResponse} with the {@code included} member the request asks for.
     *
     * @param domainSettingsResolver where each included resource type is fetched from. Passed per call, as routing may
     *                               depend on the request - the CD plugin falls back to the app itself at the local port
     *                               the request arrived on - while a gateway simply passes the same resolver each time
     */
    public CompoundDocsResult resolveCompoundDocs(String originalJsonApiResponse,
                                                  CompoundDocsRequest compoundDocsRequest,
                                                  DomainSettingsResolver domainSettingsResolver) {
        Validate.notNull(domainSettingsResolver, "DomainSettingsResolver must not be null");
        if (!compoundDocsRequest.isProcessable()) {
            return new CompoundDocsResult(originalJsonApiResponse, null);
        }
        return observer.includes(new IncludesObservationPayload(compoundDocsRequest.getIncludes()))
                .call(() -> {
                    CheckedIncludes includes = includesChecker.check(compoundDocsRequest);
                    String relationshipName = compoundDocsRequest.getRelationshipNameFromRequestUri();
                    ParseResult parseResult = relationshipName == null
                            ? jsonApiResponseParser.parsePrimaryResourceDoc(originalJsonApiResponse)
                            : jsonApiResponseParser.parseRelationshipDoc(originalJsonApiResponse, relationshipName);
                    return new Resolution(compoundDocsRequest, domainSettingsResolver).resolve(
                            originalJsonApiResponse,
                            parseResult,
                            includes
                    );
                })
                .run();
    }

    /**
     * @return the resources of {@code frontier} still to fetch - all of them, unless deduplicating, which skips those
     * already requested with every relationship they need now
     */
    private List<IdAndType> pendingResources(IncludeFrontier frontier, Map<IdAndType, Set<String>> requestedIncludes) {
        return frontier.resources()
                .stream()
                .filter(resource -> {
                    Set<String> alreadyRequestedIncludes = requestedIncludes.get(resource);
                    return config.getDeduplication() == Deduplication.NONE
                            || alreadyRequestedIncludes == null
                            || !alreadyRequestedIncludes.containsAll(frontier.requiredIncludes(resource));
                })
                .toList();
    }

    /**
     * @return a gap for each include path the {@code pending} resources were reached through - resolution stopped
     * before them, so these paths and everything below them are missing
     */
    private Set<IncludedGap> truncatedPaths(IncludeFrontier frontier, List<IdAndType> pending, IncompleteReason reason) {
        return pending.stream()
                .flatMap(resource -> frontier.paths(resource).stream())
                .map(path -> IncludedGap.forPath(reason, path))
                .collect(Collectors.toSet());
    }

    /**
     * A route in-process is usable only when this resolver can fetch in-process - it is created with an in-process
     * {@link BatchFetcher}.
     */
    private DomainSettings fetchable(DomainSettings domainSettings, String resourceType) {
        if (domainSettings instanceof DomainSettings.InProcess && !fetcher.isInProcessFetcherConfigured()) {
            throw new DomainResolutionException(String.format(
                    "Resource type '%s' is routed in-process, but no in-process fetcher is configured", resourceType
            ));
        }
        return domainSettings;
    }

    /**
     * @param includes the includes the resources were fetched with
     * @param rejected the include paths the downstream service rejected on the way
     */
    private record TypeFetch(FetchResult result, Set<String> includes, List<UnsupportedInclude> rejected) {
    }

    /**
     * Resolving the includes of one request. The resolver is shared by every request, so what belongs to a single one
     * lives here: where its resources are fetched from, its {@link Deadline}, and how long each fetch took.
     */
    private class Resolution {

        private final CompoundDocsRequest request;
        private final DomainSettingsResolver domainSettingsResolver;
        private final Deadline deadline;
        private final Map<String, Long> fetchNanos = new ConcurrentHashMap<>();

        Resolution(CompoundDocsRequest request, DomainSettingsResolver domainSettingsResolver) {
            this.request = request;
            this.domainSettingsResolver = domainSettingsResolver;
            this.deadline = Deadline.after(config.getIncludesTimeoutMs());
        }

        CompoundDocsResult resolve(String originalJsonApiResponse,
                                   ParseResult originalParseResult,
                                   CheckedIncludes includes) throws ErrorJsonApiResponseException {
            IncludeTree includeTree = IncludeTree.of(includes.paths());
            CacheControlAggregator aggregator = new CacheControlAggregator();

            Map<IdAndType, Set<String>> requestedIncludes = new HashMap<>();
            Map<IdAndType, ResourceLinkage> linkages = new HashMap<>();
            Map<IdAndType, String> primaryResourceJsons = new HashMap<>();
            for (ParsedResource primaryResource : originalParseResult.primaryResources()) {
                ResourceLinkage resourceLinkage = primaryResource.linkage();
                IdAndType idAndType = resourceLinkage.idAndType();
                linkages.put(idAndType, resourceLinkage);
                requestedIncludes.put(idAndType, includeTree.children(IncludeTree.ROOT));
                primaryResourceJsons.put(idAndType, primaryResource.json());
            }
            IncludedResources included = new IncludedResources(config.getDeduplication(), primaryResourceJsons);
            Set<IncludedGap> gaps = new HashSet<>(includes.gaps());

            IncludeFrontier frontier = IncludeFrontier.start(includeTree, originalParseResult.relationships());

            int currentLevel = 1;
            while (!frontier.isEmpty()) {
                log.debug("Compound docs resolution hop {}, included resources so far: {}", currentLevel, included.size());

                frontier.resources().forEach(included::reached);
                List<IdAndType> pending = pendingResources(frontier, requestedIncludes);
                if (!pending.isEmpty() && included.size() >= config.getMaxIncludedResources()) {
                    log.debug("Stopping compound docs resolution at hop {}: {} included resources reach the maximum of {}",
                            currentLevel, included.size(), config.getMaxIncludedResources());
                    gaps.addAll(truncatedPaths(frontier, pending, IncompleteReason.MAX_INCLUDED_RESOURCES));
                    break;
                }
                if (!pending.isEmpty() && deadline.isExpired()) {
                    if (config.getErrorStrategy() == ErrorStrategy.FAIL) {
                        throw new DownstreamTimeoutException(String.format(
                                "Includes deadline of %d ms exceeded before hop %d", config.getIncludesTimeoutMs(), currentLevel
                        ), null);
                    }
                    log.warn("Stopping compound docs resolution at hop {} per error strategy: the includes deadline of {} ms is exceeded",
                            currentLevel, config.getIncludesTimeoutMs());
                    gaps.addAll(truncatedPaths(frontier, pending, IncompleteReason.DEADLINE_EXCEEDED));
                    aggregator.add(CacheControlDirectives.NO_STORE);
                    break;
                }

                Map<String, Set<String>> idsByType = new HashMap<>();
                Map<String, Set<String>> includesByType = new HashMap<>();
                for (IdAndType resource : pending) {
                    Set<String> requiredIncludes = frontier.requiredIncludes(resource);
                    Set<String> alreadyRequestedIncludes = requestedIncludes.get(resource);
                    idsByType.computeIfAbsent(resource.getType().getType(), t -> new HashSet<>()).add(resource.getId());
                    Set<String> typeIncludes = includesByType.computeIfAbsent(resource.getType().getType(), t -> new HashSet<>());
                    typeIncludes.addAll(requiredIncludes);
                    if (alreadyRequestedIncludes != null) {
                        typeIncludes.addAll(alreadyRequestedIncludes);
                    }
                }

                Map<String, CompletableFuture<FetchResult>> futures = idsByType.keySet().stream()
                        .collect(Collectors.toMap(
                                Function.identity(),
                                resourceType -> fetchAsync(
                                        resourceType,
                                        idsByType.get(resourceType),
                                        includesByType.get(resourceType)
                                )
                        ));

                for (Map.Entry<String, CompletableFuture<FetchResult>> e : futures.entrySet()) {
                    String resourceType = e.getKey();
                    TypeFetch typeFetch = awaitFetch(
                            resourceType,
                            idsByType.get(resourceType),
                            includesByType.get(resourceType),
                            e.getValue(),
                            frontier
                    );
                    FetchResult fetchResult = typeFetch.result();
                    aggregator.add(fetchResult.directives());
                    if (fetchResult.incompleteReason() != null) {
                        gaps.add(IncludedGap.forType(fetchResult.incompleteReason(), resourceType));
                    }
                    typeFetch.rejected().forEach(rejected -> gaps.add(
                            IncludedGap.forPath(IncompleteReason.UNSUPPORTED_INCLUDE, rejected.path())
                    ));
                    idsByType.get(resourceType).forEach(id -> requestedIncludes.put(
                            new IdAndType(id, new ResourceType(resourceType)),
                            typeFetch.includes()
                    ));
                    for (ParsedResource resource : fetchResult.resources()) {
                        if (resource.idAndType() == null) {
                            log.warn("Skipping a resource of type '{}' without a textual 'type' and 'id': {}", resourceType, resource.json());
                            continue;
                        }
                        linkages.put(resource.idAndType(), resource.linkage());
                        included.add(resource.idAndType(), resource.json());
                    }
                }

                frontier = frontier.next(linkages);
                currentLevel++;
            }

            List<String> includedResources = included.toList();
            log.debug("Compound docs resolution completed. Total hops: {}, total included resources: {}", currentLevel - 1, includedResources.size());

            if (!includedResources.isEmpty() || !gaps.isEmpty()) {
                String responseBody = jsonApiResponseWriter.compose(
                        (ObjectNode) originalParseResult.rootNode(),
                        includedResources,
                        gaps
                );
                return new CompoundDocsResult(responseBody, aggregator.getResult(), fetchDurations());
            }

            return new CompoundDocsResult(originalJsonApiResponse, aggregator.getResult(), fetchDurations());
        }

        /**
         * Waits for the fetch of {@code ids} of {@code resourceType}. When the downstream service rejects some of
         * {@code includes} as unknown relationships, they are mapped back to the include paths of the request: under
         * {@link UnsupportedIncludeStrategy#FAIL} the request fails naming them, under
         * {@link UnsupportedIncludeStrategy#IGNORE} the resources are fetched again without them.
         *
         * @return the fetch result, the includes it was fetched with, and the include paths rejected on the way
         */
        private TypeFetch awaitFetch(String resourceType,
                                     Set<String> ids,
                                     Set<String> includes,
                                     CompletableFuture<FetchResult> fetch,
                                     IncludeFrontier frontier) {
            try {
                return new TypeFetch(join(resourceType, fetch), includes, List.of());
            } catch (RejectedIncludesException e) {
                List<UnsupportedInclude> rejected = e.getRelationshipNames()
                        .stream()
                        .flatMap(relationshipName -> ids.stream()
                                .flatMap(id -> frontier.pathsThrough(new IdAndType(id, new ResourceType(resourceType)), relationshipName).stream())
                                .distinct()
                                .map(path -> new UnsupportedInclude(path, String.format(
                                        "Resource type '%s' has no relationship '%s'", resourceType, relationshipName
                                ))))
                        .toList();
                if (config.getUnsupportedIncludes() == UnsupportedIncludeStrategy.FAIL) {
                    throw new UnsupportedIncludeException(rejected);
                }
                log.warn("Resolving '{}' resources without unsupported includes {} per strategy", resourceType, e.getRelationshipNames());
                Set<String> accepted = includes.stream()
                        .filter(include -> !e.getRelationshipNames().contains(include))
                        .collect(Collectors.toSet());
                TypeFetch retried = awaitFetch(
                        resourceType,
                        ids,
                        accepted,
                        fetchAsync(resourceType, ids, accepted),
                        frontier
                );
                return new TypeFetch(
                        retried.result(),
                        retried.includes(),
                        ListUtils.union(rejected, retried.rejected())
                );
            }
        }

        /**
         * The time a fetch takes, counted from queueing it - waiting for a free executor thread is part of what an
         * include costs - is added up per resource type. A fetch that completes only after resolution stopped waiting
         * for it at the {@link Deadline} comes too late to be reported.
         *
         * @return the fetch of {@code ids} of {@code resourceType}, or an already {@link FetchResult#skipped() skipped}
         * one when there is no route to the type and {@link ErrorStrategy#IGNORE} lets its resources be skipped
         */
        private CompletableFuture<FetchResult> fetchAsync(String resourceType, Set<String> ids, Set<String> includes) {
            Optional<DomainSettings> domainSettings = routeFor(resourceType);
            if (domainSettings.isEmpty()) {
                return CompletableFuture.completedFuture(FetchResult.skipped());
            }
            BatchFetch<DomainSettings> batch = new BatchFetch<>(domainSettings.get(), resourceType, ids, includes, deadline);
            IncludeTransport transport = domainSettings.get() instanceof DomainSettings.InProcess
                    ? IncludeTransport.IN_PROCESS
                    : IncludeTransport.HTTP;
            log.debug("Queued batch fetch for type '{}', ids: {}, includes: {}", resourceType, ids, includes);
            long queuedAt = System.nanoTime();
            ThreadContext threadContext = ThreadContext.capture(instrumentation);
            return CompletableFuture.supplyAsync(threadContext.wrap(() -> {
                try {
                    return observer
                            .includeFetch(new IncludeFetchObservationPayload(resourceType, ids.size(), transport))
                            .call(() -> fetcher.fetch(batch, request))
                            .reportingResultCount(result -> result.resources() == null ? 0 : result.resources().size())
                            .run();
                } finally {
                    fetchNanos.merge(resourceType, System.nanoTime() - queuedAt, Long::sum);
                }
            }), executor);
        }

        /**
         * @return where to fetch {@code resourceType} from, or empty when there is no route and
         * {@link ErrorStrategy#IGNORE} lets its resources be skipped
         */
        private Optional<DomainSettings> routeFor(String resourceType) {
            try {
                return Optional.of(fetchable(domainSettingsResolver.requireDomainSettings(resourceType), resourceType));
            } catch (DomainResolutionException e) {
                if (config.getErrorStrategy() == ErrorStrategy.IGNORE) {
                    log.error(
                            "Skipping included resources of type '{}' per error strategy - no route to fetch them from: {}",
                            resourceType,
                            e.getMessage()
                    );
                    return Optional.empty();
                }
                throw e;
            }
        }

        /**
         * Waits for a fetch at most until the {@link Deadline}, rethrowing its failure as thrown rather than wrapped in
         * an {@link ExecutionException}. A fetch still running at the deadline - one in-process, which can't be cut short
         * like an HTTP call - is no longer waited for: it is reported as {@link FetchResult#deadlineExceeded()} under
         * {@link ErrorStrategy#IGNORE}, and fails the request with {@link DownstreamTimeoutException} under
         * {@link ErrorStrategy#FAIL}. Its result, once it comes, is dropped.
         */
        private FetchResult join(String resourceType, CompletableFuture<FetchResult> future) {
            try {
                return deadline.await(future);
            } catch (TimeoutException e) {
                if (config.getErrorStrategy() == ErrorStrategy.FAIL) {
                    throw new DownstreamTimeoutException(String.format(
                            "Includes deadline of %d ms exceeded fetching '%s' resources", config.getIncludesTimeoutMs(), resourceType
                    ), e);
                }
                log.warn("Skipping '{}' resources per error strategy: the includes deadline of {} ms is exceeded",
                        resourceType, config.getIncludesTimeoutMs());
                return FetchResult.deadlineExceeded();
            } catch (ExecutionException e) {
                if (e.getCause() instanceof RuntimeException cause) {
                    throw cause;
                }
                throw new CompletionException(e.getCause());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ErrorJsonApiResponseException(
                        String.format("Interrupted while fetching '%s' resources", resourceType), e
                );
            }
        }

        private Map<String, Duration> fetchDurations() {
            Map<String, Duration> fetchDurations = new HashMap<>();
            fetchNanos.forEach((resourceType, nanos) -> fetchDurations.put(resourceType, Duration.ofNanos(nanos)));
            return fetchDurations;
        }

    }

}
