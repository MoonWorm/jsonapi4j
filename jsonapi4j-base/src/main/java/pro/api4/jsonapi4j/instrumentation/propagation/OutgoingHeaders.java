package pro.api4.jsonapi4j.instrumentation.propagation;

import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;

/**
 * The headers of a request the framework is about to send to another service - see
 * {@link OutgoingRequestObservationPayload}. An instrumentation adds what carries its context there, a W3C
 * {@code traceparent} for instance.
 */
@FunctionalInterface
public interface OutgoingHeaders {

    /**
     * Accepts nothing - for a request sent without headers of its own.
     */
    OutgoingHeaders NO_OP = (name, value) -> {
    };

    /**
     * Sets a header, replacing any value it already has - also one propagated from the original request.
     * <p>
     * Headers the framework controls itself are refused, ignored with a warning: those that would change the response
     * away from a plain JSON:API document ({@code Accept}, {@code Accept-Encoding}, conditional and range headers),
     * connection-level ones ({@code Host}, {@code Connection}, hop-by-hop headers), and those claiming a client
     * address ({@code Forwarded}, {@code X-Forwarded-For}, {@code X-Real-IP}).
     *
     * @param name  the header name, case-insensitive
     * @param value the header value
     */
    void set(String name, String value);

}
