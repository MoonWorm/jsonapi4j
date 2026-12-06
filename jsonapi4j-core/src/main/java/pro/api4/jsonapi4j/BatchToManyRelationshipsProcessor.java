package pro.api4.jsonapi4j;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.model.document.data.ToManyRelationshipObject;
import pro.api4.jsonapi4j.response.PaginationAwareResponse;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.plugin.PluginSettings;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.processor.exception.DataRetrievalException;
import pro.api4.jsonapi4j.processor.multi.relationship.ToManyRelationshipsProcessor;
import pro.api4.jsonapi4j.processor.resolvers.MultipleDataItemsDocLinksResolver;
import pro.api4.jsonapi4j.processor.resolvers.MultipleDataItemsDocMetaResolver;
import pro.api4.jsonapi4j.processor.resolvers.ResourceMetaResolver;
import pro.api4.jsonapi4j.processor.resolvers.ResourceTypeAndIdResolver;
import pro.api4.jsonapi4j.processor.util.DataRetrievalUtil;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObserver;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

class BatchToManyRelationshipsProcessor {

    private List<PluginSettings> plugins;
    private JsonApi4jInstrumentation instrumentation = JsonApi4jInstrumentation.NO_OP;
    private OperationMeta operationMeta;

    <REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> BatchToManyRelationshipsJsonApiConfigurationStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> dataSupplier(
            BatchMultipleResourcesDataSupplier<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> dataSupplier
    ) {
        return new BatchToManyRelationshipsJsonApiConfigurationStage<>(
                dataSupplier,
                this
        );
    }

    public BatchToManyRelationshipsProcessor plugins(
            List<PluginSettings> plugins
    ) {
        this.plugins = plugins;
        return this;
    }

    public BatchToManyRelationshipsProcessor operationMeta(OperationMeta operationMeta) {
        this.operationMeta = operationMeta;
        return this;
    }

    public BatchToManyRelationshipsProcessor instrumentation(JsonApi4jInstrumentation instrumentation) {
        this.instrumentation = instrumentation;
        return this;
    }

    @FunctionalInterface
    interface BatchMultipleResourcesDataSupplier<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> {

        Map<RESOURCE_DTO, PaginationAwareResponse<RELATIONSHIP_DTO>> get(
                REQUEST request,
                List<RESOURCE_DTO> dataSourceDtos
        ) throws DataRetrievalException;

    }

    static class BatchToManyRelationshipsJsonApiConfigurationStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> {

        private final BatchMultipleResourcesDataSupplier<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> dataSupplier;
        private final BatchToManyRelationshipsProcessor processorConfigurations;

        private MultipleDataItemsDocLinksResolver<REQUEST, RELATIONSHIP_DTO> topLevelLinksResolver;
        private MultipleDataItemsDocMetaResolver<REQUEST, RELATIONSHIP_DTO> topLevelMetaResolver;
        private ResourceMetaResolver<REQUEST, RELATIONSHIP_DTO> resourceMetaResolver;
        private ResourceTypeAndIdResolver<RELATIONSHIP_DTO> resourceIdentifierTypeAndIdResolver;

        BatchToManyRelationshipsJsonApiConfigurationStage(
                BatchMultipleResourcesDataSupplier<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> dataSupplier,
                BatchToManyRelationshipsProcessor processorConfigurations
        ) {
            this.dataSupplier = dataSupplier;
            this.processorConfigurations = processorConfigurations;
        }

        BatchToManyRelationshipsJsonApiConfigurationStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> topLevelLinksResolver(
                MultipleDataItemsDocLinksResolver<REQUEST, RELATIONSHIP_DTO> docLinksResolver
        ) {
            this.topLevelLinksResolver = docLinksResolver;
            return this;
        }

        BatchToManyRelationshipsJsonApiConfigurationStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> topLevelMetaResolver(
                MultipleDataItemsDocMetaResolver<REQUEST, RELATIONSHIP_DTO> docMetaResolver
        ) {
            this.topLevelMetaResolver = docMetaResolver;
            return this;
        }

        BatchToManyRelationshipsJsonApiConfigurationStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> resourceIdentifierMetaResolver(
                ResourceMetaResolver<REQUEST, RELATIONSHIP_DTO> resourceMetaResolver
        ) {
            this.resourceMetaResolver = resourceMetaResolver;
            return this;
        }

        BatchToManyRelationshipsTerminalStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> resourceIdentifierTypeAndIdResolver(
                ResourceTypeAndIdResolver<RELATIONSHIP_DTO> resourceIdentifierTypeAndIdResolver
        ) {
            this.resourceIdentifierTypeAndIdResolver = resourceIdentifierTypeAndIdResolver;
            return new BatchToManyRelationshipsTerminalStage<>(
                    dataSupplier,
                    processorConfigurations,
                    this
            );
        }

    }

