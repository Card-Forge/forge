package forge.web.campaign.quest;

import forge.game.GameView;
import forge.web.campaign.Campaign;
import forge.web.protocol.CampaignProtocol.CampaignResult;

/** A match a quest started: a duel, a challenge or a round of a tournament. */
interface QuestMatch {
    /** notStarted runs if the match does not start. */
    void start(Campaign.Host host, Runnable notStarted);

    CampaignResult gameOver(GameView game);

    /** The result of the last game was sent to the browser. */
    default void resultSent() {
    }

    void left();
}
