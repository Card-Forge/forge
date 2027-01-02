package forge.web.campaign.quest;

import forge.game.GameView;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestEvent;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.QuestWinLoseController;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.web.campaign.Campaign;
import forge.web.deck.DeckFacts;
import forge.web.protocol.CampaignProtocol.CampaignResult;
import forge.web.protocol.CampaignProtocol.ResultButton;
import forge.web.protocol.CampaignProtocol.RewardStep;

import java.util.ArrayList;
import java.util.List;

/** A duel or a challenge. Quest's own controller rewards each game, and records the match when it is left. */
final class QuestBattle implements QuestMatch {
    private final QuestEvent event;
    private final List<RewardStep> rewards;
    private QuestWinLoseController controller;
    private QuestResultView view;

    QuestBattle(final QuestEvent event, final List<RewardStep> rewards) {
        this.event = event;
        this.rewards = rewards;
    }

    @Override
    public void start(final Campaign.Host host, final Runnable notStarted) {
        final QuestController quest = FModel.getQuest();
        quest.getDuelsManager().randomizeOpponents();
        quest.setCurrentEvent(event);
        quest.save();
        final String face = DeckFacts.cover(event.getEventDeck());
        host.startMatch(QuestGame.MODE, quest.getName(), () -> {
            final PreparedMatch match = QuestUtil.prepareMatch();
            match.players().get(1).getPlayer().setAvatarCardImageKey(face);
            return match;
        }, () -> {
            quest.setCurrentEvent(null);
            QuestUtil.setEvent(null);
            notStarted.run();
        });
    }

    @Override
    public CampaignResult gameOver(final GameView game) {
        view = new QuestResultView(rewards);
        controller = new QuestWinLoseController(game, view);
        controller.showRewards();
        final boolean over = game.isMatchOver();
        final List<ResultButton> buttons = new ArrayList<>();
        if (!over) {
            buttons.add(new ResultButton(view.getBtnContinue().getText(), "nextGame", true));
        }
        buttons.add(new ResultButton(view.getBtnQuit().getText(), over ? "leave" : "quit", over));
        return new CampaignResult(game.isWinner(GamePlayerUtil.getQuestPlayer()), over, null, null, buttons);
    }

    @Override
    public void resultSent() {
        view.runScript();
    }

    @Override
    public void left() {
        if (controller == null) {
            FModel.getQuest().setCurrentEvent(null);
        } else {
            controller.actionOnQuit();
            view.settle();
        }
        // The event is kept in a static field. A challenge that supplies its own deck would pass every deck check until it is cleared
        QuestUtil.setEvent(null);
    }
}
