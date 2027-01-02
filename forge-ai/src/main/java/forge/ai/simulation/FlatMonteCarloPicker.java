package forge.ai.simulation;

import forge.ai.*;
import forge.ai.simulation.GameStateEvaluator.Score;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardLists;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetRestrictions;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.MagicStack;
import forge.game.zone.ZoneType;
import forge.util.AITimeoutTracker;
import forge.util.MyRandom;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

/**
 * Flat Monte Carlo refinement on top of the normal heuristic AI.
 * <p>
 * The heuristic AI walks its sorted list of spell abilities and plays the <em>first</em> one it approves of. This
 * class receives the first few approved plays (best heuristic choice first) and compares them, plus an optional
 * "hold" option (pass with mana up), by sampling:
 * <ul>
 *   <li>every sample copies the game and re-deals the cards the AI cannot see ({@link HiddenInfoShuffler}), so the
 *       samples really differ and the AI does not peek at the opponent's hand;</li>
 *   <li>the candidate is played, then the heuristic AI itself continues the turn (the playout policy), combat is
 *       run, and the position at the second main phase is scored with {@link GameStateEvaluator};</li>
 *   <li>all candidates use the same seeds (common random numbers) and are sampled round-robin, so a time-limited
 *       run still compares like with like.</li>
 * </ul>
 * The heuristic choice gets a bonus ({@link Config#heuristicBonus}), so rollouts only override it for a clear
 * gain, and every problem (time, errors, a line that cannot be simulated) falls back to the heuristic choice.
 * No threads are used and cost is bounded by {@link Config#budgetNanos}, which is what keeps this usable on slow
 * devices: the number of samples simply shrinks with the speed of the device.
 * <p>
 * This is deliberately not a tree search (see {@link SpellAbilityPicker} for that): it only chooses between
 * plays the heuristics already approve of, and only looks as far as the end of the AI's own turn.
 */
public final class FlatMonteCarloPicker {
    /** Print one line per decision to stderr; start the JVM with -Dforge.flatmc.debug=true. */
    public static boolean DEBUG = Boolean.getBoolean("forge.flatmc.debug");

    /** Copies must never think for long: they only exist to be thrown away. */
    static final int ROLLOUT_AI_TIMEOUT_SECONDS = 2;
    /** Terminal values, sized well above any ordinary {@link GameStateEvaluator} score (which is in the low thousands). */
    static final long WIN_VALUE = 20000;
    static final long LOSS_VALUE = -20000;

    private static final long HIDDEN_INFO_SALT = 0x5DEECE66DL;
    private static final long SEED_STEP = 0x9E3779B97F4A7C15L;
    /** The second rollout (needed to compare anything) may take this many budgets in total. */
    private static final int HARD_DEADLINE_FACTOR = 2;
    /** -Dflatmc.trace=true prints the rollout values of every decision to stderr, for diagnosing the AI. */
    private static final boolean TRACE = Boolean.getBoolean("flatmc.trace");
    // Maximum strength (desktop) settings, see Config.maximized().
    static final int MAX_CANDIDATES_DESKTOP = 8;
    static final int MAX_ROLLOUTS_DESKTOP = 8;
    static final int MAX_EXTRA_ROUNDS_DESKTOP = 6;
    static final int MAX_PLAYOUT_DESKTOP = 10;
    static final int MAX_COMBO_PLAYOUT_DESKTOP = 20;
    static final int MAX_TARGET_VARIANTS_DESKTOP = 3;
    static final int MAX_DECISION_MS_DESKTOP = 1500;
    static final int MAX_TURN_MS_DESKTOP = 6000;
    static final int MAX_EXTRA_CANDIDATES_DESKTOP = 5;
    /** Share of a rollout's value that comes from the position after the opponent's next turn (desktop). */
    static final int LOOKAHEAD_PERCENT_DESKTOP = 50;
    // Phone and tablet settings, see Config.mobileLite().
    static final int MAX_CANDIDATES_MOBILE = 5;
    static final int MIN_ROLLOUTS_MOBILE = 3;
    static final int MOBILE_DECISION_MS = 600;
    static final int MOBILE_TURN_MS = 2500;
    static final int LOOKAHEAD_PERCENT_MOBILE = 35;
    /** On a phone the (expensive) look at the opponent's turn is only done for decisions with at most this many lines. */
    static final int MOBILE_LOOKAHEAD_MAX_CANDIDATES = 3;

    private static final int HOLD_VALUE_PER_CMC = 14;
    private static final int HOLD_COUNTER_VALUE_PER_CMC = 22;
    private static final int HOLD_VALUE_CAP = 90;
    private static final int HOLD_TOTAL_CAP = 140;
    /** Decks that look like control decks value holding up instants more. */
    private static final double CONTROL_HOLD_FACTOR = 1.75;

    /** Penalties/bonuses for the position after the turn, in evaluator points (a 2/2 creature is worth ~150). */
    private static final int RISK_SERIOUS_DANGER = 700;
    private static final int RISK_DANGER = 260;
    private static final int PRESSURE_BONUS = 120;
    /** Decks full of cheap creatures and burn hold up less, they would rather spend the mana. */
    private static final double AGGRO_HOLD_FACTOR = 0.5;

    /** Why the last rollout that returned null did so, for the statistics (only read right after such a rollout). */
    private static volatile String lastRolloutProblem = "?";
    /**
     * When a playout must give up: twice the decision's budget, the same as the hard deadline. The soft and hard deadlines are only checked
     * between rollouts, and a rollout is a series of heuristic decisions of its own, so one slow position could
     * otherwise take several times the budget (5 s were seen with the 2.5 s desktop budget).
     */
    private static final ThreadLocal<Long> rolloutDeadlineNanos = ThreadLocal.withInitial(() -> Long.MAX_VALUE);
    private static final int ROLLOUT_DEADLINE_FACTOR = 2;
    /** Decisions slower than this are written down in the statistics, with where the time went. */
    private static final long SLOW_DECISION_NANOS = TimeUnit.MILLISECONDS.toNanos(2500);

