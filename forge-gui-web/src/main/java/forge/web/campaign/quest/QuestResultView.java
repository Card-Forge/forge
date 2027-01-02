package forge.web.campaign.quest;

import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.model.FModel;
import forge.web.campaign.RecordedWinLoseView;
import forge.web.protocol.CampaignProtocol.RewardKind;
import forge.web.protocol.CampaignProtocol.RewardStep;

import java.util.List;

/** Records what the controller shows after one game as reward steps. */
final class QuestResultView extends RecordedWinLoseView {
    private final List<RewardStep> steps;
    /** The credits when the last message was shown. The controller changes them just before the message that says so. */
    private long credits = credits();

    QuestResultView(final List<RewardStep> steps) {
        this.steps = steps;
    }

    private static long credits() {
        return FModel.getQuest().getAssets().getCredits();
    }

    private long paid() {
        final long before = credits;
        credits = credits();
        return credits - before;
    }

    @Override
    public void showCards(final String title, final List<PaperCard> cards) {
        steps.add(QuestRewards.cards(title, cards));
    }

    @Override
    public void showLostCards(final String title, final List<PaperCard> cards) {
        steps.add(QuestRewards.lostCards(title, cards));
    }

    @Override
    public void showMessage(final String message, final String title, final FSkinProp icon) {
        steps.add(QuestRewards.message(title, message, icon, paid()));
    }

    /** Adds credits taken after the last message to that message. A loss is announced before its credits are taken. */
    void settle() {
        final long paid = paid();
        for (int i = steps.size() - 1; i >= 0 && paid != 0; i--) {
            final RewardStep step = steps.get(i);
            if (step.kind() == RewardKind.MESSAGE) {
                steps.set(i, QuestRewards.paying(step, step.amount() + paid));
                return;
            }
        }
    }
}
