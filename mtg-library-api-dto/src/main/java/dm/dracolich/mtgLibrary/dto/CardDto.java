package dm.dracolich.mtgLibrary.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import dm.dracolich.mtgLibrary.dto.enums.Format;
import dm.dracolich.mtgLibrary.dto.enums.Legality;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CardDto {
    private String id;
    @JsonProperty("oracle_id")
    private String oracleId;
    private String name;
    private Set<String> keywords;
    private Map<Format, Legality> legalities;
    private String layout;
    private Boolean reserved;
    /** True when the card's own text allows any number of copies in a deck, such as Relentless Rats. */
    @JsonProperty("any_number_in_deck")
    private Boolean anyNumberInDeck;
    /** The most copies a deck may hold, when the card's own text gives a number, such as Seven Dwarves. */
    @JsonProperty("max_in_deck")
    private Integer maxInDeck;
    @JsonProperty("first_release_date")
    private LocalDate firstReleaseDate;
    @JsonProperty("edhrec_rank")
    private Integer edhrecRank;
    @JsonProperty("penny_rank")
    private Integer pennyRank;
    private Boolean multiface;
    @JsonProperty("default_face")
    private CardFaceDto defaultFace;
    @JsonProperty("flipped_face")
    private CardFaceDto flippedFace;
    @JsonProperty("all_parts")
    private List<RelatedCardPartDto> allParts;
    @JsonProperty("default_art")
    private ArtPropertyDto defaultArt;
    // Whether the card can be a Commander deck's commander, and what it can be paired with:
    // partner, partner_with:<name>, partner_group:<name>, friends_forever, choose_a_background,
    // background, doctors_companion, doctor.
    @JsonProperty("can_be_commander")
    private Boolean canBeCommander;
    private Set<String> pairings;
}