    /** A playout ran past its decision's limit; the candidate is left out of the comparison. */
    private static final class RolloutTooSlow extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RolloutTooSlow() {
            super("rollout too slow");
        }
    }

    private static void checkRolloutDeadline() {
        if (System.nanoTime() > rolloutDeadlineNanos.get()) {
            throw new RolloutTooSlow();
        }
    }

    private static final AtomicInteger TOTAL_ROLLOUTS = new AtomicInteger();
    private static final AtomicInteger TOTAL_FAILURES = new AtomicInteger();

    /** How many rollouts have been started in this JVM; lets tests check that rollouts really happened. */
    public static int getTotalRollouts() {
        return TOTAL_ROLLOUTS.get();
    }

    /** How many rollouts (or whole decisions) ended in an unexpected exception in this JVM. Should stay at 0. */
    public static int getTotalFailures() {
        return TOTAL_FAILURES.get();
    }

    private FlatMonteCarloPicker() {
    }

    /** A phone or tablet gives the app a few hundred MB: search less there. */
    static boolean constrainedHeap() {
        return Runtime.getRuntime().maxMemory() <= (768L << 20);
    }

    /**
     * Every rollout copies the whole game. On a small heap, stop sampling before the garbage collector thrashes and
     * keep the heuristic choice. Only checked on small heaps: elsewhere the used memory is mostly garbage that has not
     * been collected yet, and an OutOfMemoryError in a rollout is already caught.
     */
    static boolean lowMemory() {
        if (!constrainedHeap()) {
            return false;
        }
        final Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory() > rt.maxMemory() * 0.85;
    }

    /** Tunable parameters, normally read from the AI profile with {@link #fromProfile}. */
    public static final class Config implements Cloneable {
        /** How many of the heuristic-approved plays are compared (the hold option comes on top). */
        public int maxCandidates = 5;
        /** Samples per candidate, at most; fewer when the time budget runs out. */
        public int rolloutsPerCandidate = 4;
        /** Plays the heuristic AI may make per main phase while a rollout continues the turn. */
        public int maxPlayoutPlays = 6;
        /** The same for a hand that looks like a combo hand (long chains of cheap spells need a longer playout). */
        public int comboPlayoutPlays = 14;
        /** Soft limit on the time of one decision. */
        public long budgetNanos = TimeUnit.MILLISECONDS.toNanos(450);
        /** Soft limit on the time of all decisions in one turn. */
        public long turnBudgetNanos = TimeUnit.MILLISECONDS.toNanos(2000);
        /** Score added to the heuristic's first choice, i.e. how clearly rollouts must prefer another line. */
        public int heuristicBonus = 80;
        /** Whether "pass and keep mana up for instants" is compared with the plays. */
        public boolean considerHolding = true;
        /** The hold option is dropped for this decision, e.g. because the AI already held up last turn. */
        public boolean holdForbidden = false;
        /** Percentage of the value of held-up instants that is counted, 0 turns the valuation off. */
        public int holdManaWeightPercent = 100;
        /** Extra multiplier for the held-up value, above 1 for decks that look like control decks. */
        public double controlFactor = 1.0;
        /** Percentage of the penalty for ending the turn open to a lethal/dangerous crack-back, 0 turns it off. */
        public int riskWeightPercent = 100;
        /** Rounds in which another line has to beat the heuristic line, as a share of rounds (percent, 50 = more than half). */
        public int overrideMajorityPercent = 50;
        /** Rounds beyond {@link #rolloutsPerCandidate} that lines still in the race may get (needs {@link #pruning}). */
        public int extraRounds = 2;
        /**
         * Time the first rollout and cut the candidate list to what the budget can pay for (at least two samples each),
         * so a slow device keeps a real, if smaller, comparison instead of one sample per line and no pairs.
         */
        public boolean scaleToDevice = true;
        /** Drop lines that are clearly behind after every round, so the budget goes to the lines still in contention. */
        public boolean pruning = true;
        /** Value held-up cards by what they do (counter, removal, trick, flash creature) instead of mana cost alone. */
        public boolean categoryHold = true;
        /** Long hands get longer playouts even when they do not look like a combo hand. */
        public boolean adaptivePlayout = true;
        /** Other targets tried in addition to the one the heuristics chose, for plays with a single target (0 = off). */
        public int targetVariants = 2;
        /** Scale (percent) of the strategic evaluation terms added to the position score, 0 = off. */
        public int strategicWeightPercent = 100;
        /** Add legal card draw / selection plays the heuristics did not approve, and keep the candidates varied. */
        public boolean discovery = true;
        /** How many such plays may be added to the comparison. */
        public int extraCandidates = 3;
        /** Discovery also adds creatures, permanents, token makers, counters and ramp the heuristics turned down. */
        public boolean broadDiscovery = false;
        /**
         * Share (percent, 0 = off) of a main phase rollout's value that comes from the position after the
         * opponent's next turn, which the opponent's heuristic AI plays out in the copy (its plays, its attack
         * against the AI's blockers). Catches crack-backs and removal that the end-of-turn estimate only guesses.
         */
        public int opponentLookaheadPercent = 0;
        /**
         * When above 0, the opponent's turn is only played out for decisions with at most this many candidates
         * (every line of such a decision gets it, so the lines stay comparable); bigger decisions are scored at the end
         * of the AI's own turn. 0 = always. This is what keeps the extra turn affordable on a phone.
         */
        public int lookaheadMaxCandidates = 0;
        /**
         * Whether the players' heuristic AIs may respond to what is on the stack in a rollout
         * (a counterspell, instant speed removal), using the hand dealt in that sample. Costs more heuristic decisions
         * per play.
         */
        public boolean opponentResponses = true;

        /** This configuration for a decision with this many candidates: the lookahead is dropped when it is too many. */
        Config forDecision(final int candidates) {
            if (opponentLookaheadPercent <= 0 || lookaheadMaxCandidates <= 0 || candidates <= lookaheadMaxCandidates) {
                return this;
            }
            try {
                final Config copy = (Config) clone();
                copy.opponentLookaheadPercent = 0;
                return copy;
            } catch (final CloneNotSupportedException e) {
                return this;
            }
        }
        /** What the deck is for; tilts the valuation a little (see {@link DeckPlan}). */
        public DeckPlan plan = DeckPlan.NONE;
        /** Compare the lands that can be played instead of taking the heuristic's land. */
        public boolean landChoice = true;
        /** Also decide on the opponent's turn: responses on the stack and instant-speed plays at their end step. */
        public boolean reactive = true;

        public static Config fromProfile(final AiController ai, final Player player) {
            final Config cfg = new Config();
            cfg.maxCandidates = intProp(ai, AiProps.FLAT_MC_MAX_CANDIDATES, 2, 8);
            cfg.rolloutsPerCandidate = intProp(ai, AiProps.FLAT_MC_ROLLOUTS_PER_CANDIDATE, 1, 10);
            cfg.maxPlayoutPlays = intProp(ai, AiProps.FLAT_MC_MAX_PLAYOUT_PLAYS, 0, 20);
            cfg.comboPlayoutPlays = intProp(ai, AiProps.FLAT_MC_COMBO_PLAYOUT_PLAYS, 0, 30);
            cfg.budgetNanos = TimeUnit.MILLISECONDS.toNanos(intProp(ai, AiProps.FLAT_MC_DECISION_BUDGET_MS, 0, 10000));
            cfg.turnBudgetNanos = TimeUnit.MILLISECONDS.toNanos(intProp(ai, AiProps.FLAT_MC_TURN_BUDGET_MS, 0, 60000));
            cfg.heuristicBonus = intProp(ai, AiProps.FLAT_MC_HEURISTIC_BONUS, 0, 100000);
            cfg.considerHolding = ai.getBoolProperty(AiProps.FLAT_MC_CONSIDER_HOLDING);
            cfg.holdManaWeightPercent = intProp(ai, AiProps.FLAT_MC_HOLD_MANA_WEIGHT, 0, 1000);
            cfg.riskWeightPercent = intProp(ai, AiProps.FLAT_MC_RISK_WEIGHT, 0, 1000);
            cfg.overrideMajorityPercent = intProp(ai, AiProps.FLAT_MC_OVERRIDE_MAJORITY, 0, 99);
            cfg.extraRounds = intProp(ai, AiProps.FLAT_MC_EXTRA_ROUNDS, 0, 10);
            cfg.pruning = ai.getBoolProperty(AiProps.FLAT_MC_PRUNING);
            cfg.categoryHold = ai.getBoolProperty(AiProps.FLAT_MC_CATEGORY_HOLD);
            cfg.adaptivePlayout = ai.getBoolProperty(AiProps.FLAT_MC_ADAPTIVE_PLAYOUT);
            cfg.targetVariants = intProp(ai, AiProps.FLAT_MC_TARGET_VARIANTS, 0, 4);
            cfg.strategicWeightPercent = intProp(ai, AiProps.FLAT_MC_STRATEGIC_WEIGHT, 0, 300);
            cfg.discovery = ai.getBoolProperty(AiProps.FLAT_MC_DISCOVERY);
            cfg.extraCandidates = intProp(ai, AiProps.FLAT_MC_EXTRA_CANDIDATES, 0, 8);
            cfg.broadDiscovery = ai.getBoolProperty(AiProps.FLAT_MC_BROAD_DISCOVERY);
            cfg.opponentLookaheadPercent = intProp(ai, AiProps.FLAT_MC_OPPONENT_LOOKAHEAD, 0, 100);
            cfg.opponentResponses = ai.getBoolProperty(AiProps.FLAT_MC_OPPONENT_RESPONSES);
            cfg.plan = ai.deckPlan(player);
            cfg.riskWeightPercent = cfg.riskWeightPercent * cfg.plan.riskPercent / 100;
            cfg.landChoice = ai.getBoolProperty(AiProps.FLAT_MC_LAND_CHOICE);
            cfg.reactive = ai.getBoolProperty(AiProps.FLAT_MC_REACTIVE);
            cfg.controlFactor = controlFactor(player, cfg.categoryHold);
            return cfg;
        }

        /**
         * Raises this configuration to the maximum strength used on desktops: more lines, more samples per line,
         * longer playouts and several times the time budget. Values already above the maximum (a profile that asks for
         * more) are kept, and the profile's judgement settings (bonus, weights, majority) are left alone, so only the
         * amount of search changes. The hard limits stay in force: the AI timeout still caps every decision and the
         * circuit breaker still switches Monte Carlo off if it errors or cannot keep up.
         */
        public Config maximized() {
            if (constrainedHeap()) {
                return mobileLite(); // the desktop strength needs desktop memory
            }
            maxCandidates = Math.max(maxCandidates, MAX_CANDIDATES_DESKTOP);
            rolloutsPerCandidate = Math.max(rolloutsPerCandidate, MAX_ROLLOUTS_DESKTOP);
            extraRounds = Math.max(extraRounds, MAX_EXTRA_ROUNDS_DESKTOP);
            maxPlayoutPlays = Math.max(maxPlayoutPlays, MAX_PLAYOUT_DESKTOP);
            comboPlayoutPlays = Math.max(comboPlayoutPlays, MAX_COMBO_PLAYOUT_DESKTOP);
            targetVariants = Math.max(targetVariants, MAX_TARGET_VARIANTS_DESKTOP);
            budgetNanos = Math.max(budgetNanos, TimeUnit.MILLISECONDS.toNanos(MAX_DECISION_MS_DESKTOP));
            turnBudgetNanos = Math.max(turnBudgetNanos, TimeUnit.MILLISECONDS.toNanos(MAX_TURN_MS_DESKTOP));
            pruning = true;
            categoryHold = true;
            adaptivePlayout = true;
            considerHolding = true;
            extraCandidates = Math.max(extraCandidates, MAX_EXTRA_CANDIDATES_DESKTOP);
            broadDiscovery = true;
            // Look at the opponent's next turn too (their plays and their attack into the AI's blockers): this is what
            // turns the end-of-turn guess about crack-backs and removal into something the rollouts actually saw.
            opponentLookaheadPercent = Math.max(opponentLookaheadPercent, LOOKAHEAD_PERCENT_DESKTOP);
            return this;
        }

        /**
         * The strength used on phones and tablets: the profile's search size is kept (the number of samples already
         * shrinks with the speed of the device), but the two things that matter most against a player who is not a
         * beginner are added at a price a phone can pay: attack sets are compared (at most
         * {@link FlatMonteCarloPicker#MAX_ATTACK_CANDIDATES}, once per turn), and the opponent's next turn is
         * played out for the best few lines only. The time limits are raised a little, never above what a phone can
         * spend without the game feeling stuck.
         */
        public Config mobileLite() {
            maxCandidates = Math.max(maxCandidates, MAX_CANDIDATES_MOBILE);
            rolloutsPerCandidate = Math.max(rolloutsPerCandidate, MIN_ROLLOUTS_MOBILE);
            budgetNanos = Math.max(budgetNanos, TimeUnit.MILLISECONDS.toNanos(MOBILE_DECISION_MS));
            turnBudgetNanos = Math.max(turnBudgetNanos, TimeUnit.MILLISECONDS.toNanos(MOBILE_TURN_MS));
            pruning = true;
            categoryHold = true;
            adaptivePlayout = true;
            opponentLookaheadPercent = Math.max(opponentLookaheadPercent, LOOKAHEAD_PERCENT_MOBILE);
            lookaheadMaxCandidates = MOBILE_LOOKAHEAD_MAX_CANDIDATES;
            opponentResponses = false; // an extra heuristic decision for every spell: more than a phone can spend
            return this;
        }

        private static int intProp(final AiController ai, final AiProps prop, final int min, final int max) {
            int value;
            try {
                value = ai.getIntProperty(prop);
            } catch (final NumberFormatException e) {
                value = Integer.parseInt(prop.getDefault()); // a typo in a profile must not break the AI
            }
            return Math.max(min, Math.min(max, value));
        }
    }

    /** What {@link #choose} decided, with enough detail for tests and debugging. */
    public static final class Result {
        /** The chosen play, or null when {@link #hold} is set. */
        public final SpellAbility choice;
        /** Pass priority and keep the mana instead of playing any of the candidates. */
        public final boolean hold;
        /** True if rollouts made the decision, false if this is just the heuristic choice. */
        public final boolean decidedByRollouts;
        public final int candidatesEvaluated;
        public final int rollouts;
        public final long elapsedNanos;
        /** Short machine readable explanation, e.g. "override", "kept-heuristic", "hold", "too-slow", "error". */
        public final String reason;
        /** How many lines were dropped from the race early because they were clearly behind. */
        public final int pruned;
        /** When rollouts preferred other targets for {@link #choice} than the heuristics picked: the target to use, else null. */
        public final GameObject target;
        /** For {@link Mode#ATTACK}: the attack set rollouts chose (empty = no attack), else null. */
        public Map<Card, GameEntity> attackers;

        Result(final SpellAbility choice, final boolean hold, final boolean decidedByRollouts,
               final int candidatesEvaluated, final int rollouts, final long elapsedNanos, final String reason) {
            this(choice, hold, decidedByRollouts, candidatesEvaluated, rollouts, elapsedNanos, reason, 0);
        }

        Result(final SpellAbility choice, final boolean hold, final boolean decidedByRollouts,
               final int candidatesEvaluated, final int rollouts, final long elapsedNanos, final String reason,
               final int pruned) {
            this(choice, hold, decidedByRollouts, candidatesEvaluated, rollouts, elapsedNanos, reason, pruned, null);
        }

        Result(final SpellAbility choice, final boolean hold, final boolean decidedByRollouts,
               final int candidatesEvaluated, final int rollouts, final long elapsedNanos, final String reason,
               final int pruned, final GameObject target) {
            this.target = target;
            this.choice = choice;
            this.hold = hold;
            this.decidedByRollouts = decidedByRollouts;
            this.candidatesEvaluated = candidatesEvaluated;
            this.rollouts = rollouts;
            this.elapsedNanos = elapsedNanos;
            this.reason = reason;
            this.pruned = pruned;
        }

        /** A result that simply keeps the heuristic choice without having sampled anything. */
        public static Result keepHeuristic(final SpellAbility heuristicChoice, final String reason) {
            return new Result(heuristicChoice, heuristicChoice == null, false, 0, 0, 0, reason);
        }

        @Override
        public String toString() {
            return "FlatMC[" + reason + ", " + (hold ? "HOLD" : String.valueOf(choice))
                    + ", candidates=" + candidatesEvaluated + ", rollouts=" + rollouts
                    + (pruned > 0 ? ", pruned=" + pruned : "")
                    + ", ms=" + TimeUnit.NANOSECONDS.toMillis(elapsedNanos) + "]";
        }
    }

    private static final class Candidate {
        /** The play, or null for the hold option. */
        final SpellAbility sa;
        /** For a target variant: the target to use instead of the one the heuristics chose, else null. */
        final GameObject target;
        /** A play the heuristics did not approve, added by discovery: it cannot be revalidated by them. */
        final boolean extra;
        /** For an attack decision: the attackers and what each attacks; empty means no attack. Null for plays. */
        final Map<Card, GameEntity> attackers;
        /**
         * The permanent the play was aimed at when this candidate was made. The candidates of one play share the same
         * SpellAbility, and every rollout aims it at its own target, so after the rollouts its targets say nothing about
         * what the heuristics wanted (see keepsMoreDangerousTarget).
         */
        final Card aim;

        Candidate(final Map<Card, GameEntity> attackers) {
            this.sa = null;
            this.target = null;
            this.extra = false;
            this.attackers = attackers;
            this.aim = null;
        }

        Candidate(final SpellAbility sa) {
            this(sa, null, false);
        }

        Candidate(final SpellAbility sa, final GameObject target) {
            this(sa, target, false);
        }

        Candidate(final SpellAbility sa, final GameObject target, final boolean extra) {
            this.sa = sa;
            this.target = target;
            this.extra = extra;
            this.attackers = null;
            this.aim = sa == null ? null : firstAimedCard(sa);
        }

        boolean isHold() {
            return sa == null && attackers == null;
        }

        /** Name for statistics: the card of the play, or HOLD. */
        String label() {
            if (attackers != null) {
                return "ATTACK" + attackers.keySet();
            }
            if (isHold()) {
                return "HOLD";
            }
            final Card host = sa.getHostCard();
            final String name = host == null ? String.valueOf(sa) : host.getName();
            return target == null ? name : name + " -> " + target;
        }

        @Override
        public String toString() {
            if (attackers != null) {
                return "ATTACK" + attackers.keySet();
            }
            return isHold() ? "HOLD" : target == null ? String.valueOf(sa) : sa + " -> " + target;
        }
    }

    /**
     * Picks between plays the heuristic AI approved of.
     *
     * @param player   the AI player, in the real game
     * @param approved plays the heuristics would make, the one they prefer first; must not be empty
     * @param revalidate asked right before a play is sampled, to have the heuristics set up its targets again
     *                   (evaluating one play can disturb the state of another); may be null
     */
    public static Result choose(final Player player, final List<SpellAbility> approved, final Config cfg,
                                final Predicate<SpellAbility> revalidate) {
        return choose(player, approved, Collections.emptyList(), cfg, revalidate);
    }

    /**
     * As {@link #choose(Player, List, Config, Predicate)}, with plays the heuristics did <em>not</em> approve but that
     * are legal and strategically relevant (card draw, card selection, ...). They are compared like the others, but
     * need no heuristic approval to be chosen. {@code approved} may be empty when there are extras.
     */
    public static Result choose(final Player player, final List<SpellAbility> approved, final List<SpellAbility> extras,
                                final Config cfg, final Predicate<SpellAbility> revalidate) {
        return choose(player, approved, extras, cfg, revalidate, Mode.MAIN);
    }

    /** Which kind of decision is being made, which decides how far a rollout plays on from the candidate. */
    public enum Mode {
        /** The AI's own main phase: play on, fight the combat, score at the second main phase. */
        MAIN,
        /** Priority with something on the stack or in combat on the opponent's turn: respond, let it resolve, score at their end of turn. */
        RESPOND,
        /** The opponent's end step, empty stack: act now or pass, then play the AI's whole next turn and score at its second main phase. */
        END_STEP,
        /** Declaring attackers: compare attack sets, play the combat out (the opponent blocks) and score at the second main phase. */
        ATTACK,
        /**
         * The AI's own turn, blockers declared, empty stack: pass (the block stands and the damage is dealt) or use a trick
         * now, when the opponent can no longer change the block. The combat is played out, scored at the second main phase.
         */
        BLOCKED
    }

    public static Result choose(final Player player, final List<SpellAbility> approved, final List<SpellAbility> extras,
                                final Config cfg, final Predicate<SpellAbility> revalidate, final Mode mode) {
        final long start = System.nanoTime();
        final SpellAbility heuristicChoice = approved.isEmpty() ? null : approved.get(0);
        try {
            final Result result = chooseImpl(player, approved, extras, cfg, revalidate, start, mode);
            if (DEBUG) {
                System.err.println(player + " " + result);
            }
            return result;
        } catch (final AITimeoutTracker.Expired e) {
            return new Result(heuristicChoice, heuristicChoice == null, false, 0, 0, System.nanoTime() - start, "deadline");
        } catch (final RuntimeException e) {
            // Rollouts only ever run on copies of the game, so whatever went wrong in there must not take the real
            // game down: play what the heuristics wanted to play anyway.
            reportFailure(e);
            return new Result(heuristicChoice, heuristicChoice == null, false, 0, 0, System.nanoTime() - start, "error");
        } finally {
            rolloutDeadlineNanos.remove();
        }
    }

    private static Result chooseImpl(final Player player, final List<SpellAbility> approved, final List<SpellAbility> extras,
                                     final Config cfg, final Predicate<SpellAbility> revalidate, final long start,
                                     final Mode mode) {
        return chooseImpl(player, approved, extras, cfg, revalidate, start, mode, null);
    }

    private static Result chooseImpl(final Player player, final List<SpellAbility> approved, final List<SpellAbility> extras,
                                     final Config cfg, final Predicate<SpellAbility> revalidate, final long start,
                                     final Mode mode, final List<Candidate> prebuilt) {
        final SpellAbility heuristicChoice = approved.isEmpty() ? null : approved.get(0);
        // When the heuristics approved nothing, "what they would do" is just passing: a discovered play then needs a
        // smaller margin than a play that has to beat the heuristics' own favourite.
        final int bonus0 = approved.isEmpty() && prebuilt == null ? cfg.heuristicBonus / 4 : cfg.heuristicBonus;
        final List<Candidate> cands = prebuilt != null ? prebuilt : buildCandidates(player, approved, extras, cfg, revalidate, mode);
        final long buildNanos = System.nanoTime() - start;
        if (cands.size() < 2) {
            return Result.keepHeuristic(heuristicChoice, "single-candidate");
        }
        if (lowMemory()) {
            return Result.keepHeuristic(heuristicChoice, "low-memory");
        }

        final long budget = Math.min(cfg.budgetNanos, AITimeoutTracker.remainingNanos() / 2);
        if (budget <= 0) {
            return Result.keepHeuristic(heuristicChoice, "no-time");
        }
        final long softDeadline = start + budget;
        final long hardDeadline = start + HARD_DEADLINE_FACTOR * budget;
        rolloutDeadlineNanos.set(start + ROLLOUT_DEADLINE_FACTOR * budget);
        final long baseSeed = MyRandom.getRandom().nextLong();

        final int playoutPlays = playoutLength(player, cfg);
        final int n = cands.size();
        // One setting for every line of this decision, so that the lines are compared like with like.
        final Config rcfg = cfg.forDecision(n);
        // With pruning, lines that are clearly behind stop costing time, and the lines still in the race may take
        // some extra rounds beyond the base number. Without it this is exactly the original round-robin.
        final int maxRounds = cfg.rolloutsPerCandidate + (cfg.pruning ? Math.max(0, cfg.extraRounds) : 0);
        final long[] sum = new long[n];
        final int[] count = new int[n];
        final boolean[] invalid = new boolean[n];
        final boolean[] pruned = new boolean[n];
        final boolean[] luckyWin = new boolean[n]; // won a sample, then failed to win with other hidden cards
        final long[][] vals = new long[n][maxRounds];
        int limitN = n; // how many lines this device can afford to compare, found out by timing the first rollout
        int evaluated = 0;
        int rollouts = 0;
        int prunedCount = 0;
        long maxRolloutNanos = 0;
        boolean tooSlow = false;

        rounds:
        for (int r = 0; r < maxRounds; r++) {
            final long seed = baseSeed + r * SEED_STEP;
            final int active = r == 0 ? limitN : evaluated;
            int racing = 0;
            for (int c = 0; c < active; c++) {
                if (!invalid[c] && !pruned[c]) {
                    racing++;
                }
            }
            if (r > 0) {
                if (racing < 2) {
                    break; // nothing left to compare
                }
                // Only start another round if all of it fits, so that every candidate gets the same samples.
                if (System.nanoTime() + maxRolloutNanos * racing > (r == 1 ? hardDeadline : softDeadline)) {
                    break;
                }
            }
            for (int c = 0; c < active; c++) {
                if (invalid[c] || pruned[c]) {
                    continue;
                }
                AITimeoutTracker.check();
                if (rollouts > 0) {
                    // The second candidate is what makes a comparison possible at all, so it may use the hard limit.
                    final long limit = r == 0 && c == 1 || r == 1 ? hardDeadline : softDeadline;
                    if (System.nanoTime() + maxRolloutNanos > limit) {
                        tooSlow = r == 0 && c < 2;
                        break rounds;
                    }
                }
                if (lowMemory()) {
                    tooSlow = r == 0 && c < 2;
                    break rounds;
                }
                final long t0 = System.nanoTime();
                final Candidate cand = cands.get(c);
                final boolean stillWanted = cand.isHold() || cand.extra || revalidate == null || revalidate.test(cand.sa);
                final boolean aimed = stillWanted && (cand.target == null || applyTarget(cand.sa, cand.target));
                final Long value = !aimed ? null : rollout(player, cand, seed, rcfg, playoutPlays, mode);
                maxRolloutNanos = Math.max(maxRolloutNanos, System.nanoTime() - t0);
                rollouts++;
                if (rollouts == 1 && value != null && cfg.scaleToDevice) {
                    limitN = Math.min(limitN, affordableLines(softDeadline - System.nanoTime(), maxRolloutNanos,
                            cfg.rolloutsPerCandidate, n));
                }
                if (value == null) {
                    invalid[c] = true;
                    FlatMonteCarloStats.noteUnsimulatable(cand.label() + (!stillWanted ? " [revalidate]" : !aimed ? " [target]" : " [" + lastRolloutProblem + "]"));
                } else {
                    sum[c] += value;
                    vals[c][count[c]] = value;
                    count[c]++;
                    if (value == WIN_VALUE && !cand.isHold() && r == 0) {
                        // One win can be luck: the top card of the library, or an opposing hand without an answer in
                        // this sample. Only a line that also wins with other hidden cards ends the search at once;
                        // otherwise it is compared like any other.
                        int confirmed = 1;
                        while (confirmed < WIN_CONFIRM_SAMPLES && System.nanoTime() + maxRolloutNanos <= hardDeadline) {
                            AITimeoutTracker.check();
                            final boolean wanted = cand.extra || revalidate == null || revalidate.test(cand.sa);
                            if (!wanted || cand.target != null && !applyTarget(cand.sa, cand.target)) {
                                break;
                            }
                            final long t1 = System.nanoTime();
                            // seeds beyond the ones of the rounds, so that these are samples of their own
                            final Long again = rollout(player, cand, baseSeed + (maxRounds + confirmed) * SEED_STEP,
                                    rcfg, playoutPlays, mode);
                            maxRolloutNanos = Math.max(maxRolloutNanos, System.nanoTime() - t1);
                            rollouts++;
                            if (again == null || again != WIN_VALUE) {
                                luckyWin[c] = again != null;
                                break;
                            }
                            confirmed++;
                        }
                        if (confirmed >= WIN_CONFIRM_SAMPLES) {
                            return new Result(cand.sa, false, true, Math.max(evaluated, c + 1), rollouts,
                                    System.nanoTime() - start, "wins", prunedCount, cand.target);
                        }
                    }
                }
                if (r == 0) {
                    evaluated = c + 1;
                }
            }
            if (cfg.pruning && r >= 1) {
                prunedCount += pruneBehind(vals, count, invalid, pruned, evaluated, bonus0);
            }
        }

        final long elapsed = System.nanoTime() - start;
        if (elapsed > SLOW_DECISION_NANOS) {
            FlatMonteCarloStats.noteSlow(mode + " " + (elapsed / 1_000_000) + "ms: candidates=" + n + " evaluated=" + evaluated
                    + " rollouts=" + rollouts + " build=" + (buildNanos / 1_000_000) + "ms longestRollout="
                    + (maxRolloutNanos / 1_000_000) + "ms budget=" + (budget / 1_000_000) + "ms");
        }
        if (evaluated < 2) {
            return new Result(heuristicChoice, heuristicChoice == null, false, evaluated, rollouts, elapsed, tooSlow ? "too-slow" : "no-time", prunedCount);
        }
        if (invalid[0] || count[0] == 0) {
            // We cannot even simulate what the heuristics want to do, so there is nothing to compare against.
            return new Result(heuristicChoice, heuristicChoice == null, false, evaluated, rollouts, elapsed, "heuristic-unsimulatable", prunedCount);
        }

        if (TRACE) {
            for (int c = 0; c < evaluated; c++) {
                System.err.println("\t[flatmc " + mode + "] " + cands.get(c) + ": n=" + count[c] + " mean="
                        + (count[c] == 0 ? "-" : String.valueOf(sum[c] / count[c])) + (invalid[c] ? " INVALID" : "")
                        + (pruned[c] ? " pruned" : "") + " values=" + Arrays.toString(Arrays.copyOf(vals[c], count[c])));
            }
        }
        // Only lines still in the race can win: a pruned line was behind when it stopped, and its few samples must not
        // be compared with the many samples of the survivors.
        // When time ran out in the middle of a round, some lines have one sample more than others: only the samples
        // that all of them have (the same hidden cards) are compared.
        final int shared = sharedSamples(count, invalid, pruned, evaluated);
        int best = 0;
        double bestValue = Double.NEGATIVE_INFINITY;
        for (int c = 0; c < evaluated; c++) {
            if (invalid[c] || pruned[c] || count[c] == 0) {
                continue;
            }
            final double value = meanOfFirst(vals[c], shared) + (c == 0 ? bonus0 : 0);
            if (value > bestValue) {
                bestValue = value;
                best = c;
            }
        }

        if (best != 0 && count[best] > 0 && count[0] > 0) {
            // Overriding the heuristics needs more than a higher mean: the line must also win a majority of the
            // paired rounds (same seed = same hidden cards), or one lucky sample could talk the AI out of a fine play.
            final int pairs = Math.min(count[0], count[best]);
            int wins = 0;
            int losses = 0;
            for (int i = 0; i < pairs; i++) {
                if (vals[best][i] > vals[0][i] + bonus0 / 4) {
                    wins++;
                } else if (vals[best][i] + bonus0 / 4 < vals[0][i]) {
                    losses++;
                }
            }
            // A line that is never worse in any paired round and clearly better on average (a cantrip: often only a
            // small gain, when it draws a land, but it costs nothing) does not have to win a majority outright.
            final double bestMean = meanOfFirst(vals[best], pairs);
            final double heuristicMean = meanOfFirst(vals[0], pairs);
            final boolean neverWorse = pairs >= 3 && losses == 0 && wins >= 1 && bestMean > heuristicMean + bonus0;
            if (pairs >= 2 && !neverWorse && wins * 100 <= pairs * cfg.overrideMajorityPercent) {
                best = 0;
            } else if (pairs < 2 && (luckyWin[best] || bestMean < heuristicMean + 2.0 * bonus0)) {
                // One sample per line is only noise: leave the heuristic choice unless the gap is large, and never
                // follow a single win that another sample has already contradicted.
                best = 0;
            }
        }

        if (best == 0 && approved.isEmpty() && mode == Mode.MAIN) {
            // The heuristics approved nothing, so index 0 is passing and a discovered play has to beat it by a margin. A
            // plus ability of a Planeswalker is worth little in the score (two points a loyalty counter) but costs nothing
            // else: it is taken unless the rollouts show it hurting (never worse than passing in the paired rounds).
            int pick = -1;
            for (int c = 1; c < evaluated; c++) {
                final Candidate cc = cands.get(c);
                if (cc.isHold() || !cc.extra || cc.attackers != null || !isLoyaltyPlay(cc.sa)
                        || !ActivationGuard.gainsLoyalty(cc.sa)) {
                    continue;
                }
                final int pairs = Math.min(count[0], count[c]);
                long diff = 0;
                for (int i = 0; i < pairs; i++) {
                    diff += vals[c][i] - vals[0][i];
                }
                if (diff >= 0 && (pick < 0 || count[c] > 0 && diff > 0)) {
                    pick = c;
                }
            }
            if (pick > 0) {
                best = pick;
            }
        }

        if (best != 0 && keepsMoreDangerousTarget(player, cands.get(0), cands.get(best))) {
            // the rollouts only see stats: an opposing creature with an effect (Doran, a death engine) outranks them
            best = 0;
        }

        final Candidate chosen = cands.get(best);
        final String reason = chosen.isHold() ? "hold" : best == 0 ? "kept-heuristic"
                : chosen.target != null ? "target-override" : "override";
        if (TRACE) {
            System.err.println("\t[flatmc " + mode + "] => " + reason + " " + chosen + " (heuristic: " + cands.get(0) + ", turn "
                    + player.getGame().getPhaseHandler().getTurn() + " " + player.getGame().getPhaseHandler().getPhase() + ")");
        }
        final Result decided = new Result(chosen.sa, chosen.isHold(), true, evaluated, rollouts, elapsed, reason, prunedCount, chosen.target);
        decided.attackers = chosen.attackers;
        return decided;
    }

    /**
     * How many lines fit in the time that is left when one rollout took {@code rolloutNanos}: every line should get
     * at least {@code rounds} samples (two at the least, or nothing can be compared), and the first line has had its
     * first already. Never fewer than two lines, never more than {@code n}.
     */
    static int affordableLines(final long leftNanos, final long rolloutNanos, final int rounds, final int n) {
        final long perRollout = Math.max(1, rolloutNanos);
        final long fit = Math.max(0, leftNanos) / perRollout + 1;
        final long lines = fit / Math.max(2, rounds);
        return (int) Math.max(2, Math.min(n, lines));
    }

    /** How many samples every line still in the race has. */
    static int sharedSamples(final int[] count, final boolean[] invalid, final boolean[] pruned, final int candidates) {
        int shared = Integer.MAX_VALUE;
        for (int c = 0; c < candidates; c++) {
            if (!invalid[c] && !pruned[c] && count[c] > 0) {
                shared = Math.min(shared, count[c]);
            }
        }
        return shared == Integer.MAX_VALUE ? 0 : shared;
    }

    /** The mean of the first {@code n} values, 0 when there are none. */
    static double meanOfFirst(final long[] values, final int n) {
        long total = 0;
        for (int i = 0; i < n; i++) {
            total += values[i];
        }
        return n == 0 ? 0 : (double) total / n;
    }

    /** Samples, each with other hidden cards, that a line has to win before it ends the search at once. */
    static final int WIN_CONFIRM_SAMPLES = 3;

    /**
     * Fewest paired samples before a line may be dropped. Two are not enough: when both differences happen to be the
     * same, the estimated standard error is zero, and a line is gone for good on very little evidence.
     */
    private static final int PRUNE_MIN_SAMPLES = 3;
    /** How many standard errors a line must be behind the leader (on paired samples) to be dropped for good. */
    private static final double PRUNE_Z = 1.5;
    /** Smallest lead, in evaluator points, that is worth dropping a line for. */
    private static final double PRUNE_MIN_GAP = 25;

    /**
     * Successive elimination: marks lines that are clearly behind the current leader as pruned, so the remaining
     * time goes to the lines that are still close. "Clearly behind" means the paired difference to the leader
     * (same seed, so the same hidden cards) is above {@link #PRUNE_MIN_GAP} even after subtracting
     * {@link #PRUNE_Z} standard errors, which keeps the chance of dropping the truly best line small. The leader
     * itself is never pruned, and the heuristic line (index 0) gets its bonus like it does in the final decision.
     *
     * @param vals  the sampled values, {@code vals[candidate][round]}, valid up to {@code count[candidate]}
     * @return how many lines were pruned by this call
     */
    static int pruneBehind(final long[][] vals, final int[] count, final boolean[] invalid, final boolean[] pruned,
                           final int candidates, final int heuristicBonus) {
        int leader = -1;
        double leaderMean = Double.NEGATIVE_INFINITY;
        int live = 0;
        for (int c = 0; c < candidates; c++) {
            if (invalid[c] || pruned[c] || count[c] < PRUNE_MIN_SAMPLES) {
                continue;
            }
            live++;
            long total = 0;
            for (int i = 0; i < count[c]; i++) {
                total += vals[c][i];
            }
            final double mean = (double) total / count[c] + (c == 0 ? heuristicBonus : 0);
            if (mean > leaderMean) {
                leaderMean = mean;
                leader = c;
            }
        }
        if (live < 2) {
            return 0;
        }
        int dropped = 0;
        for (int c = 0; c < candidates; c++) {
            if (c == leader || invalid[c] || pruned[c] || count[c] < PRUNE_MIN_SAMPLES) {
                continue;
            }
            final int pairs = Math.min(count[c], count[leader]);
            double diffSum = 0;
            double diffSquares = 0;
            for (int i = 0; i < pairs; i++) {
                final double d = (vals[leader][i] + (leader == 0 ? heuristicBonus : 0))
                        - (vals[c][i] + (c == 0 ? heuristicBonus : 0));
                diffSum += d;
                diffSquares += d * d;
            }
            final double mean = diffSum / pairs;
            final double variance = Math.max(0.0, (diffSquares - pairs * mean * mean) / (pairs - 1));
            final double stdErr = Math.sqrt(variance / pairs);
            if (mean - PRUNE_Z * stdErr > PRUNE_MIN_GAP) {
                pruned[c] = true;
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * How many plays the heuristic AI may make while a rollout continues the turn. Hands that look like combo hands
     * get the long limit; with {@link Config#adaptivePlayout} a hand with many spells in it gets a limit that fits its
     * size too, so that a full grip is not cut short just because it does not look like a combo.
     */
    static int playoutLength(final Player player, final Config cfg) {
        if (isComboLike(player) || cfg.plan.longPlayouts) {
            return Math.max(cfg.maxPlayoutPlays, cfg.comboPlayoutPlays);
        }
        if (!cfg.adaptivePlayout) {
            return cfg.maxPlayoutPlays;
        }
        int spells = 0;
        for (final Card c : player.getCardsIn(ZoneType.Hand)) {
            if (!c.isLand()) {
                spells++;
            }
        }
        return Math.max(cfg.maxPlayoutPlays, Math.min(cfg.comboPlayoutPlays, spells + 2));
    }

    private static boolean returnsOpponentTargetWithUnpromisedGift(final Player player, final SpellAbility sa,
                                                                    final GameObject target) {
        if (!(target instanceof Card card) || card.getOwner() == null
                || !card.getOwner().isOpponentOf(player)) {
            return false;
        }
        return ComputerUtilAbility.hasUnpromisedGiftReturn(sa);
    }

    /**
     * Drops plays that are the same as an earlier one: same card name, same ability text and same targets, like two
     * copies of a permanent with an activated ability. (Identical cards in hand are already merged by the heuristics.)
     * Playing either gives the same result, so sampling both only wastes the time budget. The order is kept.
     */
    public static List<SpellAbility> dedupePlays(final List<SpellAbility> plays) {
        final List<SpellAbility> unique = new ArrayList<>(plays.size());
        final Set<String> seen = new HashSet<>();
        for (final SpellAbility sa : plays) {
            final Card host = sa.getHostCard();
            final String key = (host == null ? "" : host.getName()) + "|" + sa.getDescription() + "|"
                    + (sa.usesTargeting() ? String.valueOf(sa.getTargets()) : "") + "|gift=" + sa.isGiftPromised();
            if (seen.add(key)) {
                unique.add(sa);
            }
        }
        return unique;
    }

    private static List<Candidate> buildCandidates(final Player player, final List<SpellAbility> approvedPlays,
                                                   final List<SpellAbility> extras, final Config cfg,
                                                   final Predicate<SpellAbility> revalidate, final Mode mode) {
        final List<SpellAbility> approved = new ArrayList<>();
        if (!approvedPlays.isEmpty()) {
            for (final SpellAbility sa : dedupePlays(approvedPlays)) {
                if (!returnsOpponentTargetWithUnpromisedGift(player, sa, firstAimedCard(sa))) {
                    approved.add(sa);
                }
            }
        }
        final List<Candidate> cands = new ArrayList<>();
        // Index 0 is always what the heuristics would do: their favourite play, or passing when they approved nothing.
        cands.add(approved.isEmpty() ? new Candidate((SpellAbility) null) : new Candidate(approved.get(0)));
        // On the opponent's turn passing is always an option, and the plays are compared against it; on the AI's own
        // turn holding is only worth comparing when there is an instant to keep the mana up for.
        final boolean passOption = mode != Mode.MAIN || cfg.considerHolding && !cfg.holdForbidden && isHoldPossible(player);
        if (!approved.isEmpty() && passOption) {
            cands.add(new Candidate((SpellAbility) null));
        }
        final int plays = Math.min(approved.size(), cfg.maxCandidates);
        for (int i = 1; i < plays; i++) {
            cands.add(new Candidate(approved.get(i)));
        }
        // Other targets for the plays that have one: the heuristics pick a target by rules of thumb, rollouts can tell
        // whether another one (the face instead of a creature, the second best creature) is better in this position.
        // They come last so that the indexes of the plays do not move, and their number is capped for the decision.
        int variantsLeft = cfg.targetVariants;
        for (int i = 0; i < plays && variantsLeft > 0; i++) {
            final SpellAbility sa = approved.get(i);
            if (revalidate != null && !revalidate.test(sa)) {
                continue; // the heuristics have set the target up again, or no longer want the play
            }
            for (final GameObject target : alternativeTargets(player, sa, variantsLeft)) {
                if (returnsOpponentTargetWithUnpromisedGift(player, sa, target)) {
                    continue;
                }
                if (wastedOnHarmless(player, sa, target)) {
                    continue;
                }
                cands.add(new Candidate(sa, target));
                variantsLeft--;
            }
        }
        FlatMonteCarloStats.noteTargetVariants(cfg.targetVariants - variantsLeft);
        // Plays the heuristics did not approve, found by discovery: they come last and are limited in number.
        int extrasLeft = cfg.extraCandidates;
        final Set<String> seen = new HashSet<>();
        for (final Candidate c : cands) {
            if (!c.isHold()) {
                seen.add(playKey(c.sa));
            }
        }
        for (final SpellAbility sa : extras) {
            if (extrasLeft <= 0) {
                break;
            }
            if (!seen.add(playKey(sa))) {
                continue;
            }
            GameObject target = null;
            if (XChoice.isManaX(sa)) {
                // an activated "{X}..." ability: X and the target are decided together, as for a "-X" loyalty ability
                final XChoice.LoyaltyPlan plan = XChoice.manaXPlan(player, sa);
                if (plan == null) {
                    continue;
                }
                sa.setXManaCostPaid(plan.x);
                if (plan.target != null && !applyTarget(sa, plan.target)) {
                    continue;
                }
                cands.add(new Candidate(sa, plan.target, true));
                extrasLeft--;
                continue;
            }
            if (isLoyaltyPlay(sa) && sa.getPayCosts() != null && sa.getPayCosts().hasXInAnyCostPart()) {
                // a "-X" Planeswalker ability: X and the target are decided together, with the Planeswalker kept alive
                final XChoice.LoyaltyPlan plan = XChoice.loyaltyPlan(player, sa);
                if (plan == null) {
                    continue;
                }
                sa.setXManaCostPaid(plan.x);
                if (plan.target != null && !applyTarget(sa, plan.target)) {
                    continue;
                }
                cands.add(new Candidate(sa, plan.target, true));
                extrasLeft--;
                continue;
            }
            if (ComputerUtil.cannotPayPact(player, sa)) {
                continue; // a pact that cannot be paid at the next upkeep loses the game
            }
            final SpellAbility targeting = singleTargetingAbility(sa);
            if (targeting != null && targeting.getTargetRestrictions() != null && targeting.getTargetRestrictions().isRandomTarget()) {
                continue; // "chosen at random" (Goblin Test Pilot): aiming it would make the AI the one who chooses
            }
            if (targeting != null && comparesWithUnspentMana(sa)) {
                target = unspentManaTarget(player, sa); // not the best permanent, but one the ability really destroys
                if (target == null) {
                    continue;
                }
            } else if (targeting != null && TutorPlan.isLibraryTutor(sa)) {
                if (!aimAtOpponent(player, targeting)) {
                    continue;
                }
            } else if (targeting != null && (targeting.getApi() == ApiType.Reveal || targeting.getApi() == ApiType.RevealHand)
                    && targeting.getTargetRestrictions() != null && targeting.getTargetRestrictions().canTgtPlayer()) {
                if (!aimAtOpponent(player, targeting)) {
                    continue; // Urza's Bauble looks at the opponent's hand: looking at one's own tells nothing
                }
            } else if (targeting != null && targeting.getApi() == ApiType.Counter) {
                // aimed at the spell on the stack by the caller, which no GameEntity target can express
                if (targeting.getTargets().isEmpty()) {
                    continue;
                }
            } else if (targeting != null && isRecursion(sa)) {
                target = recursionTarget(player, sa); // one's own card in the graveyard, not an opposing permanent
                if (target == null) {
                    continue;
                }
            } else if (targeting != null) {
                target = hostileTarget(player, sa);
                if (target == null && grantsBlockingKeyword(targeting)) {
                    target = keywordGrantTarget(player, sa); // flying for the blocker, menace for the attacker: the creature it is for
                    if (target == null) {
                        continue;
                    }
                }
                if (target == null && isSavingPlay(player, sa)) {
                    target = savingTarget(player, sa);
                } else if (target == null && (mode == Mode.BLOCKED || defendingWindow(player, mode))) {
                    if (multiCombatTargets(player, sa)) {
                        cands.add(new Candidate(sa, null, true)); // aimed at several creatures: the targets stay on the play
                        extrasLeft--;
                        continue;
                    }
                    target = combatTarget(player, sa); // one creature in the fight (or a trick with a single target)
                } else if (target == null && (isLoyaltyPlay(sa) || isActivationPlay(sa) || isOtherZonePlay(sa))) {
                    target = loyaltyTarget(player, sa);
                }
                if (target == null) {
                    continue; // a targeted play with nothing sensible to aim at is not worth a rollout
                }
            }
            if (returnsOpponentTargetWithUnpromisedGift(player, sa, target)) {
                continue; // the unpaid Gift mode gives the opposing creature back: it is not hostile removal
            }
            if (shieldAlreadyUp(sa, target)) {
                continue; // a regeneration shield that is up cannot be improved by paying for another one
            }
            if (wastedOnHarmless(player, sa, target)) {
                continue; // removal or a wipe whose only victims are creatures that cannot hurt us: the rollouts would still count the card they remove
            }
            cands.add(new Candidate(sa, target, true));
            extrasLeft--;
        }
        FlatMonteCarloStats.noteExtraCandidates(cfg.extraCandidates - extrasLeft);
        return cands;
    }

    private static String playKey(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return (host == null ? "" : host.getName()) + "|" + sa.getDescription() + "|gift=" + sa.isGiftPromised();
    }

    /** What a play is for, for keeping the candidates varied and for deciding what discovery may add. */
    enum PlayKind { STRATEGIC, INTERACTION, CREATURE, OTHER }

    static PlayKind playKind(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host != null && sa.isSpell() && host.isCreature()) {
            return PlayKind.CREATURE;
        }
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            final ApiType api = a.getApi();
            if (api == null) {
                continue;
            }
            switch (api) {
                case Draw:
                case Dig:
                case Scry:
                case Surveil:
                case Investigate:
                case GainLife:
                    return PlayKind.STRATEGIC;
                case Counter:
                case Destroy:
                case DestroyAll:
                case DamageAll:
                case DealDamage:
                case Fight:
                case Tap:
                case TapAll:
                    return PlayKind.INTERACTION;
                case ChangeZone:
                    if (a.usesTargeting()) {
                        return PlayKind.INTERACTION; // bounce, exile
                    }
                    break;
                default:
                    break;
            }
        }
        return PlayKind.OTHER;
    }

    /**
     * Whether discovery may add this play although the heuristics did not approve it: card draw, card selection, life
     * gain and clues without targets, and bounce, removal and tapping of an opposing permanent. Plays with an X in
     * the cost, lands and mana abilities never are.
     */
    public static boolean isDiscoverable(final SpellAbility sa) {
        return isDiscoverable(sa, false);
    }

    /**
     * With {@code broad}, also the plays that develop the position without a target: creature and other permanent
     * spells, token makers, counters, library searches and animation. Rollouts decide whether they beat the plan the
     * heuristics had; nothing here approves them.
     */
    public static boolean isDiscoverable(final SpellAbility sa, final boolean broad) {
        if (sa == null || sa.isLandAbility() || sa.isManaAbility() || sa.getHostCard() == null) {
            return false;
        }
        if (sa.isSpell() && sa.getHostCard().hasSVar("EndOfTurnLeavePlay") && sa.getHostCard().getController() != null) {
            // Ball Lightning: its single attack is pointless against a player who is protected from it
            for (final Player opp : sa.getHostCard().getController().getOpponents()) {
                if (AiAttackController.isDamageProtected(opp, sa.getHostCard())) {
                    return false;
                }
            }
        }
        if (XChoice.isManaX(sa)) {
            // an X of mana: only with a careful plan (damage that kills something), and when the mana it takes is spare
            final Player owner = sa.getHostCard().getController();
            final XChoice.LoyaltyPlan plan = XChoice.manaXPlan(owner, sa);
            return plan != null && sparesMana(owner, sa, plan.x * XChoice.xCount(sa))
                    && ActivationGuard.problem(owner, sa) == null;
        }
        if (sa.getPayCosts() != null && sa.getPayCosts().hasXInAnyCostPart()
                && !(isLoyaltyPlay(sa) && XChoice.loyaltyPlan(sa.getHostCard().getController(), sa) != null)) {
            return false; // an X is paid with a value the rollouts do not choose: only a "-X" with a careful plan is allowed
        }
        if (SurpriseEntry.isEntryAbility(sa)) {
            // Quicksilver Amulet, Elvish Piper, Sneak Attack: a surprise at the moments that make it one (the attack is
            // declared and the blockers are not, the opponent's end step, the AI's own combat for a hasty creature), and
            // never a reason to wait for spare mana: the creature in hand is what the mana would be spent on anyway
            final Player owner = sa.getHostCard().getController();
            return owner != null && SurpriseEntry.offered(owner, sa);
        }
        if (isOtherZonePlay(sa)) {
            if (!sparesMana(sa.getHostCard().getController(), sa)) {
                return false; // the mana is wanted for something else this turn
            }
            if (isMeaningfulOtherZone(sa)) {
                return true; // unearth, embalm, eternalize, scavenge, encore: a creature or a counter for the mana
            }
        }
        if (isActivationPlay(sa) && !sparesMana(sa.getHostCard().getController(), sa)) {
            return false; // the mana is wanted for something else this turn: rollouts cannot see an ability's later waste
        }
        if (isRemoveDeckCantrip(sa)) {
            return true;
        }
        if (isManaGrantingEffect(sa)) {
            return true;
        }
        if (isActivationPlay(sa) && isMeaningfulActivation(sa)) {
            return true; // firebreathing, a pinger, an equip: the rollouts play the combat out and weigh it
        }
        if (isLoyaltyPlay(sa)) {
            return true; // a Planeswalker's ability: the rollouts weigh the loyalty and the effect against everything else
        }
        final PlayKind kind = playKind(sa);
        if (kind == PlayKind.INTERACTION && MassRemoval.worthOffering(sa.getHostCard().getController(), sa)) {
            return true; // a wipe that wins the board (or the game): the rollouts weigh it against holding
        }
        if (kind == PlayKind.STRATEGIC) {
            return singleTargetingAbility(sa) == null && !hasTargeting(sa);
        }
        if (kind == PlayKind.INTERACTION) {
            final SpellAbility ts = singleTargetingAbility(sa);
            if (ts == null) {
                return false;
            }
            final ApiType api = ts.getApi();
            return api == ApiType.ChangeZone || api == ApiType.Destroy || api == ApiType.Tap;
        }
        return broad && isDevelopment(sa);
    }

    /**
     * An effect spell that grants a mana ability is useful to discovery even though EffectAi has no generic
     * heuristic for deciding when to play it. The rollout can judge the effect by what it lets the player cast.
     * Keep this narrow: only effects that actually grant a mana ability are added.
     */
    private static boolean isManaGrantingEffect(final SpellAbility sa) {
        if (sa.getApi() != ApiType.Effect || !sa.hasParam("Abilities")) {
            return false;
        }
        final Card host = sa.getHostCard();
        for (final String name : sa.getParam("Abilities").split(",")) {
            final String sVar = name.trim();
            if (host.hasSVar(sVar)) {
                final String script = host.getSVar(sVar);
                if (script != null && script.trim().startsWith("AB$ Mana")) {
                    return true;
                }
            }
        }
        return false;
    }

    /** An activated, non-mana ability of a permanent in play that is not a loyalty ability: a pinger, firebreathing, an equip. */
    static boolean isActivationPlay(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return sa.isActivatedAbility() && !sa.isPwAbility() && !sa.isManaAbility() && !sa.isSpell()
                && host != null && host.isInZone(ZoneType.Battlefield) && host.getController() != null;
    }

    /** An activated ability of a card in the graveyard or in exile: unearth, embalm, eternalize, scavenge, encore. */
    public static boolean isOtherZonePlay(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return host != null && sa.isActivatedAbility() && !sa.isSpell() && !sa.isManaAbility() && !sa.isPwAbility()
                && (host.isInZone(ZoneType.Graveyard) || host.isInZone(ZoneType.Exile)) && host.getController() != null;
    }

    /**
     * The graveyard and exile abilities that give a permanent or a counter for their cost: the five keywords, and any
     * script that makes a token, a copy or a counter. They are discovered when the mana is spare, and the rollouts decide.
     */
    static boolean isMeaningfulOtherZone(final SpellAbility sa) {
        if (sa.isKeyword(Keyword.UNEARTH) || sa.isKeyword(Keyword.EMBALM) || sa.isKeyword(Keyword.ETERNALIZE)
                || sa.isKeyword(Keyword.SCAVENGE) || sa.isKeyword(Keyword.ENCORE)) {
            return true;
        }
        final ApiType api = sa.getApi();
        return api == ApiType.Token || api == ApiType.CopyPermanent || api == ApiType.PutCounter
                || api == ApiType.PutCounterAll || api == ApiType.ChangeZone && !sa.usesTargeting()
                && !"Library".equals(sa.getParamOrDefault("Origin", ""))
                || api == ApiType.Discard || api == ApiType.LoseLife || api == ApiType.Animate || isRecursion(sa);
    }

    /** A targeted ability of a graveyard or exile card that brings a card back to the hand or the battlefield. */
    static boolean isRecursion(final SpellAbility sa) {
        if (sa.getApi() != ApiType.ChangeZone || !sa.usesTargeting()) {
            return false;
        }
        final String origin = sa.getParamOrDefault("Origin", "");
        final String destination = sa.getParamOrDefault("Destination", "");
        return (origin.contains("Graveyard") || origin.contains("Exile"))
                && ("Hand".equals(destination) || "Battlefield".equals(destination));
    }

    /** The best card of the AI's own that a recursion ability can bring back: the best creature, else the dearest card. */
    static GameObject recursionTarget(final Player player, final SpellAbility sa) {
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null || ts.getTargetRestrictions() == null
                || ts.getTargetRestrictions().getMaxTargets(sa.getHostCard(), ts) != 1) {
            return null;
        }
        sa.setActivatingPlayer(player);
        Card best = null;
        int bestValue = Integer.MIN_VALUE;
        for (final GameEntity e : ts.getTargetRestrictions().getAllCandidates(ts)) {
            if (!(e instanceof Card) || !player.equals(((Card) e).getOwner()) || e.equals(sa.getHostCard())) {
                continue;
            }
            final Card c = (Card) e;
            final int value = c.isCreature() ? ComputerUtilCard.evaluateCreature(c) : 100 + 10 * c.getCMC();
            if (value > bestValue) {
                bestValue = value;
                best = c;
            }
        }
        return best != null && applyTarget(sa, best) ? best : null;
    }

    /**
     * The activated abilities the rollouts can judge on their own in the main phase: damage, counters, tokens, discard
     * and life loss. Equipment is deliberately left to AttachAi because its target selection is part of the decision.
     * Other abilities are discovered when they are not idle (see {@link ActivationGuard}) and their mana is spare
     * ({@link #sparesMana}); the rollouts then say whether they beat doing nothing.
     */
    static boolean isMeaningfulActivation(final SpellAbility sa) {
        if (sa.isEquip()) {
            return false; // AttachAi owns the target filters and whether moving this Equipment is worth doing.
        }
        final ApiType api = sa.getApi();
        // A pump is not offered in the main phase: the opponent would see it before he blocks. It is a combat trick, and
        // those are offered once the blocks are down (Mode.BLOCKED, isCombatTrick).
        if (api != ApiType.DealDamage && api != ApiType.Attach && api != ApiType.PutCounter && api != ApiType.Token
                && api != ApiType.Discard && api != ApiType.LoseLife && api != ApiType.Untap
                && api != ApiType.CopyPermanent && api != ApiType.Sacrifice && !isCheatFromHand(sa)) {
            return false;
        }
        return ActivationGuard.problem(sa.getHostCard().getController(), sa) == null;
    }

    /**
     * "You may put a creature (an Equipment) card from your hand onto the battlefield" on a permanent in play: Elvish
     * Piper, Stoneforge Mystic, Quicksilver Amulet. The rollouts see the card that arrives and the mana it did not
     * cost, so the ability competes with the other plays like any other. Only offered with such a card in hand.
     */
    public static boolean isCheatFromHand(final SpellAbility sa) {
        if (sa.getApi() != ApiType.ChangeZone || !sa.isActivatedAbility() || sa.usesTargeting()) {
            return false;
        }
        final Card host = sa.getHostCard();
        final String valid = sa.getParam("ChangeType");
        if (host == null || valid == null || !host.isInZone(ZoneType.Battlefield)
                || !"Hand".equals(sa.getParam("Origin")) || !"Battlefield".equals(sa.getParam("Destination"))) {
            return false;
        }
        final Player owner = host.getController();
        return !CardLists.getValidCards(owner.getCardsIn(ZoneType.Hand), valid, owner, host, sa).isEmpty();
    }

    /**
     * Whether paying for the ability leaves the mana that something else in the hand needs this turn: a firebreathing
     * dragon with a creature to cast waits for the creature. An ability with no mana in its cost always does, and so does
     * one with nothing castable in hand to compete with.
     */
    public static boolean sparesMana(final Player ai, final SpellAbility sa) {
        return sparesMana(ai, sa, 0);
    }

    /**
     * The same with {@code extra} more mana for an X. A spell in the hand is kept when the ability would stop it being cast
     * this turn: it can be paid for now (the colours too, as the AI's own payment sees them) and cannot once the ability's
     * mana is set aside. Instants and flash cards are left out: they are held for the opponent's turn, and the rollouts
     * already price the mana held open for them. A cost that does not leave the cheapest card its mana is the fallback
     * when the payment check cannot say.
     */
    public static boolean sparesMana(final Player ai, final SpellAbility sa, final int extra) {
        try {
            final int cost;
            if (sa.isEquip() && sa.getPayCosts() != null) {
                // Use the adjusted cost: cost reducers can make a printed Equip {1} free or reduce it to {0}.
                final Player previous = sa.getActivatingPlayer();
                try {
                    sa.setActivatingPlayer(ai);
                    cost = ComputerUtilMana.calculateManaCost(sa.getPayCosts(), sa, ai, true, 0, false)
                            .getConvertedManaCost() + extra;
                } finally {
                    sa.setActivatingPlayer(previous);
                }
            } else {
                cost = (sa.getPayCosts() == null || sa.getPayCosts().getTotalMana() == null ? 0
                        : sa.getPayCosts().getTotalMana().getCMC()) + extra;
            }
            if (cost == 0) {
                return true;
            }
            final int available = ComputerUtilMana.getAvailableManaEstimate(ai);
            if (cost > available) {
                return false;
            }
            // a card the ability itself puts onto the battlefield (Stoneforge Mystic and an Equipment) is no competitor
            final boolean cheat = isCheatFromHand(sa);
            final String cheatable = cheat ? sa.getParam("ChangeType") : null;
            for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
                if (c.isLand() || c == sa.getHostCard() || isInstantSpeedSpell(c)) {
                    continue;
                }
                if (cheat && c.isValid(cheatable, ai, sa.getHostCard(), sa)) {
                    continue;
                }
                for (final SpellAbility spell : c.getSpellAbilities()) {
                    if (!spell.isSpell()) {
                        continue;
                    }
                    spell.setActivatingPlayer(ai);
                    try {
                        if (ComputerUtilMana.canPayManaCost(spell, ai, 0, false)
                                && !ComputerUtilMana.canPayManaCost(spell, ai, cost, false)) {
                            return false; // the mana is for this spell
                        }
                    } catch (final RuntimeException e) {
                        if (c.getCMC() <= available && available - cost < c.getCMC()) {
                            return false; // the payment check could not say: the plain count
                        }
                    }
                }
            }
            return true;
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /**
     * A loyalty ability of a Planeswalker in play that is not idle (see {@link ActivationGuard}): Sorin's "target creature
     * gains deathtouch and lifelink" or "you may sacrifice a Vampire". The heuristics turn many of them down (the effect
     * alone is not worth a card, or it has a target they do not like) but the loyalty is worth points of its own, and
     * the rollouts count them. Abilities with an X in the cost are never discovered (see {@link #isDiscoverable}).
     */
    static boolean isLoyaltyPlay(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        return sa.isPwAbility() && sa.isActivatedAbility() && host.isPlaneswalker()
                && host.isInZone(ZoneType.Battlefield);
    }

    /**
     * The target of a Planeswalker's single-target ability that the heuristics did not aim: the opponent's best permanent
     * for an effect against them (removal, damage, tapping, a curse), otherwise the AI's own best permanent or the AI
     * itself (a pump, a counter). Null when the ability has no single target, or nothing sensible is there.
     */
    public static GameObject loyaltyTarget(final Player player, final SpellAbility sa) {
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null || ts.isDividedAsYouChoose()) {
            return null;
        }
        final TargetRestrictions tr = ts.getTargetRestrictions();
        if (tr == null || tr.getMaxTargets(sa.getHostCard(), ts) != 1) {
            return null;
        }
        final ApiType api = ts.getApi();
        final boolean hostile = ts.isCurse() || api == ApiType.Destroy || api == ApiType.DealDamage || api == ApiType.Tap
                || api == ApiType.ChangeZone || api == ApiType.Fight || api == ApiType.Sacrifice || api == ApiType.DamageAll
                || api == ApiType.Discard || api == ApiType.LoseLife;
        sa.setActivatingPlayer(player);
        GameEntity best = null;
        int bestRank = Integer.MIN_VALUE;
        for (final GameEntity e : tr.getAllCandidates(ts)) {
            final Boolean own = isOwnSide(player, e);
            if (own == null || own == hostile) {
                continue;
            }
            if (api == ApiType.Untap && e instanceof Card && !((Card) e).isTapped()) {
                continue; // an untap is for something that is tapped
            }
            final int rank = targetRank(player, e);
            if (rank > bestRank) {
                bestRank = rank;
                best = e;
            }
        }
        return best != null && applyTarget(sa, best) ? best : null;
    }

    /**
     * The free and nearly free cantrips and tutors the heuristics drop with AI:RemoveDeck:All (Gitaxian Probe, Mishra's
     * Bauble, Vampiric Tutor, Demonic Consultation, Merchant Scroll): they target the opponent only to look, or search for
     * a card, so no other rule offers them, yet a vintage deck is built around them. The rollouts decide when to cast them.
     */
    static boolean isRemoveDeckCantrip(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null || host.isLand() || host.getCMC() > 2 || !ComputerUtilCard.isCardRemAIDeck(host)) {
            return false;
        }
        if (cantripChain(sa)) {
            return true;
        }
        if (sa.isSpell() && host.isPermanent()) { // Mishra's Bauble: casting it is the way to its ability
            for (final SpellAbility ab : host.getSpellAbilities()) {
                if (cantripChain(ab)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean cantripChain(final SpellAbility sa) {
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            final ApiType api = a.getApi();
            if (api == ApiType.Draw || api == ApiType.RevealHand || api == ApiType.Reveal || api == ApiType.PeekAndReveal
                    || api == ApiType.Dig
                    || api == ApiType.DigUntil || api == ApiType.NameCard
                    || api == ApiType.ChangeZone && "Library".equals(a.getParamOrDefault("Origin", ""))) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDevelopment(final SpellAbility sa) {
        if (hasTargeting(sa) || sa.getPayCosts() == null) {
            return false;
        }
        final Card host = sa.getHostCard();
        if (sa.isSpell() && host.isPermanent() && !host.isLand()) {
            return true; // creatures, artifacts, enchantments, planeswalkers
        }
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            final ApiType api = a.getApi();
            if (api == ApiType.Token || api == ApiType.PutCounter || api == ApiType.PutCounterAll
                    || api == ApiType.Animate || api == ApiType.ChangeZone) {
                return true;
            }
        }
        return false;
    }

    /** Removal, bounce, tapping and counterspells: the plays that are worth an instant in the middle of combat. */
    public static boolean isInteraction(final SpellAbility sa) {
        return sa != null && (sa.getApi() == ApiType.Counter || playKind(sa) == PlayKind.INTERACTION);
    }

    private static boolean hasTargeting(final SpellAbility sa) {
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            if (a.usesTargeting()) {
                return true;
            }
        }
        return false;
    }

    /** Intuition and the like: "target opponent chooses". Sets the first opponent that can be targeted. */
    static boolean aimAtOpponent(final Player player, final SpellAbility targeting) {
        if (targeting.isTargetNumberValid() && !targeting.getTargets().isEmpty()) {
            return true;
        }
        targeting.resetTargets();
        for (final Player opp : player.getOpponents()) {
            if (targeting.canTarget(opp) && targeting.getTargets().add(opp)) {
                return targeting.isTargetNumberValid();
            }
        }
        return false;
    }

    /**
     * Keeps the first (the heuristics' choice) and then fills up to {@code cap} plays taking turns between the kinds
     * of play, so that a hand full of creature spells cannot push out the card draw or the removal spell the heuristics
     * ranked a little lower. Within a kind the heuristic order is kept.
     */
    public static List<SpellAbility> diversify(final List<SpellAbility> approved, final int cap) {
        if (approved.size() <= cap) {
            return approved;
        }
        final List<SpellAbility> out = new ArrayList<>();
        out.add(approved.get(0));
        final List<List<SpellAbility>> buckets = new ArrayList<>();
        for (int i = 0; i < PlayKind.values().length; i++) {
            buckets.add(new ArrayList<>());
        }
        for (int i = 1; i < approved.size(); i++) {
            buckets.get(playKind(approved.get(i)).ordinal()).add(approved.get(i));
        }
        // strategic and interaction plays first: they are the ones that a creature-first ordering buries
        final int[] order = { PlayKind.STRATEGIC.ordinal(), PlayKind.INTERACTION.ordinal(), PlayKind.CREATURE.ordinal(),
                PlayKind.OTHER.ordinal() };
        boolean added = true;
        while (out.size() < cap && added) {
            added = false;
            for (final int k : order) {
                if (out.size() < cap && !buckets.get(k).isEmpty()) {
                    out.add(buckets.get(k).remove(0));
                    added = true;
                }
            }
        }
        return out;
    }

    /**
     * The best opposing target for a play that has a single target and is meant to be used against the opponent
     * (bounce, removal, tap), or null if it is not such a play or nothing legal is there. Targets are ranked like the
     * target variants: opposing permanents by their value.
     */
    public static GameObject hostileTarget(final Player player, final SpellAbility sa) {
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null || ts.isDividedAsYouChoose()) {
            return null;
        }
        final TargetRestrictions tr = ts.getTargetRestrictions();
        if (tr == null || tr.getMaxTargets(sa.getHostCard(), ts) != 1) {
            return null;
        }
        final ApiType api = ts.getApi();
        if (api != ApiType.ChangeZone && api != ApiType.Destroy && api != ApiType.Tap && api != ApiType.DealDamage) {
            return null;
        }
        sa.setActivatingPlayer(player);
        GameEntity best = null;
        int bestRank = Integer.MIN_VALUE;
        for (final GameEntity e : tr.getAllCandidates(ts)) {
            if (!(e instanceof Card) || !Boolean.FALSE.equals(isOwnSide(player, e))) {
                continue;
            }
            final int rank = targetRank(player, e);
            if (rank > bestRank) {
                bestRank = rank;
                best = e;
            }
        }
        return best != null && applyTarget(sa, best) ? best : null;
    }

    /** The only ability of the play (itself or a sub ability) that has targets, or null if there is none or several. */
    static SpellAbility singleTargetingAbility(final SpellAbility sa) {
        SpellAbility found = null;
        for (SpellAbility ability = sa; ability != null; ability = ability.getSubAbility()) {
            if (ability.usesTargeting()) {
                if (found != null) {
                    return null;
                }
                found = ability;
            }
        }
        return found;
    }

    /**
     * Other legal targets for a play the heuristics have already set up with exactly one target, of the same kind:
     * if the heuristics aim at an opponent's permanent or at an opponent, only opposing targets are offered, and if they
     * aim at the AI's own, only its own (so a burn spell is never tried on the AI's own creature). Opposing players
     * come first, then permanents by their value, best first.
     */
    public static List<GameObject> alternativeTargets(final Player player, final SpellAbility sa, final int max) {
        final List<GameObject> result = new ArrayList<>();
        if (sa == null || sa.isEquip()) {
            return result; // don't replace AttachAi's carefully filtered Equipment target with a rollout guess
        }
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null || max <= 0 || ts.isDividedAsYouChoose() || ts.getTargets().size() != 1) {
            return result;
        }
        final TargetRestrictions tr = ts.getTargetRestrictions();
        if (tr == null || tr.getMaxTargets(sa.getHostCard(), ts) != 1) {
            return result;
        }
        final GameObject current = ts.getTargets().iterator().next();
        final Boolean wantsOwn = isOwnSide(player, current);
        if (wantsOwn == null) {
            return result;
        }
        sa.setActivatingPlayer(player);
        final List<GameEntity> candidates = new ArrayList<>(tr.getAllCandidates(ts));
        final List<GameEntity> usable = new ArrayList<>();
        for (final GameEntity e : candidates) {
            // never offer the legend the AI already has working as a target to bring back: the legend rule ends it
            if (e != current && wantsOwn == isOwnSide(player, e) && !ComboGuard.wouldBreakLegendRule(player, ts, e)) {
                usable.add(e);
            }
        }
        usable.sort((a, b) -> Integer.compare(targetRank(player, b), targetRank(player, a)));
        for (int i = 0; i < usable.size() && result.size() < max; i++) {
            result.add(usable.get(i));
        }
        return result;
    }

    /**
     * Whether the heuristics aimed at an opposing creature whose own abilities make it worth removing first and the
     * variant aims at a creature without that (#4171): the rollouts value both by their stats alone.
     */
    private static boolean keepsMoreDangerousTarget(final Player player, final Candidate heuristic, final Candidate variant) {
        if (heuristic == null || variant == null || heuristic.sa == null || !(variant.target instanceof Card)) {
            return false;
        }
        // noted when the candidate was made: the play's own targets are whatever the last rollout aimed them at, which
        // depends on how many rounds the time budget allowed, so reading them here made the verdict change from run to run
        final Card kept = heuristic.aim;
        final Card other = (Card) variant.target;
        return kept != null && kept.isCreature() && other.isCreature() && kept.getController().isOpponentOf(player)
                && ComputerUtilCard.removalEffectBonus(kept) > ComputerUtilCard.removalEffectBonus(other);
    }

    /** The permanent a play with a single target is aimed at right now, or null. */
    private static Card firstAimedCard(final SpellAbility sa) {
        final SpellAbility ts = singleTargetingAbility(sa);
        return ts == null || ts.getTargets() == null ? null : ts.getTargets().getFirstTargetedCard();
    }

    /** True for the AI itself and its permanents, false for opponents and theirs, null for anything else. */
    private static Boolean isOwnSide(final Player player, final GameObject o) {
        if (o instanceof Player) {
            return o == player || !((Player) o).isOpponentOf(player);
        }
        if (o instanceof Card) {
            final Player controller = ((Card) o).getController();
            return controller == player || controller != null && !controller.isOpponentOf(player);
        }
        return null;
    }

    private static int targetRank(final Player player, final GameEntity e) {
        if (e instanceof Player) {
            return 100000; // the face first: damage and drain are often best aimed there
        }
        final Card c = (Card) e;
        final int danger = AntiCombo.rank(player, c); // an opponent's key combo piece is the first target
        if (c.isCreature()) {
            // what an opposing creature does besides its stats (Doran, a death engine) counts, as it does for the heuristics' own
            // choice of removal target: a discovered removal spell is aimed with this rank and has no heuristic aim to fall back on
            final boolean opposing = c.getController() != null && c.getController().isOpponentOf(player);
            return ComputerUtilCard.evaluateCreature(c) + danger + (opposing ? ComputerUtilCard.removalEffectBonus(c) : 0);
        }
        return 150 + c.getCMC() * 10 + (c.isPlaneswalker() ? 100 : 0) + danger;
    }

    /**
     * Aims the play at the given target in place of what the heuristics chose.
     *
     * @return false (leaving the targets alone) if the play has no single target or this one is not legal for it
     */
    public static boolean applyTarget(final SpellAbility sa, final GameObject target) {
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null || !(target instanceof GameEntity) || !ts.canTarget((GameEntity) target)) {
            return false;
        }
        ts.resetTargets();
        return ts.getTargets().add(target);
    }

    /** Whether the ability's condition compares something with the unspent mana of its controller (Glissa Sunseeker). */
    public static boolean comparesWithUnspentMana(final SpellAbility sa) {
        final String compare = sa.getParam("ConditionSVarCompare");
        return compare != null && compare.length() > 2
                && sa.getHostCard().getSVar(compare.substring(2)).startsWith("Count$ManaPool");
    }

    /**
     * Aims the ability at an opposing permanent for which its condition holds with the mana in the pool now.
     *
     * @return that permanent, or null (with no targets left on the ability) if there is none
     */
    public static Card unspentManaTarget(final Player player, final SpellAbility sa) {
        for (final Card c : player.getOpponents().getCardsIn(ZoneType.Battlefield)) {
            if (sa.getApi() == ApiType.Destroy && !worthDestroying(player, sa, c)) {
                continue;
            }
            if (applyTarget(sa, c) && sa.metConditions()) {
                return c;
            }
        }
        sa.resetTargets();
        return null;
    }

    /** Whether "destroy" would really remove the permanent: {@code DestroyAi}'s safeguards, indestructible and regeneration. */
    private static boolean worthDestroying(final Player player, final SpellAbility sa, final Card c) {
        if (!c.canBeDestroyed() || !forge.ai.ability.DestroyAi.staysToBeDestroyed(c)) {
            return false;
        }
        return sa.hasParam("NoRegen") || c.getShieldCount() == 0 && !ComputerUtil.canRegenerate(player, c);
    }

    /** Holding is only an option if there is something to hold mana up for, and it will not force a discard. */
    public static boolean isHoldPossible(final Player player) {
        final List<Card> hand = new ArrayList<>(player.getCardsIn(ZoneType.Hand));
        if (!player.isUnlimitedHandSize() && hand.size() > player.getMaxHandSize()) {
            return false;
        }
        final int mana = ComputerUtilMana.getAvailableManaEstimate(player, true);
        for (final Card c : hand) {
            if (isInstantSpeedSpell(c) && c.getCMC() <= mana) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInstantSpeedSpell(final Card c) {
        return !c.isLand() && (c.isInstant() || c.hasKeyword(Keyword.FLASH));
    }

    private static boolean isCounterspell(final Card c) {
        for (final SpellAbility sa : c.getSpellAbilities()) {
            if (sa.getApi() == ApiType.Counter) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the AI's hand looks like it wants a long chain of plays this turn: a Storm spell, several mana
     * rituals, or a fistful of nearly free spells. Those lines only pay off at the end of a long sequence, so the
     * playout has to be allowed to run longer to see the payoff (it costs more time, which the budget still caps).
     */
    public static boolean isComboLike(final Player player) {
        int rituals = 0;
        int cheap = 0;
        for (final Card c : player.getCardsIn(ZoneType.Hand)) {
            if (c.isLand()) {
                continue;
            }
            if (c.hasKeyword(Keyword.STORM)) {
                return true;
            }
            if (c.getCMC() <= 1) {
                cheap++;
                for (final SpellAbility sa : c.getSpellAbilities()) {
                    if (sa.getApi() == ApiType.Mana) {
                        rituals++;
                        break;
                    }
                }
            }
        }
        return rituals >= 2 || cheap >= 4;
    }

    /** 1.0, or {@link #CONTROL_HOLD_FACTOR} for a deck with several counterspells or many reactive spells. */
    static double controlFactor(final Player player) {
        return controlFactor(player, true);
    }

    /**
     * @param refined false for the original rule, which takes every deck with 30% instants for a control deck. That
     *                is wrong for burn: Lightning Bolt and Shock are instants too, and a burn deck wants to spend them,
     *                not to sit on them. The refined rule needs the deck to be light on creatures as well.
     */
    static double controlFactor(final Player player, final boolean refined) {
        int spells = 0;
        int reactive = 0;
        int counters = 0;
        int creatures = 0;
        for (final Card c : player.getAllCards()) {
            if (c.isLand() || c.isToken() || c.isImmutable()) {
                continue;
            }
            spells++;
            if (c.isCreature()) {
                creatures++;
            }
            final boolean counter = isCounterspell(c);
            if (counter) {
                counters++;
            }
            if (counter || isInstantSpeedSpell(c)) {
                reactive++;
            }
        }
        if (spells == 0) {
            return 1.0;
        }
        final int reactivePercent = reactive * 100 / spells;
        final boolean creatureLight = creatures * 100 / spells <= 40;
        if (counters >= 3 || reactivePercent >= 30 && (creatureLight || !refined)) {
            return CONTROL_HOLD_FACTOR;
        }
        return reactivePercent <= 5 ? AGGRO_HOLD_FACTOR : 1.0;
    }

    /**
     * Set to false (-Dforge.flatmc.allowCopyIssues=true) to simulate in copies that the copier says differ from the
     * game, as it did before the copier reported what it cannot copy.
     */
    static volatile boolean declineUnsoundCopies = !Boolean.getBoolean("forge.flatmc.allowCopyIssues");

    /**
     * What a copy of the game is known to get wrong, or null if the copier reported nothing (or declining is turned
     * off). A line that is valued in such a copy is valued in a different game from the real one, so its candidate is
     * left out of the comparison: when that is the heuristic's own play the decision falls back to the heuristics,
     * as it does for a copy that cannot be made at all.
     */
    public static String unsoundCopy(final GameCopier copier) {
        if (!declineUnsoundCopies || copier.getIssues().isEmpty()) {
            return null;
        }
        return String.join(",", new TreeSet<>(copier.getIssues()));
    }

    /**
     * One sample of one candidate.
     *
     * @return the value of the position reached, or null if this candidate cannot be simulated
     */
    private static Long rollout(final Player player, final Candidate cand, final long seed, final Config cfg,
                                final int playoutPlays, final Mode mode) {
        TOTAL_ROLLOUTS.incrementAndGet();
        final Random savedRandom = MyRandom.getRandom();
        try {
            // MyRandom is global state; this is safe because the game thread is waiting for this AI decision.
            MyRandom.setRandom(new Random(seed));

            final GameSimulator sim = GameSimulator.forRollout(player.getGame(), player, mode == Mode.RESPOND || mode == Mode.BLOCKED);
            final Game simGame = sim.getSimulatedGameState();
            final Player simAi = sim.getSimulatedAiPlayer();
            simGame.AI_TIMEOUT = Math.min(simGame.AI_TIMEOUT, ROLLOUT_AI_TIMEOUT_SECONDS);
            // before the hidden cards are re-dealt: after that a different hand or library is intended
            if (SimAudit.ENABLED) {
                SimAudit.recordCopyDifferences(CopyEquivalence.diff(player.getGame(), simGame, sim.getGameCopier()));
            }
            // after the audit has seen the copy, so that it still learns what the gate declines
            final String unsound = unsoundCopy(sim.getGameCopier());
            if (unsound != null) {
                lastRolloutProblem = "copy " + unsound;
                return null;
            }
            HiddenInfoShuffler.shuffle(simGame, sim.getGameCopier(), player, new Random(seed ^ HIDDEN_INFO_SALT));

            final Long value;
            switch (mode) {
                case RESPOND:
                    value = rolloutRespond(sim, simGame, simAi, cand, cfg, playoutPlays);
                    break;
                case END_STEP:
                    value = rolloutEndStep(sim, simGame, simAi, cand, cfg, playoutPlays);
                    break;
                case ATTACK:
                    value = rolloutAttack(sim, simGame, simAi, cand, cfg, playoutPlays);
                    break;
                case BLOCKED:
                    value = rolloutBlocked(sim, simGame, simAi, cand, cfg, playoutPlays);
                    break;
                default:
                    value = rolloutMain(sim, simGame, simAi, cand, cfg, playoutPlays);
                    break;
            }
            return value;
        } catch (final AITimeoutTracker.Expired e) {
            throw e;
        } catch (final RolloutTooSlow e) {
            lastRolloutProblem = "slow";
            return null;
        } catch (final RuntimeException e) {
            reportFailure(e);
            lastRolloutProblem = "error";
            return null;
        } catch (final StackOverflowError | OutOfMemoryError e) {
            // A runaway copy must not kill the real game either (Android has small heaps).
            reportFailure(new RuntimeException(e));
            lastRolloutProblem = "error";
            return null;
        } finally {
            MyRandom.setRandom(savedRandom);
        }
    }

    private static Long rolloutMain(final GameSimulator sim, final Game simGame, final Player simAi, final Candidate cand,
                                    final Config cfg, final int playoutPlays) {
        if (!cand.isHold()) {
            if (!sim.applySpellAbility(cand.sa, false)) {
                lastRolloutProblem = "apply";
                return null;
            }
            resolveWithResponses(simGame, simAi, cfg, 0);
            playOut(simGame, simAi, playoutPlays, cfg);
        }

        final PhaseHandler ph = simGame.getPhaseHandler();
        if (!simGame.isGameOver() && ph.getPhase().isBefore(PhaseType.MAIN2)) {
            // Run the combat of this turn, so that plays before and after it are told apart.
            ph.devAdvanceToPhase(PhaseType.MAIN2,
                    () -> GameSimulator.resolveStack(simGame, simAi.getWeakestOpponent()));
            if (!cand.isHold()) {
                playOut(simGame, simAi, playoutPlays, cfg);
            }
        }
        final Long own = valueAtSecondMain(simGame, simAi, cand, cfg, true);
        if (cfg.opponentLookaheadPercent <= 0 || own == null || own == WIN_VALUE || own == LOSS_VALUE) {
            return own;
        }
        return withOpponentTurn(simGame, simAi, cand, cfg, playoutPlays, own);
    }

    // ------------------------------------------------------------------------------------------------ attacks

    /** Attack sets compared at most (the heuristics' own attack included). */
    static final int MAX_ATTACK_CANDIDATES = 6;

    /**
     * Compares attack sets for the declaration in progress: what the heuristics chose, not attacking, attacking with
     * everything that can, and the heuristic attack with one attacker fewer or more. Each set is played out in a copy
     * of the game (the opponent's heuristic AI blocks) up to the second main phase.
     *
     * @return the verdict; {@link Result#attackers} is the set to attack with when rollouts decided, otherwise null
     */
    public static Result chooseAttack(final Player player, final forge.game.combat.Combat combat, final Config cfg) {
        final long start = System.nanoTime();
        try {
            final List<Candidate> cands = buildAttackCandidates(player, combat);
            if (cands.size() < 2) {
                return Result.keepHeuristic(null, "single-candidate");
            }
            return chooseImpl(player, new ArrayList<>(), new ArrayList<>(), cfg, null, start, Mode.ATTACK, cands);
        } catch (final AITimeoutTracker.Expired e) {
            return new Result(null, false, false, 0, 0, System.nanoTime() - start, "deadline");
        } catch (final RuntimeException e) {
            reportFailure(e);
            return new Result(null, false, false, 0, 0, System.nanoTime() - start, "error");
        } finally {
            rolloutDeadlineNanos.remove();
        }
    }

    private static List<Candidate> buildAttackCandidates(final Player player, final forge.game.combat.Combat combat) {
        final Map<Card, GameEntity> heuristic = new LinkedHashMap<>();
        final Map<GameEntity, Integer> perDefender = new HashMap<>();
        for (final Card c : combat.getAttackers()) {
            final GameEntity d = combat.getDefenderByAttacker(c);
            if (d != null) {
                heuristic.put(c, d);
                perDefender.merge(d, 1, Integer::sum);
            }
        }
        GameEntity main = null;
        int best = 0;
        for (final Map.Entry<GameEntity, Integer> e : perDefender.entrySet()) {
            if (e.getValue() > best) {
                best = e.getValue();
                main = e.getKey();
            }
        }
        if (main == null) {
            main = player.getWeakestOpponent();
        }
        final List<Candidate> cands = new ArrayList<>();
        final Set<String> seen = new HashSet<>();
        addAttackCandidate(cands, seen, heuristic); // index 0: what the heuristics would do
        if (main == null) {
            return cands;
        }
        final List<Card> legal = new ArrayList<>();
        for (final Card c : player.getCreaturesInPlay()) {
            if (forge.game.combat.CombatUtil.canAttack(c, main)
                    // attacking is legal into protection, but the damage is prevented: not worth offering as a candidate
                    && !(main instanceof Player && AiAttackController.isDamageProtected((Player) main, c))) {
                legal.add(c);
            }
        }
        if (legal.isEmpty()) {
            return cands;
        }
        legal.sort((a, b) -> Integer.compare(ComputerUtilCard.evaluateCreature(b), ComputerUtilCard.evaluateCreature(a)));
        addAttackCandidate(cands, seen, new LinkedHashMap<>()); // not attacking
        final Map<Card, GameEntity> everything = new LinkedHashMap<>(heuristic);
        for (final Card c : legal) {
            everything.putIfAbsent(c, main);
        }
        addAttackCandidate(cands, seen, everything);
        // one attacker fewer: the weakest ones first (they are the likeliest to have been sent in for nothing)
        final List<Card> attacking = new ArrayList<>(heuristic.keySet());
        attacking.sort((a, b) -> Integer.compare(ComputerUtilCard.evaluateCreature(a), ComputerUtilCard.evaluateCreature(b)));
        if (attacking.size() >= 2) {
            for (int i = 0; i < attacking.size() && i < 2; i++) {
                final Map<Card, GameEntity> fewer = new LinkedHashMap<>(heuristic);
                fewer.remove(attacking.get(i));
                addAttackCandidate(cands, seen, fewer);
            }
        }
        // one attacker more: the strongest that stayed home
        int added = 0;
        for (final Card c : legal) {
            if (added >= 2) {
                break;
            }
            if (!heuristic.containsKey(c)) {
                final Map<Card, GameEntity> more = new LinkedHashMap<>(heuristic);
                more.put(c, main);
                addAttackCandidate(cands, seen, more);
                added++;
            }
        }
        while (cands.size() > MAX_ATTACK_CANDIDATES) {
            cands.remove(cands.size() - 1);
        }
        return cands;
    }

    private static void addAttackCandidate(final List<Candidate> cands, final Set<String> seen, final Map<Card, GameEntity> set) {
        final List<String> ids = new ArrayList<>();
        for (final Map.Entry<Card, GameEntity> e : set.entrySet()) {
            ids.add(e.getKey().getId() + ">" + e.getValue().getId());
        }
        Collections.sort(ids);
        if (seen.add(String.join(",", ids))) {
            cands.add(new Candidate(set));
        }
    }

    /** One sample of one attack set: declare it in the copy, let the opponent block, play on to the second main phase. */
    private static Long rolloutAttack(final GameSimulator sim, final Game simGame, final Player simAi, final Candidate cand,
                                      final Config cfg, final int playoutPlays) {
        final PhaseHandler ph = simGame.getPhaseHandler();
        final forge.game.combat.Combat simCombat = ph.getCombat();
        if (simCombat == null || !ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)
                || !(simAi.getController() instanceof PlayerControllerAi)) {
            lastRolloutProblem = "no-combat";
            return null;
        }
        final Map<Card, GameEntity> mapped = new LinkedHashMap<>();
        for (final Map.Entry<Card, GameEntity> e : cand.attackers.entrySet()) {
            final Card c = sim.getGameCopier().find(e.getKey());
            final GameEntity d = sim.getGameCopier().find(e.getValue());
            if (c == null || d == null) {
                lastRolloutProblem = "attack-map";
                return null;
            }
            mapped.put(c, d);
        }
        simCombat.clearAttackers();
        ((PlayerControllerAi) simAi.getController()).getAi().setAttackOverride(mapped);
        ph.devDeclareAttackers();
        if (!simGame.isGameOver()) {
            ph.devAdvanceToPhase(PhaseType.MAIN2, () -> GameSimulator.resolveStack(simGame, simAi.getWeakestOpponent()));
            if (!simGame.isGameOver()) {
                playOut(simGame, simAi, playoutPlays, cfg);
            }
        }
        return valueAtSecondMain(simGame, simAi, cand, cfg, true);
    }

    /** What winning during the opponent's turn adds, relative to how the line looked before. */
    private static final int LOOKAHEAD_WIN_BONUS = 1500;
    /**
     * What losing during the opponent's turn costs. Unlike the rest of the lookahead it is not scaled down by
     * {@link Config#opponentLookaheadPercent}: a dead AI has no board to blend with. It stays short of
     * {@link #LOSS_VALUE} because it depends on the cards the opponent was dealt in this sample, so that one bad sample
     * in several does not rule a line out on its own.
     */
    static final int LOOKAHEAD_DEATH_PENALTY = 4000;

    /**
     * Plays the opponent's next turn in the copy (their heuristic AI casts and attacks, the AI blocks) and blends the
     * position at the end of it with the one at the end of the AI's own turn. Candidates share the seed, so the same
     * opponent draw and hand hit every line: only what the line changes shows up in the difference.
     */
    private static Long withOpponentTurn(final Game simGame, final Player simAi, final Candidate cand, final Config cfg,
                                         final int playoutPlays, final long own) {
        final Player simOpp = simAi.getWeakestOpponent();
        if (simOpp == null || simGame.isGameOver()) {
            return own;
        }
        final PhaseHandler ph = simGame.getPhaseHandler();
        if (!ph.devAdvanceThroughTurnEnd(PhaseType.MAIN1, () -> GameSimulator.resolveStack(simGame, simOpp))
                && !simGame.isGameOver()) {
            return own; // not simulatable (reversed turn order): the end-of-turn estimate stands
        }
        long later;
        if (simGame.isGameOver() || !simAi.isInGame()) {
            if (!simAi.hasWon()) {
                return deathOnOpponentTurn(own);
            }
            later = own + LOOKAHEAD_WIN_BONUS;
        } else {
            if (ph.isPlayerTurn(simOpp)) {
                playOut(simGame, simOpp, playoutPlays);
                if (!simGame.isGameOver() && ph.getPhase().isBefore(PhaseType.MAIN2)) {
                    ph.devAdvanceToPhase(PhaseType.MAIN2, () -> GameSimulator.resolveStack(simGame, simAi));
                    playOut(simGame, simOpp, playoutPlays);
                }
            }
            if (simGame.isGameOver() || !simAi.isInGame()) {
                if (!simAi.hasWon()) {
                    return deathOnOpponentTurn(own);
                }
                later = own + LOOKAHEAD_WIN_BONUS;
            } else {
                final Long v = valueAtSecondMain(simGame, simAi, cand, cfg, false);
                later = v == null ? own : v;
            }
        }
        final long blended = own + (later - own) * cfg.opponentLookaheadPercent / 100;
        return Math.max(LOSS_VALUE + 1, Math.min(WIN_VALUE - 1, blended));
    }

    /** The value of a sample in which the AI is dead by the end of the opponent's turn. */
    static long deathOnOpponentTurn(final long own) {
        return Math.max(LOSS_VALUE + 1, own - LOOKAHEAD_DEATH_PENALTY);
    }

    /**
     * The value of the position at the second main phase (or wherever the AI's turn ended up): the board score plus
     * the terms for open mana, the crack-back and the strategic ones. A finished game is a win or a loss.
     */
    private static Long valueAtSecondMain(final Game simGame, final Player simAi, final Candidate cand, final Config cfg,
                                          final boolean holdAndRisk) {
        if (simGame.isGameOver() || !simAi.isInGame()) {
            return simAi.hasWon() ? WIN_VALUE : LOSS_VALUE;
        }
        // At the second main phase the evaluator needs no further game copy for combat.
        final Score score = new GameStateEvaluator().getScoreForGameState(simGame, simAi);
        // Ordinary positions stay strictly between the terminal values, so only a real win equals WIN_VALUE.
        long value = (long) score.value + StrategicEvaluator.adjust(simAi, cfg);
        if (TRACE) {
            final Player o = simAi.getWeakestOpponent();
            System.err.println("\t\t[flatmc value] " + (cand == null ? "?" : cand) + " turn=" + simGame.getPhaseHandler().getTurn() + " "
                    + simGame.getPhaseHandler().getPhase() + " board=" + score.value + " strategic=" + StrategicEvaluator.adjust(simAi, cfg)
                    + " myLife=" + simAi.getLife() + " oppLife=" + (o == null ? "-" : String.valueOf(o.getLife()))
                    + " oppBF=" + (o == null ? "-" : o.getCardsIn(ZoneType.Battlefield).toString()) + " oppHand=" + (o == null ? 0 : o.getCardsIn(ZoneType.Hand).size())
                    + " myHand=" + simAi.getCardsIn(ZoneType.Hand));
        }
        if (holdAndRisk) {
            value += holdUpBonus(simAi, cfg) + riskAdjustment(simAi, cfg);
        }
        if (cand != null && cand.sa != null) {
            value += StrategicEvaluator.selectionBonus(cand.sa, cfg) + TutorPlan.bonus(cand.sa, cfg) + SpecialActions.bonus(cand.sa, cfg)
                    + HandAbilities.bonus(cand.sa, cfg);
        }
        return Math.max(LOSS_VALUE + 1, Math.min(WIN_VALUE - 1, value));
    }

    /**
     * A decision with priority on the opponent's turn (a spell on the stack, or their attack): play the candidate on
     * top of what is there, or pass. With responses the stack then resolves in priority order, the AI's follow-ups (a
     * counterspell found by a cantrip) among them; without, the AI may follow up before the rest resolves. Then the
     * turn is played on to its end step.
     */
    private static Long rolloutRespond(final GameSimulator sim, final Game simGame, final Player simAi,
                                       final Candidate cand, final Config cfg, final int playoutPlays) {
        final Player simOpp = simAi.getWeakestOpponent();
        if (cand.isHold()) {
            resolveAfterPass(simGame, simAi, cfg);
        } else {
            final int below = simGame.getStack().size();
            if (!sim.applySpellAbility(cand.sa, false)) {
                lastRolloutProblem = "apply";
                return null;
            }
            resolveWithResponses(simGame, simAi, cfg, below);
            playOutResponding(simGame, simAi, cfg, Math.min(RESPONSE_FOLLOW_UPS, playoutPlays));
        }
        // Mana and instants still open for the rest of the turn are worth something, but the turn is nearly over.
        final long held = simGame.isGameOver() ? 0 : holdUpBonus(simAi, cfg) / 2;
        if (!simGame.isGameOver()) {
            GameSimulator.resolveStack(simGame, simOpp);
        }
        final PhaseHandler ph = simGame.getPhaseHandler();
        if (!simGame.isGameOver() && ph.getPhase().isBefore(PhaseType.END_OF_TURN)) {
            ph.devAdvanceToPhase(PhaseType.END_OF_TURN, () -> GameSimulator.resolveStack(simGame, simOpp));
        }
        final Long base = valueAtSecondMain(simGame, simAi, cand, cfg, false);
        return base == null || base == WIN_VALUE || base == LOSS_VALUE ? base
                : Math.max(LOSS_VALUE + 1, Math.min(WIN_VALUE - 1, base + held));
    }

    /**
     * The blockers are down: use the trick (or pass), let it resolve, and play the combat out to the second main phase.
     * Passing is the usual line, and the trick has to be better than that, so the AI keeps its mana and its surprise unless
     * the damage and the blocked creature it saves or kills are worth more.
     */
    private static Long rolloutBlocked(final GameSimulator sim, final Game simGame, final Player simAi,
                                       final Candidate cand, final Config cfg, final int playoutPlays) {
        final Player simOpp = simAi.getWeakestOpponent();
        if (!cand.isHold()) {
            final int below = simGame.getStack().size();
            if (!sim.applySpellAbility(cand.sa, false)) {
                lastRolloutProblem = "apply";
                return null;
            }
            resolveWithResponses(simGame, simAi, cfg, below);
        }
        final PhaseHandler ph = simGame.getPhaseHandler();
        if (!simGame.isGameOver()) {
            GameSimulator.resolveStack(simGame, simOpp);
        }
        if (!simGame.isGameOver() && ph.getPhase().isBefore(PhaseType.MAIN2)) {
            ph.devAdvanceToPhase(PhaseType.MAIN2, () -> GameSimulator.resolveStack(simGame, simOpp));
            playOut(simGame, simAi, playoutPlays, cfg);
        }
        return valueAtSecondMain(simGame, simAi, cand, cfg, true);
    }

    /**
     * The tricks worth looking at once the blocks are down: a pump (a combat trick, firebreathing, bloodrush), protection or
     * regeneration, damage or removal to finish the fight. Not judged here whether it is a good idea: the rollouts do that.
     */
    /**
     * A spell that has to be cast in an upkeep or draw step on an empty stack: a "cast only during" phase restriction (its
     * only window) or a card marked MustCastInUpkeep. Everything else waits for the main phase, the attack or the end step.
     */
    public static boolean mustBeCastNow(final Player player, final SpellAbility sa) {
        if (sa.getRestrictions() != null && sa.getRestrictions().getPhases() != null
                && !sa.getRestrictions().getPhases().isEmpty()) {
            return true; // "cast only during your upkeep" and the like: that is its only window
        }
        return sa.getHostCard() != null && (sa.getHostCard().hasSVar("MustCastInUpkeep") || sa.isTrigger());
    }

    /**
     * Whether a spell is better left for later in an upkeep or draw step with nothing on the stack (Ephemerate with nothing to
     * blink in its own upkeep, Kozilek's Command in the draw step, #12930). Deliberately narrow: it only defers a plain spell
     * that has no reason to be cast now. Whatever is lost when the step ends stays castable: floating mana, a card that is
     * only castable then, a tutor that finds its card for the whole turn, an ability that names its phases.
     */
    public static boolean shouldDeferEarlySpell(final Player player, final SpellAbility sa) {
        if (!sa.isSpell() || sa.isCopied() || sa.getApi() == ApiType.Counter) {
            return false;
        }
        final Card host = sa.getHostCard();
        if (host == null || host.hasSVar("MustCastInUpkeep") || sa.isTrigger()) {
            return false;
        }
        final Game game = host.getGame();
        // "cast only during your upkeep and end step": it can wait while a permitted step is still to come this turn
        if (sa.getRestrictions() != null && sa.getRestrictions().getPhases() != null && !sa.getRestrictions().getPhases().isEmpty()) {
            final PhaseType now = game.getPhaseHandler().getPhase();
            if (sa.getRestrictions().getPhases().stream().noneMatch(ph -> ph.isAfter(now))) {
                return false; // this is the last window it has
            }
        }
        if (!player.getManaPool().isEmpty()) {
            return false; // mana from an upkeep effect is gone when the step ends
        }
        // a tutor in the player's own turn: the card is in hand for the draw step and the main phase
        return !(TutorPlan.isLibraryTutor(sa) && game.getPhaseHandler().isPlayerTurn(player));
    }

    public static boolean isCombatTrick(final SpellAbility sa) {
        if (sa == null || sa.isLandAbility() || sa.isManaAbility() || sa.getHostCard() == null || sa.isPwAbility()) {
            return false;
        }
        if (sa.getPayCosts() != null && sa.getPayCosts().hasXInAnyCostPart()) {
            return false;
        }
        if (HandAbilities.isReinforce(sa)) {
            return true; // counters for a discarded card, once the blocks show which creature they win the fight for
        }
        if (SpecialActions.isTurnFaceUp(sa)) {
            return true; // a morph turned up once the blocks are down: the opponent decided without knowing what it is
        }
        if (sa.isNinjutsu()) {
            return true; // swap an unblocked attacker for the ninja: the classic bait, the block cannot be changed any more
        }
        final ApiType api = sa.getApi();
        if (grantsBlockingKeyword(sa) && blockersDeclared(sa)) {
            return false; // flying, reach, shadow... decide who may block: once the blockers are down it changes nothing
        }
        return api == ApiType.Pump || api == ApiType.PumpAll || api == ApiType.Protection || api == ApiType.Regenerate
                || isInteraction(sa) && api != ApiType.Counter;
    }

    private static final Set<String> BLOCKING_KEYWORDS = Set.of("Flying", "Reach", "Shadow", "Horsemanship", "Fear", "Intimidate", "Menace", "Skulk");

    /** A pump that grants a keyword which decides who can block whom (Flying, Reach, Shadow, Fear, Menace...). */
    public static boolean grantsBlockingKeyword(final SpellAbility sa) {
        if (sa == null || (sa.getApi() != ApiType.Pump && sa.getApi() != ApiType.PumpAll) || !sa.hasParam("KW")) {
            return false;
        }
        for (final String kw : sa.getParam("KW").split(" & ")) {
            if (BLOCKING_KEYWORDS.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * An attacker of the AI's own that has not been blocked yet, with an opposing creature that could block it, and a
     * pump that makes it harder to block (Searing Spear Askari's menace, Hooded Kavu's fear): the attack is declared and
     * the blockers are not, which is the last moment for it.
     */
    public static boolean enablesEvasion(final Player player, final SpellAbility sa) {
        return evasionSubject(player, sa, false) != null;
    }

    /**
     * The creatures a keyword ability is for: the host itself ({@code Defined$ Self}), or for an ability with a single
     * target every legal creature of the AI's own (Arnjlot's Ascent: "target creature gains flying").
     */
    private static List<Card> grantSubjects(final Player player, final SpellAbility sa) {
        final List<Card> out = new ArrayList<>();
        if (sa == null || sa.getHostCard() == null || !(sa.isActivatedAbility() || sa.isSpell())) {
            return out;
        }
        if (!sa.usesTargeting()) {
            if ("Self".equals(sa.getParamOrDefault("Defined", "Self")) && sa.isActivatedAbility()
                    && player.equals(sa.getHostCard().getController()) && sa.getHostCard().isInZone(ZoneType.Battlefield)) {
                out.add(sa.getHostCard());
            }
            return out;
        }
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null) {
            return out;
        }
        try {
            sa.setActivatingPlayer(player);
            for (final Card c : forge.game.card.CardUtil.getValidCardsToTarget(ts)) {
                if (player.equals(c.getController()) && c.isCreature()) {
                    out.add(c);
                }
            }
        } catch (final RuntimeException e) {
            out.clear(); // a refinement only
        }
        return out;
    }

    private static boolean grantsNewKeyword(final SpellAbility sa, final Card subject) {
        for (final String kw : sa.getParam("KW").split(" & ")) {
            if (BLOCKING_KEYWORDS.contains(kw) && !subject.hasKeyword(kw)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The attacker that a pump should make harder to block (or null): an attacker of the AI's own that has not been
     * blocked yet, with an opposing creature that could block it, in the declare attackers step, the last moment for it.
     * With {@code strict} the keyword must also take away a block that would kill the attacker or stop it for free
     * (menace against a single possible blocker, fear against a creature that is not black...).
     */
    private static Card evasionSubject(final Player player, final SpellAbility sa, final boolean strict) {
        if (!grantsBlockingKeyword(sa)) {
            return null;
        }
        final PhaseHandler ph = player.getGame().getPhaseHandler();
        final forge.game.combat.Combat combat = ph.getCombat();
        if (combat == null || !ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS) || !ph.isPlayerTurn(player) || !sparesMana(player, sa)) {
            return null;
        }
        final List<String> kws = Arrays.asList(sa.getParam("KW").split(" & "));
        Card best = null;
        for (final Card subject : grantSubjects(player, sa)) {
            if (!combat.isAttacking(subject) || combat.isBlocked(subject) || subject.getNetPower() <= 0
                    || !grantsNewKeyword(sa, subject)) {
                continue;
            }
            final List<Card> blockers = new ArrayList<>();
            for (final Card blk : player.getOpponents().getCreaturesInPlay()) {
                if (forge.game.combat.CombatUtil.canBlock(subject, blk)) {
                    blockers.add(blk);
                }
            }
            if (blockers.isEmpty()) {
                continue;
            }
            if (strict) {
                // who can still block it once it has the keyword: the ability only helps when the bad blockers are gone
                final List<Card> remaining = new ArrayList<>();
                for (final Card blk : blockers) {
                    if (stillBlocksWith(subject, blk, kws)) {
                        remaining.add(blk);
                    }
                }
                if (kws.contains("Menace")) {
                    if (remaining.size() > 1) {
                        continue; // two of them can still block it together
                    }
                    remaining.clear(); // a single creature cannot block it alone
                }
                if (!hasBadBlock(subject, blockers) || hasBadBlock(subject, remaining)) {
                    continue;
                }
            }
            if (best == null || ComputerUtilCard.evaluateCreature(subject) > ComputerUtilCard.evaluateCreature(best)) {
                best = subject;
            }
        }
        return best;
    }

    /**
     * The evasion ability of an attacker that would be blocked badly: the AI's attacker is declared, an opposing creature
     * could block it and kill it (or stop it for free), and the keyword takes that block away. Not a gamble for the
     * rollouts: the attacker is lost or stopped otherwise, and the ability costs little. For an ability that targets, the
     * attacker is aimed at before it is returned. Null when there is no such ability.
     */
    public static SpellAbility sureEvasion(final Player player, final List<SpellAbility> candidates) {
        for (final SpellAbility sa : candidates) {
            final Card subject = evasionSubject(player, sa, true);
            if (subject == null) {
                continue;
            }
            try {
                sa.setActivatingPlayer(player);
                if (sa.usesTargeting() && !applyTarget(sa, subject)) {
                    continue;
                }
                if (ComputerUtilAbility.checkRestrictions(sa, player) && sa.canPlay() && ComputerUtilCost.canPayCost(sa, player, false)) {
                    return sa;
                }
                if (sa.usesTargeting()) {
                    sa.resetTargets();
                }
            } catch (final RuntimeException e) {
                // not payable after all
            }
        }
        return null;
    }

    /**
     * The keyword ability that lets a creature block an attacker it could not (flying for Grizzly Bears against a Wind
     * Drake) when the block kills the attacker or stops it unharmed: the declare attackers step is the last moment, and
     * the mana is spared, so it is not a gamble for the rollouts (whose noise left the block undone now and then).
     */
    public static SpellAbility sureBlock(final Player player, final List<SpellAbility> candidates) {
        for (final SpellAbility sa : candidates) {
            final Card subject = blockerSubject(player, sa);
            if (subject == null) {
                continue;
            }
            try {
                sa.setActivatingPlayer(player);
                if (sa.usesTargeting() && !applyTarget(sa, subject)) {
                    continue;
                }
                if (ComputerUtilAbility.checkRestrictions(sa, player) && sa.canPlay() && ComputerUtilCost.canPayCost(sa, player, false)) {
                    return sa;
                }
                if (sa.usesTargeting()) {
                    sa.resetTargets();
                }
            } catch (final RuntimeException e) {
                // not payable after all
            }
        }
        return null;
    }

    private static boolean hasBadBlock(final Card host, final List<Card> blockers) {
        for (final Card blk : blockers) {
            if (blk.getNetPower() >= host.getNetToughness() || blk.getNetToughness() > host.getNetPower()) {
                return true; // it kills the attacker, or stops it without dying
            }
        }
        return false;
    }

    /** Whether the blocker can still block the attacker once it has all of these keywords (menace is counted by the caller). */
    private static boolean stillBlocksWith(final Card host, final Card blk, final List<String> kws) {
        for (final String kw : kws) {
            final boolean ok = switch (kw) {
                case "Flying", "Reach" -> blk.hasKeyword(Keyword.FLYING) || blk.hasKeyword(Keyword.REACH);
                case "Shadow" -> blk.hasKeyword(Keyword.SHADOW);
                case "Horsemanship" -> blk.hasKeyword(Keyword.HORSEMANSHIP);
                case "Fear" -> blk.isArtifact() || blk.getColor().hasBlack();
                case "Intimidate" -> blk.isArtifact() || blk.sharesColorWith(host);
                case "Skulk" -> blk.getNetPower() <= host.getNetPower();
                default -> true;
            };
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /**
     * A keyword for the creature itself that only matters in a fight (Deathtouch, First Strike, Wither, Trample,
     * Indestructible) or in combat at all (Lifelink, Double Strike, Infect), granted to a creature that is not in it:
     * the rollouts would still pay for it, and the mana is gone. Indestructible also helps a creature that is threatened
     * (a removal spell on the stack), as do Hexproof and Shroud. Keywords that are not listed are never called pointless.
     * Besides a creature's own ability this covers untargeted spells that grant the keywords to the AI's permanents
     * (Heroic Intervention cast after the blocks, with none of them blocking and nothing on the stack).
     */
    public static boolean pointlessKeywordTrick(final Player player, final SpellAbility sa) {
        if (sa != null && (sa.getApi() == ApiType.Regenerate || sa.getApi() == ApiType.Protection) && !sa.usesTargeting()
                && sa.isActivatedAbility() && sa.getHostCard() != null && "Self".equals(sa.getParamOrDefault("Defined", "Self"))) {
            // a shield or protection for the creature itself: only for one that is in a fight or is about to be destroyed
            final Card self = sa.getHostCard();
            final forge.game.combat.Combat cmb = player.getGame().getPhaseHandler().getCombat();
            final boolean inFight = cmb != null && (cmb.isAttacking(self) && cmb.isBlocked(self) || cmb.isBlocking(self));
            try {
                return !inFight && !ComputerUtil.predictThreatenedObjects(player, null, true).contains(self);
            } catch (final RuntimeException e) {
                return false; // a refinement only
            }
        }
        if (sa == null || (sa.getApi() != ApiType.Pump && sa.getApi() != ApiType.PumpAll) || !sa.hasParam("KW")
                || hasTargeting(sa) || sa.getHostCard() == null || sa.isCurse() || grantsBlockingKeyword(sa)
                || sa.hasParam("NumAtt") || sa.hasParam("NumDef")) {
            return false;
        }
        final Card host = sa.getHostCard();
        final boolean selfAbility = sa.getApi() == ApiType.Pump && sa.isActivatedAbility()
                && "Self".equals(sa.getParamOrDefault("Defined", "Self"));
        if (!selfAbility && sa.getSubAbility() != null) {
            return false; // more than a keyword grant (a card drawn, a counter...): the rollouts judge it
        }
        // the permanents that get the keywords: the creature itself, the Defined ones, or every ValidCards permanent
        // (Heroic Intervention: "permanents you control gain hexproof and indestructible")
        final List<Card> subjects = new ArrayList<>();
        try {
            if (selfAbility) {
                subjects.add(host);
            } else if (sa.getApi() == ApiType.Pump) {
                if (!sa.hasParam("Defined") || "Self".equals(sa.getParam("Defined"))) {
                    return false; // a spell for "itself": nothing on the battlefield to judge
                }
                subjects.addAll(AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa));
            } else {
                if (!sa.hasParam("ValidCards")) {
                    return false;
                }
                subjects.addAll(CardLists.getValidCards(player.getGame().getCardsIn(ZoneType.Battlefield),
                        sa.getParam("ValidCards"), player, host, sa));
            }
        } catch (final RuntimeException e) {
            return false; // a refinement only
        }
        if (subjects.isEmpty()) {
            return false;
        }
        for (final Card c : subjects) {
            if (!player.equals(c.getController())) {
                return false; // it reaches the opponent's permanents too: not only a trick of the AI's own
            }
        }
        final forge.game.combat.Combat combat = player.getGame().getPhaseHandler().getCombat();
        boolean inCombat = false;
        boolean fighting = false;
        boolean threatened = false;
        try {
            final List<GameObject> threats = ComputerUtil.predictThreatenedObjects(player, null, true);
            for (final Card c : subjects) {
                inCombat |= combat != null && (combat.isAttacking(c) || combat.isBlocking(c));
                fighting |= combat != null && (combat.isAttacking(c) && combat.isBlocked(c) || combat.isBlocking(c));
                threatened |= threats.contains(c);
            }
        } catch (final RuntimeException e) {
            return false; // a refinement only
        }
        for (final String kw : sa.getParam("KW").split(" & ")) {
            switch (kw) {
                case "Deathtouch", "First Strike", "Wither", "Trample" -> { if (fighting) { return false; } }
                case "Indestructible" -> { if (fighting || threatened) { return false; } }
                case "Hexproof", "Shroud" -> { if (threatened) { return false; } }
                case "Lifelink", "Double Strike", "Infect" -> { if (inCombat) { return false; } }
                default -> { return false; }
            }
        }
        return true;
    }

    /** Past the declare attackers step the blockers are chosen (or done): such a keyword cannot help any more. */
    private static boolean blockersDeclared(final SpellAbility sa) {
        final PhaseHandler ph = sa.getHostCard().getGame().getPhaseHandler();
        return ph.getPhase().isAfter(PhaseType.COMBAT_DECLARE_ATTACKERS);
    }

    /**
     * The opponent attacks with a creature that the AI's one could block if it had the keyword that this ability grants
     * (Crovax the Cursed's flying against a Serra Angel), and the block would be a good one: it kills the attacker or
     * survives it. Offered to the rollouts in the declare attackers step, the last moment it is not too late.
     */
    public static boolean enablesGoodBlock(final Player player, final SpellAbility sa) {
        return blockerSubject(player, sa) != null;
    }

    /**
     * The creature that a keyword ability should give flying, reach, shadow or horsemanship for a block (or null): the
     * opponent attacks with a creature that it could block if it had the keyword, and the block would be a good one (it
     * kills the attacker or survives it). Only in the declare attackers step, the last moment it is not too late.
     */
    private static Card blockerSubject(final Player player, final SpellAbility sa) {
        if (!grantsBlockingKeyword(sa)) {
            return null;
        }
        final PhaseHandler ph = player.getGame().getPhaseHandler();
        final forge.game.combat.Combat combat = ph.getCombat();
        if (combat == null || !ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS) || ph.isPlayerTurn(player) || !sparesMana(player, sa)) {
            return null;
        }
        final List<String> kws = Arrays.asList(sa.getParam("KW").split(" & "));
        Card best = null;
        for (final Card subject : grantSubjects(player, sa)) {
            if (!forge.game.combat.CombatUtil.canBlock(subject)) {
                continue;
            }
            boolean useful = false;
            for (final Card attacker : combat.getAttackersOf(player)) {
                for (final String kw : kws) {
                    final boolean needs = switch (kw) {
                        case "Flying", "Reach" -> attacker.hasKeyword(Keyword.FLYING) && !subject.hasKeyword(Keyword.FLYING) && !subject.hasKeyword(Keyword.REACH);
                        case "Shadow" -> attacker.hasKeyword(Keyword.SHADOW) && !subject.hasKeyword(Keyword.SHADOW);
                        case "Horsemanship" -> attacker.hasKeyword(Keyword.HORSEMANSHIP) && !subject.hasKeyword(Keyword.HORSEMANSHIP);
                        default -> false;
                    };
                    if (needs && (subject.getNetPower() >= attacker.getNetToughness() || subject.getNetToughness() > attacker.getNetPower())) {
                        useful = true;
                    }
                }
            }
            if (useful && (best == null || ComputerUtilCard.evaluateCreature(subject) > ComputerUtilCard.evaluateCreature(best))) {
                best = subject;
            }
        }
        return best;
    }

    /** The creature to aim a keyword ability at, for the block (opponent's attack) or for the attack (the AI's own). */
    static Card keywordGrantTarget(final Player player, final SpellAbility sa) {
        final Card blocker = blockerSubject(player, sa);
        return blocker != null ? blocker : evasionSubject(player, sa, false);
    }

    /**
     * Regenerate for creatures that all have a shield already: the rollouts would keep scoring "protect my creature" and
     * pay again on every priority pass (Mischievous Poltergeist paid its life away for one destruction).
     */
    static boolean shieldAlreadyUp(final SpellAbility sa, final GameObject target) {
        if (sa == null || sa.getApi() != ApiType.Regenerate || sa.getHostCard() == null) {
            return false;
        }
        final List<Card> cards = new ArrayList<>();
        if (target instanceof Card c) {
            cards.add(c);
        } else if (sa.usesTargeting() && sa.getTargets() != null && !sa.getTargets().getTargetCards().isEmpty()) {
            cards.addAll(sa.getTargets().getTargetCards());
        } else if (sa.hasParam("Defined")) {
            cards.addAll(AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("Defined"), sa));
        }
        if (cards.isEmpty()) {
            return false;
        }
        for (final Card c : cards) {
            if (c.getShieldCount() == 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * Removal or a wipe whose only victims are opposing creatures that cannot hurt the AI (Spellskite, anything under
     * Moat): not a candidate, the rollouts only see one creature fewer on the other side and would take the trade.
     */
    static boolean wastedOnHarmless(final Player player, final SpellAbility sa, final GameObject target) {
        if (sa == null || sa.getHostCard() == null || !sa.isSpell() && !sa.isActivatedAbility()) {
            return false;
        }
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts != null) {
            final ApiType api = ts.getApi();
            final boolean removal = api == ApiType.Destroy || api == ApiType.DealDamage
                    || api == ApiType.ChangeZone && ts.getParamOrDefault("Origin", "").contains("Battlefield");
            if (!removal) {
                return false;
            }
            Card victim = target instanceof Card c ? c : null;
            if (victim == null && ts.getTargets() != null && ts.getTargets().getTargetCards().size() == 1) {
                victim = ts.getTargets().getTargetCards().get(0);
            }
            return victim != null && (ComputerUtilCard.isHarmlessCreature(player, victim) || damageFallsShort(player, ts, victim));
        }
        for (SpellAbility a = sa; a != null; a = a.getSubAbility()) {
            final ApiType api = a.getApi();
            if (api != ApiType.DestroyAll && api != ApiType.DamageAll || !a.hasParam("ValidCards") || a.usesTargeting()) {
                continue;
            }
            boolean any = false;
            for (final Player opp : player.getOpponents()) {
                for (final Card c : CardLists.getValidCards(opp.getCardsIn(ZoneType.Battlefield),
                        a.getParam("ValidCards"), sa.getHostCard().getController(), sa.getHostCard(), a)) {
                    if (!ComputerUtilCard.isHarmlessCreature(player, c)) {
                        return false;
                    }
                    any = true;
                }
            }
            return any;
        }
        return false;
    }

    /**
     * Damage that does not kill the creature it is aimed at (Seal of Fire's 2 at Shalai, Voice of Plenty), with no other
     * effect and no fight to finish: the card is spent for a creature that is still there afterwards, and the rollouts
     * only see it as "one more of my permanents gone", which is no worse than keeping it for a later, better target.
     */
    static boolean damageFallsShort(final Player player, final SpellAbility ts, final Card victim) {
        if (ts == null || ts.getApi() != ApiType.DealDamage || ts.getSubAbility() != null || !victim.isCreature()
                || ts.getHostCard() == null) {
            return false;
        }
        try {
            final forge.game.combat.Combat combat = player.getGame().getPhaseHandler().getCombat();
            if (combat != null && (combat.isAttacking(victim) || combat.isBlocking(victim))) {
                return false; // it can still die in the fight with a little help
            }
            final int dmg = forge.game.ability.AbilityUtils.calculateAmount(ts.getHostCard(), ts.getParamOrDefault("NumDmg", "0"), ts);
            return dmg > 0 && ComputerUtilCombat.getEnoughDamageToKill(victim, dmg, ts.getHostCard(), false, false) > dmg;
        } catch (final RuntimeException e) {
            return false; // a refinement only
        }
    }

    /** The AI's permanents that the opponent's spell or ability on top of the stack is aimed at. */
    static List<Card> threatened(final Player player) {
        final List<Card> out = new ArrayList<>();
        final MagicStack stack = player.getGame().getStack();
        if (stack.isEmpty()) {
            return out;
        }
        final SpellAbility top = stack.peekAbility();
        if (top == null || top.getActivatingPlayer() == null || !top.getActivatingPlayer().isOpponentOf(player)
                || top.getTargets() == null) {
            return out;
        }
        for (final Card c : top.getTargets().getTargetCards()) {
            if (player.equals(c.getController())) {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * An activated ability that answers what is on the stack: regeneration, protection or a toughness boost for the
     * creature that the opponent's removal or burn is aimed at (the stack is non-empty, the opponent's, and names the
     * creature). The rollouts play the stack out and decide whether the card or the mana was worth it; this only makes
     * the answer a candidate, which the heuristics do not always do for abilities that are not spells.
     */
    public static boolean isSavingPlay(final Player player, final SpellAbility sa) {
        if (sa == null || player.getGame().getStack().isEmpty()) {
            return false;
        }
        final Card host = sa == null ? null : sa.getHostCard();
        if (host == null || !sa.isActivatedAbility() || sa.isSpell() || sa.isManaAbility() || sa.isPwAbility()
                || !host.isInZone(ZoneType.Battlefield) || (sa.getPayCosts() != null && sa.getPayCosts().hasXInAnyCostPart())) {
            return false;
        }
        final List<Card> threatened = threatened(player);
        if (threatened.isEmpty()) {
            return false;
        }
        final SpellAbility top = player.getGame().getStack().peekAbility();
        final ApiType threat = top.getApi();
        final boolean kills = threat == ApiType.Destroy || threat == ApiType.DealDamage || threat == ApiType.Fight
                || threat == ApiType.DamageAll || threat == ApiType.DestroyAll;
        final ApiType api = sa.getApi();
        boolean answers;
        if (api == ApiType.Regenerate) {
            answers = kills;
        } else if (api == ApiType.Protection) {
            answers = true;
        } else if (api == ApiType.Pump) {
            final String kw = sa.getParamOrDefault("KW", "");
            answers = kw.contains("Indestructible") && kills || kw.contains("Hexproof") || kw.contains("Shroud")
                    || kw.contains("Protection");
            if (!answers && threat == ApiType.DealDamage) {
                try {
                    answers = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("NumDef", "0"), sa) > 0;
                } catch (final RuntimeException e) {
                    answers = false;
                }
            }
        } else {
            answers = false;
        }
        if (!answers) {
            return false;
        }
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts != null) {
            return true; // aimed by savingTarget
        }
        if (hasTargeting(sa)) {
            return false;
        }
        return threatened.contains(host); // untargeted: it is for the permanent itself
    }

    /** The threatened creature that a targeted answer is for (the most valuable one it can legally target), or null. */
    public static GameObject savingTarget(final Player player, final SpellAbility sa) {
        final SpellAbility ts = singleTargetingAbility(sa);
        if (ts == null || ts.getTargetRestrictions() == null || ts.getTargetRestrictions().getMaxTargets(sa.getHostCard(), ts) != 1) {
            return null;
        }
        sa.setActivatingPlayer(player);
        final List<Card> threatened = threatened(player);
        GameEntity best = null;
        int bestRank = Integer.MIN_VALUE;
        for (final GameEntity e : ts.getTargetRestrictions().getAllCandidates(ts)) {
            if (e instanceof Card && threatened.contains(e) && targetRank(player, e) > bestRank) {
                bestRank = targetRank(player, e);
                best = e;
            }
        }
        return best != null && applyTarget(sa, best) ? best : null;
    }

    /**
     * A pump spell once the blocks are down that cannot change the fight: every creature of the AI's in the combat
     * survives it and every creature of the opponent's that fights one of them dies, with no help. The trick would only
     * spend a card (and the mana, and the surprise) on a fight that is won. An attacker that is not blocked is a use for
     * it (damage), and so is any creature that would die or any opposing one that would live.
     */
    public static boolean needlessTrick(final Player ai, final SpellAbility sa) {
        if (sa == null || !sa.isSpell() || sa.getApi() != ApiType.Pump || sa.getHostCard() == null
                || sa.getParamOrDefault("NumAtt", "").startsWith("-") || sa.getParamOrDefault("NumDef", "").startsWith("-")) {
            return false;
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final forge.game.combat.Combat combat = ph.getCombat();
        if (combat == null || !ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            return false;
        }
        boolean mine = false;
        try {
            for (final Card attacker : combat.getAttackers()) {
                if (ai.equals(attacker.getController())) {
                    mine = true;
                    if (!combat.isBlocked(attacker) || ComputerUtilCombat.combatantWouldBeDestroyed(ai, attacker, combat)) {
                        return false;
                    }
                    for (final Card blocker : combat.getBlockers(attacker)) {
                        if (!ComputerUtilCombat.combatantWouldBeDestroyed(ai, blocker, combat)) {
                            return false;
                        }
                    }
                }
            }
            for (final Card blocker : combat.getAllBlockers()) {
                if (ai.equals(blocker.getController())) {
                    mine = true;
                    if (ComputerUtilCombat.combatantWouldBeDestroyed(ai, blocker, combat)) {
                        return false;
                    }
                    for (final Card attacker : combat.getAttackersBlockedBy(blocker)) {
                        if (!ComputerUtilCombat.combatantWouldBeDestroyed(ai, attacker, combat)) {
                            return false;
                        }
                    }
                }
            }
        } catch (final RuntimeException e) {
            return false; // a refinement only
        }
        return mine;
    }

    /**
     * Whether the AI has priority on the opponent's turn after the blockers were declared, with an empty stack: the moment
     * to pump the creature it blocked with (or to save it), when the opponent can no longer change the attack.
     */
    static boolean defendingWindow(final Player player, final Mode mode) {
        final PhaseHandler ph = player.getGame().getPhaseHandler();
        return mode == Mode.RESPOND && player.getGame().getStack().isEmpty() && ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS)
                && !ph.isPlayerTurn(player) && ph.getCombat() != null;
    }

    /**
     * The creature of the AI's that a trick is for once the blocks are down. On the AI's own turn the attacker that was
     * blocked (the one the trick can save or let win), else one that is not blocked (extra damage). On the opponent's
     * turn the creature that blocks (a pump that wins the fight, protection that saves it), the one in the biggest
     * fight first. Null when no such creature is a legal target.
     */
    public static GameObject combatTarget(final Player player, final SpellAbility sa) {
        final forge.game.combat.Combat combat = player.getGame().getPhaseHandler().getCombat();
        final SpellAbility ts = singleTargetingAbility(sa);
        if (combat == null || ts == null || ts.getTargetRestrictions() == null
                || ts.getTargetRestrictions().getMinTargets(sa.getHostCard(), ts) > 1) {
            return null; // "up to two" is aimed at the one creature that matters; one that needs two is left to the heuristics
        }
        final boolean defending = !player.getGame().getPhaseHandler().isPlayerTurn(player);
        sa.setActivatingPlayer(player);
        GameEntity best = null;
        int bestRank = Integer.MIN_VALUE;
        for (final GameEntity e : ts.getTargetRestrictions().getAllCandidates(ts)) {
            if (!(e instanceof Card) || !player.equals(((Card) e).getController())) {
                continue;
            }
            final Card c = (Card) e;
            final int rank;
            if (defending) {
                if (!combat.isBlocking(c)) {
                    continue;
                }
                rank = 100000 + targetRank(player, e);
            } else {
                if (!combat.isAttacking(c)) {
                    continue;
                }
                final boolean blocked = combat.isBlocked(c) || !combat.getBlockers(c).isEmpty();
                rank = (blocked ? 100000 : 0) + targetRank(player, e);
            }
            if (rank > bestRank) {
                bestRank = rank;
                best = e;
            }
        }
        if (best != null && !fightChanges(sa, (Card) best, combat)) {
            return null; // the pump changes nothing: the creature wins (or dies) anyway, and the trick is worth more later
        }
        return best != null && applyTarget(sa, best) ? best : null;
    }

    /**
     * A trick with "up to N target creatures" (a team pump, protection for two creatures) aimed at the AI's creatures
     * that are in the fight, the ones in the biggest fights first. The targets are left on the play. False when the
     * trick has one target, is divided, or has fewer than two of the AI's creatures in the fight (then see
     * {@link #combatTarget}, which is also where the check that the pump changes the fight is made).
     */
    public static boolean multiCombatTargets(final Player player, final SpellAbility sa) {
        final forge.game.combat.Combat combat = player.getGame().getPhaseHandler().getCombat();
        final SpellAbility ts = singleTargetingAbility(sa);
        if (combat == null || ts == null || ts.getTargetRestrictions() == null || ts.isDividedAsYouChoose()) {
            return false;
        }
        final TargetRestrictions tr = ts.getTargetRestrictions();
        final int max = tr.getMaxTargets(sa.getHostCard(), ts);
        if (max <= 1) {
            return false;
        }
        final boolean defending = !player.getGame().getPhaseHandler().isPlayerTurn(player);
        sa.setActivatingPlayer(player);
        final List<Card> fighters = new ArrayList<>();
        final Map<Card, Integer> rank = new java.util.HashMap<>();
        for (final GameEntity e : tr.getAllCandidates(ts)) {
            if (!(e instanceof Card) || !player.equals(((Card) e).getController())) {
                continue;
            }
            final Card c = (Card) e;
            if (defending ? !combat.isBlocking(c) : !combat.isAttacking(c)) {
                continue;
            }
            final boolean fighting = defending || combat.isBlocked(c) || !combat.getBlockers(c).isEmpty();
            rank.put(c, (fighting ? 100000 : 0) + targetRank(player, c));
            fighters.add(c);
        }
        if (fighters.size() < Math.max(2, tr.getMinTargets(sa.getHostCard(), ts))) {
            return false; // one creature in the fight: combatTarget aims at it, with its check that the pump changes anything
        }
        fighters.sort((a, b) -> rank.get(b) - rank.get(a));
        ts.resetTargets();
        for (final Card c : fighters) {
            if (ts.getTargets().size() >= max) {
                break;
            }
            if (ts.canTarget(c)) {
                ts.getTargets().add(c);
            }
        }
        if (ts.getTargets().isEmpty() || !ts.isTargetNumberValid()) {
            ts.resetTargets();
            return false;
        }
        return true;
    }

    /**
     * Whether a pump can change the result of the fight of one creature against one other: the creature that would win
     * without it wins with it, and the one that would lose and still loses is not a reason to spend the card either.
     * Unknown (several opponents in the fight, keywords such as first strike or deathtouch, an amount that is not a
     * number, a pump that is not a +N/+N) is "yes": the rollouts decide.
     */
    /**
     * A pump that cannot change the fight it is for (an untargeted one, such as firebreathing, is for its own creature).
     * Used to drop it from the candidates once the blocks are down: the mana and the surprise are worth more later.
     */
    public static boolean pointlessPump(final Player player, final SpellAbility sa) {
        final forge.game.combat.Combat combat = player.getGame().getPhaseHandler().getCombat();
        if (combat == null || sa.getApi() != ApiType.Pump || hasTargeting(sa) || !sa.isActivatedAbility()
                || sa.getHostCard() == null) {
            return false;
        }
        final Card host = sa.getHostCard();
        return (combat.isAttacking(host) || combat.isBlocking(host)) && !fightChanges(sa, host, combat);
    }

    private static boolean fightChanges(final SpellAbility sa, final Card mine, final forge.game.combat.Combat combat) {
        try {
            SpellAbility ts = singleTargetingAbility(sa);
            if (ts == null && !hasTargeting(sa)) {
                ts = sa; // firebreathing and the like: the creature itself
            }
            if (ts == null || ts.getApi() != ApiType.Pump || ts.hasParam("KW")) {
                return true;
            }
            final java.util.List<Card> others = new ArrayList<>();
            if (combat.isAttacking(mine)) {
                others.addAll(combat.getBlockers(mine));
            } else if (combat.isBlocking(mine)) {
                others.addAll(combat.getAttackersBlockedBy(mine));
            }
            if (others.size() != 1) {
                return true;
            }
            final Card other = others.get(0);
            if (mine.hasDoubleStrike() || mine.hasFirstStrike() || other.hasDoubleStrike() || other.hasFirstStrike()
                    || mine.hasKeyword(Keyword.DEATHTOUCH) || other.hasKeyword(Keyword.DEATHTOUCH) || mine.hasKeyword(Keyword.TRAMPLE)) {
                return true;
            }
            // as many times as the open mana pays for an ability that can be repeated (firebreathing), once otherwise
            int times = 1;
            if (sa.isActivatedAbility() && sa.getPayCosts() != null && !sa.getPayCosts().hasTapCost()
                    && sa.getPayCosts().getTotalMana() != null && sa.getPayCosts().getTotalMana().getCMC() > 0) {
                times = Math.max(1, ComputerUtilMana.getAvailableManaEstimate(sa.getHostCard().getController())
                        / sa.getPayCosts().getTotalMana().getCMC());
            }
            final int att = times * AbilityUtils.calculateAmount(sa.getHostCard(), ts.getParamOrDefault("NumAtt", "0"), ts);
            final int def = times * AbilityUtils.calculateAmount(sa.getHostCard(), ts.getParamOrDefault("NumDef", "0"), ts);
            // under Doran, the Siege Tower the damage is the toughness: +P does nothing and +T is the damage
            final boolean byToughness = mine.toughnessAssignsDamage();
            final int myAtt = byToughness ? def : att;
            final int myDef = def;
            final boolean diesNow = other.getNetCombatDamage() >= mine.getNetToughness();
            final boolean killsNow = mine.getNetCombatDamage() >= other.getNetToughness();
            final boolean diesThen = other.getNetCombatDamage() >= mine.getNetToughness() + myDef;
            final boolean killsThen = mine.getNetCombatDamage() + myAtt >= other.getNetToughness();
            return diesNow != diesThen || killsNow != killsThen;
        } catch (final RuntimeException e) {
            return true;
        }
    }

    /**
     * The opponent's end step: act now or pass, then play on into the AI's own next turn (untap, draw, main phase
     * with what it has, combat) and score at its second main phase. This is what makes drawing a card at the end of
     * the opponent's turn worth more than the same mana wasted, while a play that taps mana the AI needed on its own
     * turn shows up as a worse turn.
     */
    private static Long rolloutEndStep(final GameSimulator sim, final Game simGame, final Player simAi,
                                       final Candidate cand, final Config cfg, final int playoutPlays) {
        final Player simOpp = simAi.getWeakestOpponent();
        if (!cand.isHold()) {
            if (!sim.applySpellAbility(cand.sa, false)) {
                lastRolloutProblem = "apply";
                return null;
            }
            resolveWithResponses(simGame, simAi, cfg, 0);
        }
        final PhaseHandler ph = simGame.getPhaseHandler();
        if (!simGame.isGameOver()
                && !ph.devAdvanceThroughTurnEnd(PhaseType.MAIN1, () -> GameSimulator.resolveStack(simGame, simOpp))
                && !simGame.isGameOver()) {
            lastRolloutProblem = "advance";
            return null;
        }
        if (!simGame.isGameOver() && ph.isPlayerTurn(simAi)) {
            playOut(simGame, simAi, playoutPlays, cfg);
            if (!simGame.isGameOver() && ph.getPhase().isBefore(PhaseType.MAIN2)) {
                ph.devAdvanceToPhase(PhaseType.MAIN2, () -> GameSimulator.resolveStack(simGame, simOpp));
                playOut(simGame, simAi, playoutPlays, cfg);
            }
        }
        return valueAtSecondMain(simGame, simAi, cand, cfg, true);
    }

    /** Without responses: the AI's follow-up plays after its response, the opponent's spell still on the stack. */
    private static final int RESPONSE_FOLLOW_UPS = 3;

    private static void playOutResponding(final Game simGame, final Player simAi, final Config cfg, final int maxPlays) {
        if (!(simAi.getController() instanceof PlayerControllerAi)) {
            return;
        }
        final PlayerControllerAi pc = (PlayerControllerAi) simAi.getController();
        for (int i = 0; i < maxPlays && !simGame.isGameOver() && !simGame.getStack().isEmpty(); i++) {
            AITimeoutTracker.check();
            checkRolloutDeadline();
            final List<SpellAbility> next = pc.chooseSpellAbilityToPlay();
            if (next == null || next.isEmpty()) {
                return;
            }
            final int below = simGame.getStack().size();
            pc.playChosenSpellAbility(next.get(0));
            // the follow-up and any answers to it resolve; what was there before stays
            resolveWithResponses(simGame, simAi, cfg, below);
        }
    }

    /** The most answers players may add while one play resolves, so an exchange cannot run on forever. */
    private static final int MAX_RESPONSES = 8;
    /** The same for mana abilities, which add nothing to the stack: they have their own count. */
    private static final int MAX_MANA_ACTIVATIONS = 8;

    /**
     * Resolves what {@code simAi} has just put on the stack. Before each spell, activated ability or triggered ability
     * resolves, the players get priority, so they can answer the AI's plays and each other's answers. Every response
     * and every resolution starts a new round: having passed before does not keep a player from answering what is on
     * top now. That goes for what was on the stack before the AI's play too, so with responses the whole stack resolves
     * here. Without them it stops at {@code floor} objects, leaving those for the AI's follow-ups.
     */
    static void resolveWithResponses(final Game simGame, final Player simAi, final Config cfg, final int floor) {
        resolveInPriorityOrder(simGame, simAi, null, cfg, cfg.opponentResponses ? 0 : floor);
    }

    /**
     * As {@link #resolveWithResponses} when {@code simAi} passes instead of playing: the others are asked about what is
     * on the stack, the AI not until one of them responds or something resolves. Does nothing without responses.
     */
    static void resolveAfterPass(final Game simGame, final Player simAi, final Config cfg) {
        if (cfg.opponentResponses) {
            resolveInPriorityOrder(simGame, simAi, simAi, cfg, 0);
        }
    }

    /** The loop behind both: {@code simAi} gets priority first; {@code passed}, if not null, has already passed. */
    private static void resolveInPriorityOrder(final Game simGame, final Player simAi, Player passed, final Config cfg,
                                               final int floor) {
        int responses = 0;
        int manaActivations = 0;
        GameSimulator.TopResolver resolver = null;
        Player first = simAi;
        putTriggersOnStack(simGame);
        while (!simGame.isGameOver() && simGame.getStack().size() > floor) {
            AITimeoutTracker.check();
            final int size = simGame.getStack().size();
            final Player actor = cfg.opponentResponses && responses < MAX_RESPONSES
                    ? offerPriority(simGame, first, passed, manaActivations < MAX_MANA_ACTIVATIONS) : null;
            passed = null; // an action or a resolution comes next: everybody gets to act again
            if (actor != null) {
                // whoever just acted keeps priority, which the controller of the top object does not tell
                first = actor;
                putTriggersOnStack(simGame);
                if (simGame.getStack().size() > size) {
                    responses++;
                } else {
                    manaActivations++;
                }
                continue; // a new round of priority
            }
            if (resolver == null) {
                resolver = new GameSimulator.TopResolver(simGame, simAi.getWeakestOpponent());
            }
            resolver.resolveTop();
            first = simGame.getPhaseHandler().getPlayerTurn(); // after a resolution the active player gets priority
        }
    }

    /** Cast triggers go on the stack before anybody gets priority. */
    private static void putTriggersOnStack(final Game simGame) {
        simGame.getAction().checkStateEffects(false);
        simGame.getStack().addAllTriggeredAbilitiesToStack();
    }

    /**
     * Offers every player priority, in turn order starting with {@code first}, to respond to what is on the stack,
     * whoever controls the top of it. {@code passed}, if not null, has already passed and is skipped. A mana ability
     * does not use the stack but is an action all the same; without {@code manaAllowed} it counts as a pass.
     * Hidden cards are the ones dealt in this sample, so the AI learns nothing about the real ones.
     *
     * @return the first of them who acts; null when all of them pass
     */
    private static Player offerPriority(final Game simGame, final Player first, final Player passed,
                                        final boolean manaAllowed) {
        for (final Player p : simGame.getPlayersInTurnOrder(first)) {
            // an empty hand is no reason to skip: abilities can be activated from the battlefield and other zones
            if (p == passed || !p.isInGame() || !(p.getController() instanceof PlayerControllerAi)) {
                continue;
            }
            AITimeoutTracker.check();
            checkRolloutDeadline();
            final PlayerControllerAi pc = (PlayerControllerAi) p.getController();
            final List<SpellAbility> answer = pc.chooseSpellAbilityToPlay();
            if (answer == null || answer.isEmpty() || answer.get(0).isLandAbility()) {
                continue;
            }
            final SpellAbility sa = answer.get(0);
            if (sa.isManaAbility()) {
                // it resolves at once, so only the play itself can tell whether it happened
                if (manaAllowed && pc.playWithRollback(sa, null)) {
                    return p;
                }
                continue;
            }
            final int before = simGame.getStack().size();
            pc.playChosenSpellAbility(sa);
            if (simGame.getStack().size() > before) {
                return p;
            }
        }
        return null;
    }

    /** As {@link #playOut(Game, Player, int)} for the AI's own plays, which the opponent may answer. */
    private static void playOut(final Game simGame, final Player simAi, final int maxPlays, final Config cfg) {
        if (!(simAi.getController() instanceof PlayerControllerAi)) {
            return;
        }
        final PlayerControllerAi pc = (PlayerControllerAi) simAi.getController();
        for (int i = 0; i < maxPlays && !simGame.isGameOver(); i++) {
            AITimeoutTracker.check();
            checkRolloutDeadline();
            final List<SpellAbility> next = pc.chooseSpellAbilityToPlay();
            if (next == null || next.isEmpty()) {
                return;
            }
            final int below = simGame.getStack().size();
            pc.playChosenSpellAbility(next.get(0));
            resolveWithResponses(simGame, simAi, cfg, below);
        }
    }

    /** Lets the heuristic AI keep playing in the copied game, like it would for real. */
    private static void playOut(final Game simGame, final Player simAi, final int maxPlays) {
        if (!(simAi.getController() instanceof PlayerControllerAi)) {
            return;
        }
        final PlayerControllerAi pc = (PlayerControllerAi) simAi.getController();
        for (int i = 0; i < maxPlays && !simGame.isGameOver(); i++) {
            AITimeoutTracker.check();
            checkRolloutDeadline();
            final List<SpellAbility> next = pc.chooseSpellAbilityToPlay();
            if (next == null || next.isEmpty()) {
                return;
            }
            pc.playChosenSpellAbility(next.get(0));
            GameSimulator.resolveStack(simGame, simAi.getWeakestOpponent());
        }
    }

    /** What a held-up instant-speed card is for. Decides how much it is worth to keep the mana open for it. */
    enum HoldKind { COUNTER, REMOVAL, TRICK, FLASH_ETB_INTERACTION, FLASH_CREATURE, OTHER }

    /** Per mana value, in evaluator points. Removal and tricks only matter when there is something to use them on. */
    private static final int HOLD_REMOVAL_PER_CMC = 16;
    private static final int HOLD_TRICK_PER_CMC = 10;
    private static final int HOLD_FLASH_CREATURE_PER_CMC = 12;
    /** A relevant flash ETB can prevent an opposing stack action, so holding it can be better than deploying the body. */
    private static final int HOLD_FLASH_ETB_INTERACTION_PER_CMC = 100;
    private static final int HOLD_FLASH_ETB_INTERACTION_CAP = 300;
    private static final int HOLD_OTHER_PER_CMC = 7;

    private static final int ETB_STACK_SPELL = 1;
    private static final int ETB_STACK_ABILITY = 2;

    /**
     * Classifies an instant-speed card by looking at its abilities, not its name, so that it works for any card of any
     * deck: counterspells, removal (destroy, damage, fight, edict, bounce or exile from the battlefield, shrink),
     * tricks (pump, protection), flash creatures, and everything else (draw spells, utility).
     */
    static HoldKind holdKind(final Card c) {
        boolean removal = false;
        boolean trick = false;
        for (final SpellAbility sa : c.getSpellAbilities()) {
            final ApiType api = sa.getApi();
            if (api == null) {
                continue;
            }
            switch (api) {
                case Counter:
                    return HoldKind.COUNTER;
                case Destroy:
                case DestroyAll:
                case DealDamage:
                case DamageAll:
                case Fight:
                case Sacrifice:
                case SacrificeAll:
                    removal = true;
                    break;
                case ChangeZone:
                case ChangeZoneAll:
                    if (sa.getParamOrDefault("Origin", "").contains("Battlefield")) {
                        removal = true; // bounce or exile
                    }
                    break;
                case Pump:
                case PumpAll:
                    if (sa.getParamOrDefault("NumAtt", "").startsWith("-")
                            || sa.getParamOrDefault("NumDef", "").startsWith("-")) {
                        removal = true; // a shrink effect kills like removal does
                    } else {
                        trick = true;
                    }
                    break;
                case Protection:
                case ProtectionAll:
                    trick = true;
                    break;
                default:
                    break;
            }
        }
        if (removal) {
            return HoldKind.REMOVAL;
        }
        if (trick) {
            return HoldKind.TRICK;
        }
        if (c.isCreature() && c.hasKeyword(Keyword.FLASH) && etbStackInteractionTargets(c) != 0) {
            return HoldKind.FLASH_ETB_INTERACTION;
        }
        return c.isCreature() ? HoldKind.FLASH_CREATURE : HoldKind.OTHER;
    }

    /**
     * The stack object types that this creature can interact with when its ETB trigger resolves.
     * The effect is read from the actual trigger script, not the card name, so new cards inherit the behaviour.
     */
    private static int etbStackInteractionTargets(final Card card) {
        int targets = 0;
        for (final Trigger trigger : card.getTriggers()) {
            if (trigger.getMode() != TriggerType.ChangesZone
                    || !ZoneType.Battlefield.toString().equals(trigger.getParam("Destination"))
                    || trigger.hasParam("ValidCard") && !trigger.getParam("ValidCard").contains("Self")) {
                continue;
            }
            final SpellAbility ability = trigger.ensureAbility();
            if (ability != null) {
                targets |= stackInteractionTargets(ability, card);
            }
        }
        return targets;
    }

    private static int stackInteractionTargets(final SpellAbility ability, final Card host) {
        int targets = 0;
        for (SpellAbility current = ability; current != null; current = current.getSubAbility()) {
            final ApiType api = current.getApi();
            if (api == ApiType.Counter) {
                targets |= stackTargetsForCounter(current.getParamOrDefault("TargetType", "Spell"));
            } else if (api == ApiType.ChangeZone || api == ApiType.ChangeZoneAll) {
                if (targetsStackObject(current.getParamOrDefault("Origin", ""))
                        || targetsStackObject(current.getParamOrDefault("TgtZone", ""))
                        || current.getParamOrDefault("ValidTgts", "").contains("inZoneStack")) {
                    targets |= ETB_STACK_SPELL;
                }
            } else if (api == ApiType.Charm && current.hasParam("Choices")) {
                // Modal ETBs (for example Ertai Resurrected) keep the selected effects in card SVars.
                for (final String choice : current.getParam("Choices").split(",")) {
                    final String script = host.getSVar(choice.trim());
                    if (script == null) {
                        continue;
                    }
                    final String effect = script.trim();
                    if (effect.startsWith("DB$ Counter")) {
                        targets |= stackTargetsForCounter(scriptParam(script, "TargetType$"));
                    } else if (effect.startsWith("DB$ ChangeZone")
                            && (targetsStackObject(scriptParam(script, "Origin$"))
                            || targetsStackObject(scriptParam(script, "TgtZone$"))
                            || scriptParam(script, "ValidTgts$").contains("inZoneStack"))) {
                        targets |= ETB_STACK_SPELL;
                    }
                }
            }
        }
        return targets;
    }

    private static int stackTargetsForCounter(final String targetTypes) {
        if (targetTypes == null || targetTypes.trim().isEmpty()) {
            return ETB_STACK_SPELL;
        }
        int targets = 0;
        for (final String targetType : targetTypes.split(",")) {
            final String type = targetType.trim();
            if (type.startsWith("Spell")) {
                targets |= ETB_STACK_SPELL;
            } else if ("Activated".equals(type) || "Triggered".equals(type)) {
                targets |= ETB_STACK_ABILITY;
            }
        }
        return targets;
    }

    private static boolean targetsStackObject(final String zones) {
        return zones.contains("Stack");
    }

    /** Reads one pipe-delimited key from a card SVar effect script. */
    private static String scriptParam(final String script, final String key) {
        for (final String part : script.split("\\|")) {
            final String value = part.trim();
            if (value.startsWith(key)) {
                return value.substring(key.length()).trim();
            }
        }
        return "";
    }

    /** Whether the opponent controls a non-mana activated or triggered ability Tidebinder-style ETBs can target. */
    private static boolean hasOpponentAbilityTarget(final Player opponent) {
        if (opponent == null) {
            return false;
        }
        for (final Card permanent : opponent.getCardsIn(ZoneType.Battlefield)) {
            for (final SpellAbility ability : permanent.getSpellAbilities()) {
                if (ability.isActivatedAbility() && !ability.isManaAbility()) {
                    return true;
                }
            }
            for (final Trigger trigger : permanent.getTriggers()) {
                if (trigger.getMode() == TriggerType.TapsForMana || trigger.getMode() == TriggerType.ManaAdded) {
                    continue;
                }
                final SpellAbility ability = trigger.ensureAbility();
                if (ability != null && !ability.isManaAbility()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Worth of keeping mana open for one card in hand, 0 if it is of no use right now. With {@code categories} off this
     * is the original valuation (mana value only, counterspells a little higher).
     */
    private static int heldCardValue(final Card c, final Player simAi, final Player opponent, final int opponentCards,
                                     final boolean categories) {
        final int cmc = Math.max(1, c.getCMC());
        if (!categories) {
            final boolean counter = isCounterspell(c);
            if (counter && opponentCards == 0) {
                return 0; // nothing to counter, and nothing will be cast into it
            }
            final int value = (counter ? HOLD_COUNTER_VALUE_PER_CMC : HOLD_VALUE_PER_CMC) * cmc;
            return opponentCards == 0 ? value / 2 : value; // can still be used on what is already on the table
        }
        final boolean opponentHasCreatures = opponent != null && !opponent.getCreaturesInPlay().isEmpty();
        final boolean aiHasCreatures = !simAi.getCreaturesInPlay().isEmpty();
        switch (holdKind(c)) {
            case COUNTER:
                // nothing to counter when the opponent has no cards, and nothing will be cast into the open mana
                return opponentCards == 0 ? 0 : HOLD_COUNTER_VALUE_PER_CMC * cmc;
            case REMOVAL:
                // damage and exile also work on the face or the table later, so it is never worth nothing
                return HOLD_REMOVAL_PER_CMC * cmc / (opponentHasCreatures ? 1 : 2);
            case TRICK:
                return aiHasCreatures ? HOLD_TRICK_PER_CMC * cmc : HOLD_TRICK_PER_CMC * cmc / 3;
            case FLASH_ETB_INTERACTION: {
                final int targets = etbStackInteractionTargets(c);
                final boolean canInteractWithSpell = (targets & ETB_STACK_SPELL) != 0 && opponentCards > 0;
                final boolean canInteractWithAbility = (targets & ETB_STACK_ABILITY) != 0
                        && hasOpponentAbilityTarget(opponent);
                return canInteractWithSpell || canInteractWithAbility
                        ? HOLD_FLASH_ETB_INTERACTION_PER_CMC * cmc : HOLD_FLASH_CREATURE_PER_CMC * cmc;
            }
            case FLASH_CREATURE:
                return HOLD_FLASH_CREATURE_PER_CMC * cmc;
            default:
                return HOLD_OTHER_PER_CMC * cmc;
        }
    }

    /**
     * What the mana and instants still unused at the end of the AI's turn are worth. The evaluator only looks at
     * what is on the table, which would always favour tapping out; this makes holding up a counterspell or a
     * removal spell comparable to the small plays that would use the mana instead. Only the best single card counts
     * (there is only so much mana) and it is capped well below the value of a real creature.
     */
    static int holdUpBonus(final Player simAi, final Config cfg) {
        if (cfg.holdManaWeightPercent <= 0) {
            return 0;
        }
        int mana = ComputerUtilMana.getAvailableManaEstimate(simAi, true);
        if (mana <= 0) {
            return 0;
        }
        final Player opponent = simAi.getWeakestOpponent();
        final int opponentCards = opponent == null ? 1 : opponent.getCardsIn(ZoneType.Hand).size();

        // Worth of each instant-speed card that can be cast, best first...
        final List<int[]> options = new ArrayList<>(); // {value, cmc, per-card cap, ETB-interaction flag}
        for (final Card c : simAi.getCardsIn(ZoneType.Hand)) {
            if (!isInstantSpeedSpell(c) || c.getCMC() > mana) {
                continue;
            }
            final int value = heldCardValue(c, simAi, opponent, opponentCards, cfg.categoryHold);
            if (value <= 0) {
                continue;
            }
            final HoldKind kind = holdKind(c);
            final int cap = kind == HoldKind.FLASH_ETB_INTERACTION
                    ? HOLD_FLASH_ETB_INTERACTION_CAP : HOLD_VALUE_CAP;
            options.add(new int[] { value, Math.max(1, c.getCMC()), cap,
                    kind == HoldKind.FLASH_ETB_INTERACTION ? 1 : 0 });
        }
        // an ability that puts a creature from the hand onto the battlefield (Quicksilver Amulet, Elvish Piper) is held
        // like a flash creature: the mana left open lets it come in as a blocker, or at the end of the opponent's turn
        for (final int[] entry : entryOptions(simAi, mana)) {
            options.add(entry);
        }
        options.sort((a, b) -> Integer.compare(b[0], a[0]));

        // ...and as many as the open mana pays for, because two counterspells held with four lands are worth more
        // than one. The first card is capped on its own, the extra ones share a second, smaller cap.
        int total = 0;
        boolean first = true;
        boolean holdingEtbStackInteraction = false;
        for (final int[] option : options) {
            if (option[1] > mana) {
                continue;
            }
            mana -= option[1];
            holdingEtbStackInteraction |= option[3] != 0;
            if (first) {
                total += Math.min(option[0], option[2]);
                first = false;
            } else {
                total += Math.min(option[0], option[2]) / 2;
            }
        }
        // Keep the ordinary hold cap unchanged; only a relevant flash ETB gets the higher cap.
        total = Math.min(total, holdingEtbStackInteraction ? HOLD_FLASH_ETB_INTERACTION_CAP : HOLD_TOTAL_CAP);
        // A live ETB answer is not generic unused-mana value; do not halve it for an aggro deck.
        final double factor = holdingEtbStackInteraction ? Math.max(1.0, cfg.controlFactor) : cfg.controlFactor;
        return (int) Math.round(total * (cfg.holdManaWeightPercent / 100.0) * factor);
    }

    /**
     * The entry abilities of the AI's permanents that can still be used on the opponent's turn: untapped, not summoning
     * sick if they need the tap, payable with the open mana, and a creature in the hand worth putting in. One option each,
     * {value, mana, cap, 0} like the cards in hand.
     */
    private static List<int[]> entryOptions(final Player simAi, final int mana) {
        final List<int[]> out = new ArrayList<>();
        for (final Card perm : simAi.getCardsIn(ZoneType.Battlefield)) {
            for (final SpellAbility sa : perm.getSpellAbilities()) {
                if (!SurpriseEntry.isEntryAbility(sa)) {
                    continue;
                }
                final forge.game.cost.Cost cost = sa.getPayCosts();
                if (cost != null && cost.hasTapCost() && (perm.isTapped() || perm.isSick())) {
                    continue;
                }
                final int need = cost == null || cost.getTotalMana() == null ? 0 : cost.getTotalMana().getCMC();
                if (need > mana) {
                    continue;
                }
                sa.setActivatingPlayer(simAi);
                int best = 0;
                for (final Card c : SurpriseEntry.candidates(simAi, sa)) {
                    best = Math.max(best, c.getCMC());
                }
                if (best > 0) {
                    out.add(new int[] { HOLD_FLASH_CREATURE_PER_CMC * best, Math.max(1, need), HOLD_VALUE_CAP, 0 });
                }
            }
        }
        return out;
    }

    /**
     * Looks one combat ahead from the position at the end of the AI's turn: ending it open to a crack-back that
     * threatens the AI's life is penalised, leaving the opponent in the same spot is rewarded. This is what stops
     * the rollouts from tapping out for a flashy play and dying to the counter-attack, which the plain board
     * evaluator cannot see.
     */
    public static int riskAdjustment(final Player simAi, final Config cfg) {
        if (cfg.riskWeightPercent <= 0) {
            return 0;
        }
        int adj = 0;
        try {
            final int danger = ComputerUtil.predictNextCombatsDanger(simAi, simAi.getOpponents());
            if (danger == 2) {
                adj -= RISK_SERIOUS_DANGER;
            } else if (danger == 1) {
                adj -= RISK_DANGER;
            }
            final Player opp = simAi.getWeakestOpponent();
            if (opp != null && ComputerUtil.predictNextCombatsRemainingLife(opp, false, false, 0, null,
                    Collections.singletonList(simAi)) == Integer.MIN_VALUE) {
                adj += PRESSURE_BONUS;
            }
        } catch (final RuntimeException e) {
            return 0; // the prediction is a refinement only
        }
        return (int) Math.round(adj * (cfg.riskWeightPercent / 100.0));
    }

    private static void reportFailure(final RuntimeException e) {
        // A few lines are plenty to notice a systematic problem without flooding the log of a long game.
        final StackTraceElement[] trace = e.getStackTrace();
        final StringBuilder where = new StringBuilder();
        for (int i = 0; i < Math.min(3, trace.length); i++) {
            where.append(i == 0 ? " @ " : " < ").append(trace[i].getClassName().replaceAll(".*\\.", "")).append('.')
                    .append(trace[i].getMethodName()).append(':').append(trace[i].getLineNumber());
        }
        FlatMonteCarloStats.noteFailure(String.valueOf(e) + where);
        if (TOTAL_FAILURES.incrementAndGet() <= 5) {
            System.err.println("Flat Monte Carlo rollout failed, using the heuristic choice instead: " + e);
            for (int i = 0; i < Math.min(8, trace.length); i++) {
                System.err.println("\tat " + trace[i]);
            }
        }
    }
}