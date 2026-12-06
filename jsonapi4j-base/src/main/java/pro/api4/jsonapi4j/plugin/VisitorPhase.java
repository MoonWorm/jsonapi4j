package pro.api4.jsonapi4j.plugin;

/**
 * The points of the request processing pipeline where plugin visitors are called, in the order they run.
 * <p>
 * Resource pipelines ({@link SingleResourceVisitors}, {@link MultipleResourcesVisitors}) run all four. Relationship
 * pipelines ({@link ToOneRelationshipVisitors}, {@link ToManyRelationshipVisitors}) run only the two data phases, as
 * they have no relationships of their own to resolve.
 */
public enum VisitorPhase {

    /**
     * Before the operation is called - {@code onDataPreRetrieval}.
     */
    DATA_PRE_RETRIEVAL,

    /**
     * After the operation returned - {@code onDataPostRetrieval}.
     */
    DATA_POST_RETRIEVAL,

    /**
     * After the document is composed, before its relationships are resolved - {@code onRelationshipsPreRetrieval}.
     */
    RELATIONSHIPS_PRE_RETRIEVAL,

    /**
     * After every relationship is resolved - {@code onRelationshipsPostRetrieval}.
     */
    RELATIONSHIPS_POST_RETRIEVAL

}
