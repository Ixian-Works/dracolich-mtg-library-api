package dm.dracolich.mtgLibrary.dto.enums;

/**
 * How a card's types, or its subtypes, are compared with the ones a search selects.
 * With Creature and Instant selected:
 */
public enum TypeMatch {
    /** One face of the card has every selected value: an Artifact Creature for Artifact and Creature. */
    ALL,
    /** Either face of the card has at least one selected value: every creature and every instant. */
    ANY
}
