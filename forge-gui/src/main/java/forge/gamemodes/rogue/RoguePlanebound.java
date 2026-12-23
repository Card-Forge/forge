package forge.gamemodes.rogue;

import forge.deck.Deck;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Data for a Planebound encounter. Represents a plane with its associated Planebound
 * commander and deck.
 *
 * Note: This is a regular class instead of a record to support XStream serialization.
 */
public class RoguePlanebound {
    static final int DEFAULT_AVATAR_INDEX = 1;

    private final String planeName;
    private final String planeboundName;
    private final String deckPath;
    private final int avatarIndex;
    private final RoguePlaneboundType type;
    private final int minRow;
    private final Deck generatedDeck;

    public RoguePlanebound(String planeName, String planeboundName, String deckPath,
                           int avatarIndex, RoguePlaneboundType type, int minRow) {
        this(planeName, planeboundName, deckPath, avatarIndex, type, minRow, null);
    }

    private RoguePlanebound(String planeName, String planeboundName, String deckPath,
                            int avatarIndex, RoguePlaneboundType type, int minRow, Deck generatedDeck) {
        this.planeName = planeName;
        this.planeboundName = planeboundName;
        this.deckPath = deckPath;
        this.avatarIndex = avatarIndex;
        this.type = type;
        this.minRow = minRow;
        this.generatedDeck = generatedDeck;
    }

    public static RoguePlanebound generated(Deck deck, String planeName, String deckPath,
                                            RoguePlaneboundType type, int minRow) {
        return new RoguePlanebound(planeName, deck.getName(), deckPath, randomAvatarIndex(), type, minRow, deck);
    }

    static int randomAvatarIndex() {
        return ThreadLocalRandom.current().nextInt(125); // Index 125 is the question-mark avatar.
    }

    public RoguePlanebound withPlane(String planeName) {
        return new RoguePlanebound(planeName, planeboundName, deckPath, avatarIndex, type, minRow, generatedDeck);
    }

    public boolean hasGeneratedDeck() {
        return generatedDeck != null;
    }

    Deck generatedDeck() {
        return generatedDeck;
    }

    public String planeName() {
        return planeName;
    }

    public String planeboundName() {
        return planeboundName;
    }

    public String deckPath() {
        return deckPath;
    }

    public int avatarIndex() {
        return avatarIndex;
    }

    public RoguePlaneboundType type() {
        return type;
    }

    /** Minimum one-based Planebound row; zero means unrestricted. */
    public int minRow() {
        return minRow;
    }

    @Override
    public String toString() {
        return planeName + " (" + planeboundName + ")";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RoguePlanebound other)) return false;
        return deckPath != null && deckPath.equals(other.deckPath);
    }

    @Override
    public int hashCode() {
        return deckPath == null ? 0 : deckPath.hashCode();
    }
}
