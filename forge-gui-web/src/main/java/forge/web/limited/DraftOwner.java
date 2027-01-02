package forge.web.limited;

import forge.deck.DeckGroup;

import java.util.function.Consumer;

/** Whoever a draft against the computer is played for when the Limited pages did not start it, such as a quest tournament. The drafted decks are kept under deckName. */
public record DraftOwner(String deckName, Consumer<DeckGroup> saved, Runnable discarded) {
}
