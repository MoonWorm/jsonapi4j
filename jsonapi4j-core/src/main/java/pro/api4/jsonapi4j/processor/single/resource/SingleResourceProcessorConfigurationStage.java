package pro.api4.jsonapi4j.processor.single.resource;

import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.plugin.PluginSettings;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.processor.ResourceProcessorContext;
import pro.api4.jsonapi4j.processor.ResourceProcessorContext.ResourceProcessorContextBuilder;
import pro.api4.jsonapi4j.processor.single.SingleDataItemSupplier;

import java.util.List;
import java.util.concurrent.Executor;

/**
 * @param <REQUEST> initial request type that must consists all the info that is needed for execution
 */
public class SingleResourceProcessorConfigurationStage<REQUEST> {

    private final REQUEST request;

    private ResourceProcessorContextBuilder processorContextBuilder;

    SingleResourceProcessorConfigurationStage(REQUEST request) {
        this.request = request;
        this.processorContextBuilder = ResourceProcessorContext.builder();
    }

    /**
     * Optional. Enables concurrent processing of relationship data providers. Brings significant performance
     * optimization only if the corresponding JSON:API Resource has more than 1 relationship.
     * <p/>
     * No parallelization by default.
     *
     * @param executor any implementation of {@link Executor}, for example <code>Executors.newCachedThreadPool()</code>
     * @return self link, {@link #dataSupplier(SingleDataItemSupplier)} can be used afterward
     */
    public SingleResourceProcessorConfigurationStage<REQUEST> concurrentRelationshipResolution(
            Executor executor
    ) {
        this.processorContextBuilder = this.processorContextBuilder.executor(executor);
        return this;
    }

    public SingleResourceProcessorConfigurationStage<REQUEST> plugins(List<PluginSettings> plugins) {
        this.processorContextBuilder = this.processorContextBuilder.plugins(plugins);
        return this;
    }

    /**
     * The operation the pipeline runs, as plugin visitors and the instrumentation see it - see
     * {@link pro.api4.jsonapi4j.plugin.context.PluginVisitorContext#getOperationMeta()}. Required when
     * {@link #plugins(List) plugins} are configured - without it, configuring the data fails.
     *
     * @param operationMeta the operation being processed
     */
    public SingleResourceProcessorConfigurationStage<REQUEST> operationMeta(OperationMeta operationMeta) {
        this.processorContextBuilder.operationMeta(operationMeta);
        return this;
    }

    /**
     * Optional. Observes the stages of processing - data retrieval, plugin phases and relationships - see
     * {@link JsonApi4jInstrumentation}. Observes nothing by default.
     *
     * @param instrumentation what observes the stages
     */
    public SingleResourceProcessorConfigurationStage<REQUEST> instrumentation(JsonApi4jInstrumentation instrumentation) {
        this.processorContextBuilder.instrumentation(instrumentation);
        return this;
    }

    /**
     * Specifies related to primary resource data provider. Moves processor to the second configuration stage -
     * JSON:API spec configuration settings.
     *
     * @param dataSupplier      data supplier function, returns object of DATA_SOURCE_DTO type, accepts parameter of type REQUEST
     * @param <DATA_SOURCE_DTO> data source dto type, usually represents intermediate dto type of data source service
     * @return the second configuration state - {@link SingleResourceJsonApiConfigurationStage}
     */
    public <DATA_SOURCE_DTO> SingleResourceJsonApiConfigurationStage<REQUEST, DATA_SOURCE_DTO> dataSupplier(
            SingleDataItemSupplier<REQUEST, DATA_SOURCE_DTO> dataSupplier
    ) {
        Validate.notNull(dataSupplier);
        return new SingleResourceJsonApiConfigurationStage<>(
                request,
                dataSupplier,
                processorContextBuilder.build()
        );
    }


}
