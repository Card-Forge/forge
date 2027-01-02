package forge.ai;

import org.testng.annotations.Test;

import java.util.List;

import com.google.common.collect.Lists;

import forge.ai.simulation.FlatMonteCarloStats;
import forge.ai.simulation.GameCopier;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.card.Card;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

/**
 * Opt-in micro benchmark of what making the copy of a game costs, which is what every FlatMC rollout pays first (and what a
 * phone pays most dearly). It does nothing unless {@code -Dflatmc.copybench=true} is set.
 * <p>
 * It builds a synthetic board for a number of players and a size (the scale: every player has 84 cards at scale 1, 161 at 2,
 * 315 at 4 (the hand stays at seven), in all their zones, and three spells are on the stack), copies it many times and prints the {@code FLATMC-COPY} line of {@link FlatMonteCarloStats}: the time of a copy
 * (average and percentiles), the cards copied, microseconds per card and the share of the time that went into copying the
 * cards. The same line ends the A/B benchmark's summary, there for the copies of real games.
 *
 * <pre>
 * mvn -pl forge-gui-desktop -am test -Dtest=GameCopierBenchmark -Dflatmc.copybench=true -Dflatmc.copybench.scales=1,3
 * </pre>
 * Options: {@code flatmc.copybench.players} (default 2,4), {@code flatmc.copybench.scales} (default 1,2,4), {@code flatmc.copybench.warmup} (default 200 copies) and
 * {@code flatmc.copybench.runs} (default 500 copies). Numbers are only comparable on the same machine: to read what a phone
 * will do, run it on the phone's class of hardware (a desktop JIT is several times faster than a phone's).
 */
public class GameCopierBenchmark extends AITest {

    private static final String[] PERMANENTS = { "Grizzly Bears", "Hill Giant", "Serra Angel", "Llanowar Elves", "Sol Ring",
        "Runeclaw Bear", "Wall of Omens", "Birds of Paradise" };
    private static final String[] LANDS = { "Mountain", "Forest", "Island", "Plains", "Swamp" };
    private static final String[] SPELLS = { "Lightning Bolt", "Counterspell", "Giant Growth", "Divination" };

    private void fill(final AITest t, final Player p, final int scale) {
        for (int i = 0; i < 10 * scale; i++) {
            t.addCardToZone(LANDS[i % LANDS.length], p, ZoneType.Battlefield);
        }
        for (int i = 0; i < 12 * scale; i++) {
            t.addCardToZone(PERMANENTS[i % PERMANENTS.length], p, ZoneType.Battlefield);
        }
        for (int i = 0; i < 7; i++) {
            t.addCardToZone(SPELLS[i % SPELLS.length], p, ZoneType.Hand);
        }
        for (int i = 0; i < 15 * scale; i++) {
            t.addCardToZone(SPELLS[i % SPELLS.length], p, ZoneType.Graveyard);
        }
        for (int i = 0; i < 40 * scale; i++) {
            t.addCardToZone(LANDS[i % LANDS.length], p, ZoneType.Library);
        }
    }

    /** A game of the given number of players (the helper of AITest makes two or three, a Commander table has four). */
    private Game createGame(final int count) {
        if (count == 2) {
            return initAndCreateGame();
        }
        initAndCreateGame();
        final List<RegisteredPlayer> players = Lists.newArrayList();
        for (int i = 0; i < count; i++) {
            players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("p" + i, null)));
        }
        final GameRules rules = new GameRules(GameType.Constructed);
        final Match match = new Match(rules, players, "Bench");
        final Game game = new Game(players, rules, match);
        game.setAge(GameStage.Play);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(1));
        game.getPhaseHandler().onStackResolved();
        return game;
    }

    private static Card firstCreature(final Player p) {
        for (final Card c : p.getCardsIn(ZoneType.Battlefield)) {
            if (c.isCreature()) {
                return c;
            }
        }
        throw new IllegalStateException("no creature on the board");
    }

    /** Casts a spell as the game does, to put it on the stack. */
    private void push(final Game game, final String name, final Player caster, final Card target) {
        final Card card = addCardToZone(name, caster, ZoneType.Hand);
        final SpellAbility sa = card.getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        final Card onStack = game.getAction().moveToStack(card, sa);
        sa.setHostCard(onStack);
        if (target != null) {
            sa.getTargets().add(target);
        }
        game.getStack().add(sa);
    }

    @Test(timeOut = 3_600_000)
    public void copyCost() {
        if (!Boolean.getBoolean("flatmc.copybench")) {
            return;
        }
        final int warmup = Integer.getInteger("flatmc.copybench.warmup", 200);
        final int runs = Integer.getInteger("flatmc.copybench.runs", 500);
        final boolean timed = GameCopier.TIME_COPIES;
        GameCopier.TIME_COPIES = true;
        try {
            for (final String playersText : System.getProperty("flatmc.copybench.players", "2,4").split(",")) {
                for (final String scaleText : System.getProperty("flatmc.copybench.scales", "1,2,4").split(",")) {
                    final int count = Integer.parseInt(playersText.trim());
                    final int scale = Integer.parseInt(scaleText.trim());
                    final Game game = createGame(count);
                    for (final Player p : game.getPlayers()) {
                        fill(this, p, scale);
                    }
                    final Player ai = game.getPlayers().get(1);
                    game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai, false);
                    final Player other = game.getPlayers().get(0);
                    // a spell with a target, a pump on the AI's own creature and one without a target
                    push(game, "Lightning Bolt", other, firstCreature(ai));
                    push(game, "Giant Growth", ai, firstCreature(ai));
                    push(game, "Divination", other, null);
                    for (final boolean withStack : new boolean[] { false, true }) {
                        for (int i = 0; i < warmup; i++) {
                            new GameCopier(game).withStack(withStack).makeCopy(null, ai);
                        }
                        FlatMonteCarloStats.reset();
                        final long t0 = System.nanoTime();
                        for (int i = 0; i < runs; i++) {
                            new GameCopier(game).withStack(withStack).makeCopy(null, ai);
                        }
                        // the wall time also holds making the copier and noting the copy: it is a little above the average below
                        final double perCopyMs = (System.nanoTime() - t0) / 1e6 / runs;
                        System.out.println("COPYBENCH players=" + count + " scale=" + scale + " stack=" + withStack + " cards="
                                + game.getCardsInGame().size() + " stackEntries=" + game.getStack().size() + " wallMsPerCopy="
                                + String.format(java.util.Locale.ROOT, "%.3f", perCopyMs));
                        System.out.println(FlatMonteCarloStats.summary().lines().filter(l -> l.startsWith("FLATMC-COPY"))
                                .findFirst().orElse("FLATMC-COPY none"));
                    }
                }
            }
        } finally {
            GameCopier.TIME_COPIES = timed;
        }
        FlatMonteCarloStats.reset();
    }
}
