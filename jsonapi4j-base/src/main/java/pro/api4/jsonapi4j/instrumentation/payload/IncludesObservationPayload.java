package pro.api4.jsonapi4j.instrumentation.payload;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Resolving the {@code include} query of a request into the {@code included} member - every hop, after the primary
 * document is ready. Each fetch it makes is an {@link IncludeFetchObservationPayload} nested under it.
 *
 * @param includes the requested include paths
 */
public record IncludesObservationPayload(Set<String> includes) {

    public IncludesObservationPayload {
        includes = includes == null ? Set.of() : Set.copyOf(includes);
    }

    /**
     * @param includes the requested include paths, or {@code null} when none are left - every path was dropped as
     *                 unsupported
     */
    public IncludesObservationPayload(Collection<String> includes) {
        this(includes == null ? null : new LinkedHashSet<>(includes));
    }

}
