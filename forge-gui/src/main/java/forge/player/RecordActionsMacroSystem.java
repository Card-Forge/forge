package forge.player;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import forge.card.MagicColor;
import forge.game.GameEntity;
import forge.game.GameEntityView;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardView;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.player.actions.ActivateAbilityAction;
import forge.game.player.actions.ColorChoiceAction;
import forge.game.player.actions.ConfirmAction;
import forge.game.player.actions.FinishTargetingAction;
import forge.game.player.actions.ManaComboAction;
import forge.game.player.actions.ModeChoiceAction;
import forge.game.player.actions.PassPriorityAction;
import forge.game.player.actions.PayCostAction;
import forge.game.player.actions.PayManaFromPoolAction;
import forge.game.player.actions.PlayerAction;
import forge.game.player.actions.SelectCardAction;
import forge.game.player.actions.SelectPlayerAction;
import forge.game.player.actions.ScryAction;
import forge.game.player.actions.StackOrderAction;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.gamemodes.match.input.Input;
import forge.gamemodes.match.input.InputAttack;
import forge.gamemodes.match.input.InputConfirm;
import forge.gamemodes.match.input.InputLockUI;
import forge.gamemodes.match.input.InputPassPriority;
import forge.gamemodes.match.input.InputPayMana;
import forge.gamemodes.match.input.InputSelectEntitiesFromList;
import forge.gamemodes.match.input.InputSelectTargets;
import forge.gui.FThreads;
import forge.interfaces.IMacroSystem;
import forge.util.Localizer;
import forge.util.ThreadUtil;
import org.apache.commons.lang3.tuple.ImmutablePair;

import java.io.Serializable;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.IntSupplier;

// Iteration on the current limited macro system. Instead of asking for IDs to click on
// Instead we wrap the input queue in a way that we can record what the player is doing and
// try to play it back as much as possible

public class RecordActionsMacroSystem implements IMacroSystem {
    private static final String DEBUG_PREFIX = "[MacroReplay] ";
    private static final boolean DEBUG = Boolean.parseBoolean(System.getProperty("forge.macro.debug", "false"));
    private static final int NO_ACTION_ACCEPTED = -1;
    private static final int WAIT_FOR_NEXT_INPUT = -2;
    private static final int MAX_REJECTED_ACTION_RETRIES = 40;
    private static final int MAX_WAIT_RETRIES = 400;
    private static final int MAX_PROMPT_STEPS = 10;
    private static final int MAX_SAVED_LOOPS = 5;

    private final PlayerControllerHuman playerControllerHuman;
    private final Localizer localizer = Localizer.getInstance();
    /**
     * Playback replays inputs on this thread, in order with the pause, resume and cancel requests. It may wait for
     * the player at a chooser, as a tap does. It is not a game thread, so the game work an input starts runs on
     * another thread and leaves this one free to answer the inputs that work asks for.
     */
    private final ThreadPoolExecutor playbackThread = newPlaybackThread();

    /** The loop iteration being played back. */
    private final List<PlayerAction> actions = Lists.newArrayList();
    /** The recorded ability of the mana source playback is clicking, which the payment's chooser takes as its answer. */
    private String replayedManaAbility;
    /** Read by the prompt on the UI thread while playback changes it. */
    private final List<PlayerAction> playbackActions = new CopyOnWriteArrayList<>();
    private int repeatIteration;
    private volatile int repeatIterations;
    private int playbackRetries;
    private ManaComboAction pendingRecordedManaCombo;
    /** This turn's inputs; Repeat offers a loop from them. */
    private final List<PlayerAction> history = Lists.newArrayList();
    private int historyTurn = -1;
    /** Where the span since the player last had priority with an empty stack begins. */
    private int spanStart;
    /** The last completed span holding more than passes: the proposed loop iteration, or -1 for none. */
    private int loopStart = -1;
    private int loopEnd;
    /** Set while the human opponents are asked whether to allow a repeat. */
    private volatile boolean proposalPending;
    /** Loops repeated earlier this match, newest first. */
    private final List<SavedLoop> savedLoops = Lists.newArrayList();
    /** Playback stops at the player's next priority prompt until Next Step or Repeat Actions is pressed. */
    private volatile boolean paused;
    /** Next Step was pressed: play the action at that prompt and run on to the next one. */
    private boolean stepping;
    /** Playback is stopped at a priority action, with nothing scheduled. */
    private volatile boolean halted;

    public RecordActionsMacroSystem(final PlayerControllerHuman playerControllerHuman) {
        this.playerControllerHuman = playerControllerHuman;
    }

