package pro.api4.jsonapi4j.springboot.autoconfiguration.otel;

import io.opentelemetry.api.GlobalOpenTelemetry;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import pro.api4.jsonapi4j.plugin.otel.JsonApiOtelPlugin;
import pro.api4.jsonapi4j.plugin.otel.config.OtelProperties;

/**
 * Registers the OpenTelemetry plugin when it is on the classpath. It uses the application's {@link OpenTelemetry}
 * bean - the one Spring Boot's tracing and metrics export through - and {@link GlobalOpenTelemetry} when there is
 * none, which is what the OpenTelemetry Java agent installs.
 */
@ConditionalOnProperty(
        prefix = "jsonapi4j.otel",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
@ConditionalOnClass(value = {JsonApiOtelPlugin.class, OpenTelemetry.class})
@EnableConfigurationProperties(SpringOtelProperties.class)
@Configuration
public class SpringJsonApi4jOtelPluginConfig {

    @ConditionalOnMissingBean(JsonApiOtelPlugin.class)
    @Bean
    public JsonApiOtelPlugin jsonApiOtelPlugin(ObjectProvider<OpenTelemetry> openTelemetry,
                                               OtelProperties otelProperties) {
        return new JsonApiOtelPlugin(openTelemetry.getIfAvailable(GlobalOpenTelemetry::get), otelProperties);
    }

}
