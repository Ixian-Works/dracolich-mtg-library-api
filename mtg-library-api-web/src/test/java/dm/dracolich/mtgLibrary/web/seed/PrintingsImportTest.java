package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.forge.exception.ResponseException;
import dm.dracolich.mtgLibrary.dto.CardDto;
import dm.dracolich.mtgLibrary.dto.PrintingDto;
import dm.dracolich.mtgLibrary.integration.client.ScryfallClient;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallBulkDataDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallListDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallSetDto;
import dm.dracolich.mtgLibrary.web.config.MongoIndexes;
import dm.dracolich.mtgLibrary.web.entity.CardEntity;
import dm.dracolich.mtgLibrary.web.mapper.ArtPropertyMapper;
import dm.dracolich.mtgLibrary.web.mapper.CardMapper;
import dm.dracolich.mtgLibrary.web.repository.*;
import dm.dracolich.mtgLibrary.web.service.CardServiceImpl;
import dm.dracolich.mtgLibrary.web.service.PrintingServiceImpl;
import dm.dracolich.mtgLibrary.web.support.EmbeddedMongo;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.domain.Page;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Every printing of a card from Scryfall's default_cards, joined to the cards of oracle_cards, and
 * each card's default printing kept from one import to the next
 * (Ixian-Works/dracolich-mtg-library-api#12). Runs the seeder's real sync against a real MongoDB,
 * with Scryfall's files given in memory.
 */
class PrintingsImportTest {

    private static final Duration WAIT = Duration.ofSeconds(30);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private AnnotationConfigApplicationContext context;
    private ReactiveMongoTemplate template;
    private ScryfallSeeder seeder;
    private PrintingServiceImpl printings;
    private CardServiceImpl cards;

    /** What the fake Scryfall serves; tests change them between imports. */
    private final List<ScryfallCardDto> oracleCards = new ArrayList<>();
    private final List<ScryfallCardDto> defaultCards = new ArrayList<>();

    @BeforeEach
    void setUp() {
        context = EmbeddedMongo.freshContext();
        template = context.getBean(ReactiveMongoTemplate.class);
        context.getBean(MongoIndexes.class).ensureAll().block(WAIT);

        ScryfallClient scryfall = mock(ScryfallClient.class);
        when(scryfall.getSets()).thenReturn(Mono.just(new ScryfallListDto<>("list", false, null, null, List.of(
                set("s-m10", "m10", "Magic 2010", "2009-07-17"),
                set("s-2x2", "2x2", "Double Masters 2022", "2022-07-08"),
                set("s-sld", "sld", "Secret Lair Drop", "2024-03-01")))));
        when(scryfall.getSymbology()).thenReturn(Mono.just(new ScryfallListDto<>("list", false, null, null, List.of())));
        when(scryfall.getBulkDataList()).thenReturn(Mono.just(new ScryfallListDto<>("list", false, null, null, List.of(
                bulk("oracle_cards", "https://example.test/oracle"),
                bulk("default_cards", "https://example.test/default"),
                bulk("rulings", "https://example.test/rulings")))));
        when(scryfall.streamBulkCards(eq("https://example.test/oracle"))).thenAnswer(i -> Flux.fromIterable(List.copyOf(oracleCards)));
        when(scryfall.streamBulkCards(eq("https://example.test/default"))).thenAnswer(i -> Flux.fromIterable(List.copyOf(defaultCards)));
        when(scryfall.streamBulkRulings(anyString())).thenReturn(Flux.empty());

        seeder = new ScryfallSeeder(scryfall, template,
                context.getBean(CollectionSetRepository.class), context.getBean(SymbolRepository.class),
                context.getBean(CardRepository.class), context.getBean(ArtPropertyRepository.class),
                context.getBean(RulingRepository.class), context.getBean(CardLayoutRepository.class),
                context.getBean(FrameEffectRepository.class), context.getBean(SubtypeRepository.class));
        printings = new PrintingServiceImpl(context.getBean(CardRepository.class),
                context.getBean(ArtPropertyRepository.class), context.getBean(CollectionSetRepository.class));
        cards = new CardServiceImpl(context.getBean(CardRepository.class), context.getBean(ArtPropertyRepository.class),
                context.getBean(CardMapper.class), context.getBean(ArtPropertyMapper.class));

        // Lightning Bolt in three sets; oracle_cards names the 2X2 printing.
        oracleCards.add(bolt("p-2x2", "s-2x2", "2x2", "117", "2022-07-08"));
        defaultCards.addAll(List.of(
                bolt("p-m10", "s-m10", "m10", "146", "2009-07-17"),
                bolt("p-2x2", "s-2x2", "2x2", "117", "2022-07-08"),
                bolt("p-sld", "s-sld", "sld", "1694", "2024-03-01")));
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private static ScryfallBulkDataDto bulk(String type, String uri) {
        return new ScryfallBulkDataDto("b-" + type, type, type, null, uri, "2026-12-04T10:00:00+00:00", 1L, "application/json", "gzip");
    }

    private static ScryfallSetDto set(String id, String code, String name, String released) {
        return new ScryfallSetDto(id, code, name, "expansion", released, null, null, null, 300, false, false, false,
                "https://svgs.example.test/" + code + ".svg");
    }

    /** The M10 printing is the cheapest, so a default that isn't read would show it. */
    private static final java.util.Map<String, String> PRICES = java.util.Map.of("p-m10", "0.50", "p-2x2", "2.00", "p-sld", "9.00");

    private static ScryfallCardDto bolt(String printingId, String setId, String setCode, String number, String released) {
        return JSON.readValue("""
                {"id": "%s", "oracle_id": "o-bolt", "name": "Lightning Bolt", "layout": "normal",
                 "type_line": "Instant", "oracle_text": "Lightning Bolt deals 3 damage to any target.",
                 "mana_cost": "{R}", "cmc": 1.0, "colors": ["R"], "color_identity": ["R"],
                 "set_id": "%s", "set": "%s", "collector_number": "%s", "released_at": "%s",
                 "rarity": "common", "lang": "en", "artist": "Christopher Moeller",
                 "image_uris": {"normal": "https://cards.example.test/%1$s.jpg"}, "prices": {"usd": "%6$s"}}
                """.formatted(printingId, setId, setCode, number, released, PRICES.getOrDefault(printingId, "1.00")),
                ScryfallCardDto.class);
    }

    private void runImport() {
        seeder.sync().block(WAIT);
    }

    private CardEntity storedBolt() {
        return template.findOne(Query.query(Criteria.where("oracle_id").is("o-bolt")), CardEntity.class).block(WAIT);
    }

    private Page<PrintingDto> printingsOfBolt(int page, int size) {
        return printings.fetchPrintingsOfCard(storedBolt().getId(), page, size).block(WAIT);
    }

    @Test
    void lightningBoltHasEveryPrintingNewestFirst() {
        runImport();

        Page<PrintingDto> page = printingsOfBolt(0, 20);

        assertThat(page.getTotalElements()).isEqualTo(3);
        assertThat(page.getContent()).extracting(PrintingDto::getId).containsExactly("p-sld", "p-2x2", "p-m10");
        PrintingDto sld = page.getContent().getFirst();
        assertThat(sld.getCardId()).isEqualTo(storedBolt().getId());
        assertThat(sld.getSet()).isEqualTo(new PrintingDto.PrintingSetDto("sld", "Secret Lair Drop", "https://svgs.example.test/sld.svg"));
        assertThat(sld.getCollectorNumber()).isEqualTo("1694");
        assertThat(sld.getArtist()).isEqualTo("Christopher Moeller");
        assertThat(sld.getImageUris()).containsEntry("normal", "https://cards.example.test/p-sld.jpg");
        assertThat(sld.getPrices()).containsEntry("usd", 9.0);
    }

    @Test
    void thePrintingsComeAPageAtATime() {
        runImport();

        Page<PrintingDto> second = printingsOfBolt(1, 2);

        assertThat(second.getTotalElements()).isEqualTo(3);
        assertThat(second.getContent()).extracting(PrintingDto::getId).containsExactly("p-m10");
    }

    @Test
    void aPrintingAskedForByItsIdIsTheSameAfterASecondImport() {
        runImport();
        PrintingDto first = printings.fetchPrinting("p-m10").block(WAIT);
        String boltId = storedBolt().getId();

        runImport();

        assertThat(printings.fetchPrinting("p-m10").block(WAIT)).isEqualTo(first);
        assertThat(storedBolt().getId()).isEqualTo(boltId);
        assertThat(template.count(new Query(), "art_properties").block(WAIT)).isEqualTo(3);
    }

    @Test
    void theFirstImportGivesACardThePrintingOracleCardsNames() {
        runImport();

        assertThat(storedBolt().getDefaultPrintingId()).isEqualTo("p-2x2");
    }

    @Test
    void aCardKeepsItsDefaultWhenOracleCardsNamesAnotherPrinting() {
        runImport();

        // The next day's oracle_cards holds the Secret Lair printing instead.
        oracleCards.set(0, bolt("p-sld", "s-sld", "sld", "1694", "2024-03-01"));
        runImport();

        assertThat(storedBolt().getDefaultPrintingId()).isEqualTo("p-2x2");
        assertThat(cards.fetchCardById(storedBolt().getId()).block(WAIT).getDefaultArt().getScryfallId()).isEqualTo("p-2x2");
    }

    @Test
    void aCardWhoseDefaultPrintingIsGoneTakesTheOneOracleCardsNames() {
        runImport();

        oracleCards.set(0, bolt("p-sld", "s-sld", "sld", "1694", "2024-03-01"));
        defaultCards.removeIf(printing -> printing.id().equals("p-2x2"));
        template.remove(Query.query(Criteria.where("scryfall_id").is("p-2x2")), "art_properties").block(WAIT);
        runImport();

        assertThat(storedBolt().getDefaultPrintingId()).isEqualTo("p-sld");
    }

    @Test
    void aPrintingGoneFromScryfallIsKeptButNoLongerADefault() {
        runImport();

        oracleCards.set(0, bolt("p-sld", "s-sld", "sld", "1694", "2024-03-01"));
        defaultCards.removeIf(printing -> printing.id().equals("p-2x2"));
        runImport();

        // Kept, since a deck may show it, but the card's art is a printing Scryfall still has.
        assertThat(printings.fetchPrinting("p-2x2").block(WAIT)).isNotNull();
        assertThat(storedBolt().getDefaultPrintingId()).isEqualTo("p-sld");
    }

    @Test
    void aCardStoredBeforeDefaultPrintingsGetsOneAndKeepsItsId() {
        ObjectId id = new ObjectId();
        template.insert(new Document("_id", id).append("oracle_id", "o-bolt").append("name", "Lightning Bolt"), "cards").block(WAIT);

        runImport();

        assertThat(storedBolt().getId()).isEqualTo(id.toHexString());
        assertThat(storedBolt().getDefaultPrintingId()).isEqualTo("p-2x2");
    }

    @Test
    void eachSearchResultCarriesItsDefaultPrintingOnly() {
        oracleCards.add(card("o-shock", "p-shock", "Shock"));
        defaultCards.add(card("o-shock", "p-shock", "Shock"));
        runImport();

        Page<CardDto> results = cards.searchCard(null, null, null, 0, 20).block(WAIT);

        assertThat(results.getContent()).hasSize(2).allSatisfy(card -> assertThat(card.getDefaultArt()).isNotNull());
        assertThat(results.getContent()).extracting(card -> card.getDefaultArt().getScryfallId())
                .containsExactlyInAnyOrder("p-2x2", "p-shock");
    }

    @Test
    void aReversibleCardsPrintingBelongsToItsFrontFacesCard() {
        defaultCards.add(JSON.readValue("""
                {"id": "p-reversible", "name": "Lightning Bolt // Lightning Bolt", "layout": "reversible_card",
                 "set_id": "s-sld", "set": "sld", "collector_number": "1500", "released_at": "2024-03-01", "lang": "en",
                 "card_faces": [{"name": "Lightning Bolt", "oracle_id": "o-bolt"}, {"name": "Lightning Bolt", "oracle_id": "o-bolt"}]}
                """, ScryfallCardDto.class));

        runImport();

        assertThat(printingsOfBolt(0, 20).getContent()).extracting(PrintingDto::getId).contains("p-reversible");
    }

    @Test
    void aPrintingInASetTheLibraryDoesNotHaveStillNamesItsSet() {
        defaultCards.add(bolt("p-unknown", "s-unknown", "UNK", "7", "2025-01-01"));

        runImport();

        PrintingDto printing = printings.fetchPrinting("p-unknown").block(WAIT);
        assertThat(printing.getSet()).isEqualTo(new PrintingDto.PrintingSetDto("unk", null, null));
    }

    @Test
    void searchAndACardByIdShowTheDefaultPrintingNotTheCheapest() {
        runImport();

        assertThat(cards.fetchCardById(storedBolt().getId()).block(WAIT).getDefaultArt().getScryfallId()).isEqualTo("p-2x2");
        assertThat(cards.searchCard(null, null, null, 0, 20).block(WAIT).getContent().getFirst().getDefaultArt().getScryfallId())
                .isEqualTo("p-2x2");
    }

    @Test
    void anUnknownCardOrPrintingIs404() {
        runImport();

        ResponseException noCard = catchThrowableOfType(ResponseException.class,
                () -> printings.fetchPrintingsOfCard(new ObjectId().toHexString(), 0, 20).block(WAIT));
        ResponseException noPrinting = catchThrowableOfType(ResponseException.class,
                () -> printings.fetchPrinting("p-nowhere").block(WAIT));

        assertThat(noCard.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(noPrinting.getHttpStatus()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test
    void aPageOutOfRangeIs400() {
        ResponseException tooBig = catchThrowableOfType(ResponseException.class,
                () -> printings.fetchPrintingsOfCard("any", 0, 101));

        assertThat(tooBig.getHttpStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private static ScryfallCardDto card(String oracleId, String printingId, String name) {
        return JSON.readValue("""
                {"id": "%s", "oracle_id": "%s", "name": "%s", "layout": "normal", "type_line": "Instant",
                 "set_id": "s-m10", "set": "m10", "collector_number": "1", "released_at": "2009-07-17", "lang": "en"}
                """.formatted(printingId, oracleId, name), ScryfallCardDto.class);
    }
}
