package pro.api4.jsonapi4j.instrumentation.payload;

import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.domain.RelationshipName;
import pro.api4.jsonapi4j.operation.OperationMeta;

/**
 * Resolving one relationship of the primary data. The relationships of a resource are resolved in parallel, so this
 * stage runs on an executor thread - the {@link ContextSnapshot} of the request is restored there first.
 *
 * @param parentOperationMeta the resource operation whose primary data the relationship belongs to - not the
 *                            relationship's own operation, so its {@code relationshipName} is {@code null};
 *                            {@code null} itself when a processor is used without one
 * @param relationshipName    the relationship being resolved within that operation
 * @param batch               whether it is resolved for all resources at once, by a batch operation, rather than per
 *                            resource
 * @param parentResourceCount how many parent resources it is resolved for - {@code 1} unless {@code batch}
 */
public record RelationshipObservationPayload(OperationMeta parentOperationMeta,
                                             RelationshipName relationshipName,
                                             boolean batch,
                                             int parentResourceCount) {
}
