package pro.api4.jsonapi4j.processor.multi.relationship;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.model.document.LinksObject;
import pro.api4.jsonapi4j.model.document.data.ResourceIdentifierObject;
import pro.api4.jsonapi4j.model.document.data.ToManyRelationshipsDoc;
import pro.api4.jsonapi4j.plugin.ToManyRelationshipVisitors;
import pro.api4.jsonapi4j.plugin.ToManyRelationshipVisitors.DataPostRetrievalPhase;
import pro.api4.jsonapi4j.plugin.ToManyRelationshipVisitors.DataPreRetrievalPhase;
import pro.api4.jsonapi4j.plugin.context.ToManyRelationshipVisitorContext;
import pro.api4.jsonapi4j.response.PaginationAwareResponse;
import pro.api4.jsonapi4j.processor.IdAndType;
import pro.api4.jsonapi4j.plugin.PluginSettings;
import pro.api4.jsonapi4j.processor.RelationshipProcessorContext;
import pro.api4.jsonapi4j.processor.multi.MultipleDataItemsSupplier;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObserver;
import pro.api4.jsonapi4j.processor.util.DataRetrievalUtil;
import pro.api4.jsonapi4j.plugin.VisitorPhase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Slf4j
public class ToManyRelationshipsTerminalStage<REQUEST, DATA_SOURCE_DTO> {

    private final REQUEST request;
    private final MultipleDataItemsSupplier<REQUEST, DATA_SOURCE_DTO> dataSupplier;
    private final RelationshipProcessorContext processorContext;
    private final StageObserver observer;
    private final ToManyRelationshipsJsonApiContext<REQUEST, DATA_SOURCE_DTO> jsonApiContext;
    private final ToManyRelationshipsJsonApiMembersResolver<REQUEST, DATA_SOURCE_DTO> jsonApiMembersResolver;

    ToManyRelationshipsTerminalStage(REQUEST request,
                                     MultipleDataItemsSupplier<REQUEST, DATA_SOURCE_DTO> dataSupplier,
                                     RelationshipProcessorContext processorContext,
                                     ToManyRelationshipsJsonApiContext<REQUEST, DATA_SOURCE_DTO> jsonApiContext) {
        this.request = request;
        this.dataSupplier = dataSupplier;
        this.processorContext = processorContext;
        this.observer = StageObserver.of(processorContext.getInstrumentation());
        this.jsonApiContext = jsonApiContext;
        this.jsonApiMembersResolver = new ToManyRelationshipsJsonApiMembersResolver<>(
                jsonApiContext
        );
    }

    public <DOC extends ToManyRelationshipsDoc> DOC toToManyRelationshipsDoc(
            ToManyRelationshipsDocSupplier<DOC> docSupplier
    ) {
        // validation
        Validate.notNull(docSupplier, "docSupplier can't be null");

        REQUEST effectiveRequest = this.request;

        List<PluginSettings> plugins = this.processorContext.getPlugins();

        // PHASE: onDataPreRetrieval
        for (PluginSettings plugin : plugins) {
            ToManyRelationshipVisitors visitors = plugin.getPlugin().toManyRelationshipVisitors();
            if (visitors != null) {
                ToManyRelationshipVisitorContext<REQUEST, DATA_SOURCE_DTO> ctx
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

        PaginationAwareResponse<DATA_SOURCE_DTO> paginationAwareResponse = retrieveData(effectiveRequest);

        // return if downstream response is null or inbound access is not allowed or the response is null
        if (paginationAwareResponse == null) {
            // top-level links
            LinksObject docLinks = jsonApiMembersResolver.resolveDocLinks(effectiveRequest, null, null);
            // top-level meta
            Object docMeta = jsonApiMembersResolver.resolveDocMeta(effectiveRequest, null, null);
            // compose doc
            return docSupplier.get(Collections.emptyList(), docLinks, docMeta);
        }

        // data
        List<ResourceIdentifierObject> data = null;
        if (paginationAwareResponse.getItems() != null) {
            data = new ArrayList<>();
            for (DATA_SOURCE_DTO dataSourceDto : paginationAwareResponse.getItems()) {
                // id and type
                IdAndType idAndType = jsonApiMembersResolver.resolveResourceTypeAndId(dataSourceDto);
                // resource identifier meta
                Object resourceIdentifierMeta = jsonApiMembersResolver.resolveResourceMeta(effectiveRequest, dataSourceDto);
                // compose resource identifier
                ResourceIdentifierObject resourceIdentifierObject = new ResourceIdentifierObject(
                        idAndType.getId(),
                        null,
                        idAndType.getType().getType(),
                        resourceIdentifierMeta
                );
                data.add(resourceIdentifierObject);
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

        DOC doc = docSupplier.get(data, docLinks, docMeta);

        // PHASE: onDataPostRetrieval
        for (PluginSettings plugin : plugins) {
            ToManyRelationshipVisitors visitors = plugin.getPlugin().toManyRelationshipVisitors();
            if (visitors != null) {
                ToManyRelationshipVisitorContext<REQUEST, DATA_SOURCE_DTO> ctx
                        = buildCtx(effectiveRequest, plugin, paginationAwareResponse, doc);
                DataPostRetrievalPhase<?> dataPostRetrievalPhase = observer
                        .pluginPhase(new PluginPhaseObservationPayload(
                                processorContext.getOperationMeta(),
                                plugin.getPlugin().pluginName(),
                                VisitorPhase.DATA_POST_RETRIEVAL
                        ))
                        .call(() -> visitors.onDataPostRetrieval(ctx))
                        .reportingContinuation(DataPostRetrievalPhase::getContinuation)
                        .run();
                if (dataPostRetrievalPhase.getContinuation() == DataPostRetrievalPhase.Continuation.MUTATE_DOC) {
                    //noinspection unchecked
                    doc = ((DataPostRetrievalPhase<DOC>) dataPostRetrievalPhase).getResult();
                } else if (dataPostRetrievalPhase.getContinuation() == DataPostRetrievalPhase.Continuation.RETURN_DOC) {
                    //noinspection unchecked
                    return ((DataPostRetrievalPhase<DOC>) dataPostRetrievalPhase).getResult();
                }
            }
        }

        // return doc
        return doc;
    }

    public ToManyRelationshipsDoc toToManyRelationshipsDoc() {
        return toToManyRelationshipsDoc(ToManyRelationshipsDoc::new);
    }

    private ToManyRelationshipVisitorContext<REQUEST, DATA_SOURCE_DTO> buildCtx(
            REQUEST request, PluginSettings plugin,
            PaginationAwareResponse<DATA_SOURCE_DTO> paginationAwareResponse, ToManyRelationshipsDoc doc) {
        return ToManyRelationshipVisitorContext.<REQUEST, DATA_SOURCE_DTO>builder()
                .request(request)
                .operationMeta(processorContext.getOperationMeta())
                .pluginInfo(plugin.getInfo())
                .jsonApiContext(jsonApiContext)
                .paginationAwareResponse(paginationAwareResponse)
                .doc(doc)
                .build();
    }

    private PaginationAwareResponse<DATA_SOURCE_DTO> retrieveData(REQUEST req) {
        if (processorContext.isDataPreRetrieved()) {
            return DataRetrievalUtil.retrieveDataNullable(() -> dataSupplier.get(req));
        }
        return observer.dataRetrieval(new DataRetrievalObservationPayload(processorContext.getOperationMeta()))
                .call(() -> DataRetrievalUtil.retrieveDataNullable(() -> dataSupplier.get(req)))
                .reportingResultCount(response -> response.getItems() == null ? 0 : response.getItems().size())
                .run();
    }

}
