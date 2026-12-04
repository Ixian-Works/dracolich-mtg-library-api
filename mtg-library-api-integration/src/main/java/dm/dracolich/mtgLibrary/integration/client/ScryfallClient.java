package dm.dracolich.mtgLibrary.integration.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallBulkDataDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallListDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallRulingDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallSetDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallSymbolDto;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;

@Component
public class ScryfallClient {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;

    public ScryfallClient(WebClient scryfallWebClient) {
        this.webClient = scryfallWebClient;
        this.objectMapper = new ObjectMapper()
                .configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    // GET /bulk-data — returns available bulk data downloads
    public Mono<ScryfallListDto<ScryfallBulkDataDto>> getBulkDataList() {
        return webClient.get()
                .uri("/bulk-data")
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<>() {});
    }

    // Streams cards one by one from a bulk data file. The whole file is never held in memory.
    public Flux<ScryfallCardDto> streamBulkCards(String downloadUri) {
        return streamBulkData(downloadUri, ScryfallCardDto.class);
    }

    public Flux<ScryfallRulingDto> streamBulkRulings(String downloadUri) {
        return streamBulkData(downloadUri, ScryfallRulingDto.class);
    }

    // GET /sets — returns all sets
    public Mono<ScryfallListDto<ScryfallSetDto>> getSets() {
        return webClient.get()
                .uri("/sets")
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<>() {});
    }

    // GET /symbology — returns all mana symbols
    public Mono<ScryfallListDto<ScryfallSymbolDto>> getSymbology() {
        return webClient.get()
                .uri("/symbology")
                .retrieve()
                .bodyToMono(new ParameterizedTypeReference<>() {});
    }

    // Streams a bulk data file from Scryfall's CDN, one object at a time, keeping memory flat
    // whatever the file's size. Scryfall serves these as gzipped JSON Lines, one object on each
    // line; a file that isn't gzipped is read the same way.
    private <T> Flux<T> streamBulkData(String downloadUri, Class<T> type) {
        return Flux.create(sink -> {
            PipedInputStream pipedIn = new PipedInputStream(65536);

            // Pipe WebClient's DataBuffer stream into an InputStream for the parser
            try {
                PipedOutputStream pipedOut = new PipedOutputStream(pipedIn);

                Flux<DataBuffer> dataStream = WebClient.create()
                        .get()
                        .uri(downloadUri)
                        .retrieve()
                        .bodyToFlux(DataBuffer.class);

                // Write DataBuffers into the pipe on a separate thread. `downloaded` records how the
                // download ended: the end of the pipe alone can't tell a whole file from one cut off
                // at a line break, so the stream completes only once the download has succeeded.
                CompletableFuture<Void> downloaded = new CompletableFuture<>();
                DataBufferUtils.write(dataStream, pipedOut)
                        .subscribe(
                                DataBufferUtils::release,
                                error -> {
                                    downloaded.completeExceptionally(error);
                                    closeQuietly(pipedOut);
                                },
                                () -> {
                                    downloaded.complete(null);
                                    closeQuietly(pipedOut);
                                }
                        );

                Thread.ofVirtual().start(() -> {
                    try {
                        readJsonLines(pipedIn, type, sink::next);
                        downloaded.join();
                        sink.complete();
                    } catch (CompletionException e) {
                        sink.error(e.getCause());
                    } catch (IOException | RuntimeException e) {
                        sink.error(e);
                    }
                });

            } catch (IOException e) {
                sink.error(e);
            }
        });
    }

    // Reads one object from each line, skipping blank lines, and ungzips first when the stream
    // starts with gzip's two magic bytes.
    <T> void readJsonLines(InputStream in, Class<T> type, Consumer<T> each) throws IOException {
        BufferedInputStream buffered = new BufferedInputStream(in, 65536);
        buffered.mark(2);
        boolean gzipped = buffered.read() == 0x1f && buffered.read() == 0x8b;
        buffered.reset();
        InputStream body = gzipped ? new GZIPInputStream(buffered, 65536) : buffered;

        try (BufferedReader lines = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8))) {
            String line;
            while ((line = lines.readLine()) != null) {
                if (!line.isBlank()) {
                    each.accept(objectMapper.readValue(line, type));
                }
            }
        }
    }

    private void closeQuietly(PipedOutputStream stream) {
        try { stream.close(); } catch (IOException ignored) {}
    }
}
