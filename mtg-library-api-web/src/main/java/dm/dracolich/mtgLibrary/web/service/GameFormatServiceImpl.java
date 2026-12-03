package dm.dracolich.mtgLibrary.web.service;

import dm.dracolich.mtgLibrary.dto.GameFormatDto;
import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.web.entity.CardEntity;
import dm.dracolich.mtgLibrary.web.entity.GameFormatEntity;
import dm.dracolich.mtgLibrary.web.mapper.GameFormatMapper;
import dm.dracolich.mtgLibrary.web.repository.GameFormatRepository;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class GameFormatServiceImpl implements GameFormatService {

    /**
     * A format no card has a legality in costs a look at every card, and anyone may ask for the
     * formats. So the answer is kept this long, and an import shows within it.
     */
    static final Duration KEPT = Duration.ofMinutes(1);

    private final GameFormatRepository repository;
    private final GameFormatMapper mapper;
    private final Mono<Set<String>> codesWithLegality;

    public GameFormatServiceImpl(GameFormatRepository repository, GameFormatMapper mapper, ReactiveMongoTemplate template) {
        this.repository = repository;
        this.mapper = mapper;
        // A failure is not kept: the next request asks again.
        this.codesWithLegality = Flux.fromArray(Format.values())
                .map(Format::name)
                // Not filterWhen, which asks for every format before it passes on an error: with the
                // database unreachable that is one timeout after another.
                .concatMap(code -> template
                        .exists(Query.query(Criteria.where("legalities." + code).exists(true)), CardEntity.class)
                        .filter(Boolean::booleanValue)
                        .map(known -> code))
                .collect(Collectors.toUnmodifiableSet())
                .cache(codes -> KEPT, error -> Duration.ZERO, () -> Duration.ZERO);
    }

    @Override
    public Flux<GameFormatDto> fetchAllFormats() {
        return codesWithLegality.flatMapMany(codes -> repository.findAll().map(format -> toDto(format, codes)));
    }

    @Override
    public Mono<GameFormatDto> fetchFormatByCode(String code) {
        return repository.findByCode(code)
                .flatMap(format -> codesWithLegality.map(codes -> toDto(format, codes)));
    }

    private GameFormatDto toDto(GameFormatEntity format, Set<String> codesWithLegality) {
        GameFormatDto dto = mapper.entityToDto(format);
        dto.setLegalityKnown(codesWithLegality.contains(format.getCode()));
        return dto;
    }
}
