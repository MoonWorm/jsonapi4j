package pro.api4.jsonapi4j.springboot.autoconfiguration.otel;

import org.springframework.boot.context.properties.ConfigurationProperties;
import pro.api4.jsonapi4j.plugin.otel.config.DefaultOtelProperties;

@ConfigurationProperties(prefix = "jsonapi4j.otel")
public class SpringOtelProperties extends DefaultOtelProperties {
}
