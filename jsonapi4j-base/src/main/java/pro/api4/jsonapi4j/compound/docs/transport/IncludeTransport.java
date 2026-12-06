package pro.api4.jsonapi4j.compound.docs.transport;

/**
 * How included resources are fetched for a compound document.
 * <p>
 * The Compound Documents plugin uses it as a setting - how to fetch the resources of a type the app serves itself; a
 * type mapped to another service is always fetched over {@link #HTTP}. Instrumentation reports it as a fact - the way
 * a fetch actually went.
 */
public enum IncludeTransport {

    /**
     * Read through the framework directly - no HTTP request, no servlet filters.
     */
    IN_PROCESS,

    /**
     * Requested over HTTP - from another service, or from the app itself through every servlet filter, with the
     * client's credentials.
     */
    HTTP

}
