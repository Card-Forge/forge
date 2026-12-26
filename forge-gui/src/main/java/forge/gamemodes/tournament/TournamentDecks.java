package forge.gamemodes.tournament;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.function.IntToDoubleFunction;
import java.util.stream.Collectors;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.LimitedDeckEvaluator;

/** The decks a tournament's seats entered. It keeps copies, so editing a saved deck does not change them. */
public final class TournamentDecks {
    private final List<Deck> entered;

    public TournamentDecks(final List<Deck> entered) {
        this.entered = entered.stream().map(Deck::new).collect(Collectors.toList());
    }

    /** Each entrant's strength for a weighted result: the summed draft value of its seats' entered decks. */
    public IntToDoubleFunction strengths(final Tournament t) {
        return entrant -> strength(t.seats(entrant));
    }

    private double strength(final List<Integer> seats) {
        return seats.stream().mapToDouble(seat -> LimitedDeckEvaluator.getDeckDraftValue(entered.get(seat))).sum();
    }

    /**
     * The players of a match between entrants, each entrant's seats in turn, each seat with its entrant's place in entrants as its
     * team. format is the format's variants. playerOf gives each seat's player.
     */
    public List<RegisteredPlayer> players(final Tournament t, final List<Integer> entrants, final Set<GameType> format,
            final IntFunction<LobbyPlayer> playerOf) {
        final Set<GameType> variants = t.variants(format);
        final List<RegisteredPlayer> players = new ArrayList<>();
        for (int side = 0; side < entrants.size(); side++) {
            for (final int seat : t.seats(entrants.get(side))) {
                final Deck deck = entered.get(seat);
                final RegisteredPlayer p = variants.isEmpty() ? new RegisteredPlayer(deck)
                        : RegisteredPlayer.forVariants(2 * t.settings().shape().teamSize(), variants, deck, null, false, null, deck.get(DeckSection.Avatar));
                p.setPlayer(playerOf.apply(seat));
                p.setTeamNumber(side);
                players.add(p);
            }
        }
        return players;
    }
}
