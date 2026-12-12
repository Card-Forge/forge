package forge.net.embedded;

import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameType;
import forge.game.ability.AbilityKey;
import forge.game.card.Card;
import forge.game.card.CardView;
import forge.game.player.PlayerView;
import forge.game.player.RegisteredPlayer;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.net.ProtocolGuiGame;
import forge.gamemodes.net.event.GuiGameEvent;
import forge.gui.FThreads;
import forge.gui.interfaces.IGuiGame;
import forge.interfaces.IDevModeCheats;
import forge.interfaces.IGameController;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.net.HeadlessNetworkGuiGame;
import forge.net.TestUtils;
import forge.player.GamePlayerUtil;
import forge.player.LobbyPlayerHuman;
import forge.player.PlayerControllerHuman;
import forge.util.Localizer;
import forge.util.MyRandom;
import forge.util.ThreadUtil;
import org.testng.annotations.Test;

import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

/** Exercises the local prompt-aware GUI adapter used by developer-mode operations. */
public class PlayerControllerHumanLocalDevModePromptLockTest {

    private static final class BlockingLocalGuiGame extends HeadlessNetworkGuiGame {
        private final CountDownLatch selectionDialogEntered = new CountDownLatch(1);
        private final CountDownLatch releaseSelectionDialog = new CountDownLatch(1);
        private final AtomicReference<CardView> selectedCardView = new AtomicReference<>();
        private final String exileSelectionTitle = Localizer.getInstance().getMessage("lblChooseCardsExile");

        @Override
        public <T> List<T> getChoices(final String message, final int min, final int max,
                final List<T> choices, final List<T> selected,
                final forge.util.FSerializableFunction<T, String> display) {
            if (choices == null || choices.isEmpty() || max == 0) {
                return Collections.emptyList();
            }
            return Collections.singletonList(choices.get(0));
        }

        @Override
        public <T> IGuiGame.OrderResult<T> order(final String title, final String top,
                final int remainingObjectsMin, final int remainingObjectsMax,
                final List<T> sourceChoices, final List<T> destChoices,
                final CardView referenceCard, final boolean sideboardingMode,
                final boolean showRememberCheckbox) {
            if (!exileSelectionTitle.equals(title)) {
                return super.order(title, top, remainingObjectsMin, remainingObjectsMax,
                        sourceChoices, destChoices, referenceCard, sideboardingMode, showRememberCheckbox);
            }
            if (sourceChoices == null || sourceChoices.isEmpty()) {
                throw new AssertionError("the exile prompt must contain at least one card");
            }

            final T selected = sourceChoices.get(0);
            selectedCardView.set((CardView) selected);
            selectionDialogEntered.countDown();
            try {
                if (!releaseSelectionDialog.await(30, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("test did not release the local exile-selection dialog");
                }
            } catch (final InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting in the local exile-selection dialog", e);
            }
            return new IGuiGame.OrderResult<>(Collections.singletonList(selected), false);
        }
    }

    private static Deck deck(final String name, final String card) {
        final Deck d = new Deck(name);
        d.getMain().add(card, 40);
        return d;
    }

