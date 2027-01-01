package forge.gamemodes.tournament;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import forge.LobbyPlayer;
import forge.PlayerIdentity;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.DeckSection;
import forge.deck.FormatChoices;
import forge.deck.io.DeckSerializer;
import forge.game.GameFormat;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.LimitedDeckEvaluator;
import forge.gamemodes.limited.LimitedMatch;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.model.FModel;
import forge.player.GamePlayerUtil;
import forge.util.FileSection;

/**
 * The players in a tournament's seats, the decks they entered, the decks changed between rounds, and the format they are played in.
 * It keeps copies of the decks, so editing a saved deck does not change them. Methods that use the changed decks are synchronized.
 */
public final class TournamentField {
    /** The players and decks as kept between sessions, in the deck file's lines. changed holds each changed deck by its seat. */
    public record Saved(List<PlayerIdentity> players, GameType type, List<GameType> variants, String cardPool, List<List<String>> entered,
            Map<Integer, List<String>> changed) {
        boolean isComplete() {
            return Stream.of(players, type, variants, entered, changed).noneMatch(Objects::isNull);
        }
    }

    private final Tournament tournament;
    private final List<PlayerIdentity> players = new ArrayList<>();
    private final GameType type;
    /** The format's own variants, such as Commander. */
    private final Set<GameType> variants;
    /** The name of the card pool that constructed decks are limited to, or null for no limit. */
    private final String cardPool;
    private final List<Deck> entered;
    private final Map<Integer, Deck> changed;

    /** players and entered hold one entry a seat. */
    public TournamentField(final Tournament tournament, final List<PlayerIdentity> players, final GameType type, final Set<GameType> variants,
            final List<Deck> entered) {
        this(tournament, players, type, variants, null, entered.stream().map(Deck::new).collect(Collectors.toList()), new HashMap<>());
    }

    private TournamentField(final Tournament tournament, final List<PlayerIdentity> players, final GameType type,
            final Collection<GameType> variants, final String cardPool, final List<Deck> entered, final Map<Integer, Deck> changed) {
        this.tournament = tournament;
        final int seats = tournament.seatCount();
        if (players.size() != seats || entered.size() != seats) {
            throw new IllegalArgumentException(players.size() + " players and " + entered.size() + " decks for " + seats + " seats");
        }
        // The tournament numbers repeated names, and its matches must show the same ones
        for (int seat = 0; seat < seats; seat++) {
            this.players.add(players.get(seat).named(tournament.seatName(seat)));
        }
        this.type = type;
        this.variants = EnumSet.noneOf(GameType.class);
        this.variants.addAll(variants);
        this.cardPool = cardPool;
        this.entered = entered;
        this.changed = changed;
    }

    /** A new tournament for one human, who is the first of players. */
    public static TournamentField enter(final String name, final Settings settings, final List<PlayerIdentity> players, final GameType type,
            final Set<GameType> variants, final GameFormat cardPool, final List<Deck> entered) {
        final List<String> names = players.stream().map(PlayerIdentity::name).collect(Collectors.toList());
        return new TournamentField(new Tournament(name, settings, names, 1), players, type, variants, cardPool == null ? null : cardPool.getName(),
                entered.stream().map(Deck::new).collect(Collectors.toList()), new HashMap<>());
    }

    /** A new tournament between a pool's human deck and its AI decks. mode is Draft or Sealed. */
    public static TournamentField enterPool(final DeckGroup pool, final GameType mode, final PlayerIdentity human, final Settings settings) {
        return enterPool(pool, mode, human, settings, IntStream.range(0, pool.getAiDecks().size()).boxed().collect(Collectors.toList()));
    }

    /** As above, but only against the AI decks at these places in the pool. */
    public static TournamentField enterPool(final DeckGroup pool, final GameType mode, final PlayerIdentity human, final Settings settings,
            final List<Integer> opponents) {
        final GameType type = LimitedMatch.resolveGameType(mode, pool.getHumanDeck());
        final List<PlayerIdentity> players = new ArrayList<>();
        players.add(human);
        final List<PlayerIdentity> identities = GamePlayerUtil.poolOpponents(pool.getName(), pool.getAiDecks().size());
        final List<Deck> decks = new ArrayList<>();
        decks.add(pool.getHumanDeck());
        for (final int i : opponents) {
            players.add(identities.get(i));
            decks.add(pool.getAiDecks().get(i));
        }
        return enter(pool.getName(), settings, players, type, type == GameType.CommanderDraft ? Set.of(GameType.Commander) : Set.of(), null, decks);
    }

    public static TournamentField fromSaved(final Tournament tournament, final Saved saved) {
        final Map<Integer, Deck> changed = new HashMap<>();
        saved.changed().forEach((seat, lines) -> changed.put(seat, fromLines(lines)));
        return new TournamentField(tournament, saved.players(), saved.type(), saved.variants(), saved.cardPool(),
                saved.entered().stream().map(TournamentField::fromLines).collect(Collectors.toList()), changed);
    }

    public synchronized Saved save() {
        return new Saved(players, type, new ArrayList<>(variants), cardPool, entered.stream().map(TournamentField::lines).collect(Collectors.toList()),
                changed.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> lines(e.getValue()))));
    }

    private static Deck fromLines(final List<String> lines) {
        // The copy loads the sections, which a deck read from lines leaves until first use. Threads could race to do that.
        return new Deck(DeckSerializer.fromSections(FileSection.parseSections(lines)));
    }

    /** A deck as lines of a deck file. serializeDeck gives each section's cards as one string, which parseSections would read as one line. */
    private static List<String> lines(final Deck deck) {
        return Arrays.asList(String.join("\n", DeckSerializer.serializeDeck(deck)).split("\r?\n"));
    }

    public Tournament tournament() {
        return tournament;
    }

    public PlayerIdentity player(final int seat) {
        return players.get(seat);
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

    /** What the decks are checked against. A constructed format's variant, such as Commander, has its own rules. */
    public GameType format() {
        return type != GameType.Constructed ? type
                : FormatChoices.FORMAT_GAME_TYPES.stream().filter(variants::contains).findFirst().orElse(type);
    }

    /** The card pool that constructed decks are limited to, or null for no limit. */
    public GameFormat cardPool() {
        return cardPool == null ? null : FModel.getFormats().getFormat(cardPool);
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
                final LobbyPlayer player = playerOf.apply(seat);
                player.setSleeveArtKey(deck.getSleeveArtKey());
                player.setSleeveArtOffset(deck.getSleeveArtOffset());
                p.setPlayer(player);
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
