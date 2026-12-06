package pro.api4.jsonapi4j.processor;

import lombok.Builder;
import lombok.Getter;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.plugin.PluginSettings;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;

@Getter
public class ResourceProcessorContext {

    public static final Executor DEFAULT_EXECUTOR = Runnable::run; // no parallelization

    private final Executor executor;
    private final List<PluginSettings> plugins;
    private final JsonApi4jInstrumentation instrumentation;
    private final OperationMeta operationMeta;

    /**
     * Plugin visitors read the operation from their context - access control, for one, tells a read from a write by
     * it - so a context with plugins can't exist without one. Rejected here, rather than failing in whichever visitor
     * first reads it.
     *
     * @param executor        runs relationship resolution, {@link #DEFAULT_EXECUTOR} when {@code null}
     * @param plugins         the plugins visiting the pipeline, none when {@code null}
     * @param instrumentation observes the stages, {@link JsonApi4jInstrumentation#NO_OP} when {@code null}
     * @param operationMeta   the operation the pipeline runs, required when there are plugins
     * @throws IllegalStateException when plugins are configured without the operation they visit
     */
    @Builder
    private ResourceProcessorContext(Executor executor,
                                     List<PluginSettings> plugins,
                                     JsonApi4jInstrumentation instrumentation,
                                     OperationMeta operationMeta) {
        this.executor = executor == null ? DEFAULT_EXECUTOR : executor;
        this.plugins = plugins == null ? Collections.emptyList() : plugins;
        this.instrumentation = instrumentation == null ? JsonApi4jInstrumentation.NO_OP : instrumentation;
        this.operationMeta = operationMeta;
        Validate.validState(
                this.plugins.isEmpty() || operationMeta != null,
                "operationMeta is required when plugins are configured: "
                        + "plugin visitors read the operation from their context"
        );
    }

}
