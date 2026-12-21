package dm.dracolich.mtgLibrary.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dm.dracolich.mtgLibrary.dto.enums.CardFinish;
import dm.dracolich.mtgLibrary.dto.enums.Language;
import dm.dracolich.mtgLibrary.dto.enums.Rarity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One printing of a card, for the art scroller and for a screen that names printings
 * (Ixian-Works/dracolich-mtg-library-api#12). {@code id} is Scryfall's id for the printing, which
 * stays the same from one import to the next.
 */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class PrintingDto {
    private String id;
    @JsonProperty("card_id")
    private String cardId;
    private PrintingSetDto set;
    @JsonProperty("collector_number")
    private String collectorNumber;
    @JsonProperty("release_date")
    private LocalDate releaseDate;
    private Rarity rarity;
    private Language lang;
    private String artist;
    @JsonProperty("face_artists")
    private List<String> faceArtists;
    @JsonProperty("image_uris")
    private Map<String, String> imageUris;
    @JsonProperty("face_image_uris")
    private List<Map<String, String>> faceImageUris;
    private Map<String, Double> prices;
    private Set<CardFinish> finishes;
    @JsonProperty("frame_effects")
    private Set<String> frameEffects;
    @JsonProperty("promo_types")
    private Set<String> promoTypes;
    @JsonProperty("full_art")
    private Boolean fullArt;
    private Boolean textless;
    @JsonProperty("digital_only")
    private Boolean digitalOnly;

    /** The set a printing is in. {@code name} and {@code icon_svg_uri} are left out for a set the library doesn't have. */
    @Data
    @Builder
    @AllArgsConstructor
    @NoArgsConstructor
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class PrintingSetDto {
        private String code;
        private String name;
        @JsonProperty("icon_svg_uri")
        private String iconSvgUri;
    }
}
