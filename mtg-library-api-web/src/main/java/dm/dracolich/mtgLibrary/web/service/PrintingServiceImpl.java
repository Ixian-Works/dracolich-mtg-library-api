package dm.dracolich.mtgLibrary.web.service;

import dm.dracolich.mtgLibrary.dto.PrintingDto;
import dm.dracolich.mtgLibrary.web.entity.ArtPropertyEntity;
import dm.dracolich.mtgLibrary.web.entity.CollectionSetEntity;
import dm.dracolich.mtgLibrary.web.helpers.PageBounds;
import dm.dracolich.mtgLibrary.web.repository.ArtPropertyRepository;
import dm.dracolich.mtgLibrary.web.repository.CardRepository;
import dm.dracolich.mtgLibrary.web.repository.CollectionSetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Objects;

import static dm.dracolich.mtgLibrary.web.helpers.ErrorUtil.notFound;

@Service
@RequiredArgsConstructor
public class PrintingServiceImpl implements PrintingService {

    /** Newest first; within a day, by set, then in collector order, then a fixed tiebreak. */
    static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("releaseDate"), Sort.Order.asc("setCode"),
            Sort.Order.asc("collectorOrder"), Sort.Order.asc("collectorNumber"), Sort.Order.asc("id"));

    private final CardRepository cards;
    private final ArtPropertyRepository printings;
    private final CollectionSetRepository sets;

    @Override
    public Mono<Page<PrintingDto>> fetchPrintingsOfCard(String cardId, int page, int size) {
        PageBounds.check(page, size);
        Pageable pageable = PageRequest.of(page, size, NEWEST_FIRST);
        return cards.existsById(cardId)
                .flatMap(exists -> exists ? Mono.just(cardId) : Mono.error(notFound("printings", "card", cardId)))
                .flatMap(id -> Mono.zip(printings.findByCardId(id, pageable).collectList(), printings.countByCardId(id)))
                .flatMap(found -> withSets(found.getT1())
                        .map(content -> (Page<PrintingDto>) new PageImpl<>(content, pageable, found.getT2())));
    }

    @Override
    public Mono<PrintingDto> fetchPrinting(String id) {
        return printings.findByScryfallId(id)
                .switchIfEmpty(Mono.error(notFound("printing", "id", id)))
                .flatMap(printing -> withSets(List.of(printing)))
                .map(List::getFirst);
    }

    /** The printings as DTOs, with their sets from one query. */
    private Mono<List<PrintingDto>> withSets(List<ArtPropertyEntity> found) {
        List<String> setIds = found.stream().map(ArtPropertyEntity::getSetId).filter(Objects::nonNull).distinct().toList();
        Mono<Map<String, CollectionSetEntity>> byId = setIds.isEmpty() ? Mono.just(Map.of())
                : sets.findAllById(setIds).collectMap(CollectionSetEntity::getId);
        return byId.map(setsById -> found.stream().map(p -> toDto(p, setsById.get(p.getSetId()))).toList());
    }

    static PrintingDto toDto(ArtPropertyEntity printing, CollectionSetEntity set) {
        String code = set != null && set.getCode() != null ? set.getCode() : printing.getSetCode();
        return PrintingDto.builder()
                .id(printing.getScryfallId())
                .cardId(printing.getCardId())
                .set(PrintingDto.PrintingSetDto.builder()
                        .code(code)
                        .name(set != null ? set.getName() : null)
                        .iconSvgUri(set != null ? set.getIconSvgUri() : null)
                        .build())
                .collectorNumber(printing.getCollectorNumber())
                .releaseDate(printing.getReleaseDate())
                .rarity(printing.getRarity())
                .lang(printing.getLang())
                .artist(printing.getArtist())
                .faceArtists(printing.getFaceArtists())
                .imageUris(printing.getImageUris())
                .faceImageUris(printing.getFaceImageUris())
                .prices(printing.getPrices())
                .finishes(printing.getFinishes())
                .frameEffects(printing.getFrameEffects())
                .promoTypes(printing.getPromoTypes())
                .fullArt(printing.getFullArt())
                .textless(printing.getTextless())
                .digitalOnly(printing.getDigitalOnly())
                .build();
    }
}
