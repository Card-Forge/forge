package forge.net.embedded;

import forge.ai.LobbyPlayerAi;
import forge.ai.PlayerControllerAi;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.net.ProtocolGuiGame;
import forge.gamemodes.net.event.GuiGameEvent;
import forge.gui.FThreads;
import forge.interfaces.IGameController;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.net.TestUtils;
import forge.player.LobbyPlayerHuman;
import forge.player.PlayerControllerHuman;
import forge.util.MyRandom;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertTrue;

/**
 * A real hosted match, human against AI, with the AI in the middle of a decision: the game thread is inside the
 * game loop holding the game lock, exactly as when the AI is thinking, and the human's UI requests must neither
 * block nor get lost.
 */
public class HumanVsAiThinkingTest {

    private static Deck deck(final String name, final String card) {
        final Deck d = new Deck(name);
        d.getMain().add(card, 40);
        return d;
    }

    /** An AI whose decision takes as long as the test wants, spent on the game thread like a real one. */
    private static final class SlowThinkingAi extends LobbyPlayerAi {
        final CountDownLatch thinking = new CountDownLatch(1);
        final CountDownLatch finishThinking = new CountDownLatch(1);

        SlowThinkingAi() {
            super("Slow AI", null);
        }

        @Override
        public Player createIngamePlayer(final Game game, final int id) {
            final Player ai = new Player(getName(), game, id);
            ai.setFirstController(new PlayerControllerAi(game, ai, this) {
                @Override
                public List<SpellAbility> chooseSpellAbilityToPlay() {
                    thinking.countDown();
                    try {
                        finishThinking.await(60, TimeUnit.SECONDS);
                    } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return super.chooseSpellAbilityToPlay();
                }
            });
            return ai;
        }
    }

    @Test(timeOut = 180_000)
    public void humanUiStaysResponsiveAndIsNotLostWhileTheAiThinks() throws Exception {
        TestUtils.ensureFModelInitialized();
        FModel.getPreferences().setPref(FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS, false);
        FModel.getPreferences().setPref(FPref.UI_RECORD_REPLAYS, false);
        MyRandom.setRandom(new Random(7));

        final ProtocolGuiGameInProcessTest.RecordingRemote remote = new ProtocolGuiGameInProcessTest.RecordingRemote();
        final ProtocolGuiGame gui = new ProtocolGuiGame(remote);
        final SlowThinkingAi slowAi = new SlowThinkingAi();
        final RegisteredPlayer humanPlayer = new RegisteredPlayer(deck("Human", "Drifting Meadow"))
                .setPlayer(new LobbyPlayerHuman("Human"));
        final RegisteredPlayer aiPlayer = new RegisteredPlayer(deck("AI", "Plains")).setPlayer(slowAi);
        final HostedMatch match = new HostedMatch();
        match.startMatch(GameType.Constructed, null, List.of(humanPlayer, aiPlayer), humanPlayer, gui);

        PlayerControllerHuman human = null;
        final List<Thread> uiThreads = new ArrayList<>();
        try {
            final long viewDeadline = System.currentTimeMillis() + 30_000;
            while (remote.myPlayers == null && System.currentTimeMillis() < viewDeadline) {
                Thread.sleep(25);
            }
            assertNotNull(remote.myPlayers, "the hosted game must publish the human player's view");
            final PlayerView owner = remote.myPlayers.iterator().next();
            human = (PlayerControllerHuman) gui.getGameController(owner);
            final PlayerControllerHuman testedController = human;
            final Game game = match.getGame();

            // play the human's part of the opening (play or draw, mulligans) until the AI is asked what to do
            final long thinkingDeadline = System.currentTimeMillis() + 90_000;
            while (!slowAi.thinking.await(100, TimeUnit.MILLISECONDS) && System.currentTimeMillis() < thinkingDeadline) {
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
            }
            assertTrue(slowAi.thinking.getCount() == 0, "the AI must be asked for a decision");
            // the game thread is now inside that decision, holding the lock
            assertFalse(game.getAction().callFromUiThread(() -> true, false), "the game lock must be busy while the AI thinks");

            // what the human can click meanwhile, each from its own UI thread
            final List<String> blocked = new ArrayList<>();
            final AtomicBoolean selectCardResult = new AtomicBoolean(true);
            final Object[][] calls = {
                    {"selectButtonOk", (Runnable) testedController::selectButtonOk},
                    {"selectButtonCancel", (Runnable) testedController::selectButtonCancel},
                    {"useMana", (Runnable) () -> testedController.useMana((byte) 0)},
                    {"selectCard", (Runnable) () -> selectCardResult.set(testedController.selectCard(null, null, null))},
                    {"canUndoLastAction", (Runnable) testedController::canUndoLastAction},
                    {"setDisableAutoTriggers", (Runnable) () -> testedController.setDisableAutoTriggers(true)},
            };
            for (final Object[] call : calls) {
                final Thread ui = new Thread((Runnable) call[1], "UI " + call[0]);
                ui.setDaemon(true);
                uiThreads.add(ui);
                ui.start();
                ui.join(1000);
                if (ui.isAlive()) {
                    blocked.add((String) call[0]);
                }
            }
            assertTrue(blocked.isEmpty(), "blocked while the AI was thinking: " + blocked);
            assertFalse(selectCardResult.get(),
                    "card selection during InputLockUI must return false rather than wait for the AI lock");
            assertFalse(testedController.getYieldController().getDisableAutoTriggers(),
                    "the request must wait for the game thread, not change state under the AI's decision");

            // the AI finishes: the queued requests are applied and the game carries on
            slowAi.finishThinking.countDown();
            final long appliedDeadline = System.currentTimeMillis() + 30_000;
            while (!testedController.getYieldController().getDisableAutoTriggers()
                    && System.currentTimeMillis() < appliedDeadline) {
                Thread.sleep(20);
            }
            assertTrue(testedController.getYieldController().getDisableAutoTriggers(),
                    "the request made while the AI was thinking must still be applied");
            final long freeDeadline = System.currentTimeMillis() + 30_000;
            while (!game.getAction().callFromUiThread(() -> true, false) && System.currentTimeMillis() < freeDeadline) {
                Thread.sleep(20);
            }
            assertTrue(game.getAction().callFromUiThread(() -> true, false),
                    "the game thread must give the lock up again after the decision");
        } finally {
            slowAi.finishThinking.countDown();
            for (final Thread ui : uiThreads) {
                ui.join(5000);
            }
            if (human != null) {
                try {
                    human.concede();
                } catch (final RuntimeException ignored) {
                    // the match may already be over if the test failed during startup
                }
            }
        }
    }
}
