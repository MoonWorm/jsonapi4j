package pro.api4.jsonapi4j.processor.multi.resource;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.MapUtils;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.model.document.LinksObject;
import pro.api4.jsonapi4j.model.document.data.MultipleResourcesDoc;
import pro.api4.jsonapi4j.model.document.data.ResourceObject;
import pro.api4.jsonapi4j.model.document.data.ToManyRelationshipsDoc;
import pro.api4.jsonapi4j.model.document.data.ToOneRelationshipDoc;
import pro.api4.jsonapi4j.plugin.MultipleResourcesVisitors;
import pro.api4.jsonapi4j.plugin.MultipleResourcesVisitors.DataPostRetrievalPhase;
import pro.api4.jsonapi4j.plugin.MultipleResourcesVisitors.DataPreRetrievalPhase;
import pro.api4.jsonapi4j.plugin.MultipleResourcesVisitors.RelationshipsPostRetrievalPhase;
import pro.api4.jsonapi4j.plugin.MultipleResourcesVisitors.RelationshipsPreRetrievalPhase;
import pro.api4.jsonapi4j.plugin.PluginSettings;
import pro.api4.jsonapi4j.plugin.context.MultipleResourcesVisitorContext;
import pro.api4.jsonapi4j.util.ReflectionUtils;
import pro.api4.jsonapi4j.processor.*;
import pro.api4.jsonapi4j.processor.multi.MultipleDataItemsSupplier;
import pro.api4.jsonapi4j.util.CustomCollectors;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObserver;
import pro.api4.jsonapi4j.processor.util.DataRetrievalUtil;
import pro.api4.jsonapi4j.processor.util.RelationshipTasks;
import pro.api4.jsonapi4j.plugin.VisitorPhase;
import pro.api4.jsonapi4j.response.PaginationAwareResponse;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.apache.commons.collections4.ListUtils.emptyIfNull;
import static pro.api4.jsonapi4j.model.document.data.ResourceObject.RELATIONSHIPS_FIELD;


@Slf4j
public class MultipleResourcesTerminalStage<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> {

    private final REQUEST request;
    private final MultipleDataItemsSupplier<REQUEST, DATA_SOURCE_DTO> dataSupplier;
    private final ResourceProcessorContext processorContext;
    private final StageObserver observer;
    private final MultipleResourcesJsonApiContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> jsonApiContext;
    private final MultipleResourcesJsonApiMembersResolver<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> jsonApiMembersResolver;

    public MultipleResourcesTerminalStage(REQUEST request,
                                          MultipleDataItemsSupplier<REQUEST, DATA_SOURCE_DTO> dataSupplier,
                                          ResourceProcessorContext processorContext,
                                          MultipleResourcesJsonApiContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> jsonApiContext) {
        this.request = request;
        this.dataSupplier = dataSupplier;
        this.processorContext = processorContext;
        this.observer = StageObserver.of(processorContext.getInstrumentation());
        this.jsonApiContext = jsonApiContext;
        this.jsonApiMembersResolver = new MultipleResourcesJsonApiMembersResolver<>(
                jsonApiContext,
                new RelationshipTasks(
                        processorContext.getExecutor(),
                        processorContext.getInstrumentation(),
                        processorContext.getOperationMeta()
                )
        );
    }

    public MultipleResourcesDoc<?> toMultipleResourcesDoc() {
        return toMultipleResourcesDoc(
                (toManyRelationshipsDocMap, toOneRelationshipDocMap) -> {
                    if (MapUtils.isEmpty(toManyRelationshipsDocMap) && MapUtils.isEmpty(toOneRelationshipDocMap)) {
                        return null;
                    }
                    return Stream.concat(
                                    toManyRelationshipsDocMap.entrySet().stream(),
                                    toOneRelationshipDocMap.entrySet().stream()
                            ).sorted(Comparator.comparing(Map.Entry::getKey))
                            .collect(CustomCollectors.toOrderedMapThatSupportsNullValues(
                                    e -> e.getKey().getName(),
                                    Map.Entry::getValue
                            ));
                },
                (ResourceSupplier<ATTRIBUTES, Map<String, Object>, ResourceObject<ATTRIBUTES, Map<String, Object>>>) (id, type, attributes, relationships, links, meta) -> new ResourceObject<>(id, null, type, attributes, relationships, links, meta),
                (MultipleResourcesDocSupplier<ResourceObject<ATTRIBUTES, Map<String, Object>>, MultipleResourcesDoc<ResourceObject<ATTRIBUTES, Map<String, Object>>>>) MultipleResourcesDoc::new
        );
    }

