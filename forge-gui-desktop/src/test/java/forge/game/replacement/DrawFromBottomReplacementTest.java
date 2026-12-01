package forge.game.replacement;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** Draw replacements acting on "that card" take the card the player would draw, the bottom one with River Song. */
public class DrawFromBottomReplacementTest extends AITest {

    private Game game;
    private Player me;
    private Player opp;
    private Card top;
    private Card bottom;

    private void newGame() {
        game = initAndCreateGame();
        me = game.getPlayers().get(1);
        opp = game.getPlayers().get(0);
        top = addCardToZone("Grizzly Bears", me, ZoneType.Library);
        addCardToZone("Runeclaw Bear", me, ZoneType.Library);
        bottom = addCardToZone("Island", me, ZoneType.Library);
        AssertJUnit.assertSame(top, me.getCardsIn(ZoneType.Library).getFirst());
        AssertJUnit.assertSame(bottom, me.getCardsIn(ZoneType.Library).getLast());
    }

    private void settle() {
        game.getAction().checkStateEffects(true);
    }

    private boolean inZone(Card c, ZoneType zone) {
        return game.getCardState(c).isInZone(zone);
    }

    private void resolve(String script, Card host) {
        SpellAbility sa = AbilityFactory.getAbility(script, host);
        sa.setActivatingPlayer(me);
        AbilityUtils.resolve(sa);
        settle();
    }

    /** Fails if Uba Mask exiles the top card while River Song makes its controller draw from the bottom. */
    @Test
    public void ubaMaskExilesTheBottomCardWithRiverSong() {
        newGame();
        addCard("Uba Mask", opp);
        addCard("River Song", me);
        settle();

        me.drawCard();
        settle();

        AssertJUnit.assertTrue("the bottom card was not exiled", inZone(bottom, ZoneType.Exile));
        AssertJUnit.assertTrue("the top card left the library", inZone(top, ZoneType.Library));
        AssertJUnit.assertTrue("the draw was not replaced", me.getCardsIn(ZoneType.Hand).isEmpty());
    }

    /** Fails if Uba Mask stops exiling the top card when nobody draws from the bottom. */
    @Test
    public void ubaMaskExilesTheTopCardWithoutRiverSong() {
        newGame();
        addCard("Uba Mask", opp);
        settle();

        me.drawCard();
        settle();

        AssertJUnit.assertTrue(inZone(top, ZoneType.Exile));
        AssertJUnit.assertTrue(inZone(bottom, ZoneType.Library));
    }

    /** Fails if an opponent's River Song changes which card Uba Mask exiles for me. */
    @Test
    public void anOpponentsRiverSongDoesNotChangeMyDraws() {
        newGame();
        addCard("Uba Mask", me);
        addCard("River Song", opp);
        settle();

        me.drawCard();
        settle();

        AssertJUnit.assertTrue(inZone(top, ZoneType.Exile));
        AssertJUnit.assertTrue(inZone(bottom, ZoneType.Library));
    }

    /** Fails if Zur's Weirding reveals and moves the top card while River Song makes its controller draw from the bottom. */
    @Test
    public void zursWeirdingUsesTheBottomCardWithRiverSong() {
        newGame();
        addCard("Zur's Weirding", opp);
        addCard("River Song", me);
        settle();

        me.drawCard();
        settle();

        // whether the opponent pays 2 life or not, the bottom card goes to the graveyard or to the hand
        AssertJUnit.assertFalse("the bottom card is still in the library", inZone(bottom, ZoneType.Library));
        AssertJUnit.assertTrue("the top card left the library", inZone(top, ZoneType.Library));
    }

    /** Fails if PeekAndReveal ignores FromBottom. */
    @Test
    public void peekAndRevealFollowsFromBottom() {
        newGame();
        Card host = addCard("Island", me);
        String peek = "DB$ PeekAndReveal | Defined$ You | NoPeek$ True | RememberRevealed$ True";

        resolve(peek + " | FromBottom$ IfDrawsFromBottom", host);
        AssertJUnit.assertTrue("not drawing from the bottom, so the top card is revealed", host.isRemembered(top));
        host.clearRemembered();

        resolve(peek + " | FromBottom$ True", host);
        AssertJUnit.assertTrue(host.isRemembered(bottom));
        host.clearRemembered();

        addCard("River Song", me);
        settle();
        resolve(peek + " | FromBottom$ IfDrawsFromBottom", host);
        AssertJUnit.assertTrue(host.isRemembered(bottom));
    }

    /** Fails if Dig's FromBottom$ True stops taking the bottom card, or IfDrawsFromBottom takes it without River Song. */
    @Test
    public void digFollowsFromBottom() {
        newGame();
        Card host = addCard("Island", me);
        String dig = "DB$ Dig | Defined$ You | DigNum$ 1 | ChangeNum$ All | DestinationZone$ Exile";

        resolve(dig + " | FromBottom$ IfDrawsFromBottom", host);
        AssertJUnit.assertTrue(inZone(top, ZoneType.Exile));

        resolve(dig + " | FromBottom$ True", host);
        AssertJUnit.assertTrue(inZone(bottom, ZoneType.Exile));
    }
}
