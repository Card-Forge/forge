package forge.gamesimulationtests.priority;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.testng.annotations.Test;

import forge.ai.ComputerUtilMana;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.cost.CostPartMana;
import forge.game.mana.ManaConversionMatrix;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * A human who cancels a cast after tapping artifacts for improvise gets them back untapped: the cast is taken back to
 * the undo checkpoint of the priority prompt it was started from.
 */
public class CancelledImproviseCastTest extends PriorityTestBase {

    /** Casts the way PlayerControllerHuman does, with an undo checkpoint at every priority prompt. */
    private class HumanLikeController extends ScriptedController {
        /** One entry per cast: whether to cancel it while paying the mana. */
        final Deque<Boolean> cancels = new ArrayDeque<>();
        boolean cancelThisCast;
        int attempts;
        /** After the first cast, prompt the way a running macro does: without a checkpoint. */
        boolean macroAfterFirstCast;

        HumanLikeController(final Player p) {
            super(p);
        }

        @Override
        public List<SpellAbility> chooseSpellAbilityToPlay() {
            if (macroAfterFirstCast && attempts > 0) {
                getGame().getUndoManager().skipCheckpoint();
            } else {
                getGame().getUndoManager().checkpoint(getGame(), player);
            }
            return super.chooseSpellAbilityToPlay();
        }

        @Override
        public boolean playChosenSpellAbility(final SpellAbility sa) {
            attempts++;
            cancelThisCast = Boolean.TRUE.equals(cancels.poll());
            return PlaySpellAbility.playSpellAbility(this, player, sa);
        }

        @Override
        public boolean payManaCost(final ManaCost toPay, final CostPartMana costPartMana, final SpellAbility sa,
                final String prompt, final ManaConversionMatrix matrix, final boolean effect) {
            return PlaySpellAbility.payManaCost(this, toPay, costPartMana, sa, player, prompt, matrix, effect);
        }

        @Override
        public boolean applyManaToCost(final ManaCostBeingPaid toPay, final SpellAbility ability, final String prompt,
                final ManaConversionMatrix matrix, final boolean effect) {
            return !cancelThisCast && ComputerUtilMana.payManaCost(toPay, ability, player, effect);
        }

        /** Taps as many untapped artifacts as there is generic mana to pay. */
        @Override
        public Map<Card, ManaCostShard> chooseCardsForConvokeOrImprovise(final SpellAbility sa, final ManaCost manaCost,
                final CardCollectionView untappedCards, final boolean artifacts, final boolean creatures, final Integer maxReduction) {
            final Map<Card, ManaCostShard> out = new HashMap<>();
            for (final Card c : untappedCards) {
                if (out.size() < manaCost.getGenericCost()) {
                    out.put(c, ManaCostShard.GENERIC);
                }
            }
            return out;
        }
    }

    private HumanLikeController setUpHuman() {
        setUpGame();
        final HumanLikeController human = new HumanLikeController(a);
        a.dangerouslySetController(human);
        return human;
    }

    private void castInventor(final HumanLikeController human, final boolean cancel) {
        final Card inventor = addCardToZone("Bastion Inventor", a, ZoneType.Hand);
        human.actions.add(inventor.getFirstSpellAbility());
        human.cancels.add(cancel);
    }

    @Test(timeOut = 60000)
    public void cancelledCastUntapsTheImprovisedArtifact() {
        final HumanLikeController human = setUpHuman();
        final Card island = addCard("Island", a);
        final Card relic = addCard("Darksteel Relic", a);
        castInventor(human, true);

        runUntil(() -> human.attempts == 1, "the cast");

        assertFalse(relic.isTapped(), "the artifact tapped for improvise untaps with the cancelled cast\n" + log);
        assertFalse(island.isTapped());
        assertEquals(count("Bastion Inventor", ZoneType.Hand), 1, "the spell is back in hand\n" + log);
        assertTrue(game.getStack().isEmpty());
    }

    @Test(timeOut = 60000)
    public void castThatGoesThroughKeepsItsArtifactsTapped() {
        final HumanLikeController human = setUpHuman();
        final Card island = addCard("Island", a);
        final List<Card> relics = lands("Darksteel Relic", a, 6);
        castInventor(human, false);
        // started from the prompt after the first cast, so cancelling it goes back to there
        castInventor(human, true);

        runUntil(() -> human.attempts == 2, "both casts");

        int tapped = 0;
        for (final Card c : relics) {
            tapped += c.isTapped() ? 1 : 0;
        }
        assertEquals(tapped, 5, "only the artifacts of the cast that went through stay tapped\n" + log);
        assertTrue(island.isTapped());
        assertEquals(count("Bastion Inventor", ZoneType.Hand), 1, "only the cancelled one is back in hand\n" + log);
    }

    @Test(timeOut = 60000)
    public void cancelWithoutPromptCheckpointKeepsEarlierCast() {
        final HumanLikeController human = setUpHuman();
        human.macroAfterFirstCast = true;
        addCard("Island", a);
        lands("Darksteel Relic", a, 6);
        castInventor(human, false);
        // the prompt this one is started from has no checkpoint, so the older one must not be restored
        castInventor(human, true);

        runUntil(() -> human.attempts == 2, "both casts");

        assertEquals(count("Bastion Inventor", ZoneType.Hand), 1, "only the cancelled one is back in hand\n" + log);
        assertEquals(count("Bastion Inventor", ZoneType.Stack) + count("Bastion Inventor", ZoneType.Battlefield), 1,
                "the first cast is not taken back\n" + log);
    }
}
