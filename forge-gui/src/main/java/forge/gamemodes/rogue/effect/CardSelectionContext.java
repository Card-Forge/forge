package forge.gamemodes.rogue.effect;

/**
 * Mutable context for onCardSelection triggers (card rewards AND bazaar).
 * Effects accumulate into this object; the caller reads the final state.
 */
public class CardSelectionContext {
    public int extraMythics;
    public String rerollLabel; // null when rerolling is unavailable
    public int rerollCost;
    public int maxRerolls;
    public boolean firstRerollFree;
}
