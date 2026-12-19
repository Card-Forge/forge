package forge.gamemodes.rogue;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import forge.card.CardDb;
import forge.card.CardMockTestCase;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.gamemodes.rogue.effect.AetherEffect;
import forge.item.PaperCard;
import forge.model.FModel;
import forge.util.Localizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.mockito.Mockito;
import org.testng.annotations.Test;

public class CardRewardHelperTest extends CardMockTestCase {

    @Test
    public void rerollThenClaimReward() {
        List<PaperCard> rewardCards = createRewardCards();
        PaperCard chosenCard = rewardCards.get(0);
        int expectedRerollCost = 3;
        RogueRun run = createRun(rewardCards, 2 * expectedRerollCost);
        AtomicBoolean reroll = new AtomicBoolean(true);

        List<PaperCard> chosenCards = CardRewardHelper.runReward(run, (title, cards, maxSelections,
                rerollLabel, rerollCost, rerollEnabled, gold) -> {
            assertEquals(rerollCost, expectedRerollCost);
            if (reroll.getAndSet(false)) {
                assertTrue(rerollEnabled);
                return null;
            }
            assertTrue(gold >= rerollCost);
            assertFalse(rerollEnabled);
            assertTrue(cards.contains(chosenCard));
            return List.of(chosenCard);
        }, false, null, null);

        assertEquals(chosenCards, List.of(chosenCard));
        assertEquals(run.getCurrentGold(), expectedRerollCost);
        assertEquals(run.getCurrentDeck().getMain().count(chosenCard), 1);

        // Draw without the owned-card filter so it cannot hide a failed pool removal.
        List<PaperCard> remaining = run.getSelectedRogueDeck().drawRewardOptions(rewardCards.size(), null);
        assertEquals(remaining.size(), rewardCards.size() - 1);
        assertEquals(Set.copyOf(remaining), Set.copyOf(rewardCards.subList(1, rewardCards.size())));
    }

    @Test
    public void spectralExpanderMakesFirstRerollFreeWithinTheLimit() {
        List<PaperCard> rewardCards = createRewardCards();
        PaperCard chosenCard = rewardCards.get(0);
        RogueRun run = createRun(rewardCards, 6);
        RogueMetaProgress progress = Mockito.mock(RogueMetaProgress.class);
        Mockito.when(progress.getActiveAetherEffects()).thenReturn(Set.of(AetherEffect.SPECTRAL_EXPANDER));
        Mockito.when(progress.getAetherEffectRank(AetherEffect.SPECTRAL_EXPANDER)).thenReturn(1);
        run.snapshotAetherEffects(progress);

        Localizer localizer = Localizer.getInstance();
        Mockito.when(localizer.getMessage("lblRogueRerollsRemaining", 2)).thenReturn("Reroll (2 left)");
        Mockito.when(localizer.getMessage("lblRoguePaidRerollsRemaining", 1, 3)).thenReturn("Reroll (1 left): 3");
        Mockito.when(localizer.getMessage("lblRoguePaidRerollsRemaining", 0, 3)).thenReturn("Reroll (0 left): 3");

        record RerollOffer(String label, int cost, boolean enabled, int gold) {}
        List<RerollOffer> offers = new ArrayList<>();
        List<PaperCard> chosenCards = CardRewardHelper.runReward(run, (title, cards, maxSelections,
                rerollLabel, rerollCost, rerollEnabled, gold) -> {
            offers.add(new RerollOffer(rerollLabel, rerollCost, rerollEnabled, gold));
            return offers.size() <= 2 ? null : List.of(chosenCard);
        }, false, null, null);

        assertEquals(offers, List.of(new RerollOffer("Reroll (2 left)", 0, true, 6),
            new RerollOffer("Reroll (1 left): 3", 3, true, 6), new RerollOffer("Reroll (0 left): 3", 3, false, 3)));
        assertEquals(chosenCards, List.of(chosenCard));
        assertEquals(run.getCurrentGold(), 3);
    }

    @Test
    public void skippedRewardsReturnAfterReshuffle() {
        List<PaperCard> rewardCards = createRewardCards();
        RogueRun run = createRun(rewardCards, 0);

        List<PaperCard> skippedCards = CardRewardHelper.runReward(run, (title, cards, maxSelections,
                rerollLabel, rerollCost, rerollEnabled, gold) -> {
            assertEquals(Set.copyOf(cards), Set.copyOf(rewardCards));
            return List.of();
        }, false, null, null);

        assertTrue(skippedCards.isEmpty());
        RogueDeck deck = run.getSelectedRogueDeck();
        assertTrue(deck.getRewardPoolCards().isEmpty());
        List<PaperCard> reshuffled = deck.drawRewardOptions(rewardCards.size(), null);
        assertEquals(reshuffled.size(), rewardCards.size());
        assertEquals(Set.copyOf(reshuffled), Set.copyOf(rewardCards));
    }

    private RogueRun createRun(List<PaperCard> rewardCards, int gold) {
        Mockito.when(Localizer.getInstance().getMessage(Mockito.eq("lblRoguePaidRerollsRemaining"),
            Mockito.anyInt(), Mockito.anyInt())).thenReturn(MOCKED_LOCALISED_STRING);

        CardPool rewardPool = new CardPool();
        rewardPool.add(rewardCards);
        RogueDeck rogueDeck = new RogueDeck();
        // This fixture has no curated commander and should skip Codex tracking.
        rogueDeck.setExperimental(true);
        rogueDeck.setStartDeck(new Deck("Test Deck"));
        rogueDeck.setRewardPool(rewardPool);

        RogueRun run = new RogueRun(rogueDeck);
        run.setCurrentGold(gold);
        return run;
    }

    private List<PaperCard> createRewardCards() {
        CardDb cards = FModel.getMagicDb().getCommonCards();
        // A normal offer draws six nonmythics and one mythic, exhausting this pool.
        return List.of(cards.getCard("Sol Ring", "MOC"), cards.getCard("Hedron Archive", "BFZ"),
            cards.getCard("Runeclaw Bear", "M10"), cards.getCard("Thraben Inspector", "SOI"),
            cards.getCard("Serra Angel", "M10"), cards.getCard("Lightning Bolt", "M10"),
            cards.getCard("Atraxa, Grand Unifier", "ONE"));
    }
}
