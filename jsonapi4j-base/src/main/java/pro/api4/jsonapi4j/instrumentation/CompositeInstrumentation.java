package pro.api4.jsonapi4j.instrumentation;

import pro.api4.jsonapi4j.instrumentation.propagation.ContextSnapshot;
import pro.api4.jsonapi4j.instrumentation.payload.OutgoingRequestObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludeFetchObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.IncludesObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.PluginPhaseObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.RelationshipObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.DataRetrievalObservationPayload;
import pro.api4.jsonapi4j.instrumentation.payload.OperationObservationPayload;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Lets several instrumentations observe the same stages, as if they were one.
 * <p>
 * Stages begin in the given order and end in reverse, so the first instrumentation's observation encloses the
 * others'. Each instrumentation is isolated from the rest and from the request: whatever one throws is logged and
 * skipped.
 */
@Slf4j
public final class CompositeInstrumentation implements JsonApi4jInstrumentation {

    private final List<JsonApi4jInstrumentation> instrumentations;

    private CompositeInstrumentation(List<JsonApi4jInstrumentation> instrumentations) {
        this.instrumentations = instrumentations;
    }

    /**
     * @param instrumentations the instrumentations to compose, in the order stages begin in; {@code null} entries are
     *                         skipped
     * @return {@link JsonApi4jInstrumentation#NO_OP} when there are none, a composite otherwise - also around a single
     * one, which is what isolates its failures from the request
     */
    public static JsonApi4jInstrumentation of(List<JsonApi4jInstrumentation> instrumentations) {
        List<JsonApi4jInstrumentation> present = instrumentations == null
                ? List.of()
                : instrumentations.stream()
                .filter(Objects::nonNull)
                .filter(instrumentation -> instrumentation != NO_OP)
                .toList();
        return present.isEmpty() ? NO_OP : new CompositeInstrumentation(present);
    }

    @Override
    public StageObservation beginOperation(OperationObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginOperation(payload));
    }

    @Override
    public StageObservation beginDataRetrieval(DataRetrievalObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginDataRetrieval(payload));
    }

    @Override
    public StageObservation beginRelationship(RelationshipObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginRelationship(payload));
    }

    @Override
    public StageObservation beginPluginPhase(PluginPhaseObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginPluginPhase(payload));
    }

    @Override
    public StageObservation beginIncludes(IncludesObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginIncludes(payload));
    }

    @Override
    public StageObservation beginIncludeFetch(IncludeFetchObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginIncludeFetch(payload));
    }

    @Override
    public StageObservation beginOutgoingRequest(OutgoingRequestObservationPayload payload) {
        return begin(instrumentation -> instrumentation.beginOutgoingRequest(payload));
    }

    @Override
    public ContextSnapshot captureForAnotherThread() {
        List<ContextSnapshot> snapshots = new ArrayList<>(instrumentations.size());
        for (JsonApi4jInstrumentation instrumentation : instrumentations) {
            try {
                ContextSnapshot snapshot = instrumentation.captureForAnotherThread();
                if (snapshot != null && snapshot != ContextSnapshot.NO_OP) {
                    snapshots.add(snapshot);
                }
            } catch (RuntimeException e) {
                warn("capturing the context", instrumentation, e);
            }
        }
        if (snapshots.isEmpty()) {
            return ContextSnapshot.NO_OP;
        }
        return () -> {
            List<ContextSnapshot.Scope> scopes = new ArrayList<>(snapshots.size());
            for (ContextSnapshot snapshot : snapshots) {
                try {
                    scopes.add(snapshot.restore());
                } catch (RuntimeException e) {
                    log.warn("Instrumentation failed restoring a context snapshot, ignoring it", e);
                }
            }
            return () -> {
                for (int i = scopes.size() - 1; i >= 0; i--) {
                    try {
                        scopes.get(i).close();
                    } catch (RuntimeException e) {
                        log.warn("Instrumentation failed closing a restored context snapshot, ignoring it", e);
                    }
                }
            };
        };
    }


    private StageObservation begin(Function<JsonApi4jInstrumentation, StageObservation> beginner) {
        List<StageObservation> observations = new ArrayList<>(instrumentations.size());
        for (JsonApi4jInstrumentation instrumentation : instrumentations) {
            try {
                StageObservation observation = beginner.apply(instrumentation);
                if (observation != null && observation != StageObservation.NO_OP) {
                    observations.add(observation);
                }
            } catch (RuntimeException e) {
                warn("beginning a stage", instrumentation, e);
            }
        }
        return observations.isEmpty() ? StageObservation.NO_OP : new CompositeObservation(observations);
    }

    private static void warn(String action, JsonApi4jInstrumentation instrumentation, RuntimeException e) {
        log.warn("Instrumentation {} failed {}, ignoring it", instrumentation.getClass().getName(), action, e);
    }

    private record CompositeObservation(List<StageObservation> observations) implements StageObservation {

        @Override
        public void attribute(String key, Object value) {
            for (StageObservation observation : observations) {
                try {
                    observation.attribute(key, value);
                } catch (RuntimeException e) {
                    log.warn("Stage observation failed recording attribute '{}', ignoring it", key, e);
                }
            }
        }

        @Override
        public void error(Throwable error) {
            for (StageObservation observation : observations) {
                try {
                    observation.error(error);
                } catch (RuntimeException e) {
                    log.warn("Stage observation failed recording an error, ignoring it", e);
                }
            }
        }

        @Override
        public void close() {
            for (int i = observations.size() - 1; i >= 0; i--) {
                try {
                    observations.get(i).close();
                } catch (RuntimeException e) {
                    log.warn("Stage observation failed closing, ignoring it", e);
                }
            }
        }

    }

}
