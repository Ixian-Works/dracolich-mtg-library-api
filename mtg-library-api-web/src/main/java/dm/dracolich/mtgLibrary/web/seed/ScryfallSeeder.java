package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.web.repository.custom.CollectorNumbers;
import dm.dracolich.mtgLibrary.dto.enums.*;
import dm.dracolich.mtgLibrary.integration.client.ScryfallClient;
import dm.dracolich.mtgLibrary.integration.dto.*;
import dm.dracolich.mtgLibrary.web.entity.*;
import dm.dracolich.mtgLibrary.web.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.mongodb.MongoNamespace;
import com.mongodb.client.model.RenameCollectionOptions;
import org.springframework.data.domain.Sort;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.BulkOperations;
import org.springframework.data.mongodb.core.FindAndReplaceOptions;
import org.springframework.data.mongodb.core.ReactiveBulkOperations;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
@Slf4j
public class ScryfallSeeder {

    private final AtomicBoolean syncing = new AtomicBoolean(false);

    private final ScryfallClient scryfallClient;
    private final ReactiveMongoTemplate mongoTemplate;
    private final CollectionSetRepository setRepository;
    private final SymbolRepository symbolRepository;
    private final CardRepository cardRepository;
    private final ArtPropertyRepository artPropertyRepository;
    private final RulingRepository rulingRepository;
    private final CardLayoutRepository layoutRepository;
    private final FrameEffectRepository frameEffectRepository;
    private final SubtypeRepository subtypeRepository;

    /**
     * One full import from Scryfall: sets, symbols, cards, then rulings. Only one runs at a time in
     * this process; a second caller gets an {@code IllegalStateException}. Across replicas,
     * {@link SyncService} holds a lock in MongoDB around it.
     *
     * <p>The flag is taken when the import is subscribed to. It is given back once, before the caller
     * hears that the import ended, failed or was cancelled, so a caller may start another straight
     * away (Ixian-Works/dracolich-mtg-library-api#45).
     */
    public Mono<SyncCounts> sync() {
        return Mono.using(this::takeFlag, flag -> importEverything(), flag -> flag.set(false));
    }

    private AtomicBoolean takeFlag() {
        if (!syncing.compareAndSet(false, true)) {
            throw new AlreadyRunningException();
        }
        return syncing;
    }

    private Mono<SyncCounts> importEverything() {
        log.info("Starting Scryfall sync...");
        AtomicLong sets = new AtomicLong();
        AtomicLong symbols = new AtomicLong();
        AtomicLong cards = new AtomicLong();
        AtomicLong rulings = new AtomicLong();
        AtomicLong gone = new AtomicLong();
        return seedSets().doOnNext(sets::set)
                .then(seedSymbols().doOnNext(symbols::set))
                .then(seedCards(cards, gone))
                .then(seedRulings().doOnNext(rulings::set))
                .then(Mono.fromSupplier(() -> new SyncCounts(sets.get(), symbols.get(), cards.get(), rulings.get(), gone.get())))
                .doOnSuccess(v -> log.info("Sync complete."));
    }

    /** A sync was asked for while another runs in this process. */
    public static class AlreadyRunningException extends IllegalStateException {
        public AlreadyRunningException() {
            super("Sync already in progress.");
        }
    }

    /** Whether a sync is running in this process. */
    public boolean isSyncing() {
        return syncing.get();
    }

    // -----------------------------------------------------------------------
    // Step 1: Sets — GET /sets
    // -----------------------------------------------------------------------
    private Mono<Long> seedSets() {
        return scryfallClient.getSets()
                .flatMapMany(list -> Flux.fromIterable(list.data()))
                .map(this::mapSet)
                .concatMap(entity -> upsert("scryfall_id", entity.getScryfallId(), entity))
                .count()
                .doOnNext(count -> log.info("Sets synced: {}.", count));
    }

    // -----------------------------------------------------------------------
    // Step 2: Symbols — GET /symbology
    // -----------------------------------------------------------------------
    private Mono<Long> seedSymbols() {
        return scryfallClient.getSymbology()
                .flatMapMany(list -> Flux.fromIterable(list.data()))
                .map(this::mapSymbol)
                .concatMap(entity -> upsert("symbol", entity.getSymbol(), entity))
                .count()
                .doOnNext(count -> log.info("Symbols synced: {}.", count));
    }

