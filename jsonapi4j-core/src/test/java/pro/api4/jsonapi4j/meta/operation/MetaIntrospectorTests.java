package pro.api4.jsonapi4j.meta.operation;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import pro.api4.jsonapi4j.config.DefaultJsonApi4jProperties;
import pro.api4.jsonapi4j.config.Integration;
import pro.api4.jsonapi4j.domain.DomainRegistry;
import pro.api4.jsonapi4j.domain.Resource;
import pro.api4.jsonapi4j.domain.annotation.JsonApiResource;
import pro.api4.jsonapi4j.meta.context.MetaContext;
import pro.api4.jsonapi4j.meta.context.MetaRuntime;
import pro.api4.jsonapi4j.meta.domain.operations.OperationsResource.OperationDescriptorAttributes;
import pro.api4.jsonapi4j.meta.domain.plugins.PluginsResource.PluginAttributes;
import pro.api4.jsonapi4j.operation.OperationsRegistry;
import pro.api4.jsonapi4j.operation.ResourceOperations;
import pro.api4.jsonapi4j.operation.annotation.JsonApiResourceOperation;
import pro.api4.jsonapi4j.plugin.JsonApi4jPlugin;
import pro.api4.jsonapi4j.plugin.PluginRegistry;
import pro.api4.jsonapi4j.request.JsonApiRequest;
import pro.api4.jsonapi4j.response.PaginationAwareResponse;

import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

public class MetaIntrospectorTests {

    private static MetaIntrospector introspector(PluginRegistry pluginRegistry, OperationsRegistry operationsRegistry) {
        return new MetaIntrospector(new MetaRuntime(
                MetaContext.of(Map.of(), Integration.SERVLET),
                new DefaultJsonApi4jProperties(),
                pluginRegistry,
                DomainRegistry.empty(),
                operationsRegistry
        ));
    }

    @Nested
    class Plugins {

        private final MetaIntrospector sut = introspector(
                PluginRegistry.builder()
                        .register(new TestPlugin("EnabledPlugin", true))
                        .register(new TestPlugin("DisabledPlugin", false))
                        .build(),
                OperationsRegistry.empty()
        );

        @Test
        public void plugins_disabledPlugin_isReportedAsDisabledRatherThanOmitted() {
            assertThat(sut.plugins())
                    .extracting(PluginAttributes::name, PluginAttributes::enabled)
                    .containsExactly(
                            tuple("DisabledPlugin", false),
                            tuple("EnabledPlugin", true)
                    );
        }

        @Test
        public void pluginById_disabledPlugin_isStillAddressable() {
            assertThat(sut.pluginById("DisabledPlugin")).isPresent();
        }

        @Test
        public void plugins_pluginBehindAContainerProxy_reportsTheUserClass() {
            MetaIntrospector proxied = introspector(
                    PluginRegistry.builder().register(new TestClassPluginClientProxy()).build(),
                    OperationsRegistry.empty()
            );

            assertThat(proxied.plugins())
                    .extracting(PluginAttributes::className)
                    .containsExactly(TestClassPlugin.class.getName());
        }
    }

    @Nested
    class Operations {

        @Test
        public void operations_operationBehindAContainerProxy_reportsTheUserClass() {
            MetaIntrospector sut = introspector(
                    PluginRegistry.empty(),
                    OperationsRegistry.builder(PluginRegistry.empty())
                            .operation(new TestFooOperationsClientProxy())
                            .build()
            );

            assertThat(sut.operations())
                    .extracting(OperationDescriptorAttributes::className)
                    .containsExactly(TestFooOperations.class.getName());
        }
    }

    private record TestPlugin(String name, boolean enabled) implements JsonApi4jPlugin {

        @Override
        public String pluginName() {
            return name;
        }

    }

    private static class TestClassPlugin implements JsonApi4jPlugin {

        @Override
        public String pluginName() {
            return "ClassPlugin";
        }

    }

    private static class TestClassPluginClientProxy extends TestClassPlugin implements io.quarkus.arc.ClientProxy {
    }

    @JsonApiResource(resourceType = "foo")
    private static class TestFooResource implements Resource<String> {

        @Override
        public String resolveResourceId(String dataSourceDto) {
            return dataSourceDto;
        }

    }

    @JsonApiResourceOperation(resource = TestFooResource.class)
    private static class TestFooOperations implements ResourceOperations<String> {

        @Override
        public PaginationAwareResponse<String> readPage(JsonApiRequest request) {
            return PaginationAwareResponse.fromItemsNotPageable(Collections.emptyList());
        }

    }

    private static class TestFooOperationsClientProxy extends TestFooOperations implements io.quarkus.arc.ClientProxy {

        @Override
        public PaginationAwareResponse<String> readPage(JsonApiRequest request) {
            return super.readPage(request);
        }

    }

}
