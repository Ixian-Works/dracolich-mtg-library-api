package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.dto.CardDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import dm.dracolich.mtgLibrary.web.entity.CardEntity;
import dm.dracolich.mtgLibrary.web.mapper.CardFaceMapper;
import dm.dracolich.mtgLibrary.web.mapper.CardMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mapstruct.factory.Mappers;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mock;

class CopyLimitTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @ParameterizedTest
    @ValueSource(strings = {
            "Relentless Rats gets +1/+1 for each other creature on the battlefield named Relentless Rats.\nA deck can have any number of cards named Relentless Rats.",
            "{T}: Target player mills a card.\nTap four untapped Advisors you control: Target player mills twelve cards.\nA deck can have any number of cards named Persistent Petitioners.",
            "Dragon's Approach deals 3 damage to each opponent. You may exile Dragon's Approach and four cards named Dragon's Approach from your graveyard.\nA deck can have any number of cards named Dragon's Approach."})
    void anyNumber(String text) {
        assertThat(CopyLimit.of(text)).isEqualTo(new CopyLimit(true, null));
    }

    @Test
    void aNumberOfItsOwn() {
        assertThat(CopyLimit.of("Seven Dwarves gets +1/+1 for each other creature named Seven Dwarves you control.\nA deck can have up to seven cards named Seven Dwarves."))
                .isEqualTo(new CopyLimit(null, 7));
        assertThat(CopyLimit.of("A deck can have up to nine cards named Nazgûl.")).isEqualTo(new CopyLimit(null, 9));
        assertThat(CopyLimit.of("A deck can have up to 12 cards named X.")).isEqualTo(new CopyLimit(null, 12));
    }

    @Test
    void anOrdinaryCardABasicLandAndAnUnknownWordingSayNothing() {
        assertThat(CopyLimit.of("Lightning Bolt deals 3 damage to any target.")).isEqualTo(CopyLimit.NONE);
        assertThat(CopyLimit.of("({T}: Add {R}.)")).isEqualTo(CopyLimit.NONE);
        assertThat(CopyLimit.of(null, null)).isEqualTo(CopyLimit.NONE);
        assertThat(CopyLimit.of("A deck can have up to umpteen cards named X.")).isEqualTo(CopyLimit.NONE);
    }

    @Test
    void theImportStoresItAndTheCardReturnedCarriesIt() {
        assertThat(imported("Seven Dwarves", "A deck can have up to seven cards named Seven Dwarves.").getMaxInDeck()).isEqualTo(7);
        CardEntity rats = imported("Relentless Rats", "A deck can have any number of cards named Relentless Rats.");
        CardMapper mapper = Mappers.getMapper(CardMapper.class);
        ReflectionTestUtils.setField(mapper, "cardFaceMapper", mock(CardFaceMapper.class)); // Spring injects it
        CardDto dto = mapper.entityToDto(CardEntity.builder()
                .anyNumberInDeck(rats.getAnyNumberInDeck()).maxInDeck(7).build());

        Map<?, ?> wire = json.convertValue(dto, Map.class);
        assertThat(wire.get("any_number_in_deck")).isEqualTo(true);
        assertThat(wire.get("max_in_deck")).isEqualTo(7);
    }

    @Test
    void theImportReadsTheSecondFaceToo() {
        ScryfallCardDto card = json.readValue(json.writeValueAsString(Map.of("oracle_id", "o", "name", "Front // Back",
                "layout", "transform", "card_faces", List.of(
                        Map.of("name", "Front", "type_line", "Creature", "oracle_text", "Flying"),
                        Map.of("name", "Back", "type_line", "Creature",
                                "oracle_text", "A deck can have up to nine cards named Back.")))), ScryfallCardDto.class);

        assertThat(mock(ScryfallSeeder.class, CALLS_REAL_METHODS).mapCard(card).getMaxInDeck()).isEqualTo(9);
    }

    private CardEntity imported(String name, String text) {
        ScryfallCardDto card = json.readValue(json.writeValueAsString(Map.of("oracle_id", "o", "name", name,
                "layout", "normal", "type_line", "Creature", "oracle_text", text)), ScryfallCardDto.class);
        // mapCard touches none of the seeder's collaborators.
        return mock(ScryfallSeeder.class, CALLS_REAL_METHODS).mapCard(card);
    }
}
