package forge.ai;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

import forge.game.Game;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/**
 * A cap on how often the AI activates the same ability in one turn when the card that has it keeps coming back as a new
 * object (Felidar Guardian blinking Saheeli Rai, so that every {@code -2} is a first activation of a fresh planeswalker).
 * {@link SpellAbility#getActivationsThisTurn()} starts again at zero each time, so the AI went on until the game ran out
 * of memory. The turn, the player, the card name and the text of the ability make the key.
 */
public final class RunawayLoop {
    /** Enough hasty copies to win with: a loop that has not won after this many is not going to. */
    public static final int LIMIT = 40;

    /** The limit in the copy of the game a rollout plays in. */
    static final int SIMULATION_LIMIT = 5;

    private static final Map<Game, Map<String, Integer>> COUNTS = new WeakHashMap<>();

    /** The same count per card object (the id of the host) instead of per card name: two copies of a card count apart. */
    private static final Map<Game, Map<String, Integer>> CARD_COUNTS = new WeakHashMap<>();

    /** Free equip activations are counted once per Equipment permanent, not once per equip ability it has. */
    private static final Map<Game, Map<String, Integer>> FREE_EQUIP_COUNTS = new WeakHashMap<>();

    // optional triggers the AI has accepted: two Enduring Scalelords each put a counter on the other for ever
    private static final Map<Game, Map<String, Integer>> TRIGGER_COUNTS = new WeakHashMap<>();

    private RunawayLoop() {
    }

    // notes that the AI said yes to an optional trigger
    public static void noteTrigger(final Player ai, final SpellAbility sa) {
        if (ai == null || sa == null || sa.getHostCard() == null) {
            return;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> turn = TRIGGER_COUNTS.computeIfAbsent(ai.getGame(), g -> new HashMap<>());
            if (turn.size() > 500) {
                turn.clear(); // keys of past turns
            }
            turn.merge(key(ai, sa), 1, Integer::sum);
        }
    }

    // whether the AI has said yes to this optional trigger as often as it is going to this turn, all copies of the card together
    public static boolean triggerExceeded(final Player ai, final SpellAbility sa) {
        if (ai == null || sa == null || sa.getHostCard() == null) {
            return false;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> turn = TRIGGER_COUNTS.get(ai.getGame());
            // a rollout goes round in a copy of the game for every play it tries, so it stops sooner, like the activated abilities
            final int limit = ai.getGame().isSimulationCopy() ? SIMULATION_LIMIT : LIMIT;
            return turn != null && turn.getOrDefault(key(ai, sa), 0) >= limit;
        }
    }

    private static String key(final Player ai, final SpellAbility sa) {
        final Game game = ai.getGame();
        return game.getPhaseHandler().getTurn() + "|" + ai.getId() + "|" + sa.getHostCard().getName() + "|"
                + sa.getDescription();
    }

    private static String cardKey(final Player ai, final SpellAbility sa) {
        return ai.getGame().getPhaseHandler().getTurn() + "|" + ai.getId() + "|" + sa.getHostCard().getId() + "|"
                + sa.getDescription();
    }

    /** Notes that the AI is activating the ability. */
    public static void note(final Player ai, final SpellAbility sa) {
        if (ai == null || sa == null || sa.getHostCard() == null || !sa.isActivatedAbility()) {
            return;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> turn = COUNTS.computeIfAbsent(ai.getGame(), g -> new HashMap<>());
            if (turn.size() > 500) {
                turn.clear(); // keys of past turns
            }
            turn.merge(key(ai, sa), 1, Integer::sum);
            final Map<String, Integer> byCard = CARD_COUNTS.computeIfAbsent(ai.getGame(), g -> new HashMap<>());
            if (byCard.size() > 500) {
                byCard.clear();
            }
            byCard.merge(cardKey(ai, sa), 1, Integer::sum);
        }
    }

    /**
     * Whether the AI has activated the ability of this very card object (not of any card of the same name) at least
     * {@code limit} times this turn. For an ability whose limit is about one permanent: an Equipment that moves.
     */
    public static boolean exceededByCard(final SpellAbility sa, final int limit) {
        final Player ai = sa == null ? null : sa.getActivatingPlayer();
        if (ai == null || sa.getHostCard() == null || !sa.isActivatedAbility()) {
            return false;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> byCard = CARD_COUNTS.get(ai.getGame());
            return byCard != null && byCard.getOrDefault(cardKey(ai, sa), 0) >= limit;
        }
    }

