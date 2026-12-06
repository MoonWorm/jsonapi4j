package pro.api4.jsonapi4j.compound.docs;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import pro.api4.jsonapi4j.compound.docs.client.BatchFetch;
import pro.api4.jsonapi4j.compound.docs.client.FetchResult;
import pro.api4.jsonapi4j.compound.docs.client.RoutingBatchFetcher;
import pro.api4.jsonapi4j.compound.docs.config.CompoundDocsResolverConfig;
import pro.api4.jsonapi4j.compound.docs.config.Deduplication;
import pro.api4.jsonapi4j.compound.docs.config.ErrorStrategy;
import pro.api4.jsonapi4j.compound.docs.config.UnsupportedIncludeStrategy;
import pro.api4.jsonapi4j.compound.docs.exception.DomainResolutionException;
import pro.api4.jsonapi4j.compound.docs.exception.DownstreamTimeoutException;
import pro.api4.jsonapi4j.compound.docs.exception.ErrorJsonApiResponseException;
import pro.api4.jsonapi4j.compound.docs.exception.RejectedIncludesException;
import pro.api4.jsonapi4j.exception.UnsupportedIncludeException;
import pro.api4.jsonapi4j.compound.docs.json.JsonApiResponseParser;
import pro.api4.jsonapi4j.compound.docs.json.JsonApiResponseWriter;
import pro.api4.jsonapi4j.compound.docs.json.ParsedResource;
import pro.api4.jsonapi4j.http.cache.CacheControlDirectives;
import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.StageObservation;
import pro.api4.jsonapi4j.processor.IdAndType;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static pro.api4.jsonapi4j.compound.docs.IdAndTypeFixtures.idAndType;

@ExtendWith(MockitoExtension.class)
public class CompoundDocsResolverTests {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final JsonApiResponseParser PARSER = new JsonApiResponseParser(MAPPER);
    private static final URI BASE_URL = URI.create("http://localhost/jsonapi");
    private static final DomainSettingsResolver ROUTE_ALL = resourceType -> Optional.of(DomainSettings.overHttp(BASE_URL));

    private static final IdAndType USER_1 = idAndType("users", "1");
    private static final IdAndType USER_2 = idAndType("users", "2");
    private static final IdAndType USER_3 = idAndType("users", "3");
    private static final IdAndType USER_4 = idAndType("users", "4");
    private static final IdAndType USER_5 = idAndType("users", "5");
    private static final IdAndType NORWAY = idAndType("countries", "NO");
    private static final IdAndType FINLAND = idAndType("countries", "FI");
    private static final IdAndType USA = idAndType("countries", "US");
    private static final IdAndType NOK = idAndType("currencies", "NOK");
    private static final IdAndType EUR = idAndType("currencies", "EUR");
    private static final IdAndType USD = idAndType("currencies", "USD");

    private static final Map<IdAndType, Map<String, List<IdAndType>>> DOWNSTREAM = Map.ofEntries(
            Map.entry(USER_1, Map.of(
                    "relatives", List.of(USER_2, USER_3),
                    "citizenships", List.of(NORWAY, USA),
                    "placeOfBirth", List.of(USA)
            )),
            Map.entry(USER_2, Map.of(
                    "relatives", List.of(USER_3),
                    "placeOfBirth", List.of(FINLAND)
            )),
            Map.entry(USER_3, Map.of(
                    "relatives", List.of(),
                    "placeOfBirth", List.of(NORWAY)
            )),
            Map.entry(USER_4, Map.of(
                    "relatives", List.of(USER_5),
                    "placeOfBirth", List.of(FINLAND)
            )),
            Map.entry(USER_5, Map.of(
                    "relatives", List.of(USER_4),
                    "placeOfBirth", List.of(USA)
            )),
            Map.entry(NORWAY, Map.of("currencies", List.of(NOK))),
            Map.entry(FINLAND, Map.of("currencies", List.of(EUR))),
            Map.entry(USA, Map.of("currencies", List.of(USD)))
    );

    private record FetchCall(String type, Set<String> ids, Set<String> includes) {
    }

    @Mock
    private RoutingBatchFetcher fetcher;

