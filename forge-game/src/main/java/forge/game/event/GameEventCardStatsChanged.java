package forge.game.event;

import java.util.Arrays;
import java.util.Collection;

import com.google.common.collect.Iterables;
import org.apache.commons.lang3.StringUtils;

import forge.game.card.Card;
import forge.game.card.CardView;
import forge.util.collect.FCollection;

/**
 * This means card's characteristics have changed on server, clients must re-request them
 */
public record GameEventCardStatsChanged(FCollection<CardView> cards) implements GameEvent {

    public GameEventCardStatsChanged(Card affected) {
        this(Arrays.asList(affected));
    }

    public GameEventCardStatsChanged(Collection<Card> affected) {
        this(CardView.getCollection(affected));
    }

    /* (non-Javadoc)
     * @see forge.game.event.GameEvent#visit(forge.game.event.IGameEventVisitor)
     */
    @Override
    public boolean isRedrawHint() {
        return true;
    }

    @Override
    public <T> T visit(IGameEventVisitor<T> visitor) {
        return visitor.visit(this);
    }

    @Override
    public String toString() {
        CardView card = Iterables.getFirst(cards, null);
        if (null == card)
            return "Card state changes: (empty list)";
        if (cards.size() == 1)
            return "Card state changes: " + card.getName() +
                  " (" + StringUtils.join(card.getCurrentState().getType(), ' ') + ") " +
                  card.getCurrentState().getPower() + "/" + card.getCurrentState().getToughness();
        else
            return "Card state changes: " + card.getName() +
                  " (" + StringUtils.join(card.getCurrentState().getType(), ' ') + ") " +
                  card.getCurrentState().getPower() + "/" + card.getCurrentState().getToughness() +
                  " and " + (cards.size() - 1) + " more";
    }

}
