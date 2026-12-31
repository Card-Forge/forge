package forge.interfaces;

import forge.card.MagicColor;
import forge.game.card.CardCollection;
import forge.game.card.CardView;
import forge.game.player.actions.PlayerAction;
import forge.game.spellability.SpellAbility;
import org.apache.commons.lang3.tuple.ImmutablePair;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

public interface IMacroSystem {
    /** What the host's macro system is doing, sent to a netplay client so its macro buttons can show it. */
    record State(boolean replaying, boolean paused, boolean hasActions) implements Serializable { }

    void addRememberedAction(PlayerAction action);
    void repeatRememberedActions();
    default void cancelPlayback() { }
    /** The OK button during playback: pauses at the player's next priority prompt, then plays on to the following one per press. */
    default void pauseOrStepPlayback() { }
    default void cancelCurrentMacro() { cancelPlayback(); }
    /** The player gets priority with an empty stack: the inputs since the last such prompt become the loop to repeat. */
    default void onEmptyStackPriority() { }
    /** The game was rewound, so playback stops and this turn's inputs no longer match it. */
    default void forgetLoop() { }
    default boolean isReplaying() { return false; }
    default boolean isPaused() { return false; }
    default boolean hasRememberedActions() { return false; }
    /** Repeat Actions starts a repeat, or resumes a paused one. */
    default boolean canRepeat() { return hasRememberedActions() && (!isReplaying() || isPaused()); }
    default void applyState(final State state) { }
    default Boolean consumeRememberedConfirm(final CardView card) { return null; }
    default Byte consumeRememberedColorChoice(final List<MagicColor.Color> choices) { return null; }
    default Map<Byte, Integer> consumeRememberedManaCombo(final List<MagicColor.Color> choices,
                                                          final int manaAmount, final boolean different) {
        return null;
    }
    default List<String> consumeRememberedModeChoice(final List<String> choices, final int min, final int num,
                                                     final boolean allowRepeat) {
        return null;
    }
    default List<String> consumeRememberedAbilityOrder(final List<String> choices) { return null; }
    default ImmutablePair<CardCollection, CardCollection> consumeRememberedScry(final CardCollection topN) { return null; }
    /** While playback clicks a recorded mana source, the one of these mana abilities that was picked when it was recorded. */
    default SpellAbility rememberedManaAbility(final List<SpellAbility> choices) { return null; }
    String playbackText();
}