    private final ExecutorService executorService = Executors.newFixedThreadPool(4);
    private final List<FetchCall> fetchCalls = Collections.synchronizedList(new ArrayList<>());

    @AfterEach
    public void tearDown() {
        executorService.shutdownNow();
    }

    @Nested
    class Builder {

        private final CompoundDocsResolverConfig config = new CompoundDocsResolverConfig(
                true, 3, UnsupportedIncludeStrategy.FAIL, 100, ErrorStrategy.FAIL, List.of(), Set.of(),
                Deduplication.DATA_AND_INCLUDED, 1000, 1000, 0, false, 1
        );

        @Test
        public void builder_noConfig_throws() {
            assertThatThrownBy(() -> CompoundDocsResolver.builder(null, MAPPER, executorService))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("CompoundDocsResolverConfig");
        }

        @Test
        public void builder_noObjectMapper_throws() {
            assertThatThrownBy(() -> CompoundDocsResolver.builder(config, null, executorService))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("ObjectMapper");
        }

        @Test
        public void builder_noExecutor_throws() {
            assertThatThrownBy(() -> CompoundDocsResolver.builder(config, MAPPER, null))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("Executor");
        }

        @Test
        public void build_onlyMandatoryParts_resolvesIncludes() throws Exception {
            CompoundDocsResolver sut = CompoundDocsResolver.builder(config, MAPPER, executorService)
                    .fetcher(fetcher)
                    .build();
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactly(USA);
        }

    }

    @Nested
    class ResolveCompoundDocs {

        @Test
        public void resolveCompoundDocs_includePathsReachingSameType_includesOnlyResourcesOnRequestedPaths() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("citizenships", "placeOfBirth")),
                    request("/users/1", "citizenships", "placeOfBirth.currencies"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(NORWAY, USA, USD);
            assertThat(fetchCalls).containsExactlyInAnyOrder(
                    new FetchCall("countries", Set.of("NO", "US"), Set.of("currencies")),
                    new FetchCall("currencies", Set.of("USD"), Set.of())
            );
        }

        @Test
        public void resolveCompoundDocs_relationshipDoc_followsIncludesFromRelationshipName() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    "{\"data\":[{\"type\":\"countries\",\"id\":\"NO\"},{\"type\":\"countries\",\"id\":\"US\"}]}",
                    request("/users/1/relationships/citizenships", "citizenships.currencies"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(NORWAY, USA, NOK, USD);
        }