    // -----------------------------------------------------------------------
    // Step 3: Cards and their printings — two bulk files, streamed
    //
    // oracle_cards holds one printing per card and is the source of the cards. default_cards holds
    // every printing, in English or in its printed language where there is no English one, and is
    // the source of the printings (art records), joined to their cards on oracle_id.
    //
    // Each Scryfall card is FLAT. The model splits it into:
    //   - CardEntity (oracle-level: name, keywords, legalities, faces)
    //   - ArtPropertyEntity (printing-level: images, prices, rarity, set)
    //   - CardLayoutEntity (discovered from card.layout)
    //   - FrameEffectEntity (discovered from card.frame_effects)
    //   - SubtypeEntity (discovered from parsing type_line)
    //
    // Neither file is ever held whole. Each is read in batches, and each batch is written with one
    // bulk write. What stays in memory for the whole import is ImportState: a few maps keyed by
    // oracle id or printing id, tens of megabytes at Scryfall's size of 2026-12-04.
    // -----------------------------------------------------------------------

    static final int CARD_BATCH = 500;
    static final int PRINTING_BATCH = 1000;

    /** What one import keeps between its batches. */
    static final class ImportState {
        /** Each card's id here, by its oracle id. */
        final Map<String, String> cardIdByOracleId = new HashMap<>();
        /** The printing oracle_cards names for each card, by the card's oracle id. */
        final Map<String, String> namedPrintingByOracleId = new HashMap<>();
        /** Scryfall's id of every printing this import wrote. */
        final Set<String> printingsSeen = new HashSet<>();
        final Set<String> layouts = new LinkedHashSet<>();
        final Set<String> frameEffects = new LinkedHashSet<>();
        final Set<SubtypeEntity> subtypes = new LinkedHashSet<>();
        final Map<String, Long> unknownFormats = new TreeMap<>();
        Map<String, String> setIdByScryfallId = Map.of();
        long printingsWithoutCard;
    }

    private Mono<Void> seedCards(AtomicLong cards, AtomicLong gone) {
        return scryfallClient.getBulkDataList().flatMap(list -> {
            String oracleCards = bulkUri(list, "oracle_cards");
            String defaultCards = bulkUri(list, "default_cards");
            ImportState state = new ImportState();
            return setIdsByScryfallId().doOnNext(ids -> state.setIdByScryfallId = ids)
                    .then(Mono.defer(() -> importCards(oracleCards, state)))
                    .doOnNext(cards::set)
                    .then(Mono.defer(() -> countCardsGone(state.namedPrintingByOracleId.keySet()).doOnNext(gone::set)))
                    .then(Mono.defer(() -> persistLookups(state)))
                    .then(Mono.defer(() -> importPrintings(defaultCards, state)))
                    .then(Mono.defer(() -> settleDefaultPrintings(state)));
        });
    }

