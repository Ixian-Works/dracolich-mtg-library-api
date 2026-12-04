package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.dto.enums.Color;
import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.dto.enums.Legality;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import dm.dracolich.mtgLibrary.web.entity.CardEntity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a card's colour identity ends up when it is imported. Scryfall sends it once per card,
 * beside the faces and not inside them.
 */
@ExtendWith(OutputCaptureExtension.class)
class ScryfallSeederColourIdentityTest {

    private final JsonMapper json = JsonMapper.builder().build();
    // mapCard touches none of the seeder's collaborators.
    private final ScryfallSeeder seeder = new ScryfallSeeder(null, null, null, null, null, null, null, null, null, null);

    private CardEntity imported(String scryfallCard) {
        return seeder.mapCard(json.readValue(scryfallCard, ScryfallCardDto.class));
    }

    @Test
    void aTwoFacedCardKeepsItsIdentityOnTheDefaultFace() {
        CardEntity card = imported("""
                {"oracle_id": "o-esika", "name": "Esika, God of the Tree // The Prismatic Bridge",
                 "layout": "modal_dfc", "type_line": "Legendary Creature — God // Legendary Enchantment",
                 "color_identity": ["B", "G", "R", "U", "W"],
                 "card_faces": [
                   {"name": "Esika, God of the Tree", "mana_cost": "{1}{G}{G}",
                    "type_line": "Legendary Creature — God", "colors": ["G"]},
                   {"name": "The Prismatic Bridge", "mana_cost": "{W}{U}{B}{R}{G}",
                    "type_line": "Legendary Enchantment", "colors": ["B", "G", "R", "U", "W"]}]}
                """);

        assertThat(card.getDefaultFace().getGameplayProperty().getColorIdentity())
                .containsExactlyInAnyOrder(Color.W, Color.U, Color.B, Color.R, Color.G);
        // The faces keep their own colours: the front of this card is green alone.
        assertThat(card.getDefaultFace().getGameplayProperty().getColors()).containsExactly(Color.G);
        assertThat(card.getFlippedFace().getGameplayProperty().getColorIdentity()).isNull();
    }

    @Test
    void aColourlessTwoFacedCardHasAnEmptyIdentityAndNotAMissingOne() {
        CardEntity card = imported("""
                {"oracle_id": "o-colourless", "name": "Front // Back", "layout": "transform",
                 "type_line": "Artifact // Artifact", "color_identity": [],
                 "card_faces": [
                   {"name": "Front", "type_line": "Artifact", "colors": []},
                   {"name": "Back", "type_line": "Artifact", "colors": []}]}
                """);

        assertThat(card.getDefaultFace().getGameplayProperty().getColorIdentity()).isNotNull().isEmpty();
    }

    @Test
    void aCardWithOneFaceKeepsItsIdentityWhereItAlwaysWas() {
        CardEntity card = imported("""
                {"oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal", "type_line": "Instant",
                 "mana_cost": "{R}", "cmc": 1.0, "colors": ["R"], "color_identity": ["R"]}
                """);

        assertThat(card.getDefaultFace().getGameplayProperty().getColorIdentity()).containsExactly(Color.R);
        assertThat(card.getFlippedFace()).isNull();
    }

    @Test
    void theImportedPrintingsRarityAndSetAreCopiedOntoTheCard() {
        CardEntity card = imported("""
                {"oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal",
                 "type_line": "Instant", "color_identity": ["R"], "colors": ["R"],
                 "rarity": "common", "set": "CLB"}
                """);

        assertThat(card.getRarity()).isEqualTo(dm.dracolich.mtgLibrary.dto.enums.Rarity.COMMON);
        assertThat(card.getSetCode()).isEqualTo("clb");
    }

    @Test
    void aCardsNameKeysAreItsNameAndItsFacesNamesLowerCased() {
        CardEntity card = imported("""
                {"oracle_id": "o-fire-ice", "name": "Fire // Ice", "layout": "split",
                 "type_line": "Instant // Instant", "color_identity": ["R", "U"],
                 "card_faces": [
                   {"name": "Fire", "type_line": "Instant", "colors": ["R"]},
                   {"name": "Ice", "type_line": "Instant", "colors": ["U"]}]}
                """);

        assertThat(card.getNameKeys()).containsExactly("fire // ice", "fire", "ice");
    }

