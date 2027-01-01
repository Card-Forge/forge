package forge.web.tournament;

import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.web.protocol.ToBrowser.ShapeChoice;
import forge.web.protocol.ToBrowser.StructureChoice;
import forge.web.protocol.ToBrowser.TourneyChoices;

import java.util.stream.Stream;

/** The tournaments a field can play: what the browser offers and greys out. */
public final class TournamentChoices {
    private TournamentChoices() {
    }

    /** For this many seats, in teams of the shape's size. */
    public static TourneyChoices of(final int seats, final MatchShape shape) {
        final int size = shape.teamSize();
        final int entrants = seats / size;
        return new TourneyChoices(
                Stream.of(Structure.values()).map(s -> new StructureChoice(s, Tournament.defaultRounds(s, entrants), s.problem(entrants, size > 1))).toList(),
                Stream.of(MatchShape.values()).map(m -> new ShapeChoice(m, m.problem(seats))).toList(),
                Tournament.roundChoices(Structure.SWISS, entrants));
    }
}
