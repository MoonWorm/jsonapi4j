package pro.api4.jsonapi4j.instrumentation.payload;

import pro.api4.jsonapi4j.domain.RelationshipName;
import pro.api4.jsonapi4j.domain.ResourceType;
import pro.api4.jsonapi4j.operation.OperationType;

/**
 * A JSON:API operation, from validating the request to the finished document - everything
 * {@code JsonApi4j.execute} does. Every other stage of the request nests under it.
 *
 * @param operationType    the operation being executed
 * @param resourceType     the resource type it targets
 * @param relationshipName the relationship it targets, {@code null} for a resource operation
 */
public record OperationObservationPayload(OperationType operationType,
                                          ResourceType resourceType,
                                          RelationshipName relationshipName) {
}
