package pro.api4.jsonapi4j.plugin.cd;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import pro.api4.jsonapi4j.compound.docs.CompoundDocsRequest;
import pro.api4.jsonapi4j.compound.docs.CompoundDocsResolver;
import pro.api4.jsonapi4j.compound.docs.CompoundDocsResult;
import pro.api4.jsonapi4j.compound.docs.DomainSettingsResolver;
import pro.api4.jsonapi4j.compound.docs.IncludesChecker;
import pro.api4.jsonapi4j.compound.docs.json.JsonApiResponseParser;
import pro.api4.jsonapi4j.JsonApi4j;
import pro.api4.jsonapi4j.plugin.PluginRegistry;
import pro.api4.jsonapi4j.principal.PrincipalResolver;
import pro.api4.jsonapi4j.http.cache.CacheControlAggregator;
import pro.api4.jsonapi4j.http.cache.CacheControlDirectives;
import pro.api4.jsonapi4j.http.cache.CacheControlParser;
import pro.api4.jsonapi4j.compound.docs.cache.CompoundDocsResourceCache;
import pro.api4.jsonapi4j.compound.docs.config.CompoundDocsResolverConfig;
import pro.api4.jsonapi4j.plugin.cd.config.CompoundDocsProperties;
import pro.api4.jsonapi4j.servlet.response.ServerTiming;
import pro.api4.jsonapi4j.servlet.response.errorhandling.ErrorsDocResponseWriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static pro.api4.jsonapi4j.http.HttpHeaders.CACHE_CONTROL;
import static pro.api4.jsonapi4j.http.HttpStatusCodes.SC_400_BAD_REQUEST;
import static pro.api4.jsonapi4j.init.JsonApi4jServletContainerInitializer.*;
import static pro.api4.jsonapi4j.plugin.cd.init.JsonApi4jCompoundDocsServletContainerInitializer.COMPOUND_DOCS_PLUGIN_CACHE_ATT_NAME;
import static pro.api4.jsonapi4j.plugin.cd.init.JsonApi4jCompoundDocsServletContainerInitializer.COMPOUND_DOCS_PLUGIN_DOMAIN_SETTINGS_RESOLVER_ATT_NAME;

@Slf4j
public class CompoundDocsFilter implements Filter {

    /**
     * How long resolving the includes of a request took - see {@link ServerTiming}. Each resource type fetched for them
     * gets a metric of its own, named after it under this prefix: {@code includes-countries}.
     */
    static final String INCLUDES_METRIC = "includes";

    private CompoundDocsRequestSupplier requestSupplier;
    private SelfFallbackRouting routing;
    private ErrorsDocResponseWriter errorsDocResponseWriter;
    private IncludesChecker includesChecker;
    private JsonApiResponseParser responseParser;
    private CompoundDocsResolver resolver;
    private ServerTiming serverTiming;

    public CompoundDocsFilter() {
    }

    CompoundDocsFilter(CompoundDocsRequestSupplier requestSupplier,
                       SelfFallbackRouting routing,
                       ErrorsDocResponseWriter errorsDocResponseWriter,
                       IncludesChecker includesChecker,
                       JsonApiResponseParser responseParser,
                       CompoundDocsResolver resolver,
                       ServerTiming serverTiming) {
        this.requestSupplier = requestSupplier;
        this.routing = routing;
        this.errorsDocResponseWriter = errorsDocResponseWriter;
        this.includesChecker = includesChecker;
        this.responseParser = responseParser;
        this.resolver = resolver;
        this.serverTiming = serverTiming;
    }

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        log.info("Initializing {} ...", CompoundDocsFilter.class.getSimpleName());

        JsonApi4j jsonApi4j = initJsonApi4j(filterConfig.getServletContext());
        CompoundDocsProperties cdProperties = jsonApi4j.getPluginRegistry()
                .configOf(CompoundDocsProperties.class)
                .orElse(null);

