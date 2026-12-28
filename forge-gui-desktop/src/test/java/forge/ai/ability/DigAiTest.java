package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.ComputerUtil;
import forge.ai.SpellApiToAi;
import forge.ai.simulation.ActivationGuard;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

public class DigAiTest extends AITest {
    private static final String JUNK = "c_a_junk_sac_exileplay";
    private Player ai;

    /** The AI's first main phase with an empty hand, this many Treasures and a library of one card only. */
    private SpellAbility startWith(final String source, final int treasures, final String library) {
        final Game game = initAndCreateGame();
        ai = game.getPlayers().get(1);
        for (int i = 0; i < 20; i++) {
            addCardToZone(library, ai, ZoneType.Library);
        }
        for (final Card treasure : addTokens("c_a_treasure_sac", treasures, ai)) {
            treasure.setSVar("SacMe", "1"); // the AI gives them up for a cost
        }
        final Card card = JUNK.equals(source) ? addToken(source, ai) : addCard(source, ai);
        if (card.isPlaneswalker()) {
            card.setCounters(CounterEnumType.LOYALTY, 8);
        }
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);
        final SpellAbility exile = card.getSpellAbilities().stream().filter(sa -> sa.getApi() == ApiType.Dig).findFirst().orElseThrow();
        exile.setActivatingPlayer(ai);
        return exile;
    }

    /** What the AI's own logic says, which the search must not overrule. */
    private boolean wants(final SpellAbility sa) {
        final boolean wants = SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay();
        assertEquals(ActivationGuard.problem(ai, sa) == null, wants);
        return wants;
    }

    @DataProvider
    public Object[][] boards() {
        return new Object[][] {
                // one Treasure to exile a card and six to cast it
                {"Professional Face-Breaker", 6, "Craw Wurm", null, null, false},
                {"Professional Face-Breaker", 7, "Craw Wurm", null, null, true},
                // the land drop
                {"Heroes for Hire", 1, "Forest", null, null, true},
                // the mana for the card in hand, not to be spent on looking for a land
                {"Professional Face-Breaker", 6, "Forest", "Craw Wurm", null, false},
                {"Professional Face-Breaker", 7, "Forest", "Craw Wurm", null, true},
                {"Professional Face-Breaker", 7, "Raging Goblin", "Craw Wurm", null, false},
                // the sacrifice itself is worth something
                {JUNK, 0, "Raging Goblin", null, null, false},
                {JUNK, 0, "Raging Goblin", null, "Mayhem Devil", true},
                // loyalty
                {"Jaya, Fiery Negotiator", 0, "Craw Wurm", null, null, false},
        };
    }

    @Test(dataProvider = "boards")
    public void givesSomethingUpOnlyForACardItCanPlay(final String source, final int treasures, final String library,
            final String inHand, final String inPlay, final boolean expected) {
        final SpellAbility sa = startWith(source, treasures, library);
        if (inHand != null) {
            addCardToZone(inHand, ai, ZoneType.Hand);
        }
        if (inPlay != null) {
            addCard(inPlay, ai);
        }
        assertEquals(wants(sa), expected);
    }

    @DataProvider
    public Object[][] ultimates() {
        return new Object[][] {
                // her trigger deals 7 damage
                {"Chandra, Fire Artisan"},
                // an emblem
                {"Chandra, Dressed to Kill"},
        };
    }

    @Test(dataProvider = "ultimates")
    public void anUltimateDoesMoreThanExile(final String planeswalker) {
        final Card chandra = startWith(planeswalker, 0, "Craw Wurm").getHostCard();
        final SpellAbility ultimate = chandra.getSpellAbilities().stream().filter(sa -> sa.hasParam("Ultimate")).findFirst().orElseThrow();
        ultimate.setActivatingPlayer(ai);
        assertTrue(wants(ultimate));
    }

    @Test
    public void cardsExiledBeforeNeedTheirManaToo() {
        final SpellAbility sa = startWith("Professional Face-Breaker", 14, "Craw Wurm");
        int exiled = 0;
        while (exiled < 14 && wants(sa)) {
            assertTrue(ComputerUtil.playNoStack(ai, sa, ai.getGame(), false));
            exiled++;
        }
        assertEquals(exiled, 2);
    }

    @DataProvider
    public Object[][] libraries() {
        return new Object[][] {{"Runeclaw Bear", false}, {"Forest", false}, {"Lightning Bolt", true}};
    }

    @Test(dataProvider = "libraries")
    public void onlyAnInstantCanBePlayedOnTheOpponentsTurn(final String library, final boolean expected) {
        final SpellAbility sa = startWith("Professional Face-Breaker", 5, library);
        ai.getGame().getPhaseHandler().devModeSet(PhaseType.MAIN1, ai.getSingleOpponent());
        assertEquals(wants(sa), expected);
    }
}
