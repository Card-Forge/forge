package forge.ai;

import static org.testng.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;

import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * ChangeZone with {@code Reorder$ True} asks the player to order the moved cards. With fewer than two cards there
 * is no order to choose, so it should not ask.
 */
public class ChangeZoneReorderTest extends AITest {

    /** Records the size of every order prompt and keeps the given order. */
    private static class Recording extends PlayerControllerAi {
        final List<Integer> orderPromptSizes = new ArrayList<>();

        Recording(final Game game, final Player p) {
            super(game, p, p.getLobbyPlayer());
        }

        @Override
        public CardCollectionView orderMoveToZoneList(final CardCollectionView cards, final ZoneType destinationZone,
                final SpellAbility source) {
            orderPromptSizes.add(cards.size());
            return cards;
        }
    }

    private Player emptyPlayer(final Game game) {
        final Player p = game.getPlayers().get(1);
        p.getZone(ZoneType.Hand).removeAllCards(true);
        p.getZone(ZoneType.Library).removeAllCards(true);
        return p;
    }

    private Recording resolve(final Game game, final Player p, final SpellAbility sa) {
        sa.setActivatingPlayer(p);
        final Recording controller = new Recording(game, p);
        p.runWithController(() -> AbilityUtils.resolve(sa), controller);
        return controller;
    }

    private Recording castBrainstorm(final Game game, final Player p) {
        final Card brainstorm = createCard("Brainstorm", p);
        return resolve(game, p, brainstorm.getFirstSpellAbility());
    }

    @Test
    public void brainstormPuttingTwoBackAsksForTheirOrder() {
        final Game game = initAndCreateGame();
        final Player p = emptyPlayer(game);
        fillLibrary(p, 10);

        final Recording c = castBrainstorm(game, p);

        assertEquals(p.getCardsIn(ZoneType.Hand).size(), 1);
        assertEquals(c.orderPromptSizes, List.of(2));
    }

    @Test
    public void brainstormPuttingOneBackDoesNotAskForAnOrder() {
        final Game game = initAndCreateGame();
        final Player p = emptyPlayer(game);
        fillLibrary(p, 1); // draws only one card, so only one can go back

        final Recording c = castBrainstorm(game, p);

        assertEquals(p.getCardsIn(ZoneType.Library).size(), 1, "the drawn card went back");
        assertEquals(c.orderPromptSizes, List.of(), "one card has no order to choose");
    }

    @Test
    public void brainstormPuttingNothingBackDoesNotAskForAnOrder() {
        final Game game = initAndCreateGame();
        final Player p = emptyPlayer(game); // empty library and hand: nothing drawn, nothing to put back

        final Recording c = castBrainstorm(game, p);

        assertEquals(c.orderPromptSizes, List.of(), "no cards have no order to choose");
    }

    @Test
    public void goblinRecruiterFindingOneGoblinDoesNotAskForAnOrder() {
        final Game game = initAndCreateGame();
        final Player p = emptyPlayer(game);
        fillLibrary(p, 5);
        addCardToZone("Goblin Piker", p, ZoneType.Library);
        final Card recruiter = addCard("Goblin Recruiter", p);

        final Recording c = resolve(game, p, recruiter.getTriggers().getFirst().ensureAbility());

        assertEquals(p.getCardsIn(ZoneType.Library).getFirst().getName(), "Goblin Piker", "the Goblin went on top");
        assertEquals(c.orderPromptSizes, List.of(), "one card has no order to choose");
    }
}