    @Slf4j
    static class BatchToManyRelationshipsTerminalStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> {

        private final BatchMultipleResourcesDataSupplier<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> dataSupplier;

        private final List<PluginSettings> plugins;
        private final JsonApi4jInstrumentation instrumentation;
        private final OperationMeta operationMeta;

        private final MultipleDataItemsDocLinksResolver<REQUEST, RELATIONSHIP_DTO> topLevelLinksResolver;
        private final MultipleDataItemsDocMetaResolver<REQUEST, RELATIONSHIP_DTO> topLevelMetaResolver;
        private final ResourceMetaResolver<REQUEST, RELATIONSHIP_DTO> resourceMetaResolver;
        private final ResourceTypeAndIdResolver<RELATIONSHIP_DTO> resourceIdentifierTypeAndIdResolver;

        BatchToManyRelationshipsTerminalStage(
                BatchMultipleResourcesDataSupplier<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> dataSupplier,
                BatchToManyRelationshipsProcessor processorConfigurations,
                BatchToManyRelationshipsJsonApiConfigurationStage<REQUEST, RESOURCE_DTO, RELATIONSHIP_DTO> jsonApiConfigurations
        ) {
            this.dataSupplier = dataSupplier;

            this.plugins = processorConfigurations.plugins;
            this.instrumentation = processorConfigurations.instrumentation;
            this.operationMeta = processorConfigurations.operationMeta;

            this.topLevelLinksResolver = jsonApiConfigurations.topLevelLinksResolver;
            this.topLevelMetaResolver = jsonApiConfigurations.topLevelMetaResolver;
            this.resourceMetaResolver = jsonApiConfigurations.resourceMetaResolver;
            this.resourceIdentifierTypeAndIdResolver = jsonApiConfigurations.resourceIdentifierTypeAndIdResolver;
        }

        Map<RESOURCE_DTO, ToManyRelationshipObject> toManyRelationshipsDocBatch(
                REQUEST originalRequest,
                List<RESOURCE_DTO> resourceDtos,
                RelationshipRequestSupplier<REQUEST, RESOURCE_DTO> relationshipRequestSupplier
        ) {
            if (CollectionUtils.isEmpty(resourceDtos)) {
                return Collections.emptyMap();
            }

            // validation
            Validate.notNull(dataSupplier, "dataSupplier can't be null");
            Validate.notNull(resourceIdentifierTypeAndIdResolver, "resourceIdentifierTypeAndIdResolver can't be null");

            // compose relationship requests
            Map<RESOURCE_DTO, REQUEST> resourceDtosToRelationshipRequestMap = resourceDtos
                    .stream()
                    .collect(Collectors.toMap(
                            dto -> dto,
                            dto -> relationshipRequestSupplier.create(
                                    originalRequest,
                                    dto
                            )
                    ));

            //
            // Resolve relationships in batch
            //
            Map<RESOURCE_DTO, PaginationAwareResponse<RELATIONSHIP_DTO>> responseMap =
                    StageObserver.of(instrumentation)
                            .dataRetrieval(new DataRetrievalObservationPayload(operationMeta))
                            .call(() -> DataRetrievalUtil.retrieveDataNullable(
                                    () -> dataSupplier.get(originalRequest, resourceDtos)
                            ))
                            .reportingResultCount(Map::size)
                            .run();

            if (MapUtils.isEmpty(responseMap)) {
                log.debug("Resolve relationships in batch. Empty result. Returning empty map ");
                return Collections.emptyMap();
            }

            return resourceDtosToRelationshipRequestMap.entrySet().stream()
                    .collect(Collectors.toUnmodifiableMap(
                            Map.Entry::getKey,
                            e -> {
                                return new ToManyRelationshipsProcessor()
                                        .forRequest(e.getValue())
                                        .operationMeta(this.operationMeta)
                                        .plugins(this.plugins)
                                        .instrumentation(this.instrumentation)
                                        .data(responseMap.get(e.getKey()))
                                        .topLevelLinksResolver(this.topLevelLinksResolver)
                                        .topLevelMetaResolver(this.topLevelMetaResolver)
                                        .resourceIdentifierMetaResolver(this.resourceMetaResolver)
                                        .resourceTypeAndIdSupplier(this.resourceIdentifierTypeAndIdResolver)
                                        .toToManyRelationshipsDoc();
                            }
                    ));
        }

    }
}