    private static String bulkUri(ScryfallListDto<ScryfallBulkDataDto> list, String type) {
        return list.data().stream()
                .filter(bd -> type.equals(bd.type()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No " + type + " bulk data found"))
                .requireDownloadUri();
    }

    private Mono<Map<String, String>> setIdsByScryfallId() {
        return setRepository.findAll()
                .collectMap(CollectionSetEntity::getScryfallId, CollectionSetEntity::getId);
    }

    /** Streams oracle_cards: writes the cards and the printing each names. Returns how many cards. */
    Mono<Long> importCards(String uri, ImportState state) {
        log.info("Streaming oracle_cards from Scryfall...");
        return scryfallClient.streamBulkCards(uri)
                .buffer(CARD_BATCH)
                .concatMap(batch -> writeCards(batch, state).thenReturn((long) batch.size()))
                .reduce(0L, Long::sum)
                .doOnNext(count -> {
                    logUnknownFormats(state.unknownFormats);
                    log.info("Cards synced: {}.", count);
                });
    }

    /** What a batch of cards adds to the lookups, and the formats nobody knows, for the end of the import. */
    void noteCards(List<ScryfallCardDto> batch, ImportState state) {
        FormatLegalities.unknownKeys(batch.stream().map(ScryfallCardDto::legalities).toList())
                .forEach((key, count) -> state.unknownFormats.merge(key, count, Long::sum));
        for (ScryfallCardDto card : batch) {
            if (card.layout() != null) state.layouts.add(card.layout());
            if (card.frameEffects() != null) state.frameEffects.addAll(card.frameEffects());
            collectSubtypesFromTypeLine(card.typeLine(), state.subtypes);
            if (card.cardFaces() != null) {
                for (ScryfallCardFaceDto face : card.cardFaces()) {
                    collectSubtypesFromTypeLine(face.typeLine(), state.subtypes);
                }
            }
        }
    }

    /**
     * Writes a batch of cards with one bulk write, each replacing the stored card with its oracle
     * id. A stored card keeps its id and its default printing; a new one gets a new id here, so the
     * import knows every card's id without reading it back.
     */
    private Mono<Void> writeCards(List<ScryfallCardDto> batch, ImportState state) {
        noteCards(batch, state);
        List<String> oracleIds = batch.stream().map(ScryfallCardDto::oracleId).filter(Objects::nonNull).distinct().toList();
        Query stored = Query.query(Criteria.where("oracle_id").in(oracleIds));
        stored.fields().include("_id").include("oracle_id").include("default_printing_id");
        return mongoTemplate.find(stored, Document.class, CARDS)
                .collectMap(doc -> doc.getString("oracle_id"))
                .flatMap(storedByOracleId -> {
                    ReactiveBulkOperations cards = mongoTemplate.bulkOps(BulkOperations.BulkMode.UNORDERED, CardEntity.class);
                    List<ArtPropertyEntity> named = new ArrayList<>();
                    for (ScryfallCardDto dto : batch) {
                        if (dto.oracleId() == null) continue;
                        CardEntity card = mapCard(dto);
                        Document existing = storedByOracleId.get(dto.oracleId());
                        String id = existing != null ? existing.getObjectId("_id").toHexString()
                                : state.cardIdByOracleId.getOrDefault(dto.oracleId(), new ObjectId().toHexString());
                        card.setId(id);
                        if (existing != null) card.setDefaultPrintingId(existing.getString("default_printing_id"));
                        state.cardIdByOracleId.put(dto.oracleId(), id);
                        state.namedPrintingByOracleId.put(dto.oracleId(), dto.id());
                        cards.replaceOne(Query.query(Criteria.where("oracle_id").is(dto.oracleId())), card,
                                FindAndReplaceOptions.options().upsert());
                        named.add(mapArtProperty(dto, state.cardIdByOracleId, state.setIdByScryfallId));
                    }
                    // The printing oracle_cards names is stored even if default_cards were to miss it,
                    // so a card's first default always exists.
                    return cards.execute().then(writePrintings(named, state));
                });
    }

    /** Writes a batch of printings with one bulk write, each replacing the stored one with its Scryfall id. */
    private Mono<Void> writePrintings(List<ArtPropertyEntity> printings, ImportState state) {
        if (printings.isEmpty()) return Mono.empty();
        ReactiveBulkOperations ops = mongoTemplate.bulkOps(BulkOperations.BulkMode.UNORDERED, ArtPropertyEntity.class);
        for (ArtPropertyEntity printing : printings) {
            // No id: a replacement without one keeps the stored printing's.
            printing.setId(null);
            ops.replaceOne(Query.query(Criteria.where("scryfall_id").is(printing.getScryfallId())), printing,
                    FindAndReplaceOptions.options().upsert());
            state.printingsSeen.add(printing.getScryfallId());
        }
        return ops.execute().then();
    }

    /** Streams default_cards: writes every printing whose card oracle_cards has. Returns how many. */
    Mono<Long> importPrintings(String uri, ImportState state) {
        log.info("Streaming default_cards from Scryfall...");
        return scryfallClient.streamBulkCards(uri)
                .buffer(PRINTING_BATCH)
                .concatMap(batch -> {
                    List<ArtPropertyEntity> printings = new ArrayList<>(batch.size());
                    for (ScryfallCardDto dto : batch) {
                        String oracleId = printingOracleId(dto);
                        if (oracleId == null || !state.cardIdByOracleId.containsKey(oracleId)) {
                            state.printingsWithoutCard++;
                            continue;
                        }
                        ArtPropertyEntity printing = mapArtProperty(dto, state.cardIdByOracleId, state.setIdByScryfallId);
                        printing.setCardId(state.cardIdByOracleId.get(oracleId));
                        printings.add(printing);
                    }
                    return writePrintings(printings, state).thenReturn((long) printings.size());
                })
                .reduce(0L, Long::sum)
                .doOnNext(count -> log.info("Printings synced: {}. Left out, with no card in oracle_cards: {}.",
                        count, state.printingsWithoutCard))
                .flatMap(count -> countPrintingsGone(state.printingsSeen).thenReturn(count));
    }

    /** A printing's oracle id, or for a reversible card, which has none of its own, its front face's. */
    static String printingOracleId(ScryfallCardDto dto) {
        if (dto.oracleId() != null) return dto.oracleId();
        if (dto.cardFaces() == null) return null;
        return dto.cardFaces().stream().map(ScryfallCardFaceDto::oracleId).filter(Objects::nonNull).findFirst().orElse(null);
    }

    /**
     * Gives each card the default printing it should have: the printing oracle_cards names, for a
     * card that has none yet or whose printing is gone from Scryfall's files. Any other card keeps
     * its own, so a card's art doesn't change because oracle_cards names another printing today.
     */
    Mono<Void> settleDefaultPrintings(ImportState state) {
        Query all = new Query();
        all.fields().include("_id").include("oracle_id").include("default_printing_id");
        return mongoTemplate.find(all, Document.class, CARDS)
                .<Map.Entry<Object, String>>handle((card, sink) -> {
                    String current = card.getString("default_printing_id");
                    if (current != null && state.printingsSeen.contains(current)) return;
                    String named = state.namedPrintingByOracleId.get(card.getString("oracle_id"));
                    if (named != null && !named.equals(current)) sink.next(Map.entry(card.get("_id"), named));
                })
                .buffer(PRINTING_BATCH)
                .concatMap(batch -> {
                    ReactiveBulkOperations ops = mongoTemplate.bulkOps(BulkOperations.BulkMode.UNORDERED, CARDS);
                    batch.forEach(e -> ops.updateOne(Query.query(Criteria.where("_id").is(e.getKey())),
                            Update.update("default_printing_id", e.getValue())));
                    return ops.execute().thenReturn((long) batch.size());
                })
                .reduce(0L, Long::sum)
                .doOnNext(count -> log.info("Default printings given or replaced: {}.", count))
                .then();
    }

    static final String CARDS = "cards";

    /**
     * The cards stored here whose oracle id Scryfall's file no longer has. They are never deleted,
     * since a deck may still name them; the count is logged so a removal doesn't go unnoticed.
     */
    private Mono<Long> countCardsGone(Set<String> current) {
        Query stored = new Query();
        stored.fields().include("oracle_id");
        return mongoTemplate.find(stored, Document.class, CARDS)
                .filter(card -> card.getString("oracle_id") != null && !current.contains(card.getString("oracle_id")))
                .count()
                .doOnNext(count -> {
                    if (count > 0) log.warn("{} stored cards are no longer in Scryfall's file. They are kept, not deleted.", count);
                });
    }

    /** The same for printings: kept, since a deck may show one, and counted. */
    private Mono<Long> countPrintingsGone(Set<String> current) {
        Query stored = new Query();
        stored.fields().include("scryfall_id");
        return mongoTemplate.find(stored, Document.class, "art_properties")
                .filter(printing -> !current.contains(printing.getString("scryfall_id")))
                .count()
                .doOnNext(count -> {
                    if (count > 0) log.warn("{} stored printings are no longer in Scryfall's files. They are kept, not deleted.", count);
                });
    }

    /** Once per import, so that a format Scryfall adds or renames isn't dropped in silence. */
    static void logUnknownFormats(Map<String, Long> unknown) {
        if (!unknown.isEmpty()) {
            log.warn("Legalities not imported, because no format has their key (key=cards): {}", unknown);
        }
    }

    // -----------------------------------------------------------------------
    // Lookup entity discovery
    // -----------------------------------------------------------------------

    private Mono<Void> persistLookups(ImportState state) {
        return Flux.fromIterable(state.layouts)
                .map(layout -> CardLayoutEntity.builder().code(layout).name(layout.replace("_", " ")).build())
                .concatMap(entity -> upsert("code", entity.getCode(), entity))
                .count()
                .doOnNext(count -> log.info("Layouts synced: {}.", count))
                .thenMany(Flux.fromIterable(state.frameEffects))
                .map(effect -> FrameEffectEntity.builder().code(effect).name(effect.replace("_", " ")).build())
                .concatMap(entity -> upsert("code", entity.getCode(), entity))
                .count()
                .doOnNext(count -> log.info("Frame effects synced: {}.", count))
                .thenMany(Flux.fromIterable(state.subtypes))
                .concatMap(entity -> upsert("code", entity.getCode(), entity))
                .count()
                .doOnNext(count -> log.info("Subtypes synced: {}.", count))
                .then();
    }

    private void collectSubtypesFromTypeLine(String typeLine, Set<SubtypeEntity> subtypes) {
        if (typeLine == null || !typeLine.contains("\u2014")) return;

        String[] halves = typeLine.split("\\s*\u2014\\s*", 2);
        Set<CardType> types = parseTypes(halves[0]);
        String[] subtypeNames = halves[1].trim().split("\\s+");

        // Assign each subtype to the most specific type that has a SubtypeCategory.
        // Priority: Creature > Planeswalker > Land > Enchantment > Artifact > etc.
        SubtypeCategory category = resolveSubtypeCategory(types);
        if (category == null) return;

        for (String name : subtypeNames) {
            if (name.isBlank()) continue;
            String code = category.name().toLowerCase() + "-" + name.toLowerCase();
            subtypes.add(SubtypeEntity.builder()
                    .code(code)
                    .name(name)
                    .category(category)
                    .build());
        }
    }

    private SubtypeCategory resolveSubtypeCategory(Set<CardType> types) {
        // Order matters: creature subtypes are the most common, check first.
        if (types.contains(CardType.CREATURE)) return SubtypeCategory.CREATURE;
        if (types.contains(CardType.PLANESWALKER)) return SubtypeCategory.PLANESWALKER;
        if (types.contains(CardType.LAND)) return SubtypeCategory.LAND;
        if (types.contains(CardType.ENCHANTMENT)) return SubtypeCategory.ENCHANTMENT;
        if (types.contains(CardType.ARTIFACT)) return SubtypeCategory.ARTIFACT;
        if (types.contains(CardType.BATTLE)) return SubtypeCategory.BATTLE;
        if (types.contains(CardType.INSTANT)) return SubtypeCategory.SPELL;
        if (types.contains(CardType.SORCERY)) return SubtypeCategory.SPELL;
        if (types.contains(CardType.DUNGEON)) return SubtypeCategory.DUNGEON;
        if (types.contains(CardType.PLANE)) return SubtypeCategory.PLANE;
        return null;
    }

    // -----------------------------------------------------------------------
    // Card mapping — split flat Scryfall card into CardEntity + ArtPropertyEntity
    // -----------------------------------------------------------------------

    // Package-private so the mapping can be tested without running a sync.
    CardEntity mapCard(ScryfallCardDto dto) {
        boolean multiface = dto.cardFaces() != null && !dto.cardFaces().isEmpty();

        CardFaceEntity defaultFace;
        CardFaceEntity flippedFace = null;

        if (multiface) {
            defaultFace = mapCardFace(dto.cardFaces().getFirst(), dto.typeLine());
            // Scryfall gives one colour identity for the whole card, outside its faces. It is
            // kept on the default face, where a card with one face has it too.
            defaultFace.getGameplayProperty().setColorIdentity(parseColors(dto.colorIdentity()));
            if (dto.cardFaces().size() > 1) {
                flippedFace = mapCardFace(dto.cardFaces().get(1), null);
            }
        } else {
            defaultFace = mapCardFaceFromTopLevel(dto);
        }

        CopyLimit copyLimit = CopyLimit.of(defaultFace.getOracleText(),
                flippedFace != null ? flippedFace.getOracleText() : null);

        List<RelatedCardPartEntity> allParts = null;
        if (dto.allParts() != null) {
            allParts = dto.allParts().stream()
                    .map(this::mapRelatedPart)
                    .toList();
        }

        CardEntity card = CardEntity.builder()
                .oracleId(dto.oracleId())
                .name(dto.name())
                .rarity(parseEnum(Rarity.class, dto.rarity()))
                .setCode(dto.setCode() != null ? dto.setCode().toLowerCase(Locale.ROOT) : null)
                .collectorNumber(dto.collectorNumber())
                .collectorOrder(CollectorNumbers.order(dto.collectorNumber()))
                .keywords(dto.keywords() != null ? new LinkedHashSet<>(dto.keywords()) : null)
                .legalities(FormatLegalities.read(dto.legalities()))
                .layout(dto.layout())
                .reserved(dto.reserved())
                .anyNumberInDeck(copyLimit.anyNumber())
                .maxInDeck(copyLimit.max())
                .firstReleaseDate(parseDate(dto.releasedAt()))
                .edhrecRank(dto.edhrecRank())
                .pennyRank(dto.pennyRank())
                .multiface(multiface)
                .defaultFace(defaultFace)
                .flippedFace(flippedFace)
                .allParts(allParts)
                .nameKeys(nameKeys(dto.name(), defaultFace, flippedFace))
                .build();
        CommanderRules.Result commander = CommanderRules.of(card);
        card.setCanBeCommander(commander.canBeCommander());
        card.setPairings(commander.pairings());
        return card;
    }

    static Set<String> nameKeys(String name, CardFaceEntity defaultFace, CardFaceEntity flippedFace) {
        Set<String> keys = new LinkedHashSet<>();
        for (String key : new String[]{name,
                defaultFace != null ? defaultFace.getName() : null,
                flippedFace != null ? flippedFace.getName() : null}) {
            if (key != null && !key.isBlank()) keys.add(key.trim().toLowerCase(Locale.ROOT));
        }
        return keys;
    }

    private CardFaceEntity mapCardFaceFromTopLevel(ScryfallCardDto dto) {
        return CardFaceEntity.builder()
                .name(dto.name())
                .fullType(dto.typeLine())
                .types(parseTypes(dto.typeLine()))
                .supertypes(parseSupertypes(dto.typeLine()))
                .subtypes(parseSubtypeIds(dto.typeLine()))
                .oracleText(dto.oracleText())
                .flavorText(dto.flavorText())
                .gameplayProperty(GameplayPropertyEntity.builder()
                        .manaCost(dto.manaCost())
                        .manaValue(dto.cmc())
                        .colorIdentity(parseColors(dto.colorIdentity()))
                        .colors(parseColors(dto.colors()))
                        .power(dto.power())
                        .toughness(dto.toughness())
                        .defense(dto.defense())
                        .loyalty(dto.loyalty())
                        .lifeModifier(dto.lifeModifier())
                        .handModifier(dto.handModifier())
                        .producedMana(parseColors(dto.producedMana()))
                        .gameChanger(dto.gameChanger())
                        .build())
                .build();
    }

    private CardFaceEntity mapCardFace(ScryfallCardFaceDto face, String fallbackTypeLine) {
        String typeLine = face.typeLine() != null ? face.typeLine() : fallbackTypeLine;
        return CardFaceEntity.builder()
                .name(face.name())
                .fullType(typeLine)
                .types(parseTypes(typeLine))
                .supertypes(parseSupertypes(typeLine))
                .subtypes(parseSubtypeIds(typeLine))
                .oracleText(face.oracleText())
                .flavorText(face.flavorText())
                .gameplayProperty(GameplayPropertyEntity.builder()
                        .manaCost(face.manaCost())
                        .colors(parseColors(face.colors()))
                        .power(face.power())
                        .toughness(face.toughness())
                        .defense(face.defense())
                        .loyalty(face.loyalty())
                        .build())
                .build();
    }

    private RelatedCardPartEntity mapRelatedPart(ScryfallRelatedCardDto dto) {
        return RelatedCardPartEntity.builder()
                .relatedCardId(dto.id())
                .component(parseEnum(RelatedCardComponent.class, dto.component()))
                .name(dto.name())
                .typeLine(dto.typeLine())
                .build();
    }

    // -----------------------------------------------------------------------
    // ArtProperty mapping — printing-level data
    // -----------------------------------------------------------------------

    /** The card's artist, or the first face's when only the faces name one. */
    static String artist(ScryfallCardDto dto) {
        if (dto.artist() != null && !dto.artist().isBlank()) return dto.artist();
        if (dto.cardFaces() == null) return null;
        return dto.cardFaces().stream().map(ScryfallCardFaceDto::artist)
                .filter(a -> a != null && !a.isBlank()).findFirst().orElse(null);
    }

    /** Each face's artist in face order, for a card with faces; null otherwise. */
    static List<String> faceArtists(ScryfallCardDto dto) {
        if (dto.cardFaces() == null || dto.cardFaces().isEmpty()) return null;
        if (dto.cardFaces().stream().allMatch(face -> face.artist() == null)) return null;
        return dto.cardFaces().stream().map(ScryfallCardFaceDto::artist).toList();
    }

    /**
     * Each face's images in face order, for a card whose faces each have their own art, such as a
     * transform card; null otherwise. A split or adventure card has one image, at the top, and none on
     * its faces.
     */
    static List<Map<String, String>> faceImageUris(ScryfallCardDto dto) {
        if (dto.cardFaces() == null || dto.cardFaces().isEmpty()) return null;
        if (dto.cardFaces().stream().allMatch(face -> face.imageUris() == null || face.imageUris().isEmpty())) return null;
        return dto.cardFaces().stream().map(ScryfallCardFaceDto::imageUris).toList();
    }

    /** The printing's images: its own, or, when only its faces have images, its front face's. */
    static Map<String, String> imageUris(ScryfallCardDto dto) {
        if (dto.imageUris() != null && !dto.imageUris().isEmpty()) return dto.imageUris();
        List<Map<String, String>> faces = faceImageUris(dto);
        return faces == null ? dto.imageUris() : faces.getFirst();
    }

    ArtPropertyEntity mapArtProperty(ScryfallCardDto dto,
                                               Map<String, String> oracleIdToCardId,
                                               Map<String, String> scryfallSetIdToSetId) {
        return ArtPropertyEntity.builder()
                .scryfallId(dto.id())
                .cardId(oracleIdToCardId.get(dto.oracleId()))
                .setId(scryfallSetIdToSetId.getOrDefault(dto.setId(), dto.setId()))
                .setCode(dto.setCode() != null ? dto.setCode().toLowerCase(Locale.ROOT) : null)
                .collectorOrder(CollectorNumbers.order(dto.collectorNumber()))
                .artistIds(dto.artistIds() != null ? new LinkedHashSet<>(dto.artistIds()) : null)
                .artist(artist(dto))
                .faceArtists(faceArtists(dto))
                .variationOf(dto.variationOf())
                .releaseDate(parseDate(dto.releasedAt()))
                .rarity(parseEnum(Rarity.class, dto.rarity()))
                .hiResImage(dto.highresImage())
                .imageUris(imageUris(dto))
                .faceImageUris(faceImageUris(dto))
                .prices(parsePrices(dto.prices()))
                .purchaseUris(dto.purchaseUris())
                .booster(dto.booster())
                .collectorNumber(dto.collectorNumber())
                .contentWarning(dto.contentWarning())
                .digitalOnly(dto.digital())
                .finishes(parseEnumSet(CardFinish.class, dto.finishes()))
                .flavorName(dto.flavorName())
                .flavorText(dto.flavorText())
                .games(parseEnumSet(Game.class, dto.games()))
                .lang(parseEnum(Language.class, dto.lang()))
                .borderColor(parseEnum(BorderColor.class, dto.borderColor()))
                .frame(parseFrame(dto.frame()))
                .frameEffects(dto.frameEffects() != null ? new LinkedHashSet<>(dto.frameEffects()) : null)
                .promoTypes(dto.promoTypes() != null ? new LinkedHashSet<>(dto.promoTypes()) : null)
                .fullArt(dto.fullArt())
                .textless(dto.textless())
                .variation(dto.variation())
                .watermark(dto.watermark())
                .illustrationId(dto.illustrationId())
                .build();
    }

    // -----------------------------------------------------------------------
    // Step 4: Rulings — bulk data download
    // -----------------------------------------------------------------------
    /**
     * Rulings have no stable id to upsert on, so the whole set is replaced. It is written to a side
     * collection and then swapped in with one rename, so {@code rulings} is never empty during a sync,
     * and a sync that fails part way leaves the old rulings in place.
     */
    private Mono<Long> seedRulings() {
        return mongoTemplate.dropCollection(RULINGS_NEXT)
                .then(scryfallClient.getBulkDataList())
                .map(list -> list.data().stream()
                        .filter(bd -> "rulings".equals(bd.type()))
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No rulings bulk data found")))
                .flatMapMany(bulkData -> scryfallClient.streamBulkRulings(bulkData.requireDownloadUri()))
                .map(this::mapRuling)
                .buffer(1000)
                .concatMap(batch -> mongoTemplate.insert(batch, RULINGS_NEXT).count())
                .reduce(0L, Long::sum)
                .flatMap(count -> mongoTemplate.indexOps(RULINGS_NEXT)
                        .createIndex(new Index().on("oracle_id", Sort.Direction.ASC))
                        .then(swapRulingsIn())
                        .thenReturn(count))
                .doOnNext(count -> log.info("Rulings synced: {}.", count));
    }

    static final String RULINGS = "rulings";
    static final String RULINGS_NEXT = "rulings_next";

    /** Renames the side collection over {@code rulings}, dropping the old one in the same step. */
    private Mono<Void> swapRulingsIn() {
        return mongoTemplate.getMongoDatabase()
                .flatMap(db -> Mono.from(db.getCollection(RULINGS_NEXT).renameCollection(
                        new MongoNamespace(db.getName(), RULINGS), new RenameCollectionOptions().dropTarget(true))))
                .then();
    }

    // -----------------------------------------------------------------------
    // Set / Symbol / Ruling mapping
    // -----------------------------------------------------------------------

    private CollectionSetEntity mapSet(ScryfallSetDto dto) {
        return CollectionSetEntity.builder()
                .scryfallId(dto.id())
                .name(dto.name())
                .code(dto.code())
                .parentSetCode(dto.parentSetCode())
                .block(dto.block())
                .collectionSetType(parseSetType(dto.setType()))
                .releaseDate(parseDate(dto.releasedAt()))
                .iconSvgUri(dto.iconSvgUri())
                .cardCount(dto.cardCount())
                .digital(dto.digital())
                .foilOnly(dto.foilOnly())
                .nonFoilOnly(dto.nonFoilOnly())
                .build();
    }

    private SymbolEntity mapSymbol(ScryfallSymbolDto dto) {
        return SymbolEntity.builder()
                .symbol(dto.symbol())
                .plaintext(dto.english())
                .alt(dto.looseVariant())
                .representsMana(dto.representsMana())
                .manaValue(dto.manaValue() != null ? dto.manaValue().intValue() : null)
                .svgUri(dto.svgUri())
                .build();
    }

    private RulingEntity mapRuling(ScryfallRulingDto dto) {
        return RulingEntity.builder()
                .oracleId(dto.oracleId())
                .source(dto.source())
                .published(parseDate(dto.publishedAt()))
                .comment(dto.comment())
                .build();
    }

    private CollectionSetType parseSetType(String scryfallType) {
        if (scryfallType == null) return null;
        try {
            return CollectionSetType.valueOf(scryfallType.toUpperCase());
        } catch (IllegalArgumentException e) {
            log.warn("Unknown set type '{}', skipping enum mapping.", scryfallType);
            return null;
        }
    }

    private LocalDate parseDate(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) return null;
        return LocalDate.parse(dateStr);
    }

    // -----------------------------------------------------------------------
    // Type line parsing
    // -----------------------------------------------------------------------

    private Set<CardType> parseTypes(String typeLine) {
        if (typeLine == null) return Set.of();
        // Only parse the left side of the em dash (types/supertypes, not subtypes).
        String typesPart = typeLine.contains("\u2014")
                ? typeLine.split("\\s*\u2014\\s*", 2)[0]
                : typeLine;
        return Arrays.stream(typesPart.split("\\s+"))
                .map(word -> parseEnum(CardType.class, word))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<Supertype> parseSupertypes(String typeLine) {
        if (typeLine == null) return Set.of();
        String typesPart = typeLine.contains("\u2014")
                ? typeLine.split("\\s*\u2014\\s*", 2)[0]
                : typeLine;
        return Arrays.stream(typesPart.split("\\s+"))
                .map(word -> parseEnum(Supertype.class, word))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Set<String> parseSubtypeIds(String typeLine) {
        if (typeLine == null || !typeLine.contains("\u2014")) return Set.of();
        String[] halves = typeLine.split("\\s*\u2014\\s*", 2);
        Set<CardType> types = parseTypes(halves[0]);
        SubtypeCategory category = resolveSubtypeCategory(types);
        if (category == null) return Set.of();

        return Arrays.stream(halves[1].trim().split("\\s+"))
                .filter(s -> !s.isBlank())
                .map(name -> category.name().toLowerCase() + "-" + name.toLowerCase())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    // -----------------------------------------------------------------------
    // Enum & color parsing
    // -----------------------------------------------------------------------

    private Set<Color> parseColors(List<String> colorCodes) {
        if (colorCodes == null || colorCodes.isEmpty()) return Set.of();
        return colorCodes.stream()
                .map(code -> parseEnum(Color.class, code))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private <E extends Enum<E>> E parseEnum(Class<E> enumClass, String value) {
        if (value == null) return null;
        try {
            return Enum.valueOf(enumClass, value.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private <E extends Enum<E>> Set<E> parseEnumSet(Class<E> enumClass, List<String> values) {
        if (values == null || values.isEmpty()) return Set.of();
        return values.stream()
                .map(v -> parseEnum(enumClass, v))
                .filter(Objects::nonNull)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private Frame parseFrame(String frame) {
        if (frame == null) return null;
        // Scryfall sends "1993", "1997", "2003", "2015", "future".
        // Our enum uses FRAME_1993, FRAME_1997, etc.
        return switch (frame) {
            case "1993" -> Frame.FRAME_1993;
            case "1997" -> Frame.FRAME_1997;
            case "2003" -> Frame.FRAME_2003;
            case "2015" -> Frame.FRAME_2015;
            case "future" -> Frame.FUTURE;
            default -> null;
        };
    }

    private Map<String, Double> parsePrices(Map<String, String> raw) {
        if (raw == null) return Map.of();
        Map<String, Double> result = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : raw.entrySet()) {
            if (entry.getValue() != null) {
                try {
                    result.put(entry.getKey(), Double.parseDouble(entry.getValue()));
                } catch (NumberFormatException ignored) {}
            }
        }
        return result;
    }

    // -----------------------------------------------------------------------
    // Generic upsert — find by natural key, update if exists, insert if not
    // -----------------------------------------------------------------------

    private <T> Mono<T> upsert(String keyField, Object keyValue, T entity) {
        return mongoTemplate.findOne(
                        Query.query(Criteria.where(keyField).is(keyValue)),
                        (Class<T>) entity.getClass())
                .flatMap(existing -> {
                    // Copy the existing MongoDB id onto the new entity so save() updates it
                    try {
                        var idField = entity.getClass().getDeclaredField("id");
                        idField.setAccessible(true);
                        idField.set(entity, idField.get(existing));
                    } catch (NoSuchFieldException | IllegalAccessException e) {
                        return Mono.error(e);
                    }
                    return mongoTemplate.save(entity);
                })
                .switchIfEmpty(Mono.defer(() -> mongoTemplate.save(entity)));
    }
}
