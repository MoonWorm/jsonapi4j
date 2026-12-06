package pro.api4.jsonapi4j.processor;

import org.junit.jupiter.api.Test;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.operation.OperationType;
import pro.api4.jsonapi4j.plugin.JsonApiPluginInfo;
import pro.api4.jsonapi4j.plugin.PluginSettings;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class ResourceProcessorContextTests {

    private static final PluginSettings PLUGIN = PluginSettings.builder()
            .plugin(() -> "SomePlugin")
            .info(new JsonApiPluginInfo(null, null, null))
            .build();

    private static final OperationMeta OPERATION_META = OperationMeta.builder()
            .resourceType(new ResourceType("things"))
            .operationType(OperationType.READ_RESOURCE_BY_ID)
            .pluginInfo(Map.of())
            .build();

    @Test
    public void build_pluginsWithoutOperationMeta_throws() {
        assertThatThrownBy(() -> ResourceProcessorContext.builder().plugins(List.of(PLUGIN)).build())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("operationMeta is required when plugins are configured");
    }

    @Test
    public void build_pluginsWithOperationMeta_keepsBoth() {
        ResourceProcessorContext sut = ResourceProcessorContext.builder().plugins(List.of(PLUGIN)).operationMeta(OPERATION_META).build();

        assertThat(sut.getPlugins()).containsExactly(PLUGIN);
        assertThat(sut.getOperationMeta()).isSameAs(OPERATION_META);
    }

    @Test
    public void build_nothingSet_appliesDefaults() {
        ResourceProcessorContext sut = ResourceProcessorContext.builder().build();

        assertThat(sut.getPlugins()).isEmpty();
        assertThat(sut.getInstrumentation()).isSameAs(JsonApi4jInstrumentation.NO_OP);
    }

    @Test
    public void build_nullsPassed_appliesDefaults() {
        ResourceProcessorContext sut = ResourceProcessorContext.builder().plugins(null).instrumentation(null).build();

        assertThat(sut.getPlugins()).isEmpty();
        assertThat(sut.getInstrumentation()).isSameAs(JsonApi4jInstrumentation.NO_OP);
    }

}
