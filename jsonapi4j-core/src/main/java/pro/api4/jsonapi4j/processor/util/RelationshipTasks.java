package pro.api4.jsonapi4j.processor.util;

import pro.api4.jsonapi4j.domain.RelationshipName;
import pro.api4.jsonapi4j.operation.OperationMeta;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.StageObserver;
import pro.api4.jsonapi4j.instrumentation.propagation.ThreadContext;

import java.util.Collection;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/**
 * Hands the resolution of relationships to the executor, each one observed - see
 * {@link RelationshipObservationPayload} - and run with the {@link ThreadContext} of the request: its principal,
 * logging context and instrumentation context.
 */
public final class RelationshipTasks {

    private final Executor executor;
    private final JsonApi4jInstrumentation instrumentation;
    private final StageObserver observer;
    private final OperationMeta operationMeta;

    public RelationshipTasks(Executor executor, JsonApi4jInstrumentation instrumentation, OperationMeta operationMeta) {
        this.executor = executor;
        this.instrumentation = instrumentation;
        this.observer = StageObserver.of(instrumentation);
        this.operationMeta = operationMeta;
    }

    /**
     * Resolves a relationship for one parent resource, by a resolver that takes one at a time.
     *
     * @param relationshipName the relationship resolved
     * @param resolution       resolves it
     */
    public <RESULT> CompletableFuture<RESULT> perResource(RelationshipName relationshipName,
                                                          Supplier<RESULT> resolution) {
        return supplyAsync(relationshipName, false, 1, resolution);
    }

    /**
     * Resolves a relationship for all of {@code parentResources} at once, by a batch resolver.
     *
     * @param relationshipName the relationship resolved
     * @param parentResources  the resources it is resolved for
     * @param resolution       resolves it
     */
    public <RESULT> CompletableFuture<RESULT> inBatch(RelationshipName relationshipName,
                                                      Collection<?> parentResources,
                                                      Supplier<RESULT> resolution) {
        return supplyAsync(relationshipName, true, parentResources.size(), resolution);
    }

    private <RESULT> CompletableFuture<RESULT> supplyAsync(RelationshipName relationshipName,
                                                           boolean batch,
                                                           int parentResourceCount,
                                                           Supplier<RESULT> resolution) {
        ThreadContext threadContext = ThreadContext.capture(instrumentation);
        return CompletableFuture.supplyAsync(
                threadContext.wrap(
                        () -> observer
                                .relationship(new RelationshipObservationPayload(
                                        operationMeta,
                                        relationshipName,
                                        batch,
                                        parentResourceCount
                                ))
                                .call(resolution::get)
                                .run()
                ),
                executor
        );
    }

}
