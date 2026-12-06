package pro.api4.jsonapi4j.instrumentation.payload;

import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.compound.docs.transport.IncludeTransport;

/**
 * One fetch of included resources of a single type, by id. Runs on an executor thread - the {@link ContextSnapshot}
 * of the request is restored there first.
 *
 * @param resourceType the resource type fetched
 * @param idsCount     how many resources are requested
 * @param transport    how they are reached
 */
public record IncludeFetchObservationPayload(String resourceType,
                                             int idsCount,
                                             IncludeTransport transport) {
}