    @Test(timeOut = 180_000)
    public void localSelectionDialogReleasesGameLockAndRejectsAStaleCard() throws Exception {
        TestUtils.ensureFModelInitialized();
        FModel.getPreferences().setPref(FPref.UI_SHOW_ACTIONABLE_HIGHLIGHTS, false);
        FModel.getPreferences().setPref(FPref.UI_RECORD_REPLAYS, false);
        MyRandom.setRandom(new Random(17));

        final ProtocolGuiGameInProcessTest.RecordingRemote remote = new ProtocolGuiGameInProcessTest.RecordingRemote();
        final ProtocolGuiGame protocolGui = new ProtocolGuiGame(remote);
        final RegisteredPlayer humanPlayer = new RegisteredPlayer(deck("Local dev prompt lock", "Drifting Meadow"))
                .setPlayer(new LobbyPlayerHuman("Local dev prompt lock"));
        final RegisteredPlayer aiPlayer = new RegisteredPlayer(deck("AI", "Plains"))
                .setPlayer(GamePlayerUtil.createAiPlayer("AI"));
        final HostedMatch match = new HostedMatch();
        match.startMatch(GameType.Constructed, null, List.of(humanPlayer, aiPlayer), humanPlayer, protocolGui);

        PlayerControllerHuman human = null;
        IGuiGame originalGui = null;
        final BlockingLocalGuiGame localGui = new BlockingLocalGuiGame();
        try {
            final long viewDeadline = System.currentTimeMillis() + 30_000;
            while (remote.myPlayers == null && System.currentTimeMillis() < viewDeadline) {
                Thread.sleep(25);
            }
            assertNotNull(remote.myPlayers, "the hosted game must publish the human player's view");

            final PlayerView owner = remote.myPlayers.iterator().next();
            final Object controller = protocolGui.getGameController(owner);
            assertTrue(controller instanceof PlayerControllerHuman);
            human = (PlayerControllerHuman) controller;
            final PlayerControllerHuman testedController = human;
            final Game game = match.getGame();

            final long handDeadline = System.currentTimeMillis() + 60_000;
            int handSize = 0;
            while (handSize == 0 && System.currentTimeMillis() < handDeadline) {
                final GuiGameEvent prompt = remote.buttonPrompts.poll(100, TimeUnit.MILLISECONDS);
                if (prompt != null) {
                    final PlayerView promptOwner = (PlayerView) prompt.getObjects()[0];
                    if (promptOwner != null && remote.myPlayers.contains(promptOwner)) {
                        final IGameController promptController = protocolGui.getGameController(promptOwner);
                        if (promptController != null) {
                            FThreads.invokeInEdtLater(promptController::selectButtonOk);
                        }
                    }
                }
                handSize = game.getAction().callWithGameThreadLock(
                        () -> testedController.getPlayer().getCardsIn(ZoneType.Hand).size());
            }
            assertTrue(handSize > 0, "the human player must have an opening hand before the local prompt test");

            originalGui = testedController.getGui();
            assertNotNull(originalGui, "the protocol GUI should be installed before the local prompt is substituted");
            localGui.setGameView(game.getView());
            localGui.setOriginalGameController(owner, testedController);
            testedController.setGui(localGui);

            final IDevModeCheats cheats = testedController.cheat();
            final CountDownLatch cheatFinished = new CountDownLatch(1);
            final AtomicReference<Throwable> cheatFailure = new AtomicReference<>();
            ThreadUtil.invokeInGameThread(() -> {
                try {
                    cheats.exileCardsFromHand();
                } catch (final Throwable t) {
                    cheatFailure.set(t);
                } finally {
                    cheatFinished.countDown();
                }
            });

            assertTrue(localGui.selectionDialogEntered.await(30, TimeUnit.SECONDS),
                    "the local card-selection dialog should be reached");
            final CardView selectedView = localGui.selectedCardView.get();
            assertNotNull(selectedView, "the local dialog should retain the selected card view");

            final CountDownLatch competingTaskFinished = new CountDownLatch(1);
            final AtomicReference<Card> invalidatedCard = new AtomicReference<>();
            final AtomicReference<Throwable> competingTaskFailure = new AtomicReference<>();
            ThreadUtil.invokeInGameThread(() -> {
                try {
                    game.getAction().runWithGameThreadLock(() -> {
                        final Card selectedCard = testedController.getCard(selectedView);
                        if (selectedCard == null
                                || !testedController.getPlayer().getCardsIn(ZoneType.Hand).contains(selectedCard)) {
                            throw new AssertionError("the selected card should still be in hand while the dialog is open");
                        }
                        if (game.getAction().moveTo(ZoneType.Graveyard, selectedCard, null, AbilityKey.newMap()) == null) {
                            throw new AssertionError("the competing task should move the selected card to the graveyard");
                        }
                        invalidatedCard.set(selectedCard);
                    });
                } catch (final Throwable t) {
                    competingTaskFailure.set(t);
                } finally {
                    competingTaskFinished.countDown();
                }
            });

            try {
                assertTrue(competingTaskFinished.await(5, TimeUnit.SECONDS),
                        "another game task must acquire the game lock while the local selection dialog is open");
                assertNull(competingTaskFailure.get(), "the competing game-state change should complete successfully");
                assertEquals(localGui.releaseSelectionDialog.getCount(), 1L,
                        "the selection dialog must still be waiting while the competing task changes the game");
            } finally {
                localGui.releaseSelectionDialog.countDown();
            }

            assertTrue(cheatFinished.await(30, TimeUnit.SECONDS), "the developer-mode operation should finish after the dialog returns");
            assertNull(cheatFailure.get(), "the developer-mode operation should complete without an exception");

            final Card movedCard = invalidatedCard.get();
            assertNotNull(movedCard, "the competing task should have invalidated the selected card");
            game.getAction().runWithGameThreadLock(() -> {
                assertTrue(testedController.getPlayer().getCardsIn(ZoneType.Graveyard).contains(movedCard),
                        "the competing task's zone change should remain intact");
                assertFalse(testedController.getPlayer().getCardsIn(ZoneType.Exile).contains(movedCard),
                        "the stale selection must not move the card to exile");
            });
        } finally {
            localGui.releaseSelectionDialog.countDown();
            if (human != null) {
                if (originalGui != null) {
                    human.setGui(originalGui);
                }
                try {
                    human.concede();
                } catch (final RuntimeException ignored) {
                    // The match may already have ended if the test failed during setup.
                }
            }
        }
    }
}
