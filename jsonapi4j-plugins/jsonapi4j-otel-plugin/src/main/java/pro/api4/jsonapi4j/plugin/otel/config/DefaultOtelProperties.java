package pro.api4.jsonapi4j.plugin.otel.config;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import pro.api4.jsonapi4j.config.RawConfigAccessor;

import java.util.Map;

@NoArgsConstructor
@Getter
@Setter
public class DefaultOtelProperties implements OtelProperties {

    private boolean enabled = Boolean.parseBoolean(DEFAULT_ENABLED);
    private boolean tracesEnabled = Boolean.parseBoolean(DEFAULT_TRACES_ENABLED);
    private boolean metricsEnabled = Boolean.parseBoolean(DEFAULT_METRICS_ENABLED);
    private boolean pluginPhasesEnabled = Boolean.parseBoolean(DEFAULT_PLUGIN_PHASES_ENABLED);

    @Override
    public boolean enabled() {
        return enabled;
    }

    @Override
    public boolean tracesEnabled() {
        return tracesEnabled;
    }

    @Override
    public boolean metricsEnabled() {
        return metricsEnabled;
    }

    @Override
    public boolean pluginPhasesEnabled() {
        return pluginPhasesEnabled;
    }

    public static OtelProperties toOtelProperties(Map<String, Object> jsonApi4jPropertiesRaw) {
        DefaultOtelProperties otelProperties = new DefaultOtelProperties();
        new RawConfigAccessor(jsonApi4jPropertiesRaw)
                .section(OtelProperties.OTEL_PROPERTY)
                .ifPresent(otel -> {
                    otel.boolValue(OtelProperties.ENABLED_PROPERTY).ifPresent(otelProperties::setEnabled);
                    otel.boolValue(OtelProperties.TRACES_ENABLED_PROPERTY).ifPresent(otelProperties::setTracesEnabled);
                    otel.boolValue(OtelProperties.METRICS_ENABLED_PROPERTY).ifPresent(otelProperties::setMetricsEnabled);
                    otel.boolValue(OtelProperties.PLUGIN_PHASES_ENABLED_PROPERTY)
                            .ifPresent(otelProperties::setPluginPhasesEnabled);
                });
        return otelProperties;
    }

}
