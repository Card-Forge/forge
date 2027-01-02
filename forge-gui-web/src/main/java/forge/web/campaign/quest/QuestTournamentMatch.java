package forge.web.campaign.quest;

import forge.game.GameView;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.quest.QuestEventDraft;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.TournamentField;
import forge.gamemodes.tournament.TournamentRunner;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.Localizer;
import forge.web.campaign.Campaign;
import forge.web.protocol.CampaignProtocol.CampaignResult;
import forge.web.protocol.CampaignProtocol.ResultButton;

import java.util.List;

/** The player's next match in the entered tournament. The AI matches of its round get weighted results, as on mobile. */
final class QuestTournamentMatch implements QuestMatch, TournamentRunner.Host {
    /** Made for one match, so it has the deck as the player last edited it. */
    private final TournamentRunner runner;
    private Campaign.Host host;
    private Runnable notStarted;
    private TournamentPairing pairing;

    QuestTournamentMatch(final QuestEventDraft draft) {
        runner = new TournamentRunner(draft.createField(GamePlayerUtil.getGuiPlayer().getIdentity()), this);
    }

    @Override
    public void start(final Campaign.Host host0, final Runnable notStarted0) {
        host = host0;
        notStarted = notStarted0;
        // Desktop can leave AI matches of the last round unplayed, and until they are decided the player has no match
        if (runner.tournament().pairingOf(0) == null) {
            runner.finishWeighted();
        }
        runner.ready(0);
        runner.finishWeighted();
    }

    @Override
    public void open(final TournamentPairing opened) {
        pairing = opened;
        host.startMatch(QuestGame.MODE, FModel.getQuest().getName(), () -> {
            final TournamentField field = runner.field();
            final List<RegisteredPlayer> players = field.players(opened, entrant -> entrant == 0 ? GamePlayerUtil.getGuiPlayer()
                    : GamePlayerUtil.createAiPlayer(field.player(entrant), null));
            return new PreparedMatch(field.rules(), null, players, players.get(Tournament.entrants(opened).indexOf(0)));
        }, () -> {
            runner.failedToOpen(opened);
            notStarted.run();
        });
    }

    @Override
    public void save() {
        FModel.getQuest().save();
    }

    @Override
    public void changed() {
    }

    @Override
    public CampaignResult gameOver(final GameView game) {
        runner.gameEnded(pairing, game.getMatch());
        final boolean over = game.isMatchOver();
        final Localizer text = Localizer.getInstance();
        final List<ResultButton> buttons = over
                ? List.of(new ResultButton(text.getMessage("lblWebQuestContinueTournament"), "leave", true))
                : List.of(new ResultButton(text.getMessage("btnContinue"), "nextGame", true),
                        new ResultButton(text.getMessage("lblWebQuestForfeitTournament"), "quit", false, null, text.getMessage("lblWebQuestForfeitAsk")));
        return new CampaignResult(game.isWinner(GamePlayerUtil.getGuiPlayer()), over, null, null, buttons);
    }

    /** A match left before it is decided is forfeited. */
    @Override
    public void left() {
        runner.left(pairing, 0);
    }
}
