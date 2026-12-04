package dm.dracolich.mtgLibrary.web.repository.custom;

import dm.dracolich.mtgLibrary.dto.enums.CardType;
import dm.dracolich.mtgLibrary.dto.enums.TypeMatch;
import dm.dracolich.mtgLibrary.dto.records.CardSearchRecord;
import dm.dracolich.mtgLibrary.web.entity.CardEntity;
import dm.dracolich.mtgLibrary.web.entity.CardFaceEntity;
import dm.dracolich.mtgLibrary.web.repository.CardRepository;
import dm.dracolich.mtgLibrary.web.support.EmbeddedMongo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import static dm.dracolich.mtgLibrary.dto.enums.CardType.ARTIFACT;
import static dm.dracolich.mtgLibrary.dto.enums.CardType.CREATURE;
import static dm.dracolich.mtgLibrary.dto.enums.CardType.INSTANT;
import static dm.dracolich.mtgLibrary.dto.enums.CardType.PLANESWALKER;
import static dm.dracolich.mtgLibrary.dto.enums.CardType.SORCERY;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * The match modes of the type and subtype filters (Ixian-Works/dracolich-mtg-library-api#42), against
 * a real MongoDB, with types and subtypes stored as the import stores them.
 */
class TypeMatchSearchTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    private AnnotationConfigApplicationContext context;
    private CardRepository cards;

    @BeforeEach
    void setUp() {
        context = EmbeddedMongo.freshContext();
        cards = context.getBean(CardRepository.class);
        save("Goblin Guide", face(Set.of(CREATURE), "creature-goblin", "creature-scout"), null);
        save("Llanowar Elves", face(Set.of(CREATURE), "creature-elf", "creature-druid"), null);
        save("Lightning Bolt", face(Set.of(INSTANT)), null);
        save("Ornithopter", face(Set.of(ARTIFACT, CREATURE), "creature-thopter"), null);
        save("Sol Ring", face(Set.of(ARTIFACT)), null);
        // An adventurer: a creature on its default face, a sorcery on its other.
        save("Beanstalk Giant // Fertile Footsteps",
                face(Set.of(CREATURE), "creature-giant"), face(Set.of(SORCERY), "spell-adventure"));
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private static CardFaceEntity face(Set<CardType> types, String... subtypes) {
        return CardFaceEntity.builder().types(types).subtypes(Set.of(subtypes)).build();
    }

    private void save(String name, CardFaceEntity defaultFace, CardFaceEntity flippedFace) {
        CardEntity card = CardEntity.builder()
                .oracleId("o-" + name)
                .name(name)
                .defaultFace(defaultFace)
                .flippedFace(flippedFace)
                .build();
        card.setNameKeys(Set.of(name.toLowerCase(Locale.ROOT)));
        cards.save(card).block(WAIT);
    }

    private List<String> names(CardSearchRecord search) {
        return cards.findByFilters(null, search, List.of("name"), 0, 50).block(WAIT).getContent().stream()
                .map(CardEntity::getName).toList();
    }

    private static CardSearchRecord types(TypeMatch match, CardType... types) {
        return new CardSearchRecord(null, null, null, Set.of(types), null, null, null, null, null, null, null,
                null, null, null, null, match, null);
    }

    private static CardSearchRecord subtypes(TypeMatch match, String... subtypes) {
        return new CardSearchRecord(null, null, null, null, Set.of(subtypes), null, null, null, null, null, null,
                null, null, null, null, null, match);
    }

    @Nested
    class Types {

        @Test
        void anyFindsTheCardsWithEitherType() {
            assertThat(names(types(TypeMatch.ANY, CREATURE, INSTANT))).containsExactly(
                    "Beanstalk Giant // Fertile Footsteps", "Goblin Guide", "Lightning Bolt", "Llanowar Elves", "Ornithopter");
        }

        @Test
        void allOrNoModeFindsWhatItAlwaysHas() {
            // No card here is both a creature and an instant on one face.
            assertThat(names(types(TypeMatch.ALL, CREATURE, INSTANT))).isEmpty();
            assertThat(names(types(null, CREATURE, INSTANT))).isEmpty();
            assertThat(names(types(TypeMatch.ALL, ARTIFACT, CREATURE))).containsExactly("Ornithopter");
            assertThat(names(types(null, ARTIFACT, CREATURE))).containsExactly("Ornithopter");
        }

        @Test
        void anyFindsATwoFacedCardByATypeOnItsOtherFace() {
            assertThat(names(types(TypeMatch.ANY, SORCERY, PLANESWALKER)))
                    .containsExactly("Beanstalk Giant // Fertile Footsteps");
        }

        @Test
        void aRecordBuiltBeforeTheModesSearchesAsAll() {
            CardSearchRecord before = new CardSearchRecord(null, null, null, Set.of(ARTIFACT, CREATURE), null, null,
                    null, null, null, null, null, null, null, null, null);

            assertThat(before.typesMatch()).isNull();
            assertThat(names(before)).containsExactly("Ornithopter");
        }
    }

    @Nested
    class Subtypes {

        @Test
        void anyFindsTheCardsWithEitherSubtype() {
            assertThat(names(subtypes(TypeMatch.ANY, "creature-goblin", "creature-elf")))
                    .containsExactly("Goblin Guide", "Llanowar Elves");
        }

        @Test
        void allOrNoModeFindsWhatItAlwaysHas() {
            assertThat(names(subtypes(TypeMatch.ALL, "creature-goblin", "creature-elf"))).isEmpty();
            assertThat(names(subtypes(null, "creature-goblin", "creature-elf"))).isEmpty();
            assertThat(names(subtypes(TypeMatch.ALL, "creature-elf", "creature-druid"))).containsExactly("Llanowar Elves");
            assertThat(names(subtypes(null, "creature-elf", "creature-druid"))).containsExactly("Llanowar Elves");
        }

        @Test
        void anyFindsATwoFacedCardByASubtypeOnItsOtherFace() {
            assertThat(names(subtypes(TypeMatch.ANY, "spell-adventure", "creature-thopter")))
                    .containsExactly("Beanstalk Giant // Fertile Footsteps", "Ornithopter");
        }
    }

    @Test
    void eachModeIsIndependentOfTheOther() {
        // Any creature or instant, and a goblin or an elf: the two filters still both apply.
        CardSearchRecord both = new CardSearchRecord(null, null, null, Set.of(CREATURE, INSTANT),
                Set.of("creature-goblin", "creature-elf"), null, null, null, null, null, null,
                null, null, null, null, TypeMatch.ANY, TypeMatch.ANY);

        assertThat(names(both)).containsExactly("Goblin Guide", "Llanowar Elves");
    }
}