        if (cdProperties == null) {
            log.warn(
                    "{} has not been initialized: {} is not registered in the {}, so includes are not resolved",
                    CompoundDocsFilter.class.getSimpleName(),
                    JsonApiCompoundDocsPlugin.class.getSimpleName(),
                    PluginRegistry.class.getSimpleName()
            );
        } else if (cdProperties.enabled()) {
            DomainSettingsResolver domainSettingsResolver = (DomainSettingsResolver) filterConfig.getServletContext()
                    .getAttribute(COMPOUND_DOCS_PLUGIN_DOMAIN_SETTINGS_RESOLVER_ATT_NAME);

            this.requestSupplier = new CompoundDocsRequestSupplier((PrincipalResolver) filterConfig.getServletContext()
                    .getAttribute(PRINCIPAL_RESOLVER_ATT_NAME));
            this.routing = new SelfFallbackRouting(domainSettingsResolver, cdProperties);

            CompoundDocsResolverConfig config = new CompoundDocsResolverConfig(
                    cdProperties.enabled(),
                    cdProperties.maxHops(),
                    cdProperties.unsupportedIncludes(),
                    cdProperties.maxIncludedResources(),
                    cdProperties.errorStrategy(),
                    cdProperties.propagation(),
                    Set.copyOf(cdProperties.credentialHeaders()),
                    cdProperties.deduplication(),
                    cdProperties.httpConnectTimeoutMs(),
                    cdProperties.httpRequestTimeoutMs(),
                    cdProperties.includesTimeoutMs(),
                    cdProperties.cacheEnabled(),
                    cdProperties.cacheMaxSize()
            );
            log.debug("Effective {} settings: {}", CompoundDocsResolverConfig.class.getSimpleName(), config);
            this.includesChecker = IncludesChecker.from(config);

            ObjectMapper objectMapper = initObjectMapper(filterConfig.getServletContext());
            this.responseParser = new JsonApiResponseParser(objectMapper);
            this.errorsDocResponseWriter = new ErrorsDocResponseWriter(jsonApi4j.getErrorHandlers(), objectMapper);

            CompoundDocsResourceCache cache = (CompoundDocsResourceCache) filterConfig
                    .getServletContext()
                    .getAttribute(COMPOUND_DOCS_PLUGIN_CACHE_ATT_NAME);

            resolver = CompoundDocsResolver.builder(config, objectMapper, jsonApi4j.getExecutor())
                    .cache(cache)
                    .inProcessFetcher(new InProcessBatchFetcher(jsonApi4j, objectMapper, config.getPropagation()))
                    .instrumentation(jsonApi4j.getPluginRegistry().getInstrumentation())
                    .build();
            log.debug("{} has been successfully composed", CompoundDocsResolver.class.getSimpleName());
            this.serverTiming = ServerTiming.of(jsonApi4j.getProperties().diagnostics().serverTiming().enabled());

            log.info("{} has been initialized", CompoundDocsFilter.class.getSimpleName());
        } else {
            log.info(
                    "{} has not been initialized, {} is disabled",
                    CompoundDocsFilter.class.getSimpleName(),
                    JsonApiCompoundDocsPlugin.class.getSimpleName()
            );
        }
    }

    @Override
    public void doFilter(ServletRequest servletRequest,
                         ServletResponse servletResponse,
                         FilterChain chain) throws IOException, ServletException {

        if (this.resolver == null) {
            log.debug("{} has not been initialized, CD plugin initialization failed or plugin is disabled", CompoundDocsFilter.class.getSimpleName());
            chain.doFilter(servletRequest, servletResponse);
        } else {
            HttpServletRequest httpServletRequest = (HttpServletRequest) servletRequest;
            HttpServletResponse httpServletResponse = (HttpServletResponse) servletResponse;

            CompoundDocsRequest compoundDocsRequest = requestSupplier.toCompoundDocsRequest(httpServletRequest);

            if (compoundDocsRequest.isProcessable()) {
                try {
                    includesChecker.check(compoundDocsRequest);
                } catch (RuntimeException e) {
                    errorsDocResponseWriter.write(httpServletResponse, e);
                    return;
                }
                Served served = serve(httpServletRequest, httpServletResponse, compoundDocsRequest, chain);
                BufferedResponseWrapper responseWrapper = served.response();

                if (!is2xxResponseCode(responseWrapper.getStatus())) {
                    writeBody(httpServletResponse, responseWrapper.getCapturedBody());
                    return;
                }
                CompoundDocsResult result;
                long resolutionStartedAt = System.nanoTime();
                try {
                    result = resolver.resolveCompoundDocs(
                            responseWrapper.getCapturedBodyAsString(),
                            served.compoundDocsRequest(),
                            routing
                    );
                } catch (RuntimeException e) {
                    serverTiming.add(httpServletResponse, INCLUDES_METRIC, resolutionStartedAt);
                    httpServletResponse.setHeader(
                            CACHE_CONTROL.getName(),
                            CacheControlParser.format(CacheControlDirectives.NO_STORE)
                    );
                    errorsDocResponseWriter.write(httpServletResponse, e);
                    return;
                }
                serverTiming.add(httpServletResponse, INCLUDES_METRIC, resolutionStartedAt);
                serverTiming.addAll(httpServletResponse, INCLUDES_METRIC + "-", result.fetchDurations());
                applyCacheControlHeader(httpServletResponse, responseWrapper, result);
                writeBody(httpServletResponse, result.responseBody().getBytes(StandardCharsets.UTF_8));
            } else {
                chain.doFilter(servletRequest, servletResponse);
            }
        }
    }

    /**
     * Serves the request with its body captured. When the app rejects some of its include paths as unsupported and
     * the strategy is to ignore them, serves it once more without those - the same way include paths rejected by a
     * downstream service are dropped - and records them on the compound docs request, so they are reported as gaps.
     */
    private Served serve(HttpServletRequest request,
                         HttpServletResponse response,
                         CompoundDocsRequest compoundDocsRequest,
                         FilterChain chain) throws IOException, ServletException {
        BufferedResponseWrapper captured = new BufferedResponseWrapper(response);
        chain.doFilter(request, captured);
        if (captured.getStatus() != SC_400_BAD_REQUEST.getCode()) {
            return new Served(compoundDocsRequest, captured);
        }
        Set<String> dropped = includesChecker.includesToDrop(
                compoundDocsRequest,
                responseParser.parseUnsupportedIncludes(captured.getCapturedBodyAsString())
        );
        if (dropped.isEmpty()) {
            return new Served(compoundDocsRequest, captured);
        }
        log.warn("Serving the request again without unsupported includes {} per strategy", dropped);
        HttpServletRequest retried = new IncludesRemovedRequest(request, dropped);
        BufferedResponseWrapper retriedCaptured = new BufferedResponseWrapper(response);
        chain.doFilter(retried, retriedCaptured);
        return new Served(requestSupplier.toCompoundDocsRequest(retried, dropped), retriedCaptured);
    }

    private record Served(CompoundDocsRequest compoundDocsRequest, BufferedResponseWrapper response) {
    }

    private void applyCacheControlHeader(HttpServletResponse response,
                                         BufferedResponseWrapper responseWrapper,
                                         CompoundDocsResult result) {
        CacheControlAggregator aggregator = new CacheControlAggregator();

        String primaryCacheControl = responseWrapper.getHeader(CACHE_CONTROL.getName());
        if (primaryCacheControl != null) {
            aggregator.add(CacheControlParser.parse(primaryCacheControl));
        }

        aggregator.add(result.cacheControlDirectives());

        CacheControlDirectives aggregated = aggregator.getResult();
        if (aggregated != null) {
            String headerValue = CacheControlParser.format(aggregated);
            if (headerValue != null) {
                response.setHeader(CACHE_CONTROL.getName(), headerValue);
            }
        }
    }

    private void writeBody(HttpServletResponse response, byte[] body) throws IOException {
        if (body.length == 0) {
            return;
        }
        response.setContentLength(body.length);
        response.getOutputStream().write(body);
    }

    private boolean is2xxResponseCode(int statusCode) {
        return statusCode >= 200 && statusCode < 300;
    }

}
