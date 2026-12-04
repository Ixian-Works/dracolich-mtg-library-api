package dm.dracolich.mtgLibrary.web.controller;

import dm.dracolich.forge.controller.ControllerAdvice;
import dm.dracolich.mtgLibrary.dto.PrintingDto;
import dm.dracolich.mtgLibrary.web.service.PrintingService;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The two printing routes and what they pass on (Ixian-Works/dracolich-mtg-library-api#12). */
class PrintingControllerTest {

    private final PrintingService service = mock(PrintingService.class);
    private final WebTestClient client = WebTestClient.bindToController(new PrintingController(service))
            .controllerAdvice(new ControllerAdvice())
            .build();

    @Test
    void aCardsPrintingsArePagedAsAskedAndDefaultToTheFirstTwenty() {
        when(service.fetchPrintingsOfCard("card-1", 0, 20)).thenReturn(Mono.just(new PageImpl<>(
                List.of(PrintingDto.builder().id("p-1").build()), PageRequest.of(0, 20), 1)));
        when(service.fetchPrintingsOfCard("card-1", 2, 5)).thenReturn(Mono.just(new PageImpl<>(List.of(), PageRequest.of(2, 5), 1)));

        client.get().uri("/cards/card-1/printings").exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.content[0].id").isEqualTo("p-1");
        client.get().uri("/cards/card-1/printings?page=2&size=5").exchange().expectStatus().isOk();

        verify(service).fetchPrintingsOfCard("card-1", 0, 20);
        verify(service).fetchPrintingsOfCard("card-1", 2, 5);
    }

    @Test
    void onePrintingIsAskedForByScryfallsId() {
        when(service.fetchPrinting("e3285e6b-3e79-4d7c-bf96-d920f973b122"))
                .thenReturn(Mono.just(PrintingDto.builder().id("e3285e6b-3e79-4d7c-bf96-d920f973b122").collectorNumber("146").build()));

        client.get().uri("/printings/e3285e6b-3e79-4d7c-bf96-d920f973b122").exchange()
                .expectStatus().isOk()
                .expectBody()
                .jsonPath("$.id").isEqualTo("e3285e6b-3e79-4d7c-bf96-d920f973b122")
                .jsonPath("$.collector_number").isEqualTo("146");
    }

    @Test
    void aPageThatIsNotANumberIs400WithDmd043() {
        client.get().uri("/cards/card-1/printings?page=first").exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD043");

        verifyNoInteractions(service);
    }
}
