package forge.game.ability;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class TextBoxExchangeTest extends AITest {

    private static boolean hasEtbCounterRep(Card c, String counterType) {
        for (ReplacementEffect re : c.getReplacementEffects()) {
            SpellAbility sa = re.getOverridingAbility();
            if (sa != null && sa.getApi() == ApiType.PutCounter && counterType.equals(sa.getParam("CounterType"))) {
                return true;
            }
        }
        return false;
    }

    private static void exchange(Card a, Card b) {
        SpellAbility sa = AbilityFactory.getAbility("DB$ ExchangeTextBox | Defined$ Self & Remembered", a);
        a.addRemembered(b);
        sa.setActivatingPlayer(a.getController());
        AbilityUtils.resolve(sa);
        a.clearRemembered();
    }

    @Test
    public void sagaLoreCounterReplacementIsNotPartOfTextBox() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        Card bears = addCard("Grizzly Bears", p);
        Card saga = addCard("Summon: Yojimbo", p);
        game.getAction().checkStateEffects(true);

        exchange(bears, saga);

        // bears gets the chapter abilities but not the Saga's ETB lore counter (CR 714.3a)
        AssertJUnit.assertTrue(bears.hasChapter());
        AssertJUnit.assertFalse(hasEtbCounterRep(bears, "LORE"));
        // the Saga keeps it, it's still a Saga
        AssertJUnit.assertTrue(hasEtbCounterRep(saga, "LORE"));
    }

    @Test
    public void planeswalkerLoyaltyReplacementIsNotPartOfTextBox() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        Card bears = addCard("Grizzly Bears", p);
        Card pw = addCard("Ajani Goldmane", p);
        game.getAction().checkStateEffects(true);

        exchange(bears, pw);

        AssertJUnit.assertFalse(hasEtbCounterRep(bears, "LOYALTY"));
        AssertJUnit.assertTrue(hasEtbCounterRep(pw, "LOYALTY"));
    }

    @Test
    public void deadpoolEnteringDoesNotGetLoreCounterFromSaga() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        addCard("Summon: Yojimbo", p);
        Card deadpool = addCardToZone("Deadpool, Trading Card", p, ZoneType.Hand);
        // AI declines Deadpool's optional choice, so add a mandatory exchange with the Saga as it enters
        deadpool.setSVar("TestExchange", "DB$ ExchangeTextBox | Defined$ Self & Valid Saga.Other");
        deadpool.addIntrinsicKeyword("ETBReplacement:Other:TestExchange");
        game.getAction().checkStateEffects(true);

        deadpool = game.getAction().moveToPlay(deadpool, null, null);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertTrue("exchange should have happened", deadpool.hasChapter());
        AssertJUnit.assertEquals(0, deadpool.getCounters(CounterEnumType.LORE));
        AssertJUnit.assertTrue(deadpool.isInPlay());
    }
}
