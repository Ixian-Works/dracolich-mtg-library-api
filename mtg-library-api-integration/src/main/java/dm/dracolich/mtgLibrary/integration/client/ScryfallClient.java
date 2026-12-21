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
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.zip.GZIPInputStream;

@Component
public class ScryfallClient {

    private final WebClient webClient;
    private final ObjectMapper objectMapper;
    /** The bulk readers still running, for tests: each ends when its stream completes, fails or is cancelled. */
    final Set<Thread> readers = ConcurrentHashMap.newKeySet();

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
    //
    // The reader parses a line only when the subscriber has asked for another object, so a slow
    // subscriber holds the download back instead of letting parsed objects pile up in memory.
    // Cancelling stops the reader and the download.
    //
    // Holding the download back means the pipe fills and its writer waits. That writer is never
    // the HTTP client's event loop, which serves other requests: the buffers are handed to a
    // bounded-elastic thread first, a few at a time.
    <T> Flux<T> streamBulkData(String downloadUri, Class<T> type) {
        return Flux.create(sink -> {
            PipedInputStream pipedIn = new PipedInputStream(65536);
            Demand demand = new Demand();
            sink.onRequest(demand::add);

            // Pipe WebClient's DataBuffer stream into an InputStream for the parser
            try {
                PipedOutputStream pipedOut = new PipedOutputStream(pipedIn);

                Flux<DataBuffer> dataStream = WebClient.create()
                        .get()
                        .uri(downloadUri)
                        .retrieve()
                        .bodyToFlux(DataBuffer.class)
                        .publishOn(Schedulers.boundedElastic(), 4)
                        .doOnDiscard(DataBuffer.class, DataBufferUtils::release);

                // Write DataBuffers into the pipe on that bounded-elastic thread. `downloaded` records
                // how the download ended: the end of the pipe alone can't tell a whole file from one
                // cut off at a line break, so the stream completes only once the download has succeeded.
                CompletableFuture<Void> downloaded = new CompletableFuture<>();
                Disposable download = DataBufferUtils.write(dataStream, pipedOut)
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
                sink.onCancel(() -> {
                    demand.cancel();
                    download.dispose();
                    // Disposing the download calls neither of its callbacks, so a reader that reached
                    // the end of the closed pipe would otherwise wait for `downloaded` for good.
                    downloaded.completeExceptionally(new Demand.Cancelled());
                    closeQuietly(pipedOut);
                });

                Thread reader = Thread.ofVirtual().unstarted(() -> {
                    try {
                        readJsonLines(pipedIn, type, object -> {
                            demand.takeOne();
                            sink.next(object);
                        });
                        downloaded.join();
                        sink.complete();
                    } catch (Demand.Cancelled e) {
                        // The subscriber has gone; nobody is left to tell.
                    } catch (CompletionException e) {
                        if (!demand.isCancelled()) sink.error(e.getCause());
                    } catch (IOException | RuntimeException e) {
                        if (!demand.isCancelled()) sink.error(e);
                    } finally {
                        readers.remove(Thread.currentThread());
                    }
                });
                readers.add(reader);
                reader.start();

            } catch (IOException e) {
                sink.error(e);
            }
        });
    }

    /** How many more objects the subscriber has asked for, for a reader thread that waits on it. */
    static final class Demand {
        static final class Cancelled extends RuntimeException {
            Cancelled() {
                super("The subscriber cancelled.", null, false, false);
            }
        }

        private long requested;
        private boolean cancelled;

        synchronized void add(long n) {
            requested = requested + n < 0 ? Long.MAX_VALUE : requested + n;
            notifyAll();
        }

        synchronized void cancel() {
            cancelled = true;
            notifyAll();
        }

        synchronized boolean isCancelled() {
            return cancelled;
        }

        /** Waits until the subscriber wants another object, and counts it as sent. */
        synchronized void takeOne() {
            while (requested == 0 && !cancelled) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Cancelled();
                }
            }
            if (cancelled) throw new Cancelled();
            if (requested != Long.MAX_VALUE) requested--;
        }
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
