package dm.dracolich.mtgLibrary.web.controller;

import dm.dracolich.forge.controller.ControllerAdvice;
import dm.dracolich.forge.response.DmdResponse;
import dm.dracolich.mtgLibrary.web.service.CardService;
import org.junit.jupiter.api.Test;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

/** Since forge 8.1.3 a request Spring rejects keeps its own status and DMD043, instead of a 500. */
class BadRequestTest {

    private final CardService service = mock(CardService.class);
    private final WebTestClient client = WebTestClient.bindToController(new CardController(service))
            .controllerAdvice(new ControllerAdvice())
            .build();

    @Test
    void aMalformedSearchBodyIs400WithDmd043() {
        client.post().uri("/cards/search")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ this is not json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD043");

        verifyNoInteractions(service);
    }

    @Test
    void aPageThatIsNotANumberIs400WithDmd043() {
        client.post().uri("/cards/search?page=first")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD043");
    }

    /** An unknown match mode is refused like an unknown colour mode, the library's code for a bad search value. */
    @Test
    void anUnknownTypeOrSubtypeMatchIs400WithDmd043AsForColours() {
        for (String body : new String[] {
                "{\"types\": [\"CREATURE\"], \"types_match\": \"SOME\"}",
                "{\"subtypes\": [\"creature-elf\"], \"subtypes_match\": \"SOME\"}",
                "{\"colors\": [\"G\"], \"colors_match\": \"SOME\"}"}) {
            client.post().uri("/cards/search")
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .exchange()
                    .expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD043");
        }

        verifyNoInteractions(service);
    }

    /**
     * What a caller of this service reads back. Up to forge 8.1.3 a failure read back from JSON said it had
     * succeeded, because the envelope's {@code payload} setter also set {@code success}.
     */
    @Test
    void aFailureReadBackFromJsonIsStillAFailure() {
        DmdResponse<Object> envelope = client.post().uri("/cards/search")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{ this is not json")
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody(new ParameterizedTypeReference<DmdResponse<Object>>() { })
                .returnResult().getResponseBody();

        assertThat(envelope.getSuccess()).isFalse();
        assertThat(envelope.getErrors()).extracting(e -> e.getError()).containsExactly("DMD043");
    }
}
