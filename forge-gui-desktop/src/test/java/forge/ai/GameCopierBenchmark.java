package forge.ai;

import org.testng.annotations.Test;

import forge.ai.simulation.FlatMonteCarloStats;
import forge.ai.simulation.GameCopier;
import forge.game.Game;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.zone.ZoneType;

/**
 * Opt-in micro benchmark of what making the copy of a game costs, which is what every FlatMC rollout pays first (and what a
 * phone pays most dearly). It does nothing unless {@code -Dflatmc.copybench=true} is set.
 * <p>
 * It builds a board of a given size (the scale: 1 is a modern constructed mid game of about 70 cards in all, 3 a busy Commander
 * game), copies it many times and prints the {@code FLATMC-COPY} line of {@link FlatMonteCarloStats}: the time of a copy
 * (average and percentiles), the cards copied, microseconds per card and the share of the time that went into copying the
 * cards. The same line ends the A/B benchmark's summary, there for the copies of real games.
 *
 * <pre>
 * mvn -pl forge-gui-desktop -am test -Dtest=GameCopierBenchmark -Dflatmc.copybench=true -Dflatmc.copybench.scales=1,3
 * </pre>
 * Options: {@code flatmc.copybench.scales} (default 1,2,4), {@code flatmc.copybench.warmup} (default 200 copies) and
 * {@code flatmc.copybench.runs} (default 500 copies). Numbers are only comparable on the same machine: to read what a phone
 * will do, run it on the phone's class of hardware (a desktop JIT is several times faster than a phone's).
 */
public class GameCopierBenchmark extends AITest {

    private static final String[] PERMANENTS = { "Grizzly Bears", "Hill Giant", "Serra Angel", "Llanowar Elves", "Sol Ring",
        "Runeclaw Bear", "Wall of Omens", "Birds of Paradise" };
    private static final String[] LANDS = { "Mountain", "Forest", "Island", "Plains", "Swamp" };
    private static final String[] SPELLS = { "Lightning Bolt", "Counterspell", "Giant Growth", "Divination" };

    private static void fill(final AITest t, final Player p, final int scale) {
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

    @Test(timeOut = 3_600_000)
    public void copyCost() {
        if (!Boolean.getBoolean("flatmc.copybench")) {
            return;
        }
        final int warmup = Integer.getInteger("flatmc.copybench.warmup", 200);
        final int runs = Integer.getInteger("flatmc.copybench.runs", 500);
        for (final String scaleText : System.getProperty("flatmc.copybench.scales", "1,2,4").split(",")) {
            final int scale = Integer.parseInt(scaleText.trim());
            final Game game = initAndCreateGame();
            for (final Player p : game.getPlayers()) {
                fill(this, p, scale);
            }
            game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(1), false);
            final Player ai = game.getPlayers().get(1);
            for (final boolean withStack : new boolean[] { false, true }) {
                for (int i = 0; i < warmup; i++) {
                    new GameCopier(game).withStack(withStack).makeCopy(null, ai);
                }
                FlatMonteCarloStats.reset();
                final long t0 = System.nanoTime();
                for (int i = 0; i < runs; i++) {
                    new GameCopier(game).withStack(withStack).makeCopy(null, ai);
                }
                final double perCopyMs = (System.nanoTime() - t0) / 1e6 / runs;
                System.out.println("COPYBENCH scale=" + scale + " stack=" + withStack + " cards="
                        + game.getCardsIn(java.util.EnumSet.allOf(ZoneType.class)).size() + " wallMsPerCopy="
                        + String.format(java.util.Locale.ROOT, "%.3f", perCopyMs));
                System.out.println(FlatMonteCarloStats.summary().lines().filter(l -> l.startsWith("FLATMC-COPY"))
                        .findFirst().orElse("FLATMC-COPY none"));
            }
        }
        FlatMonteCarloStats.reset();
    }
}
