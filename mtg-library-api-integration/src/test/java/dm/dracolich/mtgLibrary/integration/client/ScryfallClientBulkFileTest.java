package dm.dracolich.mtgLibrary.integration.client;

import com.sun.net.httpserver.HttpServer;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallBulkDataDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallCardDto;
import dm.dracolich.mtgLibrary.integration.dto.ScryfallRulingDto;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Scryfall's bulk files as it serves them since late 2026: gzipped, one JSON object on each line
 * (Ixian-Works/dracolich-mtg-library-api#40). The samples are the first lines of the real files of
 * 2026-12-04: three cards from {@code oracle_cards} and three rulings.
 */
class ScryfallClientBulkFileTest {

    private HttpServer server;
    private final ScryfallClient client = new ScryfallClient(WebClient.create());

    @BeforeEach
    void serveTheSamples() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        Map<String, byte[]> files = Map.of(
                "/oracle-cards.jsonl.gz", resource("oracle-cards-sample.jsonl.gz"),
                "/rulings.jsonl.gz", resource("rulings-sample.jsonl.gz"),
                "/oracle-cards.jsonl", withBlankLines(gunzip(resource("oracle-cards-sample.jsonl.gz"))),
                "/cut-off.jsonl.gz", firstHalf(resource("oracle-cards-sample.jsonl.gz")),
                "/bulk-data", resource("bulk-data.json"));
        server.createContext("/", exchange -> {
            byte[] body = files.get(exchange.getRequestURI().getPath());
            if (body == null) {
                exchange.sendResponseHeaders(404, -1);
            } else {
                // As Scryfall serves it: a gzip file, not a gzip-encoded response.
                exchange.getResponseHeaders().add("Content-Type",
                        exchange.getRequestURI().getPath().equals("/bulk-data") ? "application/json" : "application/gzip");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
            exchange.close();
        });
        byte[] plain = gunzip(resource("oracle-cards-sample.jsonl.gz"));
        server.createContext("/cut-after-a-line.jsonl", exchange -> {
            // Announces the whole file, sends its first line only, then drops the connection.
            // What arrived ends at a line break, so it parses cleanly as one card.
            int firstLine = 0;
            while (plain[firstLine++] != '\n') { }
            exchange.sendResponseHeaders(200, plain.length);
            exchange.getResponseBody().write(plain, 0, firstLine);
            exchange.getResponseBody().flush();
            exchange.close(); // short of the announced length, so the server drops the connection
        });
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < MANY; i++) many.append("{\"name\": \"Card ").append(i).append("\"}\n");
        byte[] manyLines = many.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        server.createContext("/many.jsonl", exchange -> {
            exchange.sendResponseHeaders(200, manyLines.length);
            try (var out = exchange.getResponseBody()) {
                out.write(manyLines);
            } catch (IOException ignored) {
                // The reader went away, as a cancelled stream does.
            }
        });
        server.createContext("/stalls.jsonl", exchange -> {
            // Announces more than it sends: three whole lines, then nothing until the test ends.
            byte[] three = "{\"name\": \"A\"}\n{\"name\": \"B\"}\n{\"name\": \"C\"}\n"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, three.length * 10L);
            try {
                exchange.getResponseBody().write(three);
                exchange.getResponseBody().flush();
                testEnded.await();
            } catch (IOException | InterruptedException ignored) {
                // The reader went away, or the test ended.
            }
            exchange.close();
        });
        server.start();
    }

    private final java.util.concurrent.CountDownLatch testEnded = new java.util.concurrent.CountDownLatch(1);

    private static final int MANY = 20_000;

    /** One object of the many-lines file, counting how many have been parsed. */
    record Counted(String name) {
        static final java.util.concurrent.atomic.AtomicInteger PARSED = new java.util.concurrent.atomic.AtomicInteger();

        Counted {
            PARSED.incrementAndGet();
        }
    }

    @AfterEach
    void stop() {
        testEnded.countDown();
        server.stop(0);
    }

    private String at(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static byte[] resource(String name) throws IOException {
        try (InputStream in = ScryfallClientBulkFileTest.class.getResourceAsStream("/scryfall/" + name)) {
            return in.readAllBytes();
        }
    }

    private static byte[] withBlankLines(byte[] lines) {
        return ("\n" + new String(lines, java.nio.charset.StandardCharsets.UTF_8) + "\n\n")
                .getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] firstHalf(byte[] bytes) {
        return java.util.Arrays.copyOf(bytes, bytes.length / 2);
    }

    private static byte[] gunzip(byte[] gzipped) throws IOException {
        try (InputStream in = new GZIPInputStream(new java.io.ByteArrayInputStream(gzipped))) {
            return in.readAllBytes();
        }
    }

    @Test
    void aGzippedCardsFileIsReadOneCardALine() {
        List<ScryfallCardDto> cards = client.streamBulkCards(at("/oracle-cards.jsonl.gz")).collectList().block(Duration.ofSeconds(10));

        assertThat(cards).extracting(ScryfallCardDto::name)
                .containsExactly("Lightning Bolt", "Delver of Secrets // Insectile Aberration", "Fire // Ice");
    }

    @Test
    void aTwoFacedCardKeepsEachFacesImagesAsTheImportReadsThem() {
        // The shape the seeder's image mapping expects (#38): no top-level images, each face with its own.
        ScryfallCardDto delver = client.streamBulkCards(at("/oracle-cards.jsonl.gz")).collectList().block(Duration.ofSeconds(10))
                .get(1);

        assertThat(delver.imageUris()).isNull();
        assertThat(delver.cardFaces()).hasSize(2)
                .allSatisfy(face -> assertThat(face.imageUris()).containsKey("normal"));
    }

    @Test
    void aGzippedRulingsFileIsReadOneRulingALine() {
        List<ScryfallRulingDto> rulings = client.streamBulkRulings(at("/rulings.jsonl.gz")).collectList().block(Duration.ofSeconds(10));

        assertThat(rulings).hasSize(3).allSatisfy(ruling -> {
            assertThat(ruling.oracleId()).isEqualTo("00037840-6089-42ec-8c5c-281f9f474504");
            assertThat(ruling.comment()).isNotBlank();
        });
    }

    @Test
    void aFileThatIsNotGzippedIsReadTheSameWayAndBlankLinesAreSkipped() {
        List<ScryfallCardDto> cards = client.streamBulkCards(at("/oracle-cards.jsonl")).collectList().block(Duration.ofSeconds(10));

        assertThat(cards).hasSize(3);
    }

    @Test
    void aMissingFileFailsTheStream() {
        assertThatThrownBy(() -> client.streamBulkCards(at("/gone.jsonl.gz")).collectList().block(Duration.ofSeconds(10)))
                .hasMessageContaining("404");
    }

    @Test
    void aDownloadCutOffPartWayFailsTheStreamInsteadOfEndingIt() {
        assertThatThrownBy(() -> client.streamBulkCards(at("/cut-off.jsonl.gz")).collectList().block(Duration.ofSeconds(10)))
                .hasRootCauseInstanceOf(java.io.EOFException.class);
    }

    @Test
    void aDownloadCutOffAtALineBreakFailsTheStreamInsteadOfEndingIt() {
        assertThatThrownBy(() -> client.streamBulkCards(at("/cut-after-a-line.jsonl")).collectList().block(Duration.ofSeconds(10)))
                .hasRootCauseInstanceOf(reactor.netty.http.client.PrematureCloseException.class);
    }

    @Test
    void eachFileInScryfallsListHasItsJsonLinesAddress() {
        // The recorded answer of GET /bulk-data on 2026-12-04, cut to the three files the import reads.
        ScryfallClient api = new ScryfallClient(WebClient.create(at("")));

        List<ScryfallBulkDataDto> files = api.getBulkDataList().block(Duration.ofSeconds(10)).data();

        assertThat(files).extracting(ScryfallBulkDataDto::type)
                .containsExactly("oracle_cards", "default_cards", "rulings");
        assertThat(files).allSatisfy(file -> assertThat(file.requireDownloadUri())
                .startsWith("https://data.scryfall.io/" + file.type().replace('_', '-') + "/")
                .endsWith(".jsonl.gz"));
    }

    @Test
    void aSlowSubscriberHoldsTheReaderBackInsteadOfFillingMemory() throws InterruptedException {
        Counted.PARSED.set(0);

        reactor.test.StepVerifier.create(client.streamBulkData(at("/many.jsonl"), Counted.class), 5)
                .expectNextCount(5)
                .then(() -> {
                    try {
                        Thread.sleep(500);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    // The five asked for, and the one the reader holds while it waits for demand.
                    assertThat(Counted.PARSED.get()).isLessThanOrEqualTo(6);
                })
                .thenRequest(5)
                .expectNextCount(5)
                .thenCancel()
                .verify(Duration.ofSeconds(10));

        // Cancelled, the reader ends. It parsed the ten asked for and at most the one it was holding.
        for (int i = 0; i < 100 && !client.readers.isEmpty(); i++) Thread.sleep(50);
        assertThat(client.readers).isEmpty();
        assertThat(Counted.PARSED.get()).isBetween(10, 11);
    }

    @Test
    void aSlowSubscriberNeverHoldsUpTheHttpClientsEventLoop() throws InterruptedException {
        reactor.core.Disposable stream = client.streamBulkData(at("/many.jsonl"), Counted.class)
                .subscribe(c -> { }, e -> { }, () -> { }, subscription -> subscription.request(5));
        try {
            // The reader holds five and waits, so the pipe fills and its writer waits for room.
            List<Thread> writers = List.of();
            for (int i = 0; i < 100 && writers.isEmpty(); i++) {
                Thread.sleep(50);
                writers = threadsWaitingOnThePipe();
            }
            assertThat(writers).as("a thread waiting to write into the full pipe").isNotEmpty();
            assertThat(writers).extracting(Thread::getName).noneMatch(name -> name.startsWith("reactor-http"));
        } finally {
            stream.dispose();
        }
    }

    private static List<Thread> threadsWaitingOnThePipe() {
        return Thread.getAllStackTraces().entrySet().stream()
                .filter(e -> java.util.Arrays.stream(e.getValue())
                        .anyMatch(frame -> frame.getClassName().equals("java.io.PipedInputStream")
                                && frame.getMethodName().equals("awaitSpace")))
                .map(Map.Entry::getKey)
                .toList();
    }

    @Test
    void aCancelWhileTheReaderWaitsForTheRestOfTheDownloadEndsTheReader() throws InterruptedException {
        reactor.test.StepVerifier.create(client.streamBulkData(at("/stalls.jsonl"), Counted.class))
                .expectNextCount(3)
                .thenCancel()
                .verify(Duration.ofSeconds(10));

        // Cancelled, the pipe closes, and the reader finds its end at a line break.
        for (int i = 0; i < 100 && !client.readers.isEmpty(); i++) Thread.sleep(50);
        assertThat(client.readers).isEmpty();
    }

    @Test
    void aSubscriberThatAsksForEverythingGetsEveryLine() {
        Long count = client.streamBulkData(at("/many.jsonl"), Counted.class).count().block(Duration.ofSeconds(30));

        assertThat(count).isEqualTo(MANY);
    }

    @Test
    void aFileWithNoAddressNamesTheFile() {
        ScryfallBulkDataDto rulings = new ScryfallBulkDataDto("id", "rulings", "Rulings", null, null, null, null, null, null);

        assertThatThrownBy(rulings::requireDownloadUri)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Scryfall's rulings bulk data has no jsonl_download_uri");
    }
}
