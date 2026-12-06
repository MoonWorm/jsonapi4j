package pro.api4.jsonapi4j.rest.quarkus.runtime.otel;

import io.quarkus.runtime.annotations.ConfigPhase;
import io.quarkus.runtime.annotations.ConfigRoot;
import io.smallrye.config.ConfigMapping;
import io.smallrye.config.WithDefault;
import jakarta.inject.Singleton;
import pro.api4.jsonapi4j.plugin.otel.config.DefaultOtelProperties;
import pro.api4.jsonapi4j.plugin.otel.config.OtelProperties;

import static io.smallrye.config.ConfigMapping.NamingStrategy.VERBATIM;

@Singleton
@ConfigMapping(prefix = "jsonapi4j.otel", namingStrategy = VERBATIM)
@ConfigRoot(phase = ConfigPhase.BUILD_AND_RUN_TIME_FIXED)
public interface QuarkusJsonApi4jOtelProperties {

    /**
     * Enable/disable the JsonApi4j OpenTelemetry plugin.
     * Enabled by default.
     */
    @WithDefault(OtelProperties.DEFAULT_ENABLED)
    boolean enabled();

    /**
     * Whether stages are recorded as spans.
     */
    @WithDefault(OtelProperties.DEFAULT_TRACES_ENABLED)
    boolean tracesEnabled();

    /**
     * Whether stage durations are recorded as histograms.
     */
    @WithDefault(OtelProperties.DEFAULT_METRICS_ENABLED)
    boolean metricsEnabled();

    /**
     * Whether each plugin visiting each phase is observed too.
     * Disabled by default.
     */
    @WithDefault(OtelProperties.DEFAULT_PLUGIN_PHASES_ENABLED)
    boolean pluginPhasesEnabled();

    default OtelProperties toJsonapi4jOtelProperties() {
        DefaultOtelProperties otelProperties = new DefaultOtelProperties();
        otelProperties.setEnabled(enabled());
        otelProperties.setTracesEnabled(tracesEnabled());
        otelProperties.setMetricsEnabled(metricsEnabled());
        otelProperties.setPluginPhasesEnabled(pluginPhasesEnabled());
        return otelProperties;
    }

}
