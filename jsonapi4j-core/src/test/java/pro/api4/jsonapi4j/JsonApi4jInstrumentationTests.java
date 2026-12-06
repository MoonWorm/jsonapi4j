package pro.api4.jsonapi4j;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import pro.api4.jsonapi4j.domain.DomainRegistry;
import pro.api4.jsonapi4j.domain.Resource;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.domain.ToManyRelationship;
import pro.api4.jsonapi4j.domain.annotation.JsonApiRelationship;
import pro.api4.jsonapi4j.domain.annotation.JsonApiResource;
import pro.api4.jsonapi4j.operation.OperationType;
import pro.api4.jsonapi4j.operation.OperationsRegistry;
import pro.api4.jsonapi4j.operation.ResourceOperations;
import pro.api4.jsonapi4j.operation.ToManyRelationshipOperations;
import pro.api4.jsonapi4j.operation.annotation.JsonApiRelationshipOperation;
import pro.api4.jsonapi4j.operation.annotation.JsonApiResourceOperation;
import pro.api4.jsonapi4j.plugin.JsonApi4jPlugin;
import pro.api4.jsonapi4j.plugin.PluginRegistry;
import pro.api4.jsonapi4j.plugin.SingleResourceVisitors;
import pro.api4.jsonapi4j.plugin.context.SingleResourceVisitorContext;
import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObservation;
import pro.api4.jsonapi4j.processor.exception.DataRetrievalException;
import pro.api4.jsonapi4j.request.DefaultJsonApiRequest;
import pro.api4.jsonapi4j.request.JsonApiRequest;
import pro.api4.jsonapi4j.response.PaginationAwareResponse;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class JsonApi4jInstrumentationTests {

    private static final ResourceType THINGS = new ResourceType("things");
    private static final String FAILING_ID = "boom";
    private static final ThreadLocal<String> CURRENT_STAGE = new ThreadLocal<>();

    private final List<String> events = new CopyOnWriteArrayList<>();
    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    @AfterEach
    void shutDown() {
        executor.shutdownNow();
        CURRENT_STAGE.remove();
    }

    @Nested
    class Stages {

        private final JsonApi4j sut = jsonApi4jWith(new InstrumentedPlugin(), new ContinuingPlugin());

        @Test
        public void execute_readById_observesEveryStageInOrder() {
            sut.execute(readById("42"));

            assertThat(events).containsSubsequence(
                    "begin operation READ_RESOURCE_BY_ID things",
                    "begin data-retrieval READ_RESOURCE_BY_ID",
                    "attribute result.count=1",
                    "close data-retrieval READ_RESOURCE_BY_ID",
                    "begin relationship parts batch=false parentResources=1",
                    "close relationship parts",
                    "close operation READ_RESOURCE_BY_ID things"
            );
        }

        @Test
        public void execute_relationshipResolved_observesItsOwnDataRetrievalInside() {
            sut.execute(readById("42"));

            assertThat(events).containsSubsequence(
                    "begin relationship parts batch=false parentResources=1",
                    "begin data-retrieval READ_TO_MANY_RELATIONSHIP",
                    "attribute result.count=2",
                    "close data-retrieval READ_TO_MANY_RELATIONSHIP",
                    "close relationship parts"
            );
        }

        @Test
        public void execute_pluginVisitsPhase_observesPhaseWithItsContinuation() {
            sut.execute(readById("42"));

            assertThat(events).containsSubsequence(
                    "begin plugin-phase ContinuingPlugin DATA_POST_RETRIEVAL",
                    "attribute continuation=DO_NOTHING",
                    "close plugin-phase ContinuingPlugin DATA_POST_RETRIEVAL"
            );
        }

        @Test
        public void execute_operationThrows_reportsTheErrorAndStillCloses() {
            assertThatThrownBy(() -> sut.execute(readById(FAILING_ID))).isInstanceOf(DataRetrievalException.class);

            assertThat(events).containsSubsequence(
                    "begin data-retrieval READ_RESOURCE_BY_ID",
                    "error DataRetrievalException",
                    "close data-retrieval READ_RESOURCE_BY_ID",
                    "error DataRetrievalException",
                    "close operation READ_RESOURCE_BY_ID things"
            );
        }

    }

    @Nested
    class Context {

        @Test
        public void execute_relationshipOnExecutorThread_runsWithTheContextOfTheRequest() {
            JsonApi4j sut = jsonApi4jWith(new InstrumentedPlugin());

            sut.execute(readById("42"));

            assertThat(events).contains("relationship parts seen in operation READ_RESOURCE_BY_ID things");
        }

        @Test
        public void execute_instrumentedPluginDisabled_observesNothing() {
            JsonApi4j sut = jsonApi4jWith(new InstrumentedPlugin() {
                @Override
                public boolean enabled() {
                    return false;
                }
            });

            sut.execute(readById("42"));

            assertThat(events).isEmpty();
        }

    }

    private JsonApi4j jsonApi4jWith(JsonApi4jPlugin... plugins) {
        PluginRegistry pluginRegistry = PluginRegistry.builder().registerAll(List.of(plugins)).build();
        return JsonApi4j.builder()
                .pluginRegistry(pluginRegistry)
                .executor(executor)
                .domainRegistry(DomainRegistry.builder(pluginRegistry)
                        .resource(new ThingResource())
                        .relationship(new PartsRelationship())
                        .build())
                .operationsRegistry(OperationsRegistry.builder(pluginRegistry)
                        .operations(new ThingOperations())
                        .operations(new PartsOperations())
                        .build())
                .build();
    }

    private static JsonApiRequest readById(String id) {
        return DefaultJsonApiRequest.builder()
                .targetResourceType(THINGS)
                .operationType(OperationType.READ_RESOURCE_BY_ID)
                .resourceId(id)
                .includes(List.of("parts"))
                .build();
    }

    private class InstrumentedPlugin implements JsonApi4jPlugin {

        @Override
        public String pluginName() {
            return "InstrumentedPlugin";
        }

        @Override
        public JsonApi4jInstrumentation instrumentation() {
            return new JsonApi4jInstrumentation() {

                @Override
                public StageObservation beginOperation(OperationObservationPayload stage) {
                    String name = "operation " + stage.operationType() + " " + stage.resourceType();
                    String previous = CURRENT_STAGE.get();
                    CURRENT_STAGE.set(name);
                    return observation(name, () -> CURRENT_STAGE.set(previous));
                }

                @Override
                public StageObservation beginDataRetrieval(DataRetrievalObservationPayload stage) {
                    return observation("data-retrieval " + stage.operationMeta().getOperationType(), () -> {
                    });
                }

                @Override
                public StageObservation beginRelationship(RelationshipObservationPayload stage) {
                    events.add("relationship " + stage.relationshipName().getName() + " seen in " + CURRENT_STAGE.get());
                    return observation(
                            "relationship " + stage.relationshipName().getName(),
                            String.format(
                                    " batch=%s parentResources=%d",
                                    stage.batch(),
                                    stage.parentResourceCount()
                            ),
                            () -> {
                            }
                    );
                }

                @Override
                public StageObservation beginPluginPhase(PluginPhaseObservationPayload stage) {
                    return observation("plugin-phase " + stage.pluginName() + " " + stage.phase(), () -> {
                    });
                }

                @Override
                public ContextSnapshot captureForAnotherThread() {
                    String captured = CURRENT_STAGE.get();
                    return () -> {
                        String previous = CURRENT_STAGE.get();
                        CURRENT_STAGE.set(captured);
                        return () -> CURRENT_STAGE.set(previous);
                    };
                }

            };
        }

        private StageObservation observation(String name, Runnable onClose) {
            return observation(name, "", onClose);
        }

        private StageObservation observation(String name, String details, Runnable onClose) {
            events.add("begin " + name + details);
            return new StageObservation() {
                @Override
                public void attribute(String key, Object value) {
                    events.add("attribute " + key + "=" + value);
                }

                @Override
                public void error(Throwable error) {
                    events.add("error " + error.getClass().getSimpleName());
                }

                @Override
                public void close() {
                    events.add("close " + name);
                    onClose.run();
                }
            };
        }

    }

    private static class ContinuingPlugin implements JsonApi4jPlugin {

        @Override
        public String pluginName() {
            return "ContinuingPlugin";
        }

        @Override
        public SingleResourceVisitors singleResourceVisitors() {
            return new SingleResourceVisitors() {
                @Override
                public <REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> DataPostRetrievalPhase<?> onDataPostRetrieval(
                        SingleResourceVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx) {
                    return DataPostRetrievalPhase.doNothing();
                }
            };
        }

    }

    @JsonApiResource(resourceType = "things")
    private static class ThingResource implements Resource<String> {

        @Override
        public String resolveResourceId(String dto) {
            return dto;
        }

        @Override
        public Object resolveAttributes(String dto) {
            return dto;
        }

    }

    @JsonApiRelationship(relationshipName = "parts", parentResource = ThingResource.class)
    private static class PartsRelationship implements ToManyRelationship<String> {

        @Override
        public String resolveResourceIdentifierType(String dto) {
            return "parts";
        }

        @Override
        public String resolveResourceIdentifierId(String dto) {
            return dto;
        }

    }

    @JsonApiResourceOperation(resource = ThingResource.class)
    private static class ThingOperations implements ResourceOperations<String> {

        @Override
        public String readById(JsonApiRequest request) {
            if (FAILING_ID.equals(request.getResourceId())) {
                throw new IllegalStateException("data source is down");
            }
            return request.getResourceId();
        }

    }

    @JsonApiRelationshipOperation(relationship = PartsRelationship.class)
    private static class PartsOperations implements ToManyRelationshipOperations<String, String> {

        @Override
        public PaginationAwareResponse<String> readMany(JsonApiRequest request) {
            return PaginationAwareResponse.fromItemsNotPageable(List.of("p1", "p2"));
        }

    }

}
