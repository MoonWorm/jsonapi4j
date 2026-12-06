package pro.api4.jsonapi4j.plugin.otel.config;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

public class DefaultOtelPropertiesTests {

    @Test
    public void toOtelProperties_noOtelKey_returnsDefaults() {
        OtelProperties result = DefaultOtelProperties.toOtelProperties(Map.of());

        assertThat(result.enabled()).isTrue();
        assertThat(result.tracesEnabled()).isTrue();
        assertThat(result.metricsEnabled()).isTrue();
        assertThat(result.pluginPhasesEnabled()).isFalse();
    }

    @Test
    public void toOtelProperties_fullConfig_returnsConfiguredValues() {
        // given
        Map<String, Object> properties = Map.of(
                "otel", Map.of(
                        "enabled", false,
                        "tracesEnabled", false,
                        "metricsEnabled", false,
                        "pluginPhasesEnabled", true
                )
        );

        // when
        OtelProperties result = DefaultOtelProperties.toOtelProperties(properties);

        // then
        assertThat(result.enabled()).isFalse();
        assertThat(result.tracesEnabled()).isFalse();
        assertThat(result.metricsEnabled()).isFalse();
        assertThat(result.pluginPhasesEnabled()).isTrue();
    }

    @Test
    public void section_always_isOtel() {
        assertThat(new DefaultOtelProperties().section()).isEqualTo("otel");
    }

}