        @Test
        public void resolveCompoundDocs_resourceReachedAgainNeedingMoreIncludes_refetchesItWithCombinedIncludes() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives", "relatives.relatives.placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3, NORWAY);
            assertThat(fetchCalls).containsExactly(
                    new FetchCall("users", Set.of("2", "3"), Set.of("relatives")),
                    new FetchCall("users", Set.of("3"), Set.of("relatives", "placeOfBirth")),
                    new FetchCall("countries", Set.of("NO"), Set.of())
            );
        }

        @Test
        public void resolveCompoundDocs_resourceReachedAgainWithCoveredIncludes_doesNotRefetchIt() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives.relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3);
            assertThat(fetchCalls).containsExactly(
                    new FetchCall("users", Set.of("2", "3"), Set.of("relatives"))
            );
        }

        @Test
        public void resolveCompoundDocs_linkageForRelationshipNotRequested_ignoresIt() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives", "citizenships", "placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactly(USA);
        }

    }

    @Nested
    class PrimaryResources {

        @Test
        public void resolveCompoundDocs_pathCyclesBackToPrimaryResource_neitherIncludesNorFetchesIt() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_5, Set.of("relatives")),
                    request("/users/5", "relatives.relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactly(USER_4);
            assertThat(fetchCalls).containsExactly(new FetchCall("users", Set.of("4"), Set.of("relatives")));
        }

        @Test
        public void resolveCompoundDocs_pathContinuesThroughPrimaryResource_fetchesItsLinkageButExcludesIt() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_5, Set.of("relatives")),
                    request("/users/5", "relatives.relatives.placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_4, USA);
            assertThat(fetchCalls).containsExactly(
                    new FetchCall("users", Set.of("4"), Set.of("relatives")),
                    new FetchCall("users", Set.of("5"), Set.of("relatives", "placeOfBirth")),
                    new FetchCall("countries", Set.of("US"), Set.of())
            );
        }

        @Test
        public void resolveCompoundDocs_listWithPrimaryResourcesRelatedToEachOther_includesOnlyTheOthers() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryListDoc(Set.of("relatives"), USER_1, USER_2),
                    request("/users", "relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactly(USER_3);
            assertThat(fetchCalls).containsExactly(new FetchCall("users", Set.of("3"), Set.of()));
        }

        @Test
        public void resolveCompoundDocs_includedOnlyPathContinuesThroughPrimaryResource_repeatsItOnceWithFetchedLinkage() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.INCLUDED_ONLY);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_5, Set.of("relatives")),
                    request("/users/5", "relatives.relatives.placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_4, USER_5, USA);
            assertThat(fetchCalls).containsExactly(
                    new FetchCall("users", Set.of("4"), Set.of("relatives")),
                    new FetchCall("users", Set.of("5"), Set.of("relatives", "placeOfBirth")),
                    new FetchCall("countries", Set.of("US"), Set.of())
            );
            JsonNode repeatedPrimary = StreamSupport.stream(MAPPER.readTree(result.responseBody()).path("included").spliterator(), false)
                    .filter(node -> "5".equals(node.path("id").asText()))
                    .findFirst()
                    .orElseThrow();
            assertThat(repeatedPrimary.path("relationships").has("placeOfBirth")).isTrue();
        }

        @Test
        public void resolveCompoundDocs_includedOnly_repeatsReachedPrimaryResourcesWithoutFetchingThem() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.INCLUDED_ONLY);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryListDoc(Set.of("relatives"), USER_1, USER_2),
                    request("/users", "relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3);
            assertThat(fetchCalls).containsExactly(new FetchCall("users", Set.of("3"), Set.of()));
        }

        @Test
        public void resolveCompoundDocs_none_fetchesAndIncludesReachedPrimaryResources() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.NONE);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_5, Set.of("relatives")),
                    request("/users/5", "relatives.relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_4, USER_5);
            assertThat(fetchCalls).containsExactly(
                    new FetchCall("users", Set.of("4"), Set.of("relatives")),
                    new FetchCall("users", Set.of("5"), Set.of("relatives"))
            );
        }

    }

    @Nested
    class ErrorStrategies {

        private static final DomainSettingsResolver COUNTRIES_ONLY = resourceType -> "countries".equals(resourceType)
                ? Optional.of(DomainSettings.overHttp(BASE_URL))
                : Optional.empty();

        @Test
        public void resolveCompoundDocs_typeWithoutRouteUnderIgnore_skipsItAndForbidsStoring() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    COUNTRIES_ONLY
            );

            assertThat(included(result)).containsExactly(USA);
            assertThat(result.cacheControlDirectives().isNoStore()).isTrue();
        }

        @Test
        public void resolveCompoundDocs_fetchForbiddingStorage_forbidsStoringTheDocument() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            when(fetcher.fetch(any(), any())).thenReturn(new FetchResult(List.of(), CacheControlDirectives.NO_STORE, IncompleteReason.FETCH_FAILED));

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(result.cacheControlDirectives().isNoStore()).isTrue();
        }

        @Test
        public void resolveCompoundDocs_everythingResolved_allowsStoring() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(result.cacheControlDirectives().isNoStore()).isFalse();
        }

        @Test
        public void resolveCompoundDocs_typeWithoutRouteUnderIgnore_listsNoRouteGapInMeta() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    COUNTRIES_ONLY
            );

            assertThat(gaps(result)).containsExactly(IncludedGap.forType(IncompleteReason.NO_ROUTE, "currencies"));
        }

        @Test
        public void resolveCompoundDocs_nothingResolvedUnderIgnore_listsFetchFailedGapWithoutIncluded() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            when(fetcher.fetch(any(), any())).thenReturn(
                    new FetchResult(List.of(), CacheControlDirectives.NO_STORE, IncompleteReason.FETCH_FAILED)
            );

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(gaps(result)).containsExactly(IncludedGap.forType(IncompleteReason.FETCH_FAILED, "countries"));
            assertThat(MAPPER.readTree(result.responseBody()).has("included")).isFalse();
        }

        @Test
        public void resolveCompoundDocs_documentWithOwnMeta_keepsItsMembers() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            stubDownstream();
            ObjectNode document = (ObjectNode) MAPPER.readTree(primaryDoc(USER_1, Set.of("placeOfBirth")));
            document.putObject("meta").put("total", 1);

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    MAPPER.writeValueAsString(document),
                    request("/users/1", "placeOfBirth.currencies"),
                    COUNTRIES_ONLY
            );

            assertThat(MAPPER.readTree(result.responseBody()).path("meta").path("total").asInt()).isEqualTo(1);
            assertThat(gaps(result)).containsExactly(IncludedGap.forType(IncompleteReason.NO_ROUTE, "currencies"));
        }

        @Test
        public void resolveCompoundDocs_everythingResolved_addsNoMeta() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(MAPPER.readTree(result.responseBody()).has("meta")).isFalse();
        }

        @Test
        public void resolveCompoundDocs_fetchFailsUnderFail_rethrowsItUnwrapped() {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.FAIL);
            when(fetcher.fetch(any(), any())).thenThrow(new ErrorJsonApiResponseException("boom"));

            assertThatThrownBy(() -> sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    ROUTE_ALL
            )).isExactlyInstanceOf(ErrorJsonApiResponseException.class);
        }

    }

    @Nested
    class UnsupportedIncludes {

        @Test
        public void resolveCompoundDocs_includeDeeperThanMaxHopsUnderFail_throwsBeforeFetching() {
            CompoundDocsResolver sut = resolver(1, UnsupportedIncludeStrategy.FAIL, 100);

            assertThatThrownBy(() -> sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    ROUTE_ALL
            )).isInstanceOf(UnsupportedIncludeException.class);
            assertThat(fetchCalls).isEmpty();
        }

        @Test
        public void resolveCompoundDocs_includeDeeperThanMaxHopsUnderIgnore_resolvesSupportedDepthAndListsPath() throws Exception {
            CompoundDocsResolver sut = resolver(1, UnsupportedIncludeStrategy.IGNORE, 100);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactly(USA);
            assertThat(fetchCalls).containsExactly(new FetchCall("countries", Set.of("US"), Set.of()));
            assertThat(gaps(result)).containsExactly(
                    IncludedGap.forPath(IncompleteReason.UNSUPPORTED_INCLUDE, "placeOfBirth.currencies")
            );
        }

    }

    @Nested
    class RejectedByDownstream {

        @Test
        public void resolveCompoundDocs_unknownRelationshipUnderFail_throwsNamingTheFullPath() {
            CompoundDocsResolver sut = resolver(3, UnsupportedIncludeStrategy.FAIL, 100);
            stubDownstreamRejecting("countries", "economy");

            assertThatThrownBy(() -> sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.economy"),
                    ROUTE_ALL
            )).isInstanceOfSatisfying(UnsupportedIncludeException.class, e -> assertThat(e.getUnsupportedIncludes())
                    .containsExactly(new UnsupportedIncludeException.UnsupportedInclude(
                            "placeOfBirth.economy", "Resource type 'countries' has no relationship 'economy'"
                    )));
        }

        @Test
        public void resolveCompoundDocs_unknownRelationshipUnderIgnore_refetchesWithoutItAndListsTheFullPath() throws Exception {
            CompoundDocsResolver sut = resolver(3, UnsupportedIncludeStrategy.IGNORE, 100);
            stubDownstreamRejecting("countries", "economy");

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.economy", "placeOfBirth.currencies"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USA, USD);
            assertThat(fetchCalls).containsExactly(
                    new FetchCall("countries", Set.of("US"), Set.of("currencies", "economy")),
                    new FetchCall("countries", Set.of("US"), Set.of("currencies")),
                    new FetchCall("currencies", Set.of("USD"), Set.of())
            );
            assertThat(gaps(result)).containsExactly(
                    IncludedGap.forPath(IncompleteReason.UNSUPPORTED_INCLUDE, "placeOfBirth.economy")
            );
        }

        @Test
        public void resolveCompoundDocs_includesRejectedByPrimaryServer_listsThemWithoutFetching() throws Exception {
            CompoundDocsResolver sut = resolver(3, UnsupportedIncludeStrategy.IGNORE, 100);

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of()),
                    new CompoundDocsRequest("GET", null, List.of("foo"), Map.of(), Map.of(), "/users/1", Map.of()),
                    ROUTE_ALL
            );

            assertThat(fetchCalls).isEmpty();
            assertThat(gaps(result)).containsExactly(IncludedGap.forPath(IncompleteReason.UNSUPPORTED_INCLUDE, "foo"));
        }

    }

    @Nested
    class Instrumentation {

        private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

        private final List<String> events = Collections.synchronizedList(new ArrayList<>());

        private final JsonApi4jInstrumentation instrumentation = new JsonApi4jInstrumentation() {

            @Override
            public StageObservation beginIncludes(IncludesObservationPayload stage) {
                events.add("begin includes " + stage.includes().stream().sorted().toList());
                CURRENT.set("includes");
                return observation("includes", CURRENT::remove);
            }

            @Override
            public StageObservation beginIncludeFetch(IncludeFetchObservationPayload stage) {
                events.add(String.format(
                        "begin fetch %s ids=%d %s in %s",
                        stage.resourceType(),
                        stage.idsCount(),
                        stage.transport(),
                        CURRENT.get()
                ));
                return observation("fetch " + stage.resourceType(), () -> {
                });
            }

            @Override
            public ContextSnapshot captureForAnotherThread() {
                String captured = CURRENT.get();
                return () -> {
                    CURRENT.set(captured);
                    return CURRENT::remove;
                };
            }

            private StageObservation observation(String name, Runnable onClose) {
                return new StageObservation() {
                    @Override
                    public void attribute(String key, Object value) {
                        events.add(name + " " + key + "=" + value);
                    }

                    @Override
                    public void close() {
                        events.add("close " + name);
                        onClose.run();
                    }
                };
            }
        };

        @Test
        public void resolveCompoundDocs_instrumented_observesTheIncludesAndEachFetchInsideThem() throws Exception {
            CompoundDocsResolver sut = instrumentedResolver();
            stubDownstream();

            sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("citizenships")),
                    request("/users/1", "citizenships"),
                    ROUTE_ALL
            );

            assertThat(events).containsSubsequence(
                    "begin includes [citizenships]",
                    "begin fetch countries ids=2 HTTP in includes",
                    "fetch countries result.count=2",
                    "close fetch countries",
                    "close includes"
            );
        }

        @Test
        public void resolveCompoundDocs_everyIncludeRejectedByPrimaryServer_observesEmptyIncludes() throws Exception {
            CompoundDocsResolver sut = instrumentedResolver();

            sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of()),
                    new CompoundDocsRequest("GET", null, List.of("foo"), Map.of(), Map.of(), "/users/1", Map.of()),
                    ROUTE_ALL
            );

            assertThat(events).containsExactly("begin includes []", "close includes");
        }

        private CompoundDocsResolver instrumentedResolver() {
            CompoundDocsResolverConfig config = new CompoundDocsResolverConfig(
                    true, 3, UnsupportedIncludeStrategy.IGNORE, 100, ErrorStrategy.FAIL, List.of(), Set.of(),
                    Deduplication.DATA_AND_INCLUDED, 1000, 1000, 0, false, 1
            );
            return CompoundDocsResolver.builder(config, MAPPER, executorService)
                    .fetcher(fetcher)
                    .instrumentation(instrumentation)
                    .build();
        }

    }

    @Nested
    class MaxIncludedResources {

        @Test
        public void resolveCompoundDocs_reachedWithResourcesLeftToFetch_stopsAndListsTheirPath() throws Exception {
            CompoundDocsResolver sut = resolver(3, UnsupportedIncludeStrategy.FAIL, 2);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives.relatives.placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3);
            assertThat(fetchCalls).containsExactly(new FetchCall("users", Set.of("2", "3"), Set.of("relatives")));
            assertThat(gaps(result)).containsExactly(
                    IncludedGap.forPath(IncompleteReason.MAX_INCLUDED_RESOURCES, "relatives.relatives")
            );
        }

        @Test
        public void resolveCompoundDocs_reachedWithEverythingAlreadyFetched_completesWithoutGap() throws Exception {
            CompoundDocsResolver sut = resolver(3, UnsupportedIncludeStrategy.FAIL, 2);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives.relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3);
            assertThat(gaps(result)).isEmpty();
        }

        @Test
        public void resolveCompoundDocs_exceededByLastHop_keepsEverythingWithoutGap() throws Exception {
            CompoundDocsResolver sut = resolver(3, UnsupportedIncludeStrategy.FAIL, 1);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3);
            assertThat(gaps(result)).isEmpty();
        }

    }

    @Nested
    class IncludesDeadline {

        @Test
        public void resolveCompoundDocs_slowTypeWithIgnoreStrategy_returnsTheRestWithDeadlineGaps() throws Exception {
            CompoundDocsResolver sut = resolver(ErrorStrategy.IGNORE, 200);
            stubDownstreamSlow("users", 1000);

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives", "placeOfBirth")),
                    request("/users/1", "relatives", "placeOfBirth.currencies"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactly(USA);
            assertThat(gaps(result)).containsExactly(
                    IncludedGap.forType(IncompleteReason.DEADLINE_EXCEEDED, "users"),
                    IncludedGap.forPath(IncompleteReason.DEADLINE_EXCEEDED, "placeOfBirth.currencies")
            );
            assertThat(result.cacheControlDirectives().isNoStore()).isTrue();
        }

        @Test
        public void resolveCompoundDocs_slowTypeWithFailStrategy_throwsDownstreamTimeoutException() throws Exception {
            CompoundDocsResolver sut = resolver(ErrorStrategy.FAIL, 200);
            stubDownstreamSlow("users", 1000);

            assertThatThrownBy(() -> sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives"),
                    ROUTE_ALL
            ))
                    .isInstanceOf(DownstreamTimeoutException.class)
                    .hasMessage("Includes deadline of 200 ms exceeded fetching 'users' resources");
        }

        @Test
        public void resolveCompoundDocs_noDeadline_waitsForSlowType() throws Exception {
            CompoundDocsResolver sut = resolver(ErrorStrategy.IGNORE, 0);
            stubDownstreamSlow("users", 300);

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives"),
                    ROUTE_ALL
            );

            assertThat(included(result)).containsExactlyInAnyOrder(USER_2, USER_3);
            assertThat(gaps(result)).isEmpty();
        }

        @Test
        public void resolveCompoundDocs_passesDeadlineToFetches() throws Exception {
            CompoundDocsResolver sut = resolver(ErrorStrategy.IGNORE, 60_000);
            List<Deadline> deadlines = Collections.synchronizedList(new ArrayList<>());
            when(fetcher.fetch(any(), any())).thenAnswer(invocation -> {
                BatchFetch<DomainSettings> batch = invocation.getArgument(0);
                deadlines.add(batch.deadline());
                return respond(batch);
            });

            sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives.placeOfBirth"),
                    ROUTE_ALL
            );

            assertThat(deadlines).hasSize(2);
            assertThat(deadlines.get(0)).isSameAs(deadlines.get(1));
            assertThat(deadlines.get(0).isNone()).isFalse();
        }

    }

    @Nested
    class Routing {

        @Test
        public void resolveCompoundDocs_inProcessRouteWithoutInProcessFetcher_throwsDomainResolutionException() {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);

            assertThatThrownBy(() -> sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    resourceType -> Optional.of(DomainSettings.inProcess(20))
            ))
                    .isInstanceOf(DomainResolutionException.class)
                    .hasMessage("Resource type 'countries' is routed in-process, but no in-process fetcher is configured");
        }

        @Test
        public void resolveCompoundDocs_inProcessRouteWithInProcessFetcher_fetchesThroughIt() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            when(fetcher.isInProcessFetcherConfigured()).thenReturn(true);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth"),
                    resourceType -> Optional.of(DomainSettings.inProcess(20))
            );

            assertThat(included(result)).containsExactly(USA);
        }

        @Test
        public void resolveCompoundDocs_includedTypeWithoutRoute_throwsDomainResolutionException() {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstream();

            assertThatThrownBy(() -> sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    resourceType -> "countries".equals(resourceType)
                            ? Optional.of(DomainSettings.overHttp(BASE_URL))
                            : Optional.empty()
            ))
                    .isInstanceOf(DomainResolutionException.class)
                    .hasMessage("Resource type 'currencies' has no mapping");
        }

    }

    @Nested
    class FetchDurations {

        @Test
        public void resolveCompoundDocs_typesFetched_reportsHowLongEachTook() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED);
            stubDownstreamSlow("countries", 50);

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    ROUTE_ALL
            );

            assertThat(result.fetchDurations()).containsOnlyKeys("countries", "currencies");
            assertThat(result.fetchDurations().get("countries")).isGreaterThanOrEqualTo(Duration.ofMillis(50));
        }

        @Test
        public void resolveCompoundDocs_typeWithoutRouteUnderIgnore_reportsOnlyFetchedTypes() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.IGNORE);
            stubDownstream();

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("placeOfBirth")),
                    request("/users/1", "placeOfBirth.currencies"),
                    resourceType -> "countries".equals(resourceType)
                            ? Optional.of(DomainSettings.overHttp(BASE_URL))
                            : Optional.empty()
            );

            assertThat(result.fetchDurations()).containsOnlyKeys("countries");
        }

        @Test
        public void resolveCompoundDocs_typeFetchedInTwoHops_reportsTheirSum() throws Exception {
            CompoundDocsResolver sut = resolver(3, Deduplication.NONE);
            stubDownstreamSlow("users", 30);

            CompoundDocsResult result = sut.resolveCompoundDocs(
                    primaryDoc(USER_1, Set.of("relatives")),
                    request("/users/1", "relatives.relatives"),
                    ROUTE_ALL
            );

            assertThat(result.fetchDurations().get("users")).isGreaterThanOrEqualTo(Duration.ofMillis(60));
        }

    }

    private CompoundDocsResolver resolver(int maxHops, Deduplication deduplication) {
        return resolver(maxHops, deduplication, ErrorStrategy.FAIL);
    }

    private CompoundDocsResolver resolver(int maxHops, Deduplication deduplication, ErrorStrategy errorStrategy) {
        return resolver(maxHops, UnsupportedIncludeStrategy.FAIL, 100, deduplication, errorStrategy);
    }

    private CompoundDocsResolver resolver(int maxHops,
                                          UnsupportedIncludeStrategy unsupportedIncludes,
                                          int maxIncludedResources) {
        return resolver(maxHops, unsupportedIncludes, maxIncludedResources, Deduplication.DATA_AND_INCLUDED, ErrorStrategy.FAIL);
    }

    private CompoundDocsResolver resolver(int maxHops,
                                          UnsupportedIncludeStrategy unsupportedIncludes,
                                          int maxIncludedResources,
                                          Deduplication deduplication,
                                          ErrorStrategy errorStrategy) {
        return resolver(maxHops, unsupportedIncludes, maxIncludedResources, deduplication, errorStrategy, 0);
    }

    private CompoundDocsResolver resolver(ErrorStrategy errorStrategy, long includesTimeoutMs) {
        return resolver(3, UnsupportedIncludeStrategy.FAIL, 100, Deduplication.DATA_AND_INCLUDED, errorStrategy, includesTimeoutMs);
    }

    private CompoundDocsResolver resolver(int maxHops,
                                          UnsupportedIncludeStrategy unsupportedIncludes,
                                          int maxIncludedResources,
                                          Deduplication deduplication,
                                          ErrorStrategy errorStrategy,
                                          long includesTimeoutMs) {
        CompoundDocsResolverConfig config = new CompoundDocsResolverConfig(
                true, maxHops, unsupportedIncludes, maxIncludedResources, errorStrategy, List.of(), Set.of(), deduplication,
                1000, 1000, includesTimeoutMs, false, 1
        );
        return CompoundDocsResolver.builder(config, MAPPER, executorService).fetcher(fetcher).build();
    }

    @SuppressWarnings("unchecked")
    private void stubDownstreamRejecting(String rejectingType, String unknownRelationship) {
        when(fetcher.fetch(any(), any())).thenAnswer(invocation -> {
            BatchFetch<DomainSettings> batch = invocation.getArgument(0);
            if (batch.resourceType().equals(rejectingType) && batch.includes().contains(unknownRelationship)) {
                fetchCalls.add(new FetchCall(batch.resourceType(), Set.copyOf(batch.ids()), Set.copyOf(batch.includes())));
                throw new RejectedIncludesException(rejectingType, Set.of(unknownRelationship));
            }
            return respond(batch);
        });
    }

    private void stubDownstreamSlow(String slowType, long delayMs) {
        when(fetcher.fetch(any(), any())).thenAnswer(invocation -> {
            BatchFetch<DomainSettings> batch = invocation.getArgument(0);
            if (batch.resourceType().equals(slowType)) {
                Thread.sleep(delayMs);
            }
            return respond(batch);
        });
    }

    private void stubDownstream() {
        when(fetcher.fetch(any(), any())).thenAnswer(invocation -> respond(invocation.getArgument(0)));
    }

    private FetchResult respond(BatchFetch<DomainSettings> batch) throws JsonProcessingException {
        String type = batch.resourceType();
        Set<String> ids = batch.ids();
        Set<String> includes = batch.includes();
        fetchCalls.add(new FetchCall(type, Set.copyOf(ids), Set.copyOf(includes)));
        List<ParsedResource> resources = new ArrayList<>();
        for (String id : ids) {
            resources.add(PARSER.parseResource(MAPPER.writeValueAsString(resourceNode(idAndType(type, id), includes))));
        }
        return new FetchResult(resources, null);
    }

    private static CompoundDocsRequest request(String relativePath, String... includes) {
        return new CompoundDocsRequest("GET", List.of(includes), Map.of(), Map.of(), relativePath, Map.of());
    }

    private static String primaryDoc(IdAndType resource, Set<String> linkedRelationships) throws JsonProcessingException {
        ObjectNode document = MAPPER.createObjectNode();
        document.set("data", resourceNode(resource, linkedRelationships));
        return MAPPER.writeValueAsString(document);
    }

    private static String primaryListDoc(Set<String> linkedRelationships, IdAndType... resources) throws JsonProcessingException {
        ObjectNode document = MAPPER.createObjectNode();
        ArrayNode data = document.putArray("data");
        for (IdAndType resource : resources) {
            data.add(resourceNode(resource, linkedRelationships));
        }
        return MAPPER.writeValueAsString(document);
    }

    private static ObjectNode resourceNode(IdAndType resource, Set<String> linkedRelationships) {
        ObjectNode node = MAPPER.createObjectNode()
                .put("type", resource.getType().getType())
                .put("id", resource.getId());
        ObjectNode relationships = node.putObject("relationships");
        DOWNSTREAM.getOrDefault(resource, Map.of()).forEach((relationshipName, linkage) -> {
            ObjectNode relationship = relationships.putObject(relationshipName);
            if (linkedRelationships.contains(relationshipName)) {
                ArrayNode data = relationship.putArray("data");
                linkage.forEach(target -> data.addObject().put("type", target.getType().getType()).put("id", target.getId()));
            }
        });
        return node;
    }

    private static List<IncludedGap> gaps(CompoundDocsResult result) throws JsonProcessingException {
        List<IncludedGap> gaps = new ArrayList<>();
        JsonNode gapsNode = MAPPER.readTree(result.responseBody())
                .path("meta")
                .path(JsonApiResponseWriter.INCLUDED_INCOMPLETE_META_FIELD);
        for (JsonNode node : gapsNode) {
            gaps.add(new IncludedGap(
                    IncompleteReason.valueOf(node.get("reason").asText()),
                    node.has("type") ? node.get("type").asText() : null,
                    node.has("path") ? node.get("path").asText() : null
            ));
        }
        return gaps;
    }

    private static List<IdAndType> included(CompoundDocsResult result) throws JsonProcessingException {
        List<IdAndType> included = new ArrayList<>();
        for (JsonNode node : MAPPER.readTree(result.responseBody()).path("included")) {
            included.add(idAndType(node.get("type").asText(), node.get("id").asText()));
        }
        return included;
    }

}
