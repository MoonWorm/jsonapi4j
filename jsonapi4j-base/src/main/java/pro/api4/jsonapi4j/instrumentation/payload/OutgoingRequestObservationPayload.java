package pro.api4.jsonapi4j.instrumentation.payload;

import pro.api4.jsonapi4j.instrumentation.propagation.OutgoingHeaders;
import pro.api4.jsonapi4j.operation.OperationType.Method;
import java.net.URI;

/**
 * One request the framework sends to another service - fetching included resources over HTTP, for now. Runs inside
 * the {@link IncludeFetchObservationPayload} it belongs to, one per chunk of ids, on an executor thread.
 * <p>
 * Begun right before the request is sent, so an instrumentation can still add {@link #headers()} - a client span's
 * context, say - and the observation spans the network call itself.
 *
 * @param method       the HTTP method
 * @param uri          the full request URI
 * @param resourceType the resource type requested
 * @param headers      the headers of the request, still open to additions while the stage begins
 */
public record OutgoingRequestObservationPayload(Method method,
                                                URI uri,
                                                String resourceType,
                                                OutgoingHeaders headers) {

    public OutgoingRequestObservationPayload {
        headers = headers == null ? OutgoingHeaders.NO_OP : headers;
    }

}
