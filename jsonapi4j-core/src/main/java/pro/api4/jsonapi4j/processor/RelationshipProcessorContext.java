package pro.api4.jsonapi4j.processor;

import lombok.Builder;
import lombok.Getter;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.plugin.PluginSettings;

import java.util.Collections;
import java.util.List;

@Getter
public class RelationshipProcessorContext {

    private final List<PluginSettings> plugins;
    private final JsonApi4jInstrumentation instrumentation;
    private final OperationMeta operationMeta;
    /**
     * Whether the data was handed over already retrieved rather than supplied - see the {@code data(...)} entry points
     * of the relationship processors. No data retrieval stage is observed then, as none takes place.
     */
    private final boolean dataPreRetrieved;

    /**
     * Plugin visitors read the operation from their context - access control, for one, tells a read from a write by
     * it - so a context with plugins can't exist without one. Rejected here, rather than failing in whichever visitor
     * first reads it.
     *
     * @param plugins          the plugins visiting the pipeline, none when {@code null}
     * @param instrumentation  observes the stages, {@link JsonApi4jInstrumentation#NO_OP} when {@code null}
     * @param operationMeta    the operation the pipeline runs, required when there are plugins
     * @param dataPreRetrieved whether the data was handed over already retrieved
     * @throws IllegalStateException when plugins are configured without the operation they visit
     */
    @Builder
    private RelationshipProcessorContext(List<PluginSettings> plugins,
                                         JsonApi4jInstrumentation instrumentation,
                                         OperationMeta operationMeta,
                                         boolean dataPreRetrieved) {
        this.plugins = plugins == null ? Collections.emptyList() : plugins;
        this.instrumentation = instrumentation == null ? JsonApi4jInstrumentation.NO_OP : instrumentation;
        this.operationMeta = operationMeta;
        this.dataPreRetrieved = dataPreRetrieved;
        Validate.validState(
                this.plugins.isEmpty() || operationMeta != null,
                "operationMeta is required when plugins are configured: "
                        + "plugin visitors read the operation from their context"
        );
    }

}
