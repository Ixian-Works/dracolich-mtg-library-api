package dm.dracolich.mtgLibrary.web.seed;

import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.dto.enums.Legality;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * A card's legality in each format, from Scryfall's {@code legalities}.
 *
 * <p>Scryfall's keys are written out here because they are not the enum's names in lower case:
 * {@code standardbrawl} is {@link Format#STANDARD_BRAWL}. {@link Format#EXPLORER} and
 * {@link Format#HISTORIC_BRAWL} are missing on purpose: Scryfall publishes no key for either, so no
 * card has a legality in them.</p>
 */
final class FormatLegalities {

    static final Map<String, Format> KEYS = Map.ofEntries(
            Map.entry("standard", Format.STANDARD),
            Map.entry("future", Format.FUTURE),
            Map.entry("historic", Format.HISTORIC),
            Map.entry("timeless", Format.TIMELESS),
            Map.entry("gladiator", Format.GLADIATOR),
            Map.entry("pioneer", Format.PIONEER),
            Map.entry("modern", Format.MODERN),
            Map.entry("legacy", Format.LEGACY),
            Map.entry("pauper", Format.PAUPER),
            Map.entry("vintage", Format.VINTAGE),
            Map.entry("penny", Format.PENNY),
            Map.entry("commander", Format.COMMANDER),
            Map.entry("oathbreaker", Format.OATHBREAKER),
            Map.entry("standardbrawl", Format.STANDARD_BRAWL),
            Map.entry("brawl", Format.BRAWL),
            Map.entry("alchemy", Format.ALCHEMY),
            Map.entry("paupercommander", Format.PAUPER_COMMANDER),
            Map.entry("duel", Format.DUEL),
            Map.entry("oldschool", Format.OLDSCHOOL),
            Map.entry("premodern", Format.PREMODERN),
            Map.entry("predh", Format.PRE_DH));

    private FormatLegalities() {
    }

    /** The formats of the table, with the legality Scryfall gives. A key or a status that isn't known is left out. */
    static Map<Format, Legality> read(Map<String, String> raw) {
        Map<Format, Legality> result = new LinkedHashMap<>();
        if (raw == null) return result;
        raw.forEach((key, status) -> {
            Format format = KEYS.get(key);
            Legality legality = legality(status);
            if (format != null && legality != null) result.put(format, legality);
        });
        return result;
    }

    /** The keys the table doesn't know, each with the number of cards that carry it, in order of name. */
    static Map<String, Long> unknownKeys(Collection<Map<String, String>> cards) {
        Map<String, Long> unknown = new TreeMap<>();
        cards.stream().filter(Objects::nonNull).flatMap(raw -> raw.keySet().stream())
                .filter(key -> !KEYS.containsKey(key))
                .forEach(key -> unknown.merge(key, 1L, Long::sum));
        return unknown;
    }

    private static Legality legality(String status) {
        if (status == null) return null;
        return switch (status) {
            case "legal" -> Legality.LEGAL;
            case "not_legal" -> Legality.NOT_LEGAL;
            case "banned" -> Legality.BANNED;
            case "restricted" -> Legality.RESTRICTED;
            default -> null;
        };
    }
}
