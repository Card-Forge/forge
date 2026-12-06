package forge.interfaces;

import forge.card.MagicColor;
import forge.game.card.CardCollection;
import forge.game.card.CardView;
import forge.game.player.actions.PlayerAction;
import org.apache.commons.lang3.tuple.ImmutablePair;

import java.io.Serializable;
import java.util.List;
import java.util.Map;

public interface IMacroSystem {
    /** What the host's macro system is doing, sent to a netplay client so its macro buttons can show it. */
    record State(boolean replaying, boolean hasActions) implements Serializable { }

    void addRememberedAction(PlayerAction action);
    void repeatRememberedActions();
    default void cancelPlayback() { }
    default void cancelCurrentMacro() { cancelPlayback(); }
    /** The player gets priority with an empty stack: the inputs since the last such prompt become the loop to repeat. */
    default void onEmptyStackPriority() { }
    /** The game was rewound, so the remembered loop no longer matches it. */
    default void forgetLoop() { }
    default boolean isReplaying() { return false; }
    default boolean hasRememberedActions() { return false; }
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
    String playbackText();
}
