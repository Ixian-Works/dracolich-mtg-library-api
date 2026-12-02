package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.dto.enums.Legality;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** Scryfall's legality keys as Scryfall writes them, from its answer for a card on 2026-12-02. */
@ExtendWith(OutputCaptureExtension.class)
class FormatLegalitiesTest {

    private static final String LIGHTNING_BOLT = """
            {"oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal", "type_line": "Instant",
             "colors": ["R"], "color_identity": ["R"],
             "legalities": {"standard": "not_legal", "future": "not_legal", "historic": "banned",
               "timeless": "legal", "gladiator": "legal", "pioneer": "not_legal", "modern": "legal",
               "legacy": "legal", "pauper": "legal", "vintage": "legal", "penny": "not_legal",
               "commander": "legal", "oathbreaker": "legal", "standardbrawl": "not_legal", "brawl": "legal",
               "competitivebrawl": "legal", "alchemy": "not_legal", "paupercommander": "legal",
               "duel": "legal", "oldschool": "not_legal", "premodern": "legal", "predh": "legal", "tlr": "legal"}}
            """;

    private final ScryfallCardDto bolt = JsonMapper.builder().build().readValue(LIGHTNING_BOLT, ScryfallCardDto.class);
    private final ScryfallSeeder seeder = new ScryfallSeeder(null, null, null, null, null, null, null, null, null, null, null);

    @Test
    void anImportedCardHasTheThreeLegalitiesThatWereDropped() {
        assertThat(seeder.mapCard(bolt).getLegalities())
                .containsEntry(Format.STANDARD_BRAWL, Legality.NOT_LEGAL)
                .containsEntry(Format.PAUPER_COMMANDER, Legality.LEGAL)
                .containsEntry(Format.PRE_DH, Legality.LEGAL)
                .containsEntry(Format.HISTORIC, Legality.BANNED);
    }

    @Test
    void everyFormatHasAKeyExceptTheTwoScryfallDoesNotPublish() {
        Set<Format> read = seeder.mapCard(bolt).getLegalities().keySet();
        EnumSet<Format> all = EnumSet.allOf(Format.class);
        all.removeAll(Set.of(Format.EXPLORER, Format.HISTORIC_BRAWL));
        assertThat(read).containsExactlyInAnyOrderElementsOf(all);
        assertThat(FormatLegalities.KEYS.values()).doesNotHaveDuplicates();
    }

    @Test
    void theKeysWithNoFormatAreCountedAndBreakNothing() {
        assertThat(FormatLegalities.unknownKeys(Arrays.asList(bolt.legalities(), bolt.legalities(), null)))
                .isEqualTo(Map.of("competitivebrawl", 2L, "tlr", 2L));
    }

    @Test
    void theImportLogsThemByNameOnce(CapturedOutput output) {
        ReflectionTestUtils.invokeMethod(ScryfallSeeder.class, "logUnknownFormats", List.of(bolt, bolt));
        assertThat(output.getAll().lines().filter(line -> line.contains("{competitivebrawl=2, tlr=2}"))).hasSize(1);
    }

    @Test
    void aStatusThatIsNotKnownIsLeftOut() {
        assertThat(FormatLegalities.read(Map.of("modern", "suspended", "legacy", "restricted")))
                .isEqualTo(Map.of(Format.LEGACY, Legality.RESTRICTED));
        assertThat(FormatLegalities.read(null)).isEmpty();
    }
}
