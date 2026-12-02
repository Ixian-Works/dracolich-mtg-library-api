package dm.dracolich.mtgLibrary.web.service;

import dm.dracolich.mtgLibrary.dto.GameFormatDto;
import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.dto.enums.Legality;
import dm.dracolich.mtgLibrary.web.entity.CardEntity;
import dm.dracolich.mtgLibrary.web.entity.GameFormatEntity;
import dm.dracolich.mtgLibrary.web.mapper.GameFormatMapper;
import dm.dracolich.mtgLibrary.web.repository.CardRepository;
import dm.dracolich.mtgLibrary.web.repository.GameFormatRepository;
import dm.dracolich.mtgLibrary.web.support.EmbeddedMongo;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.scheduler.VirtualTimeScheduler;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Whether a format has legality data, from the cards a real database holds. */
class GameFormatLegalityTest {

    private static final Duration WAIT = Duration.ofSeconds(30);

    private AnnotationConfigApplicationContext context;

    @BeforeEach
    void twoFormats() {
        context = EmbeddedMongo.freshContext();
        context.getBean(GameFormatRepository.class).saveAll(Flux.just("MODERN", "EXPLORER", "STANDARD_BRAWL")
                .map(code -> GameFormatEntity.builder().code(code).build())).then().block(WAIT);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private GameFormatServiceImpl service() {
        return new GameFormatServiceImpl(context.getBean(GameFormatRepository.class),
                context.getBean(GameFormatMapper.class), context.getBean(ReactiveMongoTemplate.class));
    }

    private void save(String oracleId, Map<Format, Legality> legalities) {
        context.getBean(CardRepository.class)
                .save(CardEntity.builder().oracleId(oracleId).legalities(legalities).build()).block(WAIT);
    }

    private static Map<String, Boolean> known(GameFormatServiceImpl service) {
        return service.fetchAllFormats().collectMap(GameFormatDto::getCode, GameFormatDto::getLegalityKnown).block(WAIT);
    }

    @Test
    void aFormatWithDataOnOneCardSaysSoAndOneWithNoneSaysSo() {
        save("o-none", Map.of());
        save("o-bolt", Map.of(Format.MODERN, Legality.LEGAL, Format.STANDARD_BRAWL, Legality.NOT_LEGAL));

        assertThat(known(service())).isEqualTo(Map.of("MODERN", true, "STANDARD_BRAWL", true, "EXPLORER", false));
        assertThat(service().fetchFormatByCode("MODERN").block(WAIT).getLegalityKnown()).isTrue();
        assertThat(service().fetchFormatByCode("EXPLORER").block(WAIT).getLegalityKnown()).isFalse();
        assertThat(service().fetchFormatByCode("NOT_A_FORMAT").blockOptional(WAIT)).isEmpty();
    }

    @Test
    void withNoCardsNoFormatHasAny() {
        assertThat(known(service())).containsOnlyKeys("MODERN", "EXPLORER", "STANDARD_BRAWL").doesNotContainValue(true);
    }

    @Test
    void anImportShowsOnceTheAnswerIsNoLongerKept() {
        VirtualTimeScheduler time = VirtualTimeScheduler.getOrSet();
        try {
            GameFormatServiceImpl service = service();
            assertThat(known(service)).containsEntry("MODERN", false);

            save("o-bolt", Map.of(Format.MODERN, Legality.LEGAL));
            assertThat(known(service)).as("kept, so no look at every card again").containsEntry("MODERN", false);

            time.advanceTimeBy(GameFormatServiceImpl.KEPT);
            assertThat(known(service)).containsEntry("MODERN", true);
        } finally {
            VirtualTimeScheduler.reset();
        }
    }

    @Test
    void aFailureIsPassedOnAtTheFirstFormatAndNotKept() {
        ReactiveMongoTemplate template = mock(ReactiveMongoTemplate.class);
        when(template.exists(any(Query.class), eq(CardEntity.class)))
                .thenReturn(Mono.error(new DataAccessResourceFailureException("unreachable")));
        GameFormatServiceImpl service = new GameFormatServiceImpl(context.getBean(GameFormatRepository.class),
                context.getBean(GameFormatMapper.class), template);

        assertThatThrownBy(() -> service.fetchAllFormats().blockLast(WAIT))
                .isInstanceOf(DataAccessResourceFailureException.class);
        verify(template, times(1)).exists(any(Query.class), eq(CardEntity.class));

        when(template.exists(any(Query.class), eq(CardEntity.class))).thenReturn(Mono.just(true));
        assertThat(known(service)).doesNotContainValue(false);
    }
}