    private static String equipKey(final Player ai, final SpellAbility sa) {
        return ai.getGame().getPhaseHandler().getTurn() + "|" + ai.getId() + "|" + sa.getHostCard().getId();
    }

    /**
     * Whether this equip activation has no mana cost after the cost reductions that apply to it now.
     * Non-mana costs are deliberately not treated as free: paying those costs is still a meaningful activation.
     */
    public static boolean isFreeEquip(final Player ai, final SpellAbility sa) {
        if (ai == null || sa == null || sa.getHostCard() == null || !sa.isEquip()) {
            return false;
        }
        if (sa.getPayCosts() == null) {
            return true;
        }
        if (!sa.getPayCosts().isOnlyManaCost()) {
            return false;
        }
        if (!sa.getPayCosts().hasManaCost()) {
            return sa.getPayCosts().isFree();
        }

        final Player previous = sa.getActivatingPlayer();
        try {
            // Cost reductions such as Auriok Steelshaper apply to the activated equip ability, not its printed text.
            sa.setActivatingPlayer(ai);
            final ManaCostBeingPaid mana = ComputerUtilMana.calculateManaCost(sa.getPayCosts(), sa, ai, true, 0, false);
            return mana.isPaid();
        } catch (final RuntimeException e) {
            // A malformed or unsupported adjustment must not make the guard block an equip that is actually paid for.
            return sa.getPayCosts().isFree();
        } finally {
            sa.setActivatingPlayer(previous);
        }
    }

    /** Note a successful equip activation only when its effective mana cost was zero at the time of payment. */
    public static void noteEquip(final Player ai, final SpellAbility sa) {
        noteEquip(ai, sa, isFreeEquip(ai, sa));
    }

    /** Same as {@link #noteEquip(Player, SpellAbility)}, for callers that captured the cost before paying it. */
    public static void noteEquip(final Player ai, final SpellAbility sa, final boolean wasFree) {
        if (!wasFree || ai == null || sa == null || sa.getHostCard() == null || !sa.isEquip()) {
            return;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> byEquipment = FREE_EQUIP_COUNTS.computeIfAbsent(ai.getGame(), g -> new HashMap<>());
            if (byEquipment.size() > 500) {
                byEquipment.clear(); // keys of past turns
            }
            byEquipment.merge(equipKey(ai, sa), 1, Integer::sum);
        }
    }

    /** Whether this Equipment has used at least {@code limit} free equip activations this turn, across all its abilities. */
    public static boolean exceededEquipByCard(final Player ai, final SpellAbility sa, final int limit) {
        if (ai == null || sa == null || sa.getHostCard() == null || !sa.isEquip()) {
            return false;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> byEquipment = FREE_EQUIP_COUNTS.get(ai.getGame());
            return byEquipment != null && byEquipment.getOrDefault(equipKey(ai, sa), 0) >= limit;
        }
    }

    /** Whether the AI has activated the ability this turn as often as it is going to. */
    public static boolean exceeded(final SpellAbility sa) {
        final Player ai = sa == null ? null : sa.getActivatingPlayer();
        // a rollout goes round a loop in a copy of the game, for every play it tries: a few rounds are enough to see it
        return exceeded(sa, ai != null && ai.getGame().isSimulationCopy() ? SIMULATION_LIMIT : LIMIT);
    }

    /** The same with a limit of the caller's own (a loop that is meant to go round many times). */
    public static boolean exceeded(final SpellAbility sa, final int limit) {
        final Player ai = sa == null ? null : sa.getActivatingPlayer();
        if (ai == null || sa.getHostCard() == null || !sa.isActivatedAbility()) {
            return false;
        }
        synchronized (COUNTS) {
            final Map<String, Integer> turn = COUNTS.get(ai.getGame());
            return turn != null && turn.getOrDefault(key(ai, sa), 0) >= limit;
        }
    }
}
