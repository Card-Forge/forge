package forge.net.embedded;

import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameType;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.net.ProtocolGuiGame;
import forge.gamemodes.net.ProtocolMethod;
import forge.gamemodes.net.event.GuiGameEvent;
import forge.gui.FThreads;
import forge.interfaces.IDevModeCheats;
import forge.interfaces.IGameController;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.net.TestUtils;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;
import forge.player.PlayerControllerHuman;
import forge.util.Localizer;
import forge.util.MyRandom;
import forge.util.ThreadUtil;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/** Exercises a mobile-style queued developer cheat against a real hosted game. */
public class PlayerControllerHumanDevModeLockTest {

    private static Deck deck(final String name, final String card) {
        final Deck d = new Deck(name);
        d.getMain().add(card, 40);
        return d;
    }

    private static int countPlayerSelectionPrompts(
            final ProtocolGuiGameInProcessTest.RecordingRemote remote, final String title) {
        int count = 0;
        synchronized (remote.log) {
            for (final GuiGameEvent event : remote.log) {
                if (event.getMethod() == ProtocolMethod.getChoices && title.equals(event.getObjects()[0])) {
                    count++;
                }
            }
        }
        return count;
    }

    @Test(timeOut = 180_000)
    public void developerModeCheatWaitsForThePerGameLockBeforeReadingAndChangingZones() throws Exception {
        TestUtils.ensureFModelInitialized();
        FModel.getPreferences().setPref(FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS, false);
        FModel.getPreferences().setPref(FPref.UI_RECORD_REPLAYS, false);
        MyRandom.setRandom(new Random(7));

        final ProtocolGuiGameInProcessTest.RecordingRemote remote = new ProtocolGuiGameInProcessTest.RecordingRemote();
        final ProtocolGuiGame gui = new ProtocolGuiGame(remote);
        final RegisteredPlayer humanPlayer = new RegisteredPlayer(deck("Dev cheat lock", "Drifting Meadow"))
                .setPlayer(new LobbyPlayerHuman("Dev cheat lock"));
        final RegisteredPlayer aiPlayer = new RegisteredPlayer(deck("AI", "Plains"))
                .setPlayer(GamePlayerUtil.createAiPlayer("AI"));
        final HostedMatch match = new HostedMatch();
        match.startMatch(GameType.Constructed, null, List.of(humanPlayer, aiPlayer), humanPlayer, gui);

        PlayerControllerHuman human = null;
        try {
            final long viewDeadline = System.currentTimeMillis() + 30_000;
            while (remote.myPlayers == null && System.currentTimeMillis() < viewDeadline) {
                Thread.sleep(25);
            }
            assertNotNull(remote.myPlayers, "the hosted game must publish the human player's view");

            final PlayerView owner = remote.myPlayers.iterator().next();
            final Object gameController = gui.getGameController(owner);
            assertTrue(gameController instanceof PlayerControllerHuman);
            human = (PlayerControllerHuman) gameController;
            final PlayerControllerHuman testedController = human;
            final Game game = match.getGame();

            final long handDeadline = System.currentTimeMillis() + 60_000;
            int handSize = 0;
            while (handSize == 0 && System.currentTimeMillis() < handDeadline) {
                // GameAction asks the starting player whether to play or draw before dealing
                // opening hands. Drive the embedded GUI's ordinary OK prompts just as the
                // other in-process integration tests do; otherwise this fixture waits before
                // it can ever reach the hand-size assertion.
                final GuiGameEvent prompt = remote.buttonPrompts.poll(100, TimeUnit.MILLISECONDS);
                if (prompt != null) {
                    final PlayerView promptOwner = (PlayerView) prompt.getObjects()[0];
                    if (promptOwner != null && remote.myPlayers.contains(promptOwner)) {
                        final IGameController controller = gui.getGameController(promptOwner);
                        if (controller != null) {
                            FThreads.invokeInEdtLater(controller::selectButtonOk);
                        }
                    }
                }
                handSize = game.getAction().callWithGameThreadLock(
                        () -> testedController.getPlayer().getCardsIn(ZoneType.Hand).size());
            }
            assertTrue(handSize > 0, "the human player must have an opening hand before the cheat runs");

            final IDevModeCheats cheats = testedController.cheat();
            final String playerSelectionTitle = Localizer.getInstance().getMessage("lblExileCardsFromPlayerHandConfirm");
            final int initialPlayerSelectionPrompts = countPlayerSelectionPrompts(remote, playerSelectionTitle);
            final CountDownLatch attemptStarted = new CountDownLatch(1);
            final CountDownLatch cheatFinished = new CountDownLatch(1);
            final AtomicReference<Throwable> failure = new AtomicReference<>();
            final AtomicInteger initialHandSize = new AtomicInteger();
            final AtomicInteger initialExileSize = new AtomicInteger();

            // This deliberately queues work with invokeInGameThread(), as the mobile menu does.
            // The queued task must still acquire this same game's lock before even taking its
            // player/zone snapshots, not merely before applying the final move.
            game.getAction().runWithGameThreadLock(() -> {
                initialHandSize.set(testedController.getPlayer().getCardsIn(ZoneType.Hand).size());
                initialExileSize.set(testedController.getPlayer().getCardsIn(ZoneType.Exile).size());
                ThreadUtil.invokeInGameThread(() -> {
                    attemptStarted.countDown();
                    try {
                        cheats.exileCardsFromHand();
                    } catch (final Throwable t) {
                        failure.set(t);
                    } finally {
                        cheatFinished.countDown();
                    }
                });
                try {
                    assertTrue(attemptStarted.await(5, TimeUnit.SECONDS), "the queued cheat task must start");
                    assertFalse(cheatFinished.await(500, TimeUnit.MILLISECONDS),
                            "developer-mode code must not read the hand or display its selection prompt while another task owns the game lock");
                    assertEquals(countPlayerSelectionPrompts(remote, playerSelectionTitle), initialPlayerSelectionPrompts,
                            "the developer-mode player-selection prompt must not be dispatched while another task owns the game lock");
                } catch (final InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("interrupted while checking developer-mode lock exclusion", e);
                }
            });

            assertTrue(cheatFinished.await(30, TimeUnit.SECONDS), "the cheat should proceed after the game lock is released");
            assertNull(failure.get(), "the queued developer cheat should complete without an exception");
            assertEquals(countPlayerSelectionPrompts(remote, playerSelectionTitle), initialPlayerSelectionPrompts + 1,
                    "the developer-mode prompt should be dispatched after the lock is released");

            final int[] finalZoneSizes = game.getAction().callWithGameThreadLock(() -> new int[] {
                    testedController.getPlayer().getCardsIn(ZoneType.Hand).size(),
                    testedController.getPlayer().getCardsIn(ZoneType.Exile).size()
            });
            assertEquals(finalZoneSizes[0], initialHandSize.get() - 1, "one selected card should leave the hand");
            assertEquals(finalZoneSizes[1], initialExileSize.get() + 1, "the selected card should enter exile");
        } finally {
            if (human != null) {
                try {
                    human.concede();
                } catch (final RuntimeException ignored) {
                    // The match may already have ended if the test failed during startup.
                }
            }
        }
    }
}
