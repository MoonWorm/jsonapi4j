package pro.api4.jsonapi4j.plugin.otel.config;

import pro.api4.jsonapi4j.config.PluginProperties;

/**
 * The OpenTelemetry plugin, bound from {@code jsonapi4j.otel.*}.
 */
public interface OtelProperties extends PluginProperties {

    String OTEL_PROPERTY = "otel";

    String ENABLED_PROPERTY = "enabled";
    String TRACES_ENABLED_PROPERTY = "tracesEnabled";
    String METRICS_ENABLED_PROPERTY = "metricsEnabled";
    String PLUGIN_PHASES_ENABLED_PROPERTY = "pluginPhasesEnabled";

    String DEFAULT_ENABLED = "true";
    String DEFAULT_TRACES_ENABLED = "true";
    String DEFAULT_METRICS_ENABLED = "true";
    String DEFAULT_PLUGIN_PHASES_ENABLED = "false";

    @Override
    default String section() {
        return OTEL_PROPERTY;
    }

    default boolean enabled() {
        return Boolean.parseBoolean(DEFAULT_ENABLED);
    }

    /**
     * Whether stages are recorded as spans.
     */
    default boolean tracesEnabled() {
        return Boolean.parseBoolean(DEFAULT_TRACES_ENABLED);
    }

    /**
     * Whether stage durations are recorded as histograms.
     */
    default boolean metricsEnabled() {
        return Boolean.parseBoolean(DEFAULT_METRICS_ENABLED);
    }

    /**
     * Whether each plugin visiting each phase is observed too. Off by default: a request runs up to four phases per
     * enabled plugin, which mostly adds noise to a trace unless a plugin is suspected of being slow.
     */
    default boolean pluginPhasesEnabled() {
        return Boolean.parseBoolean(DEFAULT_PLUGIN_PHASES_ENABLED);
    }

}
