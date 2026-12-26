package forge.gamemodes.tournament;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.Collectors;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.LimitedDeckEvaluator;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.system.TournamentPairing;

/**
 * The decks a tournament's seats entered, the decks changed between rounds, and the format they are played in. It keeps copies of
 * the decks, so editing a saved deck does not change them. Methods that use the changed decks are synchronized.
 */
public final class TournamentDecks {
    private final Tournament tournament;
    private final GameType type;
    /** The format's own variants, such as Commander. */
    private final Set<GameType> variants;
    private final List<Deck> entered;
    private final Map<Integer, Deck> changed;

    public TournamentDecks(final Tournament tournament, final GameType type, final Set<GameType> variants, final List<Deck> entered) {
        this(tournament, type, variants, entered.stream().map(Deck::new).collect(Collectors.toList()), new HashMap<>());
    }

    private TournamentDecks(final Tournament tournament, final GameType type, final Collection<GameType> variants, final List<Deck> entered,
            final Map<Integer, Deck> changed) {
        this.tournament = tournament;
        this.type = type;
        this.variants = EnumSet.noneOf(GameType.class);
        this.variants.addAll(variants);
        this.entered = entered;
        this.changed = changed;
    }

    Tournament tournament() {
        return tournament;
    }

    public synchronized Deck deck(final int seat) {
        return changed.getOrDefault(seat, entered.get(seat));
    }

    /**
     * Gives a seat a changed deck for its next match, if the tournament allows the change. With Sideboard only the deck must hold the same
     * cards as the deck entered, counted by name, so cards only move between its sections. Basic lands are not counted, because a
     * limited deck takes as many as it needs.
     */
    public synchronized boolean change(final int seat, final Deck deck) {
        final boolean allowed = switch (tournament.settings().between()) {
            case LOCKED -> false;
            case SIDEBOARD -> cardCounts(deck).equals(cardCounts(entered.get(seat)));
            case FREE -> true;
        };
        if (allowed) {
            changed.put(seat, new Deck(deck));
        }
        return allowed;
    }

    private static Map<String, Integer> cardCounts(final Deck deck) {
        final Map<String, Integer> counts = new HashMap<>();
        deck.getAllCardsInASinglePool(true, true).forEach(e -> {
            if (!e.getKey().getRules().getType().isBasicLand()) {
                counts.merge(e.getKey().getName(), e.getValue(), Integer::sum);
            }
        });
        return counts;
    }

    /** An entrant's strength for a weighted result: the summed draft value of its seats' entered decks. */
    public double strength(final int entrant) {
        return tournament.seats(entrant).stream().mapToDouble(seat -> LimitedDeckEvaluator.getDeckDraftValue(entered.get(seat))).sum();
    }

    /** The rules of the tournament's matches. */
    public GameRules rules() {
        final GameRules rules = HostedMatch.getDefaultRules(type);
        // Decks carry over between matches, so no card may be lost to ante
        rules.setPlayForAnte(false);
        rules.setGamesPerMatch(tournament.settings().games());
        rules.setAppliedVariants(variants());
        return rules;
    }

    /** The format's variants, with Two-Headed Giant when the matches are played under it. */
    private Set<GameType> variants() {
        final Set<GameType> all = EnumSet.copyOf(variants);
        if (tournament.settings().shape() == MatchShape.TWO_HEADED_GIANT) {
            all.add(GameType.TwoHeadedGiant);
        }
        return all;
    }

    /**
     * The players of a match, each entrant's seats in turn. A player's team is their entrant's place in the pairing. playerOf gives
     * each seat's player.
     */
    public List<RegisteredPlayer> players(final TournamentPairing pairing, final IntFunction<LobbyPlayer> playerOf) {
        final Set<GameType> all = variants();
        final List<Integer> entrants = Tournament.entrants(pairing);
        final List<RegisteredPlayer> players = new ArrayList<>();
        for (int side = 0; side < entrants.size(); side++) {
            for (final int seat : tournament.seats(entrants.get(side))) {
                final Deck deck = deck(seat);
                final RegisteredPlayer p = RegisteredPlayer.forVariants(2 * tournament.settings().shape().teamSize(), all, deck, null, false, null,
                        deck.get(DeckSection.Avatar));
                p.setPlayer(playerOf.apply(seat));
                p.setTeamNumber(side);
                if (type.isCardPoolLimited()) {
                    p.assignConspiracies();
                }
                players.add(p);
            }
        }
        return players;
    }
}
