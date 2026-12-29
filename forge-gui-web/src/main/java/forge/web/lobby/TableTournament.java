package forge.web.lobby;

import forge.game.GameType;
import forge.gamemodes.match.GameLobby;
import forge.gamemodes.net.server.ServerGameLobby;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.TournamentField;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.web.deck.DeckCatalog;
import forge.web.match.NetplaySeat;
import forge.web.protocol.FromBrowser.TableTourney;
import forge.web.protocol.ToBrowser.TableTourneyState;
import forge.web.tournament.TournamentChoices;

/** The tournament the host's own table plays in place of one match, until it starts. */
public final class TableTournament {
    private final Lobby owner;
    private final NetplaySeat local;
    /** The host's pick, or null for one match. It stays picked from one table to the next. */
    private volatile TableTourney pick;

    TableTournament(final Lobby owner, final NetplaySeat local) {
        this.owner = owner;
        this.local = local;
    }

    /** The table that can play a tournament, or null. No one else can join it, and it is not a draft or sealed one. */
    private ServerGameLobby table() {
        final ServerGameLobby lobby = owner.host();
        return lobby == null || owner.shareable() || Lobby.limited(lobby) ? null : lobby;
    }

    /** Whether the table plays a tournament. */
    public boolean isOn() {
        return pick() != null;
    }

    private TableTourney pick() {
        return table() == null ? null : pick;
    }

    /**
     * Makes the table play a tournament, or with null one match. A tournament plays its format without variants, so picking one
     * switches them off. A new shape deals the seats into its teams.
     */
    public void set(final TableTourney next) {
        final ServerGameLobby lobby = table();
        if (lobby == null || next != null && (next.structure() == null || next.ai() == null || next.between() == null || next.shape() == null
                || next.loss() == null)) {
            return;
        }
        final TableTourney was = pick;
        if (next != null && was == null) {
            for (final GameType v : Lobby.variantsOn(lobby)) {
                owner.setVariant(v, false, false);
            }
        }
        pick = next;
        if (next != null && was != null && next.shape() != was.shape()) {
            dealTeams(lobby, next);
        } else if (next == null && was != null && was.shape().teamSize() > 1) {
            // One match goes back to a free-for-all, because the tournament dealt the teams
            owner.setTeams(0);
        }
        local.pushLobby();
    }

    /** Deals the seats into the tournament's teams, which each seat's team tab can then change. One-seat teams leave a free-for-all. */
    private void dealTeams(final ServerGameLobby lobby, final TableTourney t) {
        final int per = t.shape().teamSize();
        final int seats = lobby.getNumberOfSlots();
        final int count = per > 1 && seats % per == 0 ? seats / per : 0;
        if (count != Lobby.teams(lobby)) {
            owner.setTeams(count);
        }
    }

    /** Seats added or removed under a tournament of teams make more or fewer teams. */
    void seatsChanged() {
        final TableTourney t = pick();
        if (t != null && t.shape().teamSize() > 1) {
            dealTeams(owner.host(), t);
        }
    }

    TableTourneyState state(final GameLobby lobby) {
        final TableTourney t = pick();
        if (t == null) {
            return null;
        }
        final int seats = lobby.getNumberOfSlots();
        final int entrants = seats / t.shape().teamSize();
        return new TableTourneyState(t, entrants, Tournament.rounds(t.structure(), entrants, t.rounds()), TournamentChoices.of(seats, t.shape()));
    }

    /** Why the table cannot play its tournament, or null. */
    String problem(final GameLobby lobby) {
        final TableTourney t = pick();
        return t == null ? null : lobby.tournamentProblem(local.webSeat(), t.structure(), t.shape());
    }

    /** Enters the table's seats in the tournament. {@link Lobby#problems()} has checked that they can play it. */
    public TournamentField enter() {
        final TableTourney t = pick();
        final Settings settings = new Settings(t.structure(), t.rounds(), FModel.getPreferences().getPrefInt(FPref.UI_MATCHES_PER_GAME),
                t.ai(), t.between(), t.shape(), t.loss());
        // Named for its format, as the table's Format field shows it
        final String name = owner.cardPool() != null ? owner.cardPool().getName() : owner.format().toString();
        synchronized (DeckCatalog.DECKS) {
            return owner.host().enterTournament(local.webSeat(), name, settings, owner::deckAt);
        }
    }
}
