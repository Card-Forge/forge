package forge.gamemodes.tournament;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

import forge.gamemodes.tournament.Tournament.Decided;
import forge.gamemodes.tournament.Tournament.Settings;

/**
 * What a client is shown of a tournament. Entrants are numbered by their place in entrants.
 * schedule holds every round from 1 to rounds. A round not yet paired is empty, except in round robin, whose whole schedule is known.
 */
public record TournamentView(String name, Settings settings, List<Entrant> entrants, int round, int rounds,
        List<List<Match>> schedule, List<Standing> standings, List<LogLine> log, boolean over, int champion) {

    public Standing standing(final int entrant) {
        return standings.stream().filter(s -> s.entrant() == entrant).findFirst().orElseThrow(IllegalArgumentException::new);
    }

    /** The place an entrant finished in, from 1, or 0 while the tournament runs. */
    public int place(final int entrant) {
        return !over ? 0 : champion == entrant ? 1 : standings.indexOf(standing(entrant)) + 1;
    }

    /** out is true once the entrant can play no more matches: knocked out of a bracket, or a gauntlet run that ended. */
    public record Entrant(String name, boolean human, boolean out) { }

    /**
     * STOPPED is an AI match whose simulation was stopped for a human's, QUEUED one that was asked for, and NEXT a human's match
     * once every human in it is ready.
     */
    public enum MatchState { WAITING, STOPPED, QUEUED, NEXT, PLAYING, SIMULATING, DONE }

    public enum LogKind { PAIRED, RESULT }

    /** An entrant's mark for a round in the standings. */
    public enum Mark { NONE, WON, LOST, BYE, PLAYING }

    /**
     * One pairing. games is each player's game wins in the order of players. winner is -1 and decided is null until the match is
     * decided. game is the game being played while the match is live. While a simulated game runs, turn is its turn, and 0
     * otherwise. place is a queued match's place in line, from 1.
     */
    public record Match(int round, List<Integer> players, List<Integer> games, int winner, MatchState state, Decided decided, int game,
            int turn, int place) { }

    /** An event-log line, newest last. A RESULT line has players[winner] winning, with games in the order of players; a PAIRED line has no decided. */
    public record LogLine(LogKind kind, int round, List<Integer> players, List<Integer> games, int winner, Decided decided) implements Serializable {
        @Serial
        private static final long serialVersionUID = 1L;
    }

    /** An entrant's line in the standings. wins counts byes, which byes also gives. omw and gw are percentages. strip has one mark per round. */
    public record Standing(int entrant, int wins, int losses, int byes, int points, int omw, int gw, List<Mark> strip) { }
}
