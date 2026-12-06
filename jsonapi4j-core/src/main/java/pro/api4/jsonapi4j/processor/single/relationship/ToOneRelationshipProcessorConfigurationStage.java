package pro.api4.jsonapi4j.processor.single.relationship;

import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.plugin.PluginSettings;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.processor.RelationshipProcessorContext;
import pro.api4.jsonapi4j.processor.RelationshipProcessorContext.RelationshipProcessorContextBuilder;
import pro.api4.jsonapi4j.processor.single.SingleDataItemSupplier;

import java.util.List;

public class ToOneRelationshipProcessorConfigurationStage<REQUEST> {

    private final REQUEST request;

    private final RelationshipProcessorContextBuilder processorContextBuilder;

    ToOneRelationshipProcessorConfigurationStage(REQUEST request) {
        this.request = request;
        this.processorContextBuilder = RelationshipProcessorContext.builder();
    }

    public ToOneRelationshipProcessorConfigurationStage<REQUEST> plugins(List<PluginSettings> plugins) {
        this.processorContextBuilder.plugins(plugins);
        return this;
    }

    /**
     * The operation the pipeline runs, as plugin visitors and the instrumentation see it - see
     * {@link pro.api4.jsonapi4j.plugin.context.PluginVisitorContext#getOperationMeta()}. Required when
     * {@link #plugins(List) plugins} are configured - without it, configuring the data fails.
     *
     * @param operationMeta the operation being processed
     */
    public ToOneRelationshipProcessorConfigurationStage<REQUEST> operationMeta(OperationMeta operationMeta) {
        this.processorContextBuilder.operationMeta(operationMeta);
        return this;
    }

    /**
     * Optional. Observes the stages of processing - data retrieval, plugin phases and relationships - see
     * {@link JsonApi4jInstrumentation}. Observes nothing by default.
     *
     * @param instrumentation what observes the stages
     */
    public ToOneRelationshipProcessorConfigurationStage<REQUEST> instrumentation(JsonApi4jInstrumentation instrumentation) {
        this.processorContextBuilder.instrumentation(instrumentation);
        return this;
    }

    /**
     * Processes {@code data} that is already retrieved - one resource's share of a batch read, for instance - instead
     * of calling a data supplier. Plugin visitors run as usual; no data retrieval stage is observed, as none takes
     * place.
     *
     * @param data              the retrieved data, {@code null} for none
     * @param <DATA_SOURCE_DTO> data source dto type
     * @return the second configuration stage - {@link ToOneRelationshipJsonApiConfigurationStage}
     */
    public <DATA_SOURCE_DTO> ToOneRelationshipJsonApiConfigurationStage<REQUEST, DATA_SOURCE_DTO> data(DATA_SOURCE_DTO data) {
        return new ToOneRelationshipJsonApiConfigurationStage<>(
                request,
                req -> data,
                processorContextBuilder.dataPreRetrieved(true).build()
        );
    }

    public <DATA_SOURCE_DTO> ToOneRelationshipJsonApiConfigurationStage<REQUEST, DATA_SOURCE_DTO> dataSupplier(
            SingleDataItemSupplier<REQUEST, DATA_SOURCE_DTO> dataSupplier
    ) {
        Validate.notNull(dataSupplier);
        return new ToOneRelationshipJsonApiConfigurationStage<>(
                request,
                dataSupplier,
                processorContextBuilder.build()
        );
    }


}