    @Test
    void anArtRecordKeepsTheArtistsName() {
        var dto = json.readValue("""
                {"id": "s-bolt", "oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal",
                 "type_line": "Instant", "artist": "Christopher Moeller", "artist_ids": ["a-1"]}
                """, ScryfallCardDto.class);

        var art = seeder.mapArtProperty(dto, new java.util.HashMap<>(), new java.util.HashMap<>());

        assertThat(art.getArtist()).isEqualTo("Christopher Moeller");
        assertThat(art.getFaceArtists()).isNull();
    }

    @Test
    void aTwoFacedCardKeepsEachFacesArtist() {
        var dto = json.readValue("""
                {"id": "s-delver", "oracle_id": "o-delver", "name": "Delver of Secrets // Insectile Aberration",
                 "layout": "transform", "type_line": "Creature — Human Wizard // Creature — Human Insect",
                 "card_faces": [
                   {"name": "Delver of Secrets", "type_line": "Creature — Human Wizard", "artist": "Matt Stewart"},
                   {"name": "Insectile Aberration", "type_line": "Creature — Human Insect", "artist": "Nils Hamm"}]}
                """, ScryfallCardDto.class);

        var art = seeder.mapArtProperty(dto, new java.util.HashMap<>(), new java.util.HashMap<>());

        // No top-level artist on this card: the first face's credit stands for the card.
        assertThat(art.getArtist()).isEqualTo("Matt Stewart");
        assertThat(art.getFaceArtists()).containsExactly("Matt Stewart", "Nils Hamm");
    }

    /** The whole `legalities` of Scryfall's answer for this card on 2026-12-02. */
    private static final String BOLT_WITH_LEGALITIES = """
            {"oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal", "type_line": "Instant",
             "colors": ["R"], "color_identity": ["R"],
             "legalities": {"standard": "not_legal", "future": "not_legal", "historic": "banned",
               "timeless": "legal", "gladiator": "legal", "pioneer": "not_legal", "modern": "legal",
               "legacy": "legal", "pauper": "legal", "vintage": "legal", "penny": "not_legal",
               "commander": "legal", "oathbreaker": "legal", "standardbrawl": "not_legal", "brawl": "legal",
               "competitivebrawl": "legal", "alchemy": "not_legal", "paupercommander": "legal",
               "duel": "legal", "oldschool": "not_legal", "premodern": "legal", "predh": "legal", "tlr": "legal"}}
            """;

    @Test
    void anImportedCardHasALegalityForEachFormatScryfallPublishes() {
        assertThat(imported(BOLT_WITH_LEGALITIES).getLegalities())
                .containsEntry(Format.STANDARD_BRAWL, Legality.NOT_LEGAL)
                .containsEntry(Format.PAUPER_COMMANDER, Legality.LEGAL)
                .containsEntry(Format.PRE_DH, Legality.LEGAL)
                .containsEntry(Format.HISTORIC, Legality.BANNED)
                .hasSize(Format.values().length - 2);
    }

    @Test
    void anImportLogsTheFormatsItDoesNotKnowOnceAndByName(CapturedOutput output) {
        ScryfallCardDto bolt = json.readValue(BOLT_WITH_LEGALITIES, ScryfallCardDto.class);

        // Two batches of the same import: the counts add up, and the log comes once, at the end.
        ScryfallSeeder.ImportState state = new ScryfallSeeder.ImportState();
        seeder.noteCards(List.of(bolt), state);
        seeder.noteCards(List.of(bolt), state);
        ScryfallSeeder.logUnknownFormats(state.unknownFormats);

        assertThat(output.getAll().lines().filter(line -> line.contains("{competitivebrawl=2, tlr=2}"))).hasSize(1);
    }
}
