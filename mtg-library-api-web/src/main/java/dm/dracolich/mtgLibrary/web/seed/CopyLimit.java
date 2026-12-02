package dm.dracolich.mtgLibrary.web.seed;

import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How many copies of a card a deck may hold, when the card's own rules text says so. Two wordings are
 * read: "A deck can have any number of cards named ..." and "A deck can have up to seven cards named
 * ...", with the number as a word up to twenty or in digits. Any other text sets no limit of its own.
 */
public record CopyLimit(Boolean anyNumber, Integer max) {

    /** The card's text says nothing, so the format's own limit holds. */
    public static final CopyLimit NONE = new CopyLimit(null, null);

    private static final Pattern WORDING = Pattern.compile(
            "a deck can have (any number of|up to ([a-z]+|\\d{1,3})) cards named ", Pattern.CASE_INSENSITIVE);

    private static final List<String> NUMBERS = List.of("zero", "one", "two", "three", "four", "five", "six",
            "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen", "twenty");

    /** The limit in the first of these texts that sets one: a card's faces, or its only face. */
    public static CopyLimit of(String... oracleTexts) {
        for (String text : oracleTexts) {
            if (text == null) continue;
            Matcher wording = WORDING.matcher(text);
            if (!wording.find()) continue;
            if (wording.group(2) == null) return new CopyLimit(true, null);
            String number = wording.group(2).toLowerCase(Locale.ROOT);
            int max = Character.isDigit(number.charAt(0)) ? Integer.parseInt(number) : NUMBERS.indexOf(number);
            if (max > 0) return new CopyLimit(null, max);
        }
        return NONE;
    }
}
