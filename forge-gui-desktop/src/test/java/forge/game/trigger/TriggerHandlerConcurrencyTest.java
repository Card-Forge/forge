package forge.game.trigger;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import forge.ai.AITest;
import forge.game.Game;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class TriggerHandlerConcurrencyTest extends AITest {

    @Test(timeOut = 20000)
    public void activeTriggerReadUsesSnapshotWhileRegistryIsRebuilt() throws Exception {
        final Game game = initAndCreateGame();
        final Player player = game.getPlayers().get(0);
        final List<Card> manaFlares = addCards("Mana Flare", 2, player);
        final Card land = addCard("Forest", player);
        game.getAction().checkStateEffects(true);

        final Trigger firstTrigger = findTapsForManaTrigger(manaFlares.get(0));
        final Trigger secondTrigger = findTapsForManaTrigger(manaFlares.get(1));
        final TriggerHandler handler = game.getTriggerHandler();
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(land);
        runParams.put(AbilityKey.Activator, player);
        runParams.put(AbilityKey.Produced, "G");

        handler.resetActiveTriggers(false, null);
        AssertJUnit.assertEquals(2, handler.getActiveTrigger(TriggerType.TapsForMana, runParams).size());

        // Registering an already-active trigger must not add a duplicate ID.
        AssertJUnit.assertFalse(handler.registerOneTrigger(firstTrigger));
        AssertJUnit.assertFalse(handler.registerOneTrigger(secondTrigger));
        AssertJUnit.assertEquals(2, handler.getActiveTrigger(TriggerType.TapsForMana, runParams).size());

        // Removing and re-registering a trigger must restore the expected active set.
        handler.clearActiveTriggers(secondTrigger.getHostCard(), null);
        AssertJUnit.assertEquals(1, handler.getActiveTrigger(TriggerType.TapsForMana, runParams).size());
        AssertJUnit.assertTrue(handler.registerOneTrigger(secondTrigger));
        AssertJUnit.assertFalse(handler.registerOneTrigger(secondTrigger));

        // Put a blocking trigger first so the reader pauses inside canRunTrigger(), after
        // taking its snapshot but before it advances to the next list element.
        handler.clearActiveTriggers(firstTrigger.getHostCard(), null);
        handler.clearActiveTriggers(secondTrigger.getHostCard(), null);
        final CountDownLatch triggerCheckEntered = new CountDownLatch(1);
        final CountDownLatch continueTriggerCheck = new CountDownLatch(1);
        final Trigger blockingTrigger = new BlockingTapsForManaTrigger(
                firstTrigger.getHostCard(), triggerCheckEntered, continueTriggerCheck);
        AssertJUnit.assertTrue(handler.registerOneTrigger(blockingTrigger));
        AssertJUnit.assertTrue(handler.registerOneTrigger(secondTrigger));

        final ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            final Future<List<Trigger>> reader = executor.submit(
                    () -> handler.getActiveTrigger(TriggerType.TapsForMana, runParams));
            try {
                AssertJUnit.assertTrue("Reader did not reach the blocking trigger",
                        triggerCheckEntered.await(5, TimeUnit.SECONDS));

                // Mutate the same registry while the reader is paused in trigger evaluation.
                handler.clearActiveTriggers(secondTrigger.getHostCard(), null);
                AssertJUnit.assertTrue(handler.registerOneTrigger(secondTrigger));
                handler.resetActiveTriggers(false, null);
            } finally {
                continueTriggerCheck.countDown();
            }

            final List<Trigger> readResult = reader.get(5, TimeUnit.SECONDS);
            final Set<Integer> readIds = new HashSet<>();
            for (final Trigger trigger : readResult) {
                AssertJUnit.assertTrue("Duplicate ID in read snapshot: " + trigger.getId(),
                        readIds.add(trigger.getId()));
            }
            AssertJUnit.assertEquals(Set.of(blockingTrigger.getId(), secondTrigger.getId()), readIds);
        } finally {
            continueTriggerCheck.countDown();
            executor.shutdownNow();
            AssertJUnit.assertTrue("Reader thread did not terminate", executor.awaitTermination(5, TimeUnit.SECONDS));
        }

        // A rebuild after the concurrent read must contain exactly the real card triggers.
        handler.resetActiveTriggers(false, null);
        final List<Trigger> rebuilt = handler.getActiveTrigger(TriggerType.TapsForMana, runParams);
        final Set<Integer> expectedIds = Set.of(firstTrigger.getId(), secondTrigger.getId());
        final Set<Integer> rebuiltIds = new HashSet<>();
        for (final Trigger trigger : rebuilt) {
            AssertJUnit.assertTrue("Duplicate ID after rebuild: " + trigger.getId(), rebuiltIds.add(trigger.getId()));
        }
        AssertJUnit.assertEquals(expectedIds, rebuiltIds);
    }

    private static Trigger findTapsForManaTrigger(final Card card) {
        for (final Trigger trigger : card.getTriggers()) {
            if (trigger.getMode() == TriggerType.TapsForMana) {
                return trigger;
            }
        }
        throw new AssertionError(card.getName() + " is missing its TapsForMana trigger");
    }

    private static final class BlockingTapsForManaTrigger extends Trigger {
        private final CountDownLatch entered;
        private final CountDownLatch proceed;

        private BlockingTapsForManaTrigger(final Card host, final CountDownLatch entered,
                final CountDownLatch proceed) {
            super(triggerParams(), host, false);
            setMode(TriggerType.TapsForMana);
            this.entered = entered;
            this.proceed = proceed;
        }

        private static Map<String, String> triggerParams() {
            final Map<String, String> params = new HashMap<>();
            params.put("Mode", TriggerType.TapsForMana.toString());
            params.put("TriggerZones", "Battlefield");
            return params;
        }

        @Override
        public boolean performTest(final Map<AbilityKey, Object> runParams) {
            entered.countDown();
            try {
                if (!proceed.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out waiting to continue trigger evaluation");
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting to continue trigger evaluation", e);
            }
            return true;
        }

        @Override
        public void setTriggeringObjects(final Map<AbilityKey, Object> objects,
                final Map<AbilityKey, Object> runParams) {
            // The test trigger only needs to participate in the active-trigger query.
        }

        @Override
        public SpellAbility ensureAbility() {
            return null;
        }

        @Override
        public String getImportantStackObjects(final SpellAbility sa) {
            return "";
        }
    }
}
