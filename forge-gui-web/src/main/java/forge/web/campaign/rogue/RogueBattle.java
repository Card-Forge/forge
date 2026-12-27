package forge.web.campaign.rogue;

import forge.game.GameView;
import forge.gamemodes.rogue.RogueMetaProgress;
import forge.gamemodes.rogue.RoguePlanebound;
import forge.gamemodes.rogue.RogueRun;
import forge.gamemodes.rogue.RogueRunHistoryEntry;
import forge.gamemodes.rogue.RogueWinLoseController;
import forge.gamemodes.rogue.flow.RogueDecisions.RogueMatch;
import forge.gamemodes.rogue.flow.RogueFlow;
import forge.gamemodes.rogue.path.NodePlanebound;
import forge.localinstance.skin.FSkinProp;
import forge.util.Localizer;
import forge.web.protocol.CampaignProtocol.CampaignResult;
import forge.web.protocol.CampaignProtocol.ResultButton;
import forge.web.protocol.RogueProtocol.Spoil;
import forge.web.protocol.RogueProtocol.TellGains;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/** A match from its start until what follows its result is done. Only the flow thread uses it, except for its volatile fields and left. */
final class RogueBattle {
    /** The result's buttons: on to the map or out of the run, and after the boss the two endings. */
    private static final String CONTINUE = "continue";
    static final String COMPLETE = "complete";
    static final String ENDLESS = "endless";

    /** What the run's bar holds back, and the question that counts it in, or 0 before one shows it. */
    record Held(TellGains gains, int question) {
    }

    final RogueRun run;
    final RoguePlanebound plane;
    volatile boolean failed;
    /** Set as the player leaves, so the draw that closing the table causes is not taken for the result. */
    volatile boolean leaving;
    /** The host's view of the game whose result is taken. A match has one. */
    volatile GameView game;
    volatile CampaignResult result;
    /** The button the match was left by, or null. */
    final CompletableFuture<String> left = new CompletableFuture<>();
    /** Null until the game is over. */
    RogueWinLoseController controller;
    RogueResultView view;
    /** Whether the battle's spoils were sent to be shown, which the run's bar waits for. */
    boolean spoilsShown;
    /** What the screen showing the spoils counts into the run's bar, and that screen's question once asked, or null and 0. */
    private TellGains shownGains;
    private int spoilsQuestion;
    /** The run's gold and the player's echoes before the result's rewards. */
    private int goldBefore;
    private int echoesBefore;

    RogueBattle(final RogueMatch match) {
        run = match.run();
        plane = match.node() == null ? null : match.node().getRoguePlanebound();
    }

    /** Runs the result's script, whose first question waits until the match is left. */
    void score(final RogueFlow flow) {
        view = new RogueResultView();
        goldBefore = run.getCurrentGold();
        echoesBefore = RogueMetaProgress.getInstance().getTotalEchoes();
        controller = flow.matchOver(game, view);
        if (view.script != null) {
            view.script.run();
        }
    }

    /** The battle's spoils, which then count as shown. */
    List<Spoil> spoils() {
        final List<Spoil> list = List.copyOf(view.spoils);
        if (!spoilsShown && !list.isEmpty()) {
            shownGains = gains();
        }
        spoilsShown = true;
        return list;
    }

    /** The first question once the spoils are listed is the screen showing them. */
    void asked(final int question) {
        if (shownGains != null && spoilsQuestion == 0) {
            spoilsQuestion = question;
        }
    }

    /**
     * What the run's bar holds back of the battle's spoils: all of them until a screen shows them, then what that screen counts in, for as long
     * as its question is open, so each page sent is right whatever order the browser reads the page and the question in. question is the open one, or 0.
     */
    Held held(final int question) {
        if (controller == null) {
            return null;
        }
        if (!spoilsShown) {
            return new Held(gains(), 0);
        }
        return question != 0 && question == spoilsQuestion ? new Held(shownGains, question) : null;
    }

    /**
     * A gain counts only when a spoil names it, so a gain no screen lists, such as a boss's gold, is not held back.
     * The life gained is what the run has over the life it kept from the match, which the win's effects add to.
     */
    private TellGains gains() {
        final Set<String> icons = view.spoils.stream().map(Spoil::icon).filter(Objects::nonNull).collect(Collectors.toSet());
        final int kept = run.getMaxLife() > 0 ? Math.min(run.getLastMatchRawLife(), run.getMaxLife()) : run.getLastMatchRawLife();
        return new TellGains(icons.contains(FSkinProp.ICO_QUEST_COIN.name()) ? Math.max(0, run.getCurrentGold() - goldBefore) : 0,
                icons.contains(FSkinProp.ICO_QUEST_GOLD.name()) ? Math.max(0, RogueMetaProgress.getInstance().getTotalEchoes() - echoesBefore) : 0,
                icons.contains(FSkinProp.ICO_QUEST_CHARM.name()) ? Math.max(0, run.getCurrentLife() - kept) : 0);
    }

    CampaignResult result(final RogueFlow flow) {
        final Localizer text = Localizer.getInstance();
        final List<ResultButton> buttons;
        if (flow.offersEnding(controller)) {
            final boolean unlocked = RogueMetaProgress.getInstance().isEndlessModeUnlocked();
            buttons = List.of(new ResultButton(text.getMessage("lblRogueCompleteRun"), COMPLETE, true),
                    new ResultButton(text.getMessage("lblRogueGoEndless"), ENDLESS, false, unlocked ? null : text.getMessage("lblRogueUnlockEndlessHint")));
        } else {
            buttons = List.of(new ResultButton(view.getBtnQuit().getText(), CONTINUE, true));
        }
        return new CampaignResult(controller.hasWonMatch(), true, flow.resultTitle(controller), detail(), buttons);
    }

    /** A result that only lets the player out of the match, for one that could not be scored. */
    CampaignResult unscored(final String problem) {
        return new CampaignResult(controller != null && controller.hasWonMatch(), true, problem, null,
                List.of(new ResultButton(Localizer.getInstance().getMessage("btnContinue"), CONTINUE, true)));
    }

    private String detail() {
        final Localizer text = Localizer.getInstance();
        if (run.getEndlessLevel() > 0 && run.isRunWon()) {
            return text.getMessage("lblRogueEndlessLevel", run.getEndlessLevel());
        }
        if (controller.hasFailedRun()) {
            final List<RogueRunHistoryEntry> history = RogueMetaProgress.getInstance().getRunHistory();
            return history.isEmpty() ? null : history.get(history.size() - 1).getOutcomeDetail();
        }
        if (!controller.hasWonMatch()) {
            return text.getMessage("lblRogueContinuumRevive", run.getCurrentLife());
        }
        if (controller.hasWonRun() && run.getCurrentNode() instanceof NodePlanebound boss) {
            return text.getMessage("lblRogueHistoryBossSlain", boss.getRoguePlanebound().planeboundName());
        }
        return null;
    }
}
