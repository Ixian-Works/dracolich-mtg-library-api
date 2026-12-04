package dm.dracolich.mtgLibrary.web.service;

import dm.dracolich.mtgLibrary.dto.PrintingDto;
import org.springframework.data.domain.Page;
import reactor.core.publisher.Mono;

/** A card's printings, and one printing by Scryfall's id for it. */
public interface PrintingService {
    Mono<Page<PrintingDto>> fetchPrintingsOfCard(String cardId, int page, int size);

    Mono<PrintingDto> fetchPrinting(String id);
}
