package pro.api4.jsonapi4j.plugin;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import pro.api4.jsonapi4j.instrumentation.JsonApi4jInstrumentation;

import static org.assertj.core.api.Assertions.assertThat;

public class JsonApi4jPluginTests {

    private final JsonApi4jPlugin sut = () -> "BarePlugin";

    @Nested
    class Defaults {

        @Test
        public void instrumentation_notOverridden_isNoOp() {
            assertThat(sut.instrumentation()).isSameAs(JsonApi4jInstrumentation.NO_OP);
        }

        @Test
        public void singleResourceVisitors_notOverridden_isNoOp() {
            assertThat(sut.singleResourceVisitors()).isSameAs(SingleResourceVisitors.NO_OP);
        }

        @Test
        public void multipleResourcesVisitors_notOverridden_isNoOp() {
            assertThat(sut.multipleResourcesVisitors()).isSameAs(MultipleResourcesVisitors.NO_OP);
        }

        @Test
        public void toOneRelationshipVisitors_notOverridden_isNoOp() {
            assertThat(sut.toOneRelationshipVisitors()).isSameAs(ToOneRelationshipVisitors.NO_OP);
        }

        @Test
        public void toManyRelationshipVisitors_notOverridden_isNoOp() {
            assertThat(sut.toManyRelationshipVisitors()).isSameAs(ToManyRelationshipVisitors.NO_OP);
        }

    }

    @Nested
    class NoOpVisitors {

        @Test
        public void singleResourceVisitors_everyPhase_doesNothing() {
            SingleResourceVisitors visitors = SingleResourceVisitors.NO_OP;

            assertThat(visitors.onDataPreRetrieval(null).getContinuation())
                    .isEqualTo(SingleResourceVisitors.DataPreRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onDataPostRetrieval(null).getContinuation())
                    .isEqualTo(SingleResourceVisitors.DataPostRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onRelationshipsPreRetrieval(null).getContinuation())
                    .isEqualTo(SingleResourceVisitors.RelationshipsPreRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onRelationshipsPostRetrieval(null).getContinuation())
                    .isEqualTo(SingleResourceVisitors.RelationshipsPostRetrievalPhase.Continuation.DO_NOTHING);
        }

        @Test
        public void multipleResourcesVisitors_everyPhase_doesNothing() {
            MultipleResourcesVisitors visitors = MultipleResourcesVisitors.NO_OP;

            assertThat(visitors.onDataPreRetrieval(null).getContinuation())
                    .isEqualTo(MultipleResourcesVisitors.DataPreRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onDataPostRetrieval(null).getContinuation())
                    .isEqualTo(MultipleResourcesVisitors.DataPostRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onRelationshipsPreRetrieval(null).getContinuation())
                    .isEqualTo(MultipleResourcesVisitors.RelationshipsPreRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onRelationshipsPostRetrieval(null).getContinuation())
                    .isEqualTo(MultipleResourcesVisitors.RelationshipsPostRetrievalPhase.Continuation.DO_NOTHING);
        }

        @Test
        public void toOneRelationshipVisitors_everyPhase_doesNothing() {
            ToOneRelationshipVisitors visitors = ToOneRelationshipVisitors.NO_OP;

            assertThat(visitors.onDataPreRetrieval(null).getContinuation())
                    .isEqualTo(ToOneRelationshipVisitors.DataPreRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onDataPostRetrieval(null).getContinuation())
                    .isEqualTo(ToOneRelationshipVisitors.DataPostRetrievalPhase.Continuation.DO_NOTHING);
        }

        @Test
        public void toManyRelationshipVisitors_everyPhase_doesNothing() {
            ToManyRelationshipVisitors visitors = ToManyRelationshipVisitors.NO_OP;

            assertThat(visitors.onDataPreRetrieval(null).getContinuation())
                    .isEqualTo(ToManyRelationshipVisitors.DataPreRetrievalPhase.Continuation.DO_NOTHING);
            assertThat(visitors.onDataPostRetrieval(null).getContinuation())
                    .isEqualTo(ToManyRelationshipVisitors.DataPostRetrievalPhase.Continuation.DO_NOTHING);
        }

    }

}
