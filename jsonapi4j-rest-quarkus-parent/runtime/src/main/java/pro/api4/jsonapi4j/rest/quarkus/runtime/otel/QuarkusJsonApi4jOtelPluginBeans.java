package pro.api4.jsonapi4j.rest.quarkus.runtime.otel;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import io.quarkus.arc.DefaultBean;
import io.quarkus.arc.properties.IfBuildProperty;
import jakarta.enterprise.inject.Instance;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Singleton;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import pro.api4.jsonapi4j.plugin.otel.JsonApiOtelPlugin;

/**
 * Optional beans that are only registered when jsonapi4j-otel-plugin is available in the app classpath. The plugin
 * uses the {@link OpenTelemetry} bean of {@code quarkus-opentelemetry} when the app has it, and
 * {@link GlobalOpenTelemetry} otherwise.
 */
@IfBuildProperty(name = "jsonapi4j.otel.enabled", stringValue = "true")
public class QuarkusJsonApi4jOtelPluginBeans {

    private static final Logger LOG = LoggerFactory.getLogger(QuarkusJsonApi4jOtelPluginBeans.class);

    @Produces
    @Singleton
    @DefaultBean
    JsonApiOtelPlugin jsonApiOtelPlugin(Instance<OpenTelemetry> openTelemetry,
                                        QuarkusJsonApi4jOtelProperties quarkusOtelProperties) {
        LOG.info("OpenTelemetry Plugin Enabled. Composing {}...", JsonApiOtelPlugin.class.getSimpleName());
        return new JsonApiOtelPlugin(
                openTelemetry.isResolvable() ? openTelemetry.get() : GlobalOpenTelemetry.get(),
                quarkusOtelProperties.toJsonapi4jOtelProperties()
        );
    }

}
