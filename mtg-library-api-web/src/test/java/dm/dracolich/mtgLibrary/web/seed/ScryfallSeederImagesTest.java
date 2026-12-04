package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import dm.dracolich.mtgLibrary.web.entity.ArtPropertyEntity;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Where a printing's images end up when it is imported (Ixian-Works/dracolich-mtg-library-api#38). A
 * card whose faces each have their own art has no top-level {@code image_uris}: each face carries its
 * own.
 */
class ScryfallSeederImagesTest {

    private final JsonMapper json = JsonMapper.builder().build();
    // mapArtProperty touches none of the seeder's collaborators.
    private final ScryfallSeeder seeder = new ScryfallSeeder(null, null, null, null, null, null, null, null, null, null);

    private ArtPropertyEntity imported(String scryfallCard) {
        return seeder.mapArtProperty(json.readValue(scryfallCard, ScryfallCardDto.class), Map.of(), Map.of());
    }

    /** Delver of Secrets as Scryfall's API answered on 2026-12-04, trimmed to what the import reads. */
    private static final String DELVER = """
            {"id": "6904ea20-e504-47da-95a0-08739fdde260", "oracle_id": "edd531b9-f615-4399-8c8c-1c5e18c4acbf",
             "name": "Delver of Secrets // Insectile Aberration", "layout": "transform",
             "type_line": "Creature — Human Wizard // Creature — Human Insect", "cmc": 1.0,
             "color_identity": ["U"], "set": "inr", "set_id": "b9618c8c-9f31-4b42-9798-2991893c27bf",
             "collector_number": "60", "rarity": "common", "artist": "Nils Hamm", "released_at": "2025-01-24",
             "highres_image": true,
             "card_faces": [
               {"name": "Delver of Secrets", "mana_cost": "{U}", "type_line": "Creature — Human Wizard",
                "colors": ["U"], "artist": "Nils Hamm",
                "image_uris": {
                  "small": "https://cards.scryfall.io/small/front/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173",
                  "normal": "https://cards.scryfall.io/normal/front/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173",
                  "large": "https://cards.scryfall.io/large/front/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173",
                  "art_crop": "https://cards.scryfall.io/art_crop/front/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173"}},
               {"name": "Insectile Aberration", "mana_cost": "", "type_line": "Creature — Human Insect",
                "colors": ["U"], "artist": "Nils Hamm",
                "image_uris": {
                  "small": "https://cards.scryfall.io/small/back/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173",
                  "normal": "https://cards.scryfall.io/normal/back/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173",
                  "large": "https://cards.scryfall.io/large/back/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173",
                  "art_crop": "https://cards.scryfall.io/art_crop/back/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173"}}]}
            """;

    @Test
    void aTwoFacedPrintingTakesItsFrontFacesImagesAsItsImage() {
        ArtPropertyEntity art = imported(DELVER);

        assertThat(art.getImageUris()).containsEntry("normal",
                "https://cards.scryfall.io/normal/front/6/9/6904ea20-e504-47da-95a0-08739fdde260.jpg?1783908173");
        assertThat(art.getImageUris()).containsKeys("small", "large", "art_crop");
    }

    @Test
    void aTwoFacedPrintingKeepsEachFacesImagesInFaceOrder() {
        ArtPropertyEntity art = imported(DELVER);

        assertThat(art.getFaceImageUris()).hasSize(2);
        assertThat(art.getFaceImageUris().get(0).get("normal")).contains("/front/");
        assertThat(art.getFaceImageUris().get(1).get("normal")).contains("/back/");
    }

    @Test
    void aSplitCardWithOneImageKeepsItAndHasNoFaceImages() {
        // Fire // Ice: two faces, one piece of card art, so the images are at the top and not on the faces.
        ArtPropertyEntity art = imported("""
                {"id": "s-fire-ice", "oracle_id": "o-fire-ice", "name": "Fire // Ice", "layout": "split", "set_id": "set-1",
                 "image_uris": {"normal": "https://cards.test/normal/fire-ice.jpg"},
                 "card_faces": [{"name": "Fire", "mana_cost": "{1}{R}"}, {"name": "Ice", "mana_cost": "{1}{U}"}]}
                """);

        assertThat(art.getImageUris()).containsExactlyEntriesOf(Map.of("normal", "https://cards.test/normal/fire-ice.jpg"));
        assertThat(art.getFaceImageUris()).isNull();
    }

    @Test
    void aOneFacedCardIsImportedExactlyAsBefore() {
        ArtPropertyEntity art = imported("""
                {"id": "s-bolt", "oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal", "set_id": "set-1",
                 "image_uris": {"normal": "https://cards.test/normal/bolt.jpg", "small": "https://cards.test/small/bolt.jpg"}}
                """);

        assertThat(art.getImageUris()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "normal", "https://cards.test/normal/bolt.jpg", "small", "https://cards.test/small/bolt.jpg"));
        assertThat(art.getFaceImageUris()).isNull();
    }
}
