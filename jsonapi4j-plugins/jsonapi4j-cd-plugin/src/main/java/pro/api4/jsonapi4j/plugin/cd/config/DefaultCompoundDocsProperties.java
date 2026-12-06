package pro.api4.jsonapi4j.plugin.cd.config;

import pro.api4.jsonapi4j.compound.docs.transport.IncludeTransport;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import pro.api4.jsonapi4j.compound.docs.config.Deduplication;
import pro.api4.jsonapi4j.compound.docs.config.ErrorStrategy;
import pro.api4.jsonapi4j.compound.docs.config.Propagation;
import pro.api4.jsonapi4j.compound.docs.config.UnsupportedIncludeStrategy;
import pro.api4.jsonapi4j.config.JsonApi4jConfigReader;
import pro.api4.jsonapi4j.config.RawConfigAccessor;

import java.util.Collections;
import java.util.List;
import java.util.Map;

@NoArgsConstructor
@Getter
@Setter
public class DefaultCompoundDocsProperties implements CompoundDocsProperties {

    private boolean enabled = Boolean.parseBoolean(DEFAULT_ENABLED);
    private int maxHops = Integer.parseInt(DEFAULT_MAX_HOPS);
    private int maxIncludedResources = Integer.parseInt(DEFAULT_MAX_INCLUDED_RESOURCES);
    private ErrorStrategy errorStrategy = ErrorStrategy.valueOf(DEFAULT_ERROR_STRATEGY);
    private Map<String, DefaultMapping> mapping = Collections.emptyMap();
    private List<Propagation> propagation = parsePropagationString(DEFAULT_PROPAGATION);
    private Deduplication deduplication = Deduplication.valueOf(DEFAULT_DEDUPLICATION);
    private UnsupportedIncludeStrategy unsupportedIncludes = UnsupportedIncludeStrategy.valueOf(DEFAULT_UNSUPPORTED_INCLUDES);
    private List<String> credentialHeaders = CompoundDocsProperties.parseCommaSeparated(DEFAULT_CREDENTIAL_HEADERS);
    private long httpConnectTimeoutMs = Long.parseLong(DEFAULT_HTTP_CONNECT_TIMEOUT_MS);
    private long httpRequestTimeoutMs = Long.parseLong(DEFAULT_HTTP_REQUEST_TIMEOUT_MS);
    private long includesTimeoutMs = Long.parseLong(DEFAULT_INCLUDES_TIMEOUT_MS);
    private DefaultCache cache;

    @NoArgsConstructor
    @AllArgsConstructor
    @Getter
    @Setter
    public static class DefaultMapping implements Mapping {

        private String url;
        private Integer maxBatchSize;
        private boolean propagateCredentials = Boolean.parseBoolean(DEFAULT_PROPAGATE_CREDENTIALS);
        private IncludeTransport transport;

        public DefaultMapping(String url, Integer maxBatchSize, boolean propagateCredentials) {
            this(url, maxBatchSize, propagateCredentials, null);
        }

        @Override
        public String url() {
            return url;
        }

        @Override
        public Integer maxBatchSize() {
            return maxBatchSize;
        }

        @Override
        public boolean propagateCredentials() {
            return propagateCredentials;
        }

        @Override
        public IncludeTransport transport() {
            return transport;
        }
    }

    @Getter
    @Setter
    public static class DefaultCache implements Cache {

        private boolean enabled = Boolean.parseBoolean(DEFAULT_CACHE_ENABLED);
        private int maxSize = Integer.parseInt(DEFAULT_CACHE_MAX_SIZE);

        @Override
        public boolean enabled() {
            return enabled;
        }

        @Override
        public int maxSize() {
            return maxSize;
        }
    }

    public static CompoundDocsProperties toCdProperties(Map<String, Object> jsonApi4jPropertiesRaw) {
        return new RawConfigAccessor(jsonApi4jPropertiesRaw)
                .section(CompoundDocsProperties.CD_PROPERTY)
                .map(RawConfigAccessor::getProperties)
                .filter(cd -> !cd.isEmpty())
                .map(cd -> JsonApi4jConfigReader.convertToConfig(cd, DefaultCompoundDocsProperties.class))
                .orElseGet(DefaultCompoundDocsProperties::new);
    }

    @Override
    public boolean enabled() {
        return enabled;
    }

    @Override
    public int maxHops() {
        return maxHops;
    }

    @Override
    public int maxIncludedResources() {
        return maxIncludedResources;
    }

    @Override
    public ErrorStrategy errorStrategy() {
        return errorStrategy;
    }

    @Override
    public Map<String, DefaultMapping> mapping() {
        return mapping;
    }

    @Override
    public List<Propagation> propagation() {
        return propagation;
    }

    @Override
    public Deduplication deduplication() {
        return deduplication;
    }

    @Override
    public UnsupportedIncludeStrategy unsupportedIncludes() {
        return unsupportedIncludes;
    }

    @Override
    public List<String> credentialHeaders() {
        return credentialHeaders;
    }

    @Override
    public long httpConnectTimeoutMs() {
        return httpConnectTimeoutMs;
    }

    @Override
    public long httpRequestTimeoutMs() {
        return httpRequestTimeoutMs;
    }

    @Override
    public long includesTimeoutMs() {
        return includesTimeoutMs;
    }

    @Override
    public Cache cache() {
        return cache;
    }
}
