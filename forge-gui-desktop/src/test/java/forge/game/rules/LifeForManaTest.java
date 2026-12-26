package forge.game.rules;

import static org.testng.AssertJUnit.assertEquals;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Porcelain Legionnaire costs {2}{W/P}: {W/P} is one white mana or 2 life. Nurturing Peatland is "{T}, Pay 1 life: Add {B}
 * or {G}". A player can't pay more life than they have (CR 119.4), and a cast that can't be paid is reversed with all that
 * was paid for it (CR 733.1). The automatic payment does this: the AI's, and that of a person who presses Auto.
 */
public class LifeForManaTest extends AITest {
    private Game game;
    private Player me;
    private Card legionnaire;

    private void start(final int life, final String... permanents) {
        game = initAndCreateGame();
        me = game.getPlayers().get(1);
        for (final String name : permanents) {
            addCard(name, me).setSickness(false);
        }
        legionnaire = addCardToZone("Porcelain Legionnaire", me, ZoneType.Hand);
        game.getPlayers().forEach(p -> fillLibrary(p, 20));
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, me);
        game.getAction().checkStateEffects(true);
        me.setLife(life, null);
    }

    /** Tries to cast it if the automatic payment says that it can be paid for, as it does before a cast. */
    private boolean cast() {
        final SpellAbility sa = legionnaire.getFirstSpellAbility();
        sa.setActivatingPlayer(me);
        final boolean cast = forge.ai.ComputerUtilCost.canPayCost(sa, me, false) && ComputerUtil.handlePlayingSpellAbility(me, sa, null);
        legionnaire = game.getCardState(legionnaire);
        return cast;
    }

    /** At 3 life the two lands (1 life each) and {W/P} (2 life) take 4: it can't be cast, and nothing is lost. */
    @Test
    public void lifeForTheLandsAndForPhyrexianManaCountTogether() {
        start(3, "Nurturing Peatland", "Nurturing Peatland");
        final boolean cast = cast();
        assertEquals("life after a cast that can't be paid for (cast: " + cast + ")", 3, me.getLife());
        assertEquals("still in the hand", ZoneType.Hand, legionnaire.getZone().getZoneType());
        assertEquals("untapped lands", 2, me.getLandsInPlay().stream().filter(c -> !c.isTapped()).count());
    }

    /**
     * A payment that stops halfway: Skirge Familiar ("Discard a card: Add {B}") is planned with the Legionnaire itself, the
     * only card in hand, which is on the stack as it is paid for. Vilis: "Whenever you lose life, draw that many cards."
     */
    @Test
    public void aReversedCastGivesTheLifeBack() {
        start(20, "Forest", "Skirge Familiar", "Vilis, Broker of Blood");
        final boolean cast = cast();
        assertEquals("not cast", false, cast);
        assertEquals("life after the reversed cast", 20, me.getLife());
        assertEquals("life lost this turn", 0, me.getLifeLostThisTurn());
        playUntilStackClear(game);
        assertEquals("the hand: the Legionnaire, and no card drawn", 1, me.getCardsIn(ZoneType.Hand).size());
    }
}