    private static ThreadPoolExecutor newPlaybackThread() {
        final ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), r -> {
            final Thread thread = new Thread(r, "Macro playback");
            thread.setDaemon(true);
            return thread;
        });
        executor.allowCoreThreadTimeOut(true);
        return executor;
    }

    @Override
    public boolean isReplaying() { return repeatIterations > 0; }

    @Override
    public boolean isPaused() { return paused && isReplaying(); }

    @Override
    public boolean hasRememberedActions() { return (loopStart >= 0 || !savedLoops.isEmpty()) && !proposalPending; }

    @Override
    public void onEmptyStackPriority() {
        if (isReplaying()) {
            return;
        }
        clearHistoryOnNewTurn();
        flushPendingRecordedManaCombo();
        spanStart = Math.min(spanStart, history.size());
        final boolean spanHasActions = history.subList(spanStart, history.size()).stream()
                .anyMatch(action -> !(action instanceof PassPriorityAction));
        if (spanHasActions) {
            final boolean hadLoop = loopStart >= 0;
            loopStart = spanStart;
            loopEnd = history.size();
            if (!hadLoop) {
                stateChanged();
            }
        }
        spanStart = history.size();
    }

    @Override
    public void forgetLoop() {
        cancelPlayback();
        pendingRecordedManaCombo = null;
        clearHistory();
    }

    private void clearHistoryOnNewTurn() {
        final int turn = playerControllerHuman.getGame().getPhaseHandler().getTurn();
        if (turn != historyTurn) {
            historyTurn = turn;
            clearHistory();
        }
    }

    private void clearHistory() {
        final boolean hadLoop = loopStart >= 0;
        history.clear();
        spanStart = 0;
        loopStart = -1;
        loopEnd = 0;
        if (hadLoop) {
            stateChanged();
        }
    }

    @Override
    public Boolean consumeRememberedConfirm(final CardView card) {
        if (!isReplaying() || playbackActions.isEmpty()
                || !(playbackActions.get(0) instanceof ConfirmAction confirm)) {
            return null;
        }
        final GameEntityView recorded = confirm.getGameEntityView();
        if (card != null && recorded != null && !card.getName().equals(recorded.getName())) {
            return null;
        }
        debug("accepted " + confirm.describe());
        playbackActions.remove(0);
        playbackRetries = 0;
        return confirm.isConfirmed();
    }

    @Override
    public Byte consumeRememberedColorChoice(final List<MagicColor.Color> choices) {
        return consumeRememberedAction(ColorChoiceAction.class,
                action -> hasColorChoice(choices, action.getColor()) ? action.getColor() : null);
    }

    @Override
    public Map<Byte, Integer> consumeRememberedManaCombo(final List<MagicColor.Color> choices, final int manaAmount,
                                                         final boolean different) {
        return consumeRememberedAction(ManaComboAction.class,
                action -> isValidManaCombo(action.getManaCombo(), choices, manaAmount, different)
                        ? new LinkedHashMap<>(action.getManaCombo()) : null);
    }

    private boolean isValidManaCombo(final Map<Byte, Integer> manaCombo, final List<MagicColor.Color> choices,
                                     final int manaAmount, final boolean different) {
        int total = 0;
        for (final Map.Entry<Byte, Integer> entry : manaCombo.entrySet()) {
            final int amount = entry.getValue() == null ? 0 : entry.getValue();
            if (amount < 0 || (different && amount > 1)) {
                return false;
            }
            if (!hasColorChoice(choices, entry.getKey())) {
                return false;
            }
            total += amount;
        }
        return total == manaAmount;
    }

    private boolean hasColorChoice(final List<MagicColor.Color> choices, final byte colorMask) {
        for (final MagicColor.Color choice : choices) {
            if (choice != MagicColor.Color.COLORLESS && choice.getColorMask() == colorMask) {
                return true;
            }
        }
        return false;
    }

    @Override
    public List<String> consumeRememberedModeChoice(final List<String> choices, final int min, final int num,
                                                    final boolean allowRepeat) {
        return consumeRememberedAction(ModeChoiceAction.class,
                action -> isValidModeChoice(action.getModeDescriptions(), choices, min, num, allowRepeat)
                        ? Lists.newArrayList(action.getModeDescriptions()) : null);
    }

    private boolean isValidModeChoice(final List<String> selectedModes, final List<String> choices, final int min,
                                      final int num, final boolean allowRepeat) {
        if (selectedModes.size() < min || selectedModes.size() > num) {
            return false;
        }
        final List<String> available = Lists.newArrayList(choices);
        for (final String selectedMode : selectedModes) {
            if (!available.contains(selectedMode) || (!allowRepeat && !available.remove(selectedMode))) {
                return false;
            }
        }
        return true;
    }

    @Override
    public List<String> consumeRememberedAbilityOrder(final List<String> choices) {
        return consumeRememberedAction(StackOrderAction.class,
                action -> isValidAbilityOrder(action.getAbilityDescriptions(), choices)
                        ? Lists.newArrayList(action.getAbilityDescriptions()) : null);
    }

    private boolean isValidAbilityOrder(final List<String> selectedOrder, final List<String> choices) {
        if (selectedOrder.size() != choices.size()) {
            return false;
        }
        final List<String> available = Lists.newArrayList(choices);
        for (final String selected : selectedOrder) {
            if (!available.remove(selected)) {
                return false;
            }
        }
        return available.isEmpty();
    }

    @Override
    public ImmutablePair<CardCollection, CardCollection> consumeRememberedScry(final CardCollection topN) {
        return consumeRememberedAction(ScryAction.class, action -> buildRememberedScry(topN, action));
    }

    private <A extends PlayerAction, R> R consumeRememberedAction(final Class<A> actionClass,
                                                                  final Function<A, R> replay) {
        if (!isReplaying()) {
            return null;
        }
        final int actionIndex = findNextAction(actionClass);
        if (actionIndex < 0) {
            return null;
        }
        final A action = actionClass.cast(playbackActions.get(actionIndex));
        final R result = replay.apply(action);
        if (result != null) {
            debug("accepted " + action.describe());
            playbackActions.remove(actionIndex);
            playbackRetries = 0;
            playerControllerHuman.getInputQueue().updateObservers();
            return result;
        }
        debug("rejected " + action.describe());
        return null;
    }

    private ImmutablePair<CardCollection, CardCollection> buildRememberedScry(final CardCollection topN,
                                                                              final ScryAction action) {
        final CardCollection available = new CardCollection(topN);
        final CardCollection toTop = takeCardsByName(available, action.getTopCardNames());
        final CardCollection toBottom = takeCardsByName(available, action.getBottomCardNames());
        if (toTop == null || toBottom == null || !available.isEmpty()) {
            return null;
        }
        return ImmutablePair.of(toTop.isEmpty() ? null : toTop, toBottom.isEmpty() ? null : toBottom);
    }

    private CardCollection takeCardsByName(final CardCollection available, final List<String> cardNames) {
        final CardCollection result = new CardCollection();
        for (final String cardName : cardNames) {
            Card found = null;
            for (final Card card : available) {
                if (card.getName().equals(cardName)) {
                    found = card;
                    break;
                }
            }
            if (found == null) {
                return null;
            }
            result.add(found);
            available.remove(found);
        }
        return result;
    }

    @Override
    public String playbackText() {
        if (repeatIterations > 0) {
            final String progress = repeatIteration + " / " + repeatIterations;
            final PlayerAction next = halted ? Iterables.getFirst(playbackActions, null) : null;
            return next != null ? progress + "\n" + localizer.getMessage("lblMacroUpNext", describeStep(next)) : progress;
        }
        if (playbackActions.isEmpty()) {
            return null;
        }

        return actions.size() - playbackActions.size() + " / " + actions.size();
    }

    @Override
    public void addRememberedAction(PlayerAction action) {
        if (isReplaying()) {
            // nothing replays while halted, so this is the player acting for themselves
            if (halted) {
                cancelPlayback();
            }
            return;
        }
        clearHistoryOnNewTurn();

        if (action instanceof ManaComboAction manaComboAction) {
            pendingRecordedManaCombo = manaComboAction;
            return;
        }

        if (action instanceof ActivateAbilityAction) {
            removeLastCardSelectionFor(action.getGameEntityView());
        }

        if (pendingRecordedManaCombo != null && !(action instanceof PayManaFromPoolAction)) {
            flushPendingRecordedManaCombo();
        }

        if (action instanceof ConfirmAction confirmAction && replaceDuplicateConfirmAction(confirmAction)) {
            return;
        }

        history.add(action);
    }

    private boolean replaceDuplicateConfirmAction(final ConfirmAction action) {
        if (history.isEmpty() || !(history.get(history.size() - 1) instanceof ConfirmAction previousConfirm)
                || previousConfirm.isConfirmed() != action.isConfirmed()) {
            return false;
        }
        history.set(history.size() - 1, action);
        return true;
    }

    private void flushPendingRecordedManaCombo() {
        if (pendingRecordedManaCombo == null) {
            return;
        }
        history.add(pendingRecordedManaCombo);
        pendingRecordedManaCombo = null;
    }

    private void removeLastCardSelectionFor(final GameEntityView view) {
        if (view == null || history.isEmpty()) {
            return;
        }
        final PlayerAction previous = history.get(history.size() - 1);
        if (previous instanceof SelectCardAction && view.equals(previous.getGameEntityView())) {
            history.remove(history.size() - 1);
        }
    }

    @Override
    public void repeatRememberedActions() {
        if (isPaused()) {
            playbackThread.execute(this::resumePlayback);
            return;
        }
        // only at the player's own priority prompt, while the game thread waits and the history holds still
        if (proposalPending || isReplaying()
                || !(playerControllerHuman.getInputProxy().getInput() instanceof InputPassPriority)) {
            return;
        }
        final String dialogTitle = localizer.getMessage("lblRepeatActionSequence");
        if (!hasRememberedActions()) {
            playerControllerHuman.getGui().message(localizer.getMessage("lblPleaseDefineanActionSequenceFirst"), dialogTitle);
            return;
        }
        final String loopName = chooseLoop(dialogTitle);
        if (loopName == null) {
            return;
        }

        final String input = playerControllerHuman.getGui().showInputDialog(
                localizer.getMessage("lblHowManyTimesToRepeatSequence"),
                dialogTitle, null, "1", null, true);
        final int loops;
        try {
            loops = Integer.parseInt(input.trim());
        } catch (final Exception ex) {
            return;
        }
        if (loops <= 0) {
            return;
        }

        saveLoop(loopName);
        askOpponentsThenStart(loops);
    }

    private record SavedLoop(String name, List<PlayerAction> actions) { }

    /** Offers the saved loops, newest first, and a new loop from this turn's inputs. Returns the loop's name, or null if cancelled. */
    private String chooseLoop(final String dialogTitle) {
        if (savedLoops.isEmpty()) {
            return chooseLoopFromHistory() ? nameLoop(dialogTitle) : null;
        }
        final List<String> labels = Lists.newArrayList(Lists.transform(savedLoops, SavedLoop::name));
        if (loopStart >= 0) {
            labels.add(localizer.getMessage("lblNewLoopFromThisTurn"));
        }
        final int chosen = chooseIndex(localizer.getMessage("lblRepeatWhichLoop"), labels, 0);
        if (chosen < 0) {
            return null;
        }
        if (chosen == savedLoops.size()) {
            return chooseLoopFromHistory() ? nameLoop(dialogTitle) : null;
        }
        final SavedLoop loop = savedLoops.get(chosen);
        actions.clear();
        actions.addAll(loop.actions());
        return loop.name();
    }

    /** A loop already saved keeps its name; a new one is named by the player, with its first step offered. */
    private String nameLoop(final String dialogTitle) {
        for (final SavedLoop loop : savedLoops) {
            if (hasSameSteps(loop)) {
                return loop.name();
            }
        }
        final PlayerAction first = actions.stream().filter(action -> !(action instanceof PassPriorityAction))
                .findFirst().orElse(actions.get(0));
        final String defaultName = localizer.getMessage("lblSavedLoop", describeStep(first), actions.size());
        final String name = playerControllerHuman.getGui().showInputDialog(
                localizer.getMessage("lblNameThisLoop"), dialogTitle, null, defaultName, null, false);
        if (name == null) {
            return null;
        }
        return name.isBlank() ? defaultName : name.trim();
    }

    private boolean hasSameSteps(final SavedLoop loop) {
        return Lists.transform(loop.actions(), PlayerAction::describe).equals(Lists.transform(actions, PlayerAction::describe));
    }

    /** Moves the chosen loop to the front of the saved loops; a loop with the same steps is replaced. */
    private void saveLoop(final String name) {
        savedLoops.removeIf(this::hasSameSteps);
        savedLoops.add(0, new SavedLoop(name, Lists.newArrayList(actions)));
        if (savedLoops.size() > MAX_SAVED_LOOPS) {
            savedLoops.remove(MAX_SAVED_LOOPS);
        }
    }

    /** Each human opponent chooses to pass through the repeats or to keep priority and respond. The AI keeps priority as usual. */
    private void askOpponentsThenStart(final int loops) {
        final List<PlayerControllerHuman> opponents = Lists.newArrayList();
        for (final Player p : playerControllerHuman.getGame().getPlayers()) {
            if (p != playerControllerHuman.getPlayer() && p.getController() instanceof PlayerControllerHuman human) {
                opponents.add(human);
            }
        }
        if (opponents.isEmpty()) {
            playbackThread.execute(() -> startPlayback(loops));
            return;
        }
        proposalPending = true;
        stateChanged();
        final String question = describeLoopForOpponents(loops);
        final List<String> options = List.of(localizer.getMessage("lblAllowLoop"), localizer.getMessage("lblRespondToLoop"));
        // a remote opponent's answer arrives over the network, so wait for it off the EDT
        FThreads.invokeInBackgroundThread(() -> {
            final List<PlayerControllerHuman> allowing = Lists.newArrayList();
            for (final PlayerControllerHuman opponent : opponents) {
                if (opponent.getGui().confirm(null, question, true, options)) {
                    allowing.add(opponent);
                }
            }
            playbackThread.execute(() -> {
                proposalPending = false;
                startPlayback(loops);
                for (final PlayerControllerHuman opponent : allowing) {
                    opponent.allowLoop(this);
                }
            });
        });
    }

    private String describeLoopForOpponents(final int loops) {
        final StringBuilder sb = new StringBuilder(localizer.getMessage("lblAllowLoopQuestion",
                playerControllerHuman.getPlayer().getName(), loops));
        final int shown = Math.min(actions.size(), MAX_PROMPT_STEPS);
        for (int i = 0; i < shown; i++) {
            sb.append('\n').append(i + 1).append(". ").append(describeStep(actions.get(i)));
        }
        if (actions.size() > shown) {
            sb.append('\n').append(localizer.getMessage("lblAllowLoopMoreSteps", actions.size() - shown));
        }
        return sb.append("\n\n").append(localizer.getMessage("lblAllowLoopExplain")).toString();
    }

    /** Shows this turn's inputs up to the end of the proposed loop and takes the iteration from the step the player picks. */
    private boolean chooseLoopFromHistory() {
        final List<PlayerAction> steps = Lists.newArrayList(history.subList(0, Math.min(loopEnd, history.size())));
        if (loopStart >= steps.size()) {
            return false;
        }
        final List<String> labels = Lists.newArrayList();
        for (int i = 0; i < steps.size(); i++) {
            labels.add((i + 1) + ". " + describeStep(steps.get(i)));
        }
        final int chosen = chooseIndex(localizer.getMessage("lblRepeatFromWhichStep"), labels, loopStart);
        if (chosen < 0) {
            return false;
        }
        actions.clear();
        actions.addAll(steps.subList(chosen, steps.size()));
        return true;
    }

    /** Labels may repeat, so each is chosen with its index. Not a bare Integer, which mobile lays out as a number picker. */
    private record Option(int index, String label) implements Serializable { }

    /** Returns the index of the label picked, or -1 if cancelled. */
    private int chooseIndex(final String title, final List<String> labels, final int selected) {
        final List<Option> options = Lists.newArrayList();
        for (int i = 0; i < labels.size(); i++) {
            options.add(new Option(i, labels.get(i)));
        }
        final List<Option> chosen = playerControllerHuman.getGui().getChoices(
                title, 0, 1, options, List.of(options.get(selected)), Option::label);
        return chosen == null || chosen.isEmpty() ? -1 : chosen.get(0).index();
    }

    private String describeStep(final PlayerAction action) {
        final GameEntityView entity = action.getGameEntityView();
        final String name = entity == null ? "" : entity.getName();
        if (action instanceof ActivateAbilityAction activate) {
            return localizer.getMessage("lblMacroStepActivate", name, activate.getAbilityDescription());
        }
        if (action instanceof SelectCardAction select) {
            return describeSelection(select.getPrompt(), name);
        }
        if (action instanceof SelectPlayerAction select) {
            return describeSelection(select.getPrompt(), name);
        }
        if (action instanceof ConfirmAction confirm) {
            final String answer = localizer.getMessage(confirm.isConfirmed() ? "lblYes" : "lblNo");
            return name.isEmpty() ? answer : name + ": " + answer;
        }
        if (action instanceof PassPriorityAction) {
            return localizer.getMessage("lblMacroStepPass");
        }
        if (action instanceof FinishTargetingAction) {
            return localizer.getMessage("lblMacroStepFinishTargeting");
        }
        if (action instanceof PayCostAction) {
            return localizer.getMessage("lblMacroStepPayCost", name);
        }
        if (action instanceof PayManaFromPoolAction || action instanceof ManaComboAction) {
            return localizer.getMessage("lblMacroStepPayMana");
        }
        return localizer.getMessage("lblMacroStepChoice");
    }

    private String describeSelection(final PlayerAction.Prompt prompt, final String name) {
        return localizer.getMessage(switch (prompt) {
            case PRIORITY -> "lblMacroStepUse";
            case TARGET -> "lblMacroStepTarget";
            case OTHER -> "lblMacroStepChoose";
        }, name);
    }

    @Override
    public void cancelPlayback() {
        // a step already queued then stops instead of acting
        repeatIterations = 0;
        playbackThread.execute(() -> {
            if (repeatIterations > 0 || !playbackActions.isEmpty()) {
                debug("cancelled input=" + describeInput() + " remaining=" + describeActions(playbackActions));
                finishPlayback();
            }
        });
    }

    @Override
    public void pauseOrStepPlayback() {
        playbackThread.execute(() -> {
            if (!isReplaying()) {
                return;
            }
            if (!paused) {
                paused = true;
                stateChanged();
                return;
            }
            stepping = true;
            if (halted) {
                halted = false;
                continuePlayback();
            }
        });
    }

    private void resumePlayback() {
        if (!isPaused()) {
            return;
        }
        paused = false;
        stepping = false;
        stateChanged();
        if (halted) {
            halted = false;
            continuePlayback();
        }
    }

    private void startPlayback(final int loops) {
        repeatIterations = loops;
        repeatIteration = 1;
        playbackRetries = 0;
        paused = false;
        stepping = false;
        halted = false;
        restartPlaybackActions();
        debug("start loops=" + loops + " actions=" + describeActions(playbackActions));
        stateChanged();
        continuePlaybackAfterDelay();
    }

    private void continuePlayback() {
        if (repeatIterations <= 0 || playerControllerHuman.getGame().isGameOver()) {
            finishPlayback();
            return;
        }

        if (playbackActions.isEmpty()) {
            if (repeatIteration >= repeatIterations) {
                finishPlayback();
                return;
            }
            repeatIteration++;
            restartPlaybackActions();
            playerControllerHuman.getInputQueue().updateObservers();
        }

        // a pause or step ends only at the player's own priority prompt, where the game thread waits for them
        final boolean atPriority = playerControllerHuman.getInputProxy().getInput() instanceof InputPassPriority priorityInput
                && priorityInput.getChosenSa() == null;
        if (paused && !stepping && atPriority) {
            halted = true;
            stateChanged();
            return;
        }

        final int actionIndex = processNextAcceptedAction();
        if (actionIndex >= 0) {
            playbackActions.remove(actionIndex);
            playbackRetries = 0;
            if (atPriority) {
                stepping = false;
            }
            playbackThread.execute(this::continuePlayback);
            return;
        }
        if (actionIndex == WAIT_FOR_NEXT_INPUT) {
            // an opponent who chose to respond may take as long as they like
            final boolean waitingForOpponent = playerControllerHuman.getGame().getPhaseHandler().getPriorityPlayer()
                    != playerControllerHuman.getPlayer();
            if (!waitingForOpponent && ++playbackRetries > MAX_WAIT_RETRIES) {
                stopPlayback("stopped waiting");
                return;
            }
        } else if (++playbackRetries > MAX_REJECTED_ACTION_RETRIES) {
            stopPlayback("stopped");
            return;
        }

        continuePlaybackAfterDelay();
    }

    private void continuePlaybackAfterDelay() {
        ThreadUtil.delay(50, () -> playbackThread.execute(this::continuePlayback));
    }

    private int processNextAcceptedAction() {
        final Input inp = playerControllerHuman.getInputProxy().getInput();
        debug("input=" + describeInput() + " remaining=" + describeActions(playbackActions));
        if (inp instanceof InputLockUI) {
            return WAIT_FOR_NEXT_INPUT;
        } else if (inp instanceof InputPassPriority passPriorityInput && passPriorityInput.getChosenSa() != null) {
            return WAIT_FOR_NEXT_INPUT;
        } else if (inp instanceof InputAttack) {
            final int passPriority = findNextAction(PassPriorityAction.class);
            final int playerAction = findNextPlayerSelectionBefore(passPriority);
            if (playerAction >= 0) {
                return processActionAt(playerAction);
            }

            final int cardAction = findNextCardSelectionBefore(passPriority);
            final int cardResult = processActionAt(cardAction);
            if (cardResult >= 0) {
                return cardResult;
            }

            final int passResult = processAttackPassPriority(passPriority, inp);
            if (passResult >= 0) {
                return passResult;
            }
        } else if (inp instanceof InputSelectTargets) {
            for (int i = 0; i < playbackActions.size(); i++) {
                final PlayerAction action = playbackActions.get(i);
                if (action instanceof PassPriorityAction && noRemainingTargetSelectionsBefore(i)) {
                    return waitForInput(inp);
                }
                if (action instanceof FinishTargetingAction) {
                    if (noRemainingTargetSelectionsBefore(i) && processAction(action)) {
                        return i;
                    }
                    continue;
                }
                if (isSelectionAction(action)) {
                    if (processAction(action)) {
                        return i;
                    }
                }
            }
        } else if (inp instanceof InputSelectEntitiesFromList<?> selectInput) {
            return processNextListSelectionAction(selectInput);
        } else if (inp instanceof InputPayMana manaInput) {
            final int manaComboAction = findNextAction(ManaComboAction.class);
            final int paymentAction = findNextManaPaymentAction();
            if (manaComboAction >= 0 && (paymentAction < 0 || manaComboAction < paymentAction)) {
                if (payManaFromPoolBeforeManaCombo(manaInput, manaComboAction)) {
                    return WAIT_FOR_NEXT_INPUT;
                }
                return waitForInput(inp);
            }
            if (paymentAction >= 0 && processAction(playbackActions.get(paymentAction))) {
                return paymentAction;
            }
            final int manaSourceAction = activateLeadingRecordedManaSource();
            if (manaSourceAction >= 0) {
                return manaSourceAction;
            }
            if (manaInput.isActivatingManaAbility()) {
                return WAIT_FOR_NEXT_INPUT;
            }
            if (payAnyManaFromPool(manaInput)) {
                return WAIT_FOR_NEXT_INPUT;
            }
            if (activateFutureRecordedLandManaSource()) {
                return WAIT_FOR_NEXT_INPUT;
            }
            if (hasFutureUsableRecordedLandSelection()) {
                debug("waiting for recorded future land mana source");
                return WAIT_FOR_NEXT_INPUT;
            }
            return waitForInput(inp);
        } else if (inp instanceof InputConfirm) {
            final int confirmAction = findNextAction(PayCostAction.class, ConfirmAction.class);
            if (confirmAction >= 0 && processAction(playbackActions.get(confirmAction))) {
                return confirmAction;
            }
            return waitForInput(inp);
        } else if (inp instanceof InputPassPriority) {
            final int passPriority = findNextAction(PassPriorityAction.class);
            final int cardAction = findNextCardSelectionBefore(passPriority);
            final int activateAbility = findNextActionBefore(passPriority, ActivateAbilityAction.class);
            if (cardAction >= 0 && (activateAbility < 0 || cardAction < activateAbility)) {
                return processActionAt(cardAction, () -> waitForPendingCardAction(inp, cardAction));
            }

            final int activateResult = processActionAt(activateAbility);
            if (activateResult >= 0) {
                return activateResult;
            }

            if (cardAction >= 0) {
                return processActionAt(cardAction, () -> waitForPendingCardAction(inp, cardAction));
            }

            final int playerAction = findNextPlayerSelectionBefore(passPriority);
            if (playerAction >= 0) {
                return processActionAt(playerAction);
            }

            if (passPriority >= 0 && noRemainingTargetSelectionsBefore(passPriority)) {
                return skipOrProcessPassPriority(passPriority);
            }
        }

        for (int i = 0; i < playbackActions.size(); i++) {
            final PlayerAction action = playbackActions.get(i);
            if (inp instanceof InputAttack && action instanceof PassPriorityAction) {
                return processAttackPassPriority(i, inp);
            }
            if (inp instanceof InputPassPriority && action instanceof PassPriorityAction
                    && !noRemainingTargetSelectionsBefore(i)) {
                continue;
            }
            if (shouldSkipPassPriorityAction(i)) {
                debug("skipped obsolete " + action.describe());
                return i;
            }
            if (!(inp instanceof InputSelectTargets) && isTargetSelectionAction(action)) {
                continue;
            }
            if (processAction(action)) {
                return i;
            }
        }
        return NO_ACTION_ACCEPTED;
    }

    private int processActionAt(final int actionIndex) {
        return processActionAt(actionIndex, () -> NO_ACTION_ACCEPTED);
    }

    private int processActionAt(final int actionIndex, final IntSupplier fallback) {
        if (actionIndex < 0) {
            return NO_ACTION_ACCEPTED;
        }
        return processAction(playbackActions.get(actionIndex)) ? actionIndex : fallback.getAsInt();
    }

    private int skipOrProcessPassPriority(final int actionIndex) {
        if (actionIndex < 0) {
            return NO_ACTION_ACCEPTED;
        }
        if (shouldSkipPassPriorityAction(actionIndex)) {
            debug("skipped obsolete " + playbackActions.get(actionIndex).describe());
            return actionIndex;
        }
        return processActionAt(actionIndex);
    }

    private int processAttackPassPriority(final int actionIndex, final Input input) {
        if (actionIndex < 0) {
            return NO_ACTION_ACCEPTED;
        }
        final PlayerAction action = playbackActions.get(actionIndex);
        if (!(action instanceof PassPriorityAction passPriorityAction)) {
            return NO_ACTION_ACCEPTED;
        }
        if (!passPriorityAction.wasStackEmpty() && passPriorityAction.getPhase() == getCurrentPhase()) {
            return waitForInput(input);
        }
        final int result = processActionAt(actionIndex);
        if (result >= 0) {
            return result;
        }
        return waitForInput(input);
    }

    private int processNextListSelectionAction(final InputSelectEntitiesFromList<?> selectInput) {
        for (int i = 0; i < playbackActions.size(); i++) {
            final PlayerAction action = playbackActions.get(i);
            if (!isSelectionAction(action)) {
                continue;
            }
            if (processAction(action)) {
                return i;
            }
            return finishListSelectionIfAny(selectInput);
        }
        return finishListSelectionIfAny(selectInput);
    }

    private int finishListSelectionIfAny(final InputSelectEntitiesFromList<?> input) {
        return input.getSelected().isEmpty() ? NO_ACTION_ACCEPTED : waitForInput(input);
    }

    private boolean isTargetSelectionAction(final PlayerAction action) {
        return isSelectionAction(action) || action instanceof FinishTargetingAction;
    }

    private boolean isSelectionAction(final PlayerAction action) {
        return action instanceof SelectCardAction || action instanceof SelectPlayerAction;
    }

    private boolean isObsoleteStackPass(final PlayerAction action) {
        return action instanceof PassPriorityAction passPriorityAction
                && !passPriorityAction.wasStackEmpty()
                && isStackEmpty();
    }

    private boolean shouldSkipPassPriorityAction(final int actionIndex) {
        final PlayerAction action = playbackActions.get(actionIndex);
        return isObsoleteStackPass(action) || isTrailingMainPhasePassBeforeNextIteration(actionIndex);
    }

    private boolean isTrailingMainPhasePassBeforeNextIteration(final int actionIndex) {
        if (repeatIteration >= repeatIterations || !isStackEmpty()) {
            return false;
        }
        final PlayerAction action = playbackActions.get(actionIndex);
        if (!(action instanceof PassPriorityAction passPriorityAction) || !passPriorityAction.wasStackEmpty()
                || passPriorityAction.getPhase() != PhaseType.MAIN1
                || getCurrentPhase() != PhaseType.MAIN1) {
            return false;
        }
        for (int i = actionIndex + 1; i < playbackActions.size(); i++) {
            if (!(playbackActions.get(i) instanceof PassPriorityAction remainingPass)
                    || !remainingPass.wasStackEmpty()) {
                return false;
            }
        }
        return !actions.isEmpty() && !(actions.get(0) instanceof PassPriorityAction);
    }

    private boolean canReplayPassPriority(final PassPriorityAction action) {
        if (action.wasStackEmpty() != isStackEmpty()) {
            return false;
        }
        final PhaseType currentPhase = getCurrentPhase();
        return action.getPhase() == null
                || action.getPhase() == currentPhase
                || canAdvanceTowardRecordedCombatPass(action, currentPhase);
    }

    private boolean canReplayAttackPassPriority(final PassPriorityAction action) {
        return action.getPhase() == null || action.getPhase() == getCurrentPhase();
    }

    private PhaseType getCurrentPhase() {
        return playerControllerHuman.getGame().getPhaseHandler().getPhase();
    }

    private boolean isStackEmpty() {
        return playerControllerHuman.getGame().getStack().isEmpty();
    }

    private boolean canAdvanceTowardRecordedCombatPass(final PassPriorityAction action, final PhaseType currentPhase) {
        final PhaseType recordedPhase = action.getPhase();
        return action.wasStackEmpty()
                && currentPhase != null
                && recordedPhase != null
                && currentPhase.isBefore(recordedPhase)
                && isCombatPhase(currentPhase)
                && (isCombatPhase(recordedPhase) || recordedPhase == PhaseType.MAIN2);
    }

    private int waitForPendingCardAction(final Input input, final int actionIndex) {
        final PlayerAction action = playbackActions.get(actionIndex);
        if (!isStackEmpty()) {
            return waitForInput(input, "waiting for stack before " + action.describe());
        }
        if (isWaitingForPostCombatMainAction(actionIndex)) {
            return waitForInput(input, "waiting for postcombat main before " + action.describe());
        }
        if (isWaitingForAttackDeclaration(actionIndex)) {
            return waitForInput(input, "waiting for attack declaration before " + action.describe());
        }
        return NO_ACTION_ACCEPTED;
    }

    private int waitForInput(final Input input, final String debugMessage) {
        debug(debugMessage);
        return waitForInput(input);
    }

    private int waitForInput(final Input input) {
        // The priority input takes no OK on the host; its answers come from the GUI
        if (input instanceof InputPassPriority priorityInput) {
            priorityInput.passPriority();
        } else {
            input.selectButtonOK();
        }
        return WAIT_FOR_NEXT_INPUT;
    }

    private boolean isCombatPhase(final PhaseType phase) {
        return phase.name().startsWith("COMBAT_");
    }

    private boolean isWaitingForAttackDeclaration(final int actionIndex) {
        final Card card = findPendingPlayerCard(actionIndex);
        if (card == null || !card.isCreature()) {
            return false;
        }
        final PhaseType phase = getCurrentPhase();
        return phase == PhaseType.COMBAT_BEGIN || phase == PhaseType.COMBAT_DECLARE_ATTACKERS
                || playerControllerHuman.getGame().getPhaseHandler().hasExtraPhaseAfter(phase, PhaseType.COMBAT_BEGIN);
    }

    private boolean isWaitingForPostCombatMainAction(final int actionIndex) {
        if (findPendingPlayerCard(actionIndex) == null) {
            return false;
        }
        final PhaseType phase = getCurrentPhase();
        return phase == PhaseType.COMBAT_DECLARE_BLOCKERS
                || phase == PhaseType.COMBAT_FIRST_STRIKE_DAMAGE
                || phase == PhaseType.COMBAT_DAMAGE
                || phase == PhaseType.COMBAT_END;
    }

    private Card findPendingPlayerCard(final int actionIndex) {
        if (actionIndex < 0 || actionIndex >= playbackActions.size()) {
            return null;
        }
        final Card card = findCard(selectedCardView(playbackActions.get(actionIndex)));
        return isControlledByPlayer(card) ? card : null;
    }

    private int findNextAction(final Class<?>... actionClasses) {
        return findNextActionBefore(playbackActions.size(), actionClasses);
    }

    private int findNextManaPaymentAction() {
        for (int i = 0; i < playbackActions.size(); i++) {
            final PlayerAction action = playbackActions.get(i);
            if (action instanceof PayManaFromPoolAction || action instanceof ConfirmAction) {
                return i;
            }
            if (!(action instanceof ManaComboAction)) {
                return NO_ACTION_ACCEPTED;
            }
        }
        return NO_ACTION_ACCEPTED;
    }

    private boolean payManaFromPoolBeforeManaCombo(final InputPayMana input, final int manaComboAction) {
        if (input.isPaid() || manaComboAction < 0 || manaComboAction >= playbackActions.size()
                || !(playbackActions.get(manaComboAction) instanceof ManaComboAction action)) {
            return false;
        }
        for (final Map.Entry<Byte, Integer> entry : action.getManaCombo().entrySet()) {
            if (entry.getValue() != null && entry.getValue() > 0 && payManaFromPool(input, entry.getKey())) {
                return true;
            }
        }
        for (final byte color : MagicColor.WUBRGC) {
            if (payManaFromPool(input, color)) {
                return true;
            }
        }
        return false;
    }

    private boolean payManaFromPool(final InputPayMana input, final byte color) {
        input.useManaFromPool(color);
        return input.isPaid();
    }

    private boolean payAnyManaFromPool(final InputPayMana input) {
        if (playerControllerHuman.getPlayer().getManaPool().isEmpty()) {
            return false;
        }
        final int poolBefore = playerControllerHuman.getPlayer().getManaPool().totalMana();
        for (final byte color : MagicColor.WUBRGC) {
            input.useManaFromPool(color);
            if (input.isPaid()
                    || playerControllerHuman.getPlayer().getManaPool().totalMana() < poolBefore) {
                return true;
            }
        }
        return false;
    }

    private int activateLeadingRecordedManaSource() {
        final int size = findLeadingManaSourceSearchSize();
        for (int i = 0; i < size; i++) {
            final PlayerAction action = playbackActions.get(i);
            if (activateRecordedManaSource(findCard(selectedCardView(action)), action)) {
                return i;
            }
        }
        return NO_ACTION_ACCEPTED;
    }

    private int findLeadingManaSourceSearchSize() {
        for (int i = 0; i < playbackActions.size(); i++) {
            final PlayerAction action = playbackActions.get(i);
            if (!(action instanceof SelectCardAction)) {
                return i;
            }
        }
        return playbackActions.size();
    }

    private boolean activateFutureRecordedLandManaSource() {
        final int start = findLeadingManaSourceSearchSize();
        for (int i = start; i < playbackActions.size(); i++) {
            final PlayerAction action = playbackActions.get(i);
            if (activateRecordedManaSource(exactRecordedLandManaSource(selectedCardView(action)), action)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasFutureUsableRecordedLandSelection() {
        final int start = findLeadingManaSourceSearchSize();
        for (int i = start; i < playbackActions.size(); i++) {
            if (exactRecordedLandManaSource(selectedCardView(playbackActions.get(i))) != null) {
                return true;
            }
        }
        return false;
    }

    private Card exactRecordedLandManaSource(final CardView recordedCard) {
        final Card card = playerControllerHuman.getCard(recordedCard);
        return isControlledByPlayer(card) && !card.isTapped() && card.isLand() ? card : null;
    }

    private boolean activateRecordedManaSource(final Card card, final PlayerAction action) {
        if (card == null || card.isTapped() || card.getManaAbilities().isEmpty()) {
            return false;
        }
        replayedManaAbility = action instanceof SelectCardAction select ? select.getAbilityDescription() : null;
        try {
            final boolean activated = playerControllerHuman.getInputProxy().getInput() instanceof InputPassPriority priorityInput
                    ? playAtPriority(priorityInput, card, replayedManaAbility)
                    : playerControllerHuman.selectCard(card.getView(), null, null);
            if (!activated) {
                return false;
            }
        } finally {
            replayedManaAbility = null;
        }
        debug("using future mana source " + action.describe());
        return true;
    }

    @Override
    public SpellAbility rememberedManaAbility(final List<SpellAbility> choices) {
        for (final SpellAbility choice : choices) {
            if (choice.toUnsuppressedString().equals(replayedManaAbility)) {
                return choice;
            }
        }
        return null;
    }

    private boolean isControlledByPlayer(final Card card) {
        return card != null && playerControllerHuman.getPlayer().equals(card.getController());
    }

    private int findNextActionBefore(final int endIndex, final Class<?>... actionClasses) {
        final int size = endIndex < 0 ? playbackActions.size() : Math.min(endIndex, playbackActions.size());
        for (int i = 0; i < size; i++) {
            final PlayerAction action = playbackActions.get(i);
            for (final Class<?> actionClass : actionClasses) {
                if (actionClass.isInstance(action)) {
                    return i;
                }
            }
        }
        return NO_ACTION_ACCEPTED;
    }

    private int findNextCardSelectionBefore(final int endIndex) { return findNextActionBefore(endIndex, SelectCardAction.class); }

    private int findNextPlayerSelectionBefore(final int endIndex) { return findNextActionBefore(endIndex, SelectPlayerAction.class); }

    private boolean noRemainingTargetSelectionsBefore(final int endIndex) {
        final int size = Math.min(endIndex, playbackActions.size());
        for (int i = 0; i < size; i++) {
            if (isSelectionAction(playbackActions.get(i))) {
                return false;
            }
        }
        return true;
    }

    private void finishPlayback() {
        repeatIteration = 0;
        repeatIterations = 0;
        playbackRetries = 0;
        playbackActions.clear();
        paused = false;
        stepping = false;
        halted = false;
        stateChanged();
    }

    /** A netplay client's controller has no macro system of its own, so its buttons show the state sent here. */
    private void stateChanged() {
        if (playerControllerHuman.isRemoteClient()) {
            playerControllerHuman.getGui().applyMacroState(new State(isReplaying(), isPaused(), hasRememberedActions()));
        }
        playerControllerHuman.getInputQueue().updateObservers();
    }

    private void restartPlaybackActions() {
        playbackActions.clear();
        playbackActions.addAll(actions);
    }

    private void stopPlayback(final String reason) {
        debug(reason + " input=" + describeInput() + " remaining=" + describeActions(playbackActions));
        finishPlayback();
        playerControllerHuman.getGui().message(
                localizer.getMessage("lblMacroPlaybackStopped"), localizer.getMessage("lblRepeatActionSequence"));
    }

    public boolean processAction(PlayerAction action) {
        debug("try " + action.describe());
        final Input inp = playerControllerHuman.getInputProxy().getInput();
        if (action instanceof ActivateAbilityAction activateAbilityAction) {
            if (inp instanceof InputPassPriority passPriorityInput) {
                return debugResult(action, activateAbility(passPriorityInput, activateAbilityAction));
            }
        } else if (action instanceof PassPriorityAction passPriorityAction) {
            if (inp instanceof InputPassPriority priorityInput && canReplayPassPriority(passPriorityAction)) {
                priorityInput.passPriority();
                return debugResult(action, true);
            }
            if (inp instanceof InputAttack && canReplayAttackPassPriority(passPriorityAction)) {
                inp.selectButtonOK();
                return debugResult(action, true);
            }
        } else if (action instanceof FinishTargetingAction) {
            if (inp instanceof InputSelectTargets) {
                inp.selectButtonOK();
                return debugResult(action, true);
            }
        } else if (action instanceof PayManaFromPoolAction) {
            if (inp instanceof InputPayMana) {
                ((InputPayMana) inp).useManaFromPool(((PayManaFromPoolAction) action).getSelectedColor());
                return debugResult(action, true);
            }
        } else if (action instanceof PayCostAction) {
            if (inp instanceof InputConfirm) {
                inp.selectButtonOK();
                return debugResult(action, true);
            }
        } else if (action instanceof ConfirmAction confirmAction) {
            if (inp instanceof InputConfirm || inp instanceof InputPayMana) {
                if (confirmAction.isConfirmed()) {
                    inp.selectButtonOK();
                } else {
                    inp.selectButtonCancel();
                }
                return debugResult(action, true);
            }
        } else {
            GameEntityView gev = action.getGameEntityView();
            if (gev instanceof CardView cardView) {
                return debugResult(action, selectCard(cardView,
                        action instanceof SelectCardAction select ? select.getAbilityDescription() : null));
            } else if (gev instanceof PlayerView playerView) {
                return debugResult(action, selectPlayer(playerView));
            }
        }
        return debugResult(action, false);
    }

    private boolean activateAbility(final InputPassPriority input, final ActivateAbilityAction action) {
        final GameEntityView view = action.getGameEntityView();
        if (!(view instanceof CardView cardView)) {
            return false;
        }

        final Card card = findCard(cardView);
        return card != null && activateAbility(input, card, action.getAbilityDescription());
    }

    private boolean activateAbility(final InputPassPriority input, final Card card, final String abilityDescription) {
        for (final SpellAbility ability : card.getAllPossibleAbilities(playerControllerHuman.getPlayer(), true)) {
            if (ability.toUnsuppressedString().equals(abilityDescription)) {
                return input.selectAbility(ability);
            }
        }
        return false;
    }

    private boolean selectPlayer(final PlayerView playerView) {
        final Input inp = playerControllerHuman.getInputProxy().getInput();
        if (!(inp instanceof InputSelectTargets targetInput)) {
            return false;
        }
        final Player player = playerControllerHuman.getGame().getPlayer(playerView);
        return player != null && targetInput.selectPlayerForMacro(player, null);
    }

    private boolean selectCard(final CardView cardView, final String abilityDescription) {
        final Input inp = playerControllerHuman.getInputProxy().getInput();
        if (inp instanceof InputSelectEntitiesFromList<?> selectInput) {
            final Card choice = findListChoice(cardView, selectInput);
            return choice != null && playerControllerHuman.selectCard(choice.getView(), null, null);
        }

        final Card directCard = findCard(cardView);
        if (inp instanceof InputSelectTargets targetInput) {
            return directCard != null && targetInput.selectCardForMacro(directCard, null);
        }

        if (inp instanceof InputPassPriority passPriorityInput) {
            return directCard != null && playAtPriority(passPriorityInput, directCard, abilityDescription);
        }
        if (directCard != null && playerControllerHuman.selectCard(directCard.getView(), null, null)) {
            return true;
        }

        return false;
    }

    /** Plays the recorded ability; a card with several and no match asks the player, as the click would have. */
    private boolean playAtPriority(final InputPassPriority input, final Card card, final String abilityDescription) {
        final List<SpellAbility> abilities = card.getAllPossibleAbilities(playerControllerHuman.getPlayer(), true);
        if (abilities.isEmpty()) {
            return false;
        }
        if (abilities.size() == 1) {
            return input.selectAbility(abilities.get(0));
        }
        if (activateAbility(input, card, abilityDescription)) {
            return true;
        }
        final SpellAbility ability = playerControllerHuman.getAbilityToPlay(card, abilities, null);
        return ability != null && input.selectAbility(ability);
    }

    private Card findListChoice(final CardView recordedChoice, final InputSelectEntitiesFromList<?> selectInput) {
        final Card exactChoice = playerControllerHuman.getCard(recordedChoice);
        if (exactChoice != null && selectInput.getValidChoices().contains(exactChoice)) {
            return exactChoice;
        }
        if (recordedChoice == null || isRecordedBattlefieldLandChoice(recordedChoice, exactChoice, selectInput)) {
            return null;
        }
        for (final GameEntity validChoice : selectInput.getValidChoices()) {
            if (validChoice instanceof Card card && isEquivalentCard(recordedChoice, card)) {
                return card;
            }
        }
        for (final GameEntity validChoice : selectInput.getValidChoices()) {
            if (validChoice instanceof Card card && isEquivalentToken(recordedChoice, card)) {
                return card;
            }
        }
        debug("no list match for " + recordedChoice + " choices=" + selectInput.getValidChoices());
        return null;
    }

    private boolean isRecordedBattlefieldLandChoice(final CardView recordedChoice, final Card exactChoice,
                                                    final InputSelectEntitiesFromList<?> selectInput) {
        if (!(exactChoice == null ? recordedChoice.getCurrentState().getType().isLand() : exactChoice.isLand())) {
            return false;
        }
        for (final GameEntity validChoice : selectInput.getValidChoices()) {
            if (validChoice instanceof Card card && card.isInZone(ZoneType.Battlefield)) {
                return true;
            }
        }
        return false;
    }

    private boolean isEquivalentToken(final CardView original, final Card candidate) {
        return isTokenLike(original)
                && isTokenLike(candidate.getView())
                && hasSameController(original, candidate)
                && normalizeTokenName(original.getName()).equals(normalizeTokenName(candidate.getView().getName()));
    }

    private boolean isTokenLike(final CardView card) {
        return card.isToken() || card.getName().endsWith(" Token");
    }

    private String normalizeTokenName(final String name) {
        String normalized = name;
        while (normalized.endsWith(" Token")) {
            normalized = normalized.substring(0, normalized.length() - " Token".length());
        }
        return normalized;
    }

    private boolean hasSameController(final CardView original, final Card candidate) {
        return original.getController() == null || original.getController().equals(candidate.getView().getController());
    }

    private Card findCard(final CardView cardView) {
        if (cardView == null) {
            return null;
        }
        final Card directCard = playerControllerHuman.getCard(cardView);
        if (directCard != null) {
            return directCard;
        }
        for (final Card card : playerControllerHuman.getGame().getCardsInGame()) {
            if (isEquivalentCard(cardView, card)) {
                return card;
            }
        }
        return null;
    }

    private boolean isEquivalentCard(final CardView original, final Card candidate) {
        return original.getName().equals(candidate.getView().getName())
                && original.isToken() == candidate.isToken()
                && hasSameController(original, candidate);
    }

    private CardView selectedCardView(final PlayerAction action) {
        return action instanceof SelectCardAction && action.getGameEntityView() instanceof CardView cardView ? cardView : null;
    }

    private boolean debugResult(final PlayerAction action, final boolean result) {
        debug((result ? "accepted " : "rejected ") + action.describe());
        return result;
    }

    private void debug(final String message) {
        if (DEBUG) {
            System.out.println(DEBUG_PREFIX + message);
        }
    }

    private String describeInput() {
        final Input inp = playerControllerHuman.getInputProxy().getInput();
        return inp == null ? "none" : inp.getClass().getSimpleName();
    }

    private String describeActions(final List<PlayerAction> actionList) {
        final StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < actionList.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(actionList.get(i).describe());
        }
        sb.append("]");
        return sb.toString();
    }
}
