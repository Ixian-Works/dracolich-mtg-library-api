package dm.dracolich.mtgLibrary.web.database;

import com.sun.net.httpserver.HttpServer;
import dm.dracolich.mtgLibrary.integration.client.ScryfallClient;
import dm.dracolich.mtgLibrary.web.repository.ArtPropertyRepository;
import dm.dracolich.mtgLibrary.web.repository.CardLayoutRepository;
import dm.dracolich.mtgLibrary.web.repository.CardRepository;
import dm.dracolich.mtgLibrary.web.repository.CollectionSetRepository;
import dm.dracolich.mtgLibrary.web.repository.FrameEffectRepository;
import dm.dracolich.mtgLibrary.web.repository.RulingRepository;
import dm.dracolich.mtgLibrary.web.repository.SubtypeRepository;
import dm.dracolich.mtgLibrary.web.repository.SymbolRepository;
import dm.dracolich.mtgLibrary.web.config.MongoIndexes;
import dm.dracolich.mtgLibrary.web.seed.ScryfallSeeder;
import dm.dracolich.mtgLibrary.web.seed.SyncCounts;
import dm.dracolich.mtgLibrary.web.support.EmbeddedMongo;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A full import of Scryfall's real files, from a folder on disk, into the embedded MongoDB, to
 * measure its memory against the pod's limit and the size it leaves on disk. Not a test: it runs
 * only when asked, needs the files downloaded first, and takes several minutes.
 *
 * <p>The folder holds Scryfall's {@code /bulk-data} answer as {@code bulk.json}, {@code /sets} as
 * {@code sets.json}, {@code /symbology} as {@code symbology.json}, and the bulk files it names,
 * under their own file names. Run it with the heap the pod gets, 70% of 1536Mi:
 *
 * <pre>mvn test -pl mtg-library-api-web -am -Dtest=FullImportMeasurement -Dmeasure.full.import=/path/to/folder \
 *     -DargLine=-Xmx1075m -Dsurefire.failIfNoSpecifiedTests=false</pre>
 */
@EnabledIfSystemProperty(named = "measure.full.import", matches = ".+")
class FullImportMeasurement {

    private static final Pattern BULK_URI = Pattern.compile("\"(jsonl_download_uri|download_uri)\"\\s*:\\s*\"[^\"]*/([^/\"]+)\"");

    @Test
    void fullImport() throws Exception {
        Path folder = Path.of(System.getProperty("measure.full.import"));
        HttpServer server = serve(folder);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (AnnotationConfigApplicationContext context = EmbeddedMongo.freshContext()) {
            WebClient web = WebClient.builder().baseUrl(base)
                    .codecs(c -> c.defaultCodecs().maxInMemorySize(4 * 1024 * 1024)).build();
            ReactiveMongoTemplate mongo = context.getBean(ReactiveMongoTemplate.class);
            context.getBean(MongoIndexes.class).ensureAll().block(Duration.ofMinutes(1));
            ScryfallSeeder seeder = new ScryfallSeeder(new ScryfallClient(web), mongo,
                    context.getBean(CollectionSetRepository.class), context.getBean(SymbolRepository.class),
                    context.getBean(CardRepository.class), context.getBean(ArtPropertyRepository.class),
                    context.getBean(RulingRepository.class), context.getBean(CardLayoutRepository.class),
                    context.getBean(FrameEffectRepository.class), context.getBean(SubtypeRepository.class));

            AtomicLong peakHeap = new AtomicLong();
            Thread sampler = Thread.ofPlatform().daemon().start(() -> {
                var memory = ManagementFactory.getMemoryMXBean();
                while (!Thread.currentThread().isInterrupted()) {
                    peakHeap.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                    try {
                        Thread.sleep(20);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            });
            long start = System.nanoTime();
            SyncCounts counts = seeder.sync().block(Duration.ofHours(2));
            Duration took = Duration.ofNanos(System.nanoTime() - start);
            sampler.interrupt();

            System.out.printf("[library#12] full import: %s in %d s%n", counts, took.toSeconds());
            System.out.printf("[library#12] heap: max %d MiB, highest sampled use %d MiB; process peak resident %s%n",
                    Runtime.getRuntime().maxMemory() >> 20, peakHeap.get() >> 20, residentPeak());
            for (String collection : List.of("cards", "art_properties", "rulings", "sets", "symbols")) {
                Document stats = mongo.executeCommand(new Document("collStats", collection)).block();
                System.out.printf("[library#12] %s: %s documents, data %d MiB, storage %d MiB, indexes %d MiB%n",
                        collection, stats.get("count"), number(stats, "size") >> 20,
                        number(stats, "storageSize") >> 20, number(stats, "totalIndexSize") >> 20);
            }
            Document db = mongo.executeCommand(new Document("dbStats", 1)).block();
            System.out.printf("[library#12] database: data %d MiB, storage %d MiB, indexes %d MiB%n",
                    number(db, "dataSize") >> 20, number(db, "storageSize") >> 20, number(db, "indexSize") >> 20);
        } finally {
            server.stop(0);
        }
    }

    private static long number(Document document, String key) {
        Object value = document.get(key);
        return value instanceof Number n ? n.longValue() : 0;
    }

    /** The JVM process's peak resident memory, from Linux's /proc. */
    private static String residentPeak() throws IOException {
        return Files.readAllLines(Path.of("/proc/self/status")).stream()
                .filter(line -> line.startsWith("VmHWM"))
                .map(line -> line.replaceAll("\\s+", " "))
                .findFirst().orElse("unknown");
    }

    /** Serves the folder as Scryfall's API and CDN, with the bulk files' addresses pointed here. */
    private static HttpServer serve(Path folder) throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            Path file;
            byte[] rewritten = null;
            if (path.equals("/bulk-data")) {
                String bulk = Files.readString(folder.resolve("bulk.json"));
                Matcher m = BULK_URI.matcher(bulk);
                rewritten = m.replaceAll(r -> "\"" + r.group(1) + "\": \"" + base + "/files/" + r.group(2) + "\"").getBytes();
                file = null;
            } else if (path.equals("/sets")) {
                file = folder.resolve("sets.json");
            } else if (path.equals("/symbology")) {
                file = folder.resolve("symbology.json");
            } else if (path.startsWith("/files/")) {
                file = folder.resolve(path.substring("/files/".length())).normalize();
                if (!file.startsWith(folder)) file = null;
            } else {
                file = null;
            }
            if (rewritten == null && (file == null || !Files.isRegularFile(file))) {
                exchange.sendResponseHeaders(404, -1);
                exchange.close();
                return;
            }
            long length = rewritten != null ? rewritten.length : Files.size(file);
            exchange.getResponseHeaders().add("Content-Type", path.endsWith(".gz") ? "application/gzip" : "application/json");
            exchange.sendResponseHeaders(200, length);
            try (OutputStream out = exchange.getResponseBody()) {
                if (rewritten != null) out.write(rewritten);
                else Files.copy(file, out);
            }
        });
        server.start();
        return server;
    }
}
