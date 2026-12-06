package pro.api4.jsonapi4j.plugin.otel;

import io.opentelemetry.api.OpenTelemetry;
import org.apache.commons.lang3.Validate;
import pro.api4.jsonapi4j.plugin.JsonApi4jPlugin;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.plugin.otel.config.OtelProperties;

/**
 * Traces and measures every stage of request processing with OpenTelemetry - operations, the application's data
 * retrieval, relationships, includes and, when enabled, plugin phases. See {@link OtelInstrumentation} for what is
 * recorded.
 * <p>
 * Takes the {@link OpenTelemetry} instance of the application, so spans join the traces its HTTP server
 * instrumentation starts and go wherever it exports them. It runs first of all plugins, so its spans enclose whatever
 * the others record.
 */
public class JsonApiOtelPlugin implements JsonApi4jPlugin {

    public static final String NAME = JsonApiOtelPlugin.class.getSimpleName();

    private final OtelProperties otelProperties;
    private final OtelInstrumentation instrumentation;

    public JsonApiOtelPlugin(OpenTelemetry openTelemetry, OtelProperties otelProperties) {
        Validate.notNull(openTelemetry, "OpenTelemetry must not be null");
        Validate.notNull(otelProperties, "OtelProperties must not be null");
        this.otelProperties = otelProperties;
        this.instrumentation = new OtelInstrumentation(openTelemetry, otelProperties);
    }

    @Override
    public String pluginName() {
        return NAME;
    }

    @Override
    public boolean enabled() {
        return otelProperties.enabled();
    }

    @Override
    public int precedence() {
        return JsonApi4jPlugin.HIGHEST_PRECEDENCE;
    }

    @Override
    public OtelProperties configProperties() {
        return otelProperties;
    }

    @Override
    public JsonApi4jInstrumentation instrumentation() {
        return instrumentation;
    }

}