    /**
     * Triggers the terminal operation that generates the final JSON:API Document based on all previously configured
     * settings.
     *
     * @param relationshipsSupplier function that creates a new instance of 'relationships' object by passing all the
     *                              resolved To Many relationships
     *                              - {@link ToManyRelationshipsDoc},
     *                              and all the resolved to-one relationships
     *                              - {@link ToOneRelationshipDoc}
     * @param resourceSupplier      function that creates a new instance of a primary resource by passing attributes object,
     *                              relationships object (see the <code>relationshipsSupplier</code> parameter), resource-level
     *                              <code>JsonApiLinks</code>, id, type, and resource-level meta
     * @param docSupplier           function that creates a new instance of a single-resource JSON:API Document by passing
     *                              the resolved instance of a primary resource, doc-level meta, and doc-level links
     * @param <RELATIONSHIPS>       type of resource related 'relationships' object
     * @param <RESOURCE>            type of the primary resource, must extend {@link ResourceObject}
     * @param <DOC>                 type of the final multi-primary-resource JSON:API Document, must extend
     *                              {@link MultipleResourcesDoc}
     * @return Multi-primary-resource JSON:API Document
     */
    public <RELATIONSHIPS,
            RESOURCE extends ResourceObject<ATTRIBUTES, RELATIONSHIPS>,
            DOC extends MultipleResourcesDoc<RESOURCE>> DOC toMultipleResourcesDoc(
            RelationshipsSupplier<RELATIONSHIPS> relationshipsSupplier,
            ResourceSupplier<ATTRIBUTES, RELATIONSHIPS, RESOURCE> resourceSupplier,
            MultipleResourcesDocSupplier<RESOURCE, DOC> docSupplier
    ) {

        // validations
        Validate.notNull(resourceSupplier, "resourceSupplier can't be null");
        Validate.notNull(docSupplier, "docSupplier can't be null");

        REQUEST effectiveRequest = this.request;

        List<PluginSettings> plugins = this.processorContext.getPlugins();

        // PHASE: onDataPreRetrieval
        for (PluginSettings plugin : plugins) {
            MultipleResourcesVisitors visitors = plugin.getPlugin().multipleResourcesVisitors();
            if (visitors != null) {
                MultipleResourcesVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx
                        = buildCtx(effectiveRequest, plugin, null, null);
                DataPreRetrievalPhase<?> dataPreRetrievalPhase = observer
                        .pluginPhase(new PluginPhaseObservationPayload(
                                processorContext.getOperationMeta(),
                                plugin.getPlugin().pluginName(),
                                VisitorPhase.DATA_PRE_RETRIEVAL
                        ))
                        .call(() -> visitors.onDataPreRetrieval(ctx))
                        .reportingContinuation(DataPreRetrievalPhase::getContinuation)
                        .run();
                if (dataPreRetrievalPhase.getContinuation() == DataPreRetrievalPhase.Continuation.MUTATE_REQUEST) {
                    //noinspection unchecked
                    effectiveRequest = ((DataPreRetrievalPhase<REQUEST>) dataPreRetrievalPhase).getResult();
                } else if (dataPreRetrievalPhase.getContinuation() == DataPreRetrievalPhase.Continuation.RETURN_DOC) {
                    //noinspection unchecked
                    return ((DataPreRetrievalPhase<DOC>) dataPreRetrievalPhase).getResult();
                }
            }
        }
        log.debug("Multiple resources pipeline: onDataPreRetrieval phase completed");

        PaginationAwareResponse<DATA_SOURCE_DTO> paginationAwareResponse = retrieveData(effectiveRequest);

        // PHASE: onDataPostRetrieval
        for (PluginSettings plugin : plugins) {
            MultipleResourcesVisitors visitors = plugin.getPlugin().multipleResourcesVisitors();
            if (visitors != null) {
                MultipleResourcesVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx
                        = buildCtx(effectiveRequest, plugin, paginationAwareResponse, null);
                DataPostRetrievalPhase<?> dataPostRetrievalPhase = observer
                        .pluginPhase(new PluginPhaseObservationPayload(
                                processorContext.getOperationMeta(),
                                plugin.getPlugin().pluginName(),
                                VisitorPhase.DATA_POST_RETRIEVAL
                        ))
                        .call(() -> visitors.onDataPostRetrieval(ctx))
                        .reportingContinuation(DataPostRetrievalPhase::getContinuation)
                        .run();
                if (dataPostRetrievalPhase.getContinuation() == DataPostRetrievalPhase.Continuation.MUTATE_REQUEST) {
                    //noinspection unchecked
                    effectiveRequest = ((DataPostRetrievalPhase<REQUEST>) dataPostRetrievalPhase).getResult();
                } else if (dataPostRetrievalPhase.getContinuation() == DataPostRetrievalPhase.Continuation.RETURN_DOC) {
                    //noinspection unchecked
                    return ((DataPostRetrievalPhase<DOC>) dataPostRetrievalPhase).getResult();
                }
            }
        }
        log.debug("Multiple resources pipeline: onDataPostRetrieval phase completed");

        if (paginationAwareResponse == null) {
            // top-level links
            LinksObject docLinks = jsonApiMembersResolver.resolveDocLinks(effectiveRequest, null, null);
            // top-level meta
            Object docMeta = jsonApiMembersResolver.resolveDocMeta(effectiveRequest, null, null);
            // compose doc
            return docSupplier.get(Collections.emptyList(), docLinks, docMeta);
        }

        // compose data
        List<RESOURCE> data = null;
        if (paginationAwareResponse.getItems() != null) {
            data = new ArrayList<>();
            for (DATA_SOURCE_DTO dto : paginationAwareResponse.getItems()) {
                // resource id and type
                IdAndType idAndType = jsonApiMembersResolver.resolveResourceIdAndType(dto);
                // attributes
                ATTRIBUTES att = jsonApiMembersResolver.resolveAttributes(dto);
                // resource links
                LinksObject resourceLinks = jsonApiMembersResolver.resolveResourceLinks(effectiveRequest, dto);
                // resource meta
                Object resourceMeta = jsonApiMembersResolver.resolveResourceMeta(effectiveRequest, dto);
                // resource without relationships
                RESOURCE resource = resourceSupplier.get(
                        idAndType.getId(),
                        idAndType.getType().getType(),
                        att,
                        null,
                        resourceLinks,
                        resourceMeta
                );
                data.add(resource);
            }
        }
        // top-level links
        LinksObject docLinks = jsonApiMembersResolver.resolveDocLinks(
                effectiveRequest,
                paginationAwareResponse.getItems(),
                paginationAwareResponse.getPaginationContext()
        );
        // top-level meta
        Object docMeta = jsonApiMembersResolver.resolveDocMeta(
                effectiveRequest,
                paginationAwareResponse.getItems(),
                paginationAwareResponse.getPaginationContext()
        );

        // compose doc
        DOC doc = docSupplier.get(data, docLinks, docMeta);

        // PHASE: onRelationshipsPreRetrieval
        for (PluginSettings plugin : plugins) {
            MultipleResourcesVisitors visitors = plugin.getPlugin().multipleResourcesVisitors();
            if (visitors != null) {
                MultipleResourcesVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx
                        = buildCtx(effectiveRequest, plugin, paginationAwareResponse, doc);
                RelationshipsPreRetrievalPhase<?> relationshipsPreRetrievalPhase = observer
                        .pluginPhase(new PluginPhaseObservationPayload(
                                processorContext.getOperationMeta(),
                                plugin.getPlugin().pluginName(),
                                VisitorPhase.RELATIONSHIPS_PRE_RETRIEVAL
                        ))
                        .call(() -> visitors.onRelationshipsPreRetrieval(ctx))
                        .reportingContinuation(RelationshipsPreRetrievalPhase::getContinuation)
                        .run();
                if (relationshipsPreRetrievalPhase.getContinuation() == RelationshipsPreRetrievalPhase.Continuation.MUTATE_DOC) {
                    //noinspection unchecked
                    doc = ((RelationshipsPreRetrievalPhase<DOC>) relationshipsPreRetrievalPhase).getResult();
                } else if (relationshipsPreRetrievalPhase.getContinuation() == RelationshipsPreRetrievalPhase.Continuation.RETURN_DOC) {
                    //noinspection unchecked
                    return ((RelationshipsPreRetrievalPhase<DOC>) relationshipsPreRetrievalPhase).getResult();
                }
            }
        }
        log.debug("Multiple resources pipeline: onRelationshipsPreRetrieval phase completed");

        // filter out dtos
        Map<IdAndType, DATA_SOURCE_DTO> idAndTypeToDtoMap = emptyIfNull(paginationAwareResponse.getItems()).stream()
                .collect(Collectors.toMap(
                        jsonApiMembersResolver::resolveResourceIdAndType,
                        dto -> dto
                ));
        List<DATA_SOURCE_DTO> effectiveDataSourceDtos = emptyIfNull(doc.getData()).stream()
                .map(resource -> idAndTypeToDtoMap.get(
                        new IdAndType(
                                resource.getId(),
                                new ResourceType(resource.getType())
                        )
                )).filter(Objects::nonNull)
                .toList();

        // relationships resolution
        Map<IdAndType, RELATIONSHIPS> relationshipsMap = jsonApiMembersResolver.resolveResourceRelationshipsInParallel(
                effectiveRequest,
                effectiveDataSourceDtos,
                relationshipsSupplier
        );

        // set relationships to resources
        Map<IdAndType, ResourceObject<?, ?>> idAndTypeToResourceMap = emptyIfNull(doc.getData()).stream()
                .collect(Collectors.toMap(
                        resource -> new IdAndType(resource.getId(), new ResourceType(resource.getType())),
                        resource -> resource
                ));
        relationshipsMap.forEach((idAndType, relationships) -> {
            ResourceObject<?, ?> relatedResource = idAndTypeToResourceMap.get(idAndType);
            if (relatedResource != null) {
                ReflectionUtils.setFieldValueThrowing(
                        relatedResource,
                        RELATIONSHIPS_FIELD,
                        relationships
                );
            }
        });

        // PHASE: onRelationshipsPostRetrieval
        for (PluginSettings plugin : plugins) {
            MultipleResourcesVisitors visitors = plugin.getPlugin().multipleResourcesVisitors();
            if (visitors != null) {
                MultipleResourcesVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> ctx
                        = buildCtx(effectiveRequest, plugin, paginationAwareResponse, doc);
                RelationshipsPostRetrievalPhase<?> relationshipsPostRetrievalPhase = observer
                        .pluginPhase(new PluginPhaseObservationPayload(
                                processorContext.getOperationMeta(),
                                plugin.getPlugin().pluginName(),
                                VisitorPhase.RELATIONSHIPS_POST_RETRIEVAL
                        ))
                        .call(() -> visitors.onRelationshipsPostRetrieval(ctx))
                        .reportingContinuation(RelationshipsPostRetrievalPhase::getContinuation)
                        .run();
                if (relationshipsPostRetrievalPhase.getContinuation() == RelationshipsPostRetrievalPhase.Continuation.MUTATE_DOC) {
                    //noinspection unchecked
                    doc = ((RelationshipsPostRetrievalPhase<DOC>) relationshipsPostRetrievalPhase).getResult();
                } else if (relationshipsPostRetrievalPhase.getContinuation() == RelationshipsPostRetrievalPhase.Continuation.RETURN_DOC) {
                    //noinspection unchecked
                    return ((RelationshipsPostRetrievalPhase<DOC>) relationshipsPostRetrievalPhase).getResult();
                }
            }
        }
        log.debug("Multiple resources pipeline: onRelationshipsPostRetrieval phase completed");

        // return doc
        return doc;
    }

    private MultipleResourcesVisitorContext<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES> buildCtx(
            REQUEST request, PluginSettings plugin,
            PaginationAwareResponse<DATA_SOURCE_DTO> paginationAwareResponse, MultipleResourcesDoc<?> doc) {
        return MultipleResourcesVisitorContext.<REQUEST, DATA_SOURCE_DTO, ATTRIBUTES>builder()
                .request(request)
                .operationMeta(processorContext.getOperationMeta())
                .pluginInfo(plugin.getInfo())
                .jsonApiContext(jsonApiContext)
                .paginationAwareResponse(paginationAwareResponse)
                .doc(doc)
                .build();
    }

    private PaginationAwareResponse<DATA_SOURCE_DTO> retrieveData(REQUEST req) {
        return observer.dataRetrieval(new DataRetrievalObservationPayload(processorContext.getOperationMeta()))
                .call(() -> DataRetrievalUtil.retrieveDataNullable(() -> dataSupplier.get(req)))
                .reportingResultCount(response -> response.getItems() == null ? 0 : response.getItems().size())
                .run();
    }

}
