package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.dto.enums.Legality;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Scryfall's legality keys as Scryfall writes them. An import is in ScryfallSeederColourIdentityTest. */
class FormatLegalitiesTest {

    @Test
    void everyFormatHasOneKeyExceptTheTwoScryfallDoesNotPublish() {
        EnumSet<Format> all = EnumSet.allOf(Format.class);
        all.removeAll(Set.of(Format.EXPLORER, Format.HISTORIC_BRAWL));
        assertThat(FormatLegalities.KEYS.values()).containsExactlyInAnyOrderElementsOf(all);
    }

    @Test
    void theKeysWithNoFormatAreCounted() {
        Map<String, String> card = Map.of("modern", "legal", "competitivebrawl", "legal", "tlr", "legal");
        assertThat(FormatLegalities.unknownKeys(Arrays.asList(card, card, null)))
                .isEqualTo(Map.of("competitivebrawl", 2L, "tlr", 2L));
    }

    @Test
    void aStatusThatIsNotKnownIsLeftOut() {
        assertThat(FormatLegalities.read(Map.of("modern", "suspended", "legacy", "restricted")))
                .isEqualTo(Map.of(Format.LEGACY, Legality.RESTRICTED));
        assertThat(FormatLegalities.read(null)).isEmpty();
    }
}
