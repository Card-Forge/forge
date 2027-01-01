package forge.web;

import com.google.gson.JsonObject;
import forge.game.Game;
import forge.game.Match;
import forge.game.player.Player;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.match.PreparedMatch;
import forge.web.campaign.Campaign;
import forge.web.campaign.CampaignSession;
import forge.web.deck.DeckWorkspace;
import forge.web.limited.DraftOwner;
import forge.web.protocol.CampaignProtocol.CampaignResult;
import forge.web.protocol.CampaignProtocol.ResultButton;
import forge.web.protocol.MessageJson;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Runs a campaign mode's matches with no browser and no netplay. A concession ends each game, so no turns are played. */
final class CampaignTable implements Campaign.Host {
    private final Campaign campaign;
    private final String save;
    private PreparedMatch prepared;
    private Match match;

    CampaignTable(final Campaign campaign, final String save) {
        this.campaign = campaign;
        this.save = campaign.open(save);
    }

    /** Gives the mode a command from the open save's pages, and returns the messages it answers with. */
    List<JsonObject> send(final JsonObject command) {
        final List<JsonObject> replies = new ArrayList<>();
        campaign.handle(replies::add, MessageJson.decode(command), save, this);
        return replies;
    }

    /** Ends the match's next game and returns the result the mode records. */
    CampaignResult finishGame(final boolean won) {
        final Game game = match.createGame();
        for (final Player p : List.copyOf(game.getPlayers())) {
            if ((p.getRegisteredPlayer() == prepared.human()) != won) {
                p.concede();
            }
        }
        game.getAction().checkGameOverCondition();
        final CampaignResult result = campaign.gameOver(game.getView());
        campaign.resultSent();
        return result;
    }

    static List<String> buttons(final CampaignResult result) {
        return result.buttons().stream().map(ResultButton::action).toList();
    }

    @Override
    public void startMatch(final String mode, final String from, final Supplier<PreparedMatch> prepare, final Runnable failed) {
        prepared = prepare.get();
        match = new Match(prepared.rules(), prepared.players(), mode);
    }

    @Override
    public boolean hosting() {
        return true;
    }

    @Override
    public CampaignSession.Session session() {
        return null;
    }

    @Override
    public void show() {
    }

    @Override
    public DeckWorkspace decks() {
        return null;
    }

    @Override
    public void opened(final String opened) {
    }

    @Override
    public boolean startDraft(final BoosterDraft draft, final DraftOwner owner) {
        return false;
    }
}
