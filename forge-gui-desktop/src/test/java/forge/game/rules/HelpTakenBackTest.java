package forge.game.rules;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.Game;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.cost.CostPartMana;
import forge.game.mana.ManaConversionMatrix;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/** What was tapped for improvise or waterbend untaps when the payment isn't finished (CR 734.1). */
public class HelpTakenBackTest extends AITest {
    private Game game;
    private Player p;

    @BeforeMethod
    public void main2() {
        game = initAndCreateGame();
        p = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);
    }

    /** Taps the helpers for the cost, then gives up the rest of the payment. */
    private void giveUp(final SpellAbility ability, final Card... helpers) {
        final List<Card> tapped = new ArrayList<>();
        final PlayerControllerAi payer = new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public boolean payManaCost(final ManaCost toPay, final CostPartMana part, final SpellAbility sa, final String prompt,
                    final ManaConversionMatrix matrix, final boolean effect) {
                return PlaySpellAbility.payManaCost(this, toPay, part, sa, player, prompt, matrix, effect);
            }

            @Override
            public Map<Card, ManaCostShard> chooseCardsForConvokeOrImprovise(final SpellAbility sa, final ManaCost manaCost,
                    final CardCollectionView untapped, final boolean artifacts, final boolean creatures, final Integer max) {
                final Map<Card, ManaCostShard> chosen = new HashMap<>();
                List.of(helpers).forEach(c -> chosen.put(c, ManaCostShard.GENERIC));
                return chosen;
            }

            @Override
            public boolean applyManaToCost(final ManaCostBeingPaid toPay, final SpellAbility sa, final String prompt,
                    final ManaConversionMatrix matrix, final boolean effect) {
                List.of(helpers).stream().filter(Card::isTapped).forEach(tapped::add);
                return false;
            }
        };
        p.dangerouslySetController(payer);
        game.getAction().checkStateEffects(true);
        assertFalse(PlaySpellAbility.playSpellAbility(payer, p, ability));
        assertEquals(tapped, List.of(helpers));
        for (final Card helper : helpers) {
            assertFalse(helper.isTapped(), helper + " is tapped");
        }
    }

    @Test
    public void improviseWhenTheCastIsGivenUp() {
        final Card assembler = addCardToZone("Foundry Assembler", p, ZoneType.Hand);
        giveUp(assembler.getFirstSpellAbility(), addCard("Ornithopter", p));
        assertEquals(p.getCardsIn(ZoneType.Hand).size(), 1);
    }

    @Test
    public void waterbendWhenTheActivationIsGivenUp() {
        final Card iceberg = addCard("Aang's Iceberg", p);
        giveUp(findSAWithPrefix(iceberg, "Waterbend"), addCard("Ornithopter", p), addCard("Runeclaw Bear", p));
        assertTrue(iceberg.isInPlay());
    }
}
