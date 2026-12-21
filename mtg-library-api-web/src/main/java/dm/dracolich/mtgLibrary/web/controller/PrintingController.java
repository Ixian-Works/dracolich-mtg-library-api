package dm.dracolich.mtgLibrary.web.controller;

import dm.dracolich.mtgLibrary.dto.PrintingDto;
import dm.dracolich.mtgLibrary.web.helpers.PageBounds;
import dm.dracolich.mtgLibrary.web.service.PrintingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@RestController
@Tag(name = "Printings")
@RequiredArgsConstructor
public class PrintingController {
    private final PrintingService service;

    @Operation(summary = "A card's printings",
            description = "Every printing of the card, in English or in its printed language where there is no English one, "
                    + "newest first: by release date, then set code, then collector number.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "A page of printings",
                    content = @Content(schema = @Schema(implementation = PrintingDto.class))),
            @ApiResponse(responseCode = "400", description = "A page or size out of range (DMD046)"),
            @ApiResponse(responseCode = "404", description = "No card with this id (DMD021)")
    })
    @GetMapping(path = "/cards/{id}/printings", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<Page<PrintingDto>> fetchPrintingsOfCard(@PathVariable String id,
                                                        @RequestParam(defaultValue = PageBounds.DEFAULT_PAGE) int page,
                                                        @RequestParam(defaultValue = PageBounds.DEFAULT_SIZE) int size) {
        return service.fetchPrintingsOfCard(id, page, size);
    }

    @Operation(summary = "One printing",
            description = "A printing by Scryfall's id for it, which stays the same from one import to the next.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "The printing",
                    content = @Content(schema = @Schema(implementation = PrintingDto.class))),
            @ApiResponse(responseCode = "404", description = "No printing with this id (DMD021)")
    })
    @GetMapping(path = "/printings/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<PrintingDto> fetchPrinting(@PathVariable String id) {
        return service.fetchPrinting(id);
    }
}
