package pro.api4.jsonapi4j.instrumentation.payload;

import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

public class IncludesObservationPayloadTests {

    @Test
    public void new_nullIncludes_hasNoIncludes() {
        IncludesObservationPayload sut = new IncludesObservationPayload((Collection<String>) null);

        assertThat(sut.includes()).isEmpty();
    }

    @Test
    public void new_duplicateIncludes_keepsEachOnce() {
        IncludesObservationPayload sut =
                new IncludesObservationPayload(List.of("relatives", "relatives", "placeOfBirth"));

        assertThat(sut.includes()).containsExactlyInAnyOrder("relatives", "placeOfBirth");
    }

}
