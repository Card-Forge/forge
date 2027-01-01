package forge.ai.simulation;

import forge.ai.RunawayLoop;
import forge.card.mana.ManaCostShard;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostTap;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.List;
import java.util.function.Predicate;

/**
 * A creature that taps for mana, with an Aura or Equipment on it (Sword of the Paruns' tap-or-untap too: the controller's own creature is untapped) that untaps it for mana (Pemmin's Aura, Crab Umbra): the creature
 * makes more than the untap costs, so tap and untap, round and round, make mana for the hand. The cost is what the game charges,
 * reductions in, and a coloured cost is only paid by a creature that can make that colour. One step at a time, like the other mana
 * loops, and only with something to spend the mana on ({@link ManaLoopPlan#goal}).
 * <ul>
 * <li><b>The loop</b>: the creature taps for mana while the pool is short; when it is tapped and the pool pays the untap, it untaps.</li>
 * <li><b>The set-up</b>: an Aura in hand with such an untap is cast on a creature that makes more mana than the untap costs.</li>
 * </ul>
 * Recognised by what the cards do, not by their names.
 */
public final class AuraUntapLoopPlan {
    private static final int LIMIT = 60;

    private AuraUntapLoopPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty() || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        final int goal = ManaLoopPlan.goal(ai);
        if (goal <= 0 || ai.getManaPool().totalMana() >= goal) {
            return null;
        }
        for (final Card host : ai.getCreaturesInPlay()) {
            final SpellAbility tap = tapForMana(host);
            final SpellAbility untap = tap == null ? null : attachedUntap(host, candidates);
            if (untap == null || !positive(ai, host, tap, untap)) {
                continue;
            }
            final int cost = ManaLoopPlan.untapCost(ai, untap);
            if (host.isTapped()) {
                if (ai.getManaPool().totalMana() >= cost && poolHasColours(ai, untap) && !RunawayLoop.exceeded(untap, LIMIT)) {
                    untap.setActivatingPlayer(ai);
                    untap.resetTargets();
                    if (approve.test(untap)) {
                        return untap;
                    }
                }
            } else if (!host.isSick() && !RunawayLoop.exceeded(tap, LIMIT)) {
                tap.setActivatingPlayer(ai);
                if (approve.test(tap)) {
                    VetoLog.note(ai, "aura-untap-loop | " + host.getName() + " pool " + ai.getManaPool().totalMana() + " of " + goal);
                    return tap;
                }
            }
        }
        return setUp(ai, candidates, approve);
    }

    /** The creature's ability that taps it for mana and costs nothing else, or null. */
    private static SpellAbility tapForMana(final Card host) {
        for (final SpellAbility sa : host.getManaAbilities()) {
            if (sa.getApi() == ApiType.Mana && sa.getPayCosts() != null && sa.getPayCosts().hasSpecificCostType(CostTap.class)
                    && sa.getPayCosts().getCostParts().size() == 1) {
                return sa;
            }
        }
        return null;
    }

    /** The untap of a creature that an Aura or Equipment of its controller's gives, from the candidates when it is there. */
    private static SpellAbility attachedUntap(final Card host, final List<SpellAbility> candidates) {
        for (final Card attached : host.getAttachedCards()) {
            if (!host.getController().equals(attached.getController())) {
                continue;
            }
            for (final SpellAbility sa : attached.getSpellAbilities()) {
                if (untapsOnlyTheHost(sa)) {
                    for (final SpellAbility c : candidates) {
                        if (c == sa) {
                            return sa;
                        }
                    }
                }
            }
        }
        return null;
    }

    /** An activated ability that untaps what it is attached to and costs mana only. */
    private static boolean untapsOnlyTheHost(final SpellAbility sa) {
        return sa.isActivatedAbility() && (sa.getApi() == ApiType.Untap || sa.getApi() == ApiType.TapOrUntap) && !sa.usesTargeting()
                && ("Enchanted".equals(sa.getParam("Defined")) || "Equipped".equals(sa.getParam("Defined")))
                && sa.getPayCosts() != null && sa.getPayCosts().getCostParts().stream().allMatch(p -> p instanceof CostPartMana);
    }

    /** The creature makes more mana than the untap costs, and the colours of that cost are among those it makes. */
    private static boolean positive(final Player ai, final Card host, final SpellAbility tap, final SpellAbility untap) {
        final int cost = ManaLoopPlan.untapCost(ai, untap);
        if (ManaLoopPlan.produced(ai, host, tap) <= cost) {
            return false;
        }
        final int colours = ManaConversion.producedColors(tap);
        for (final ManaCostShard shard : untap.getPayCosts().getTotalMana()) {
            if (shard.getColorMask() != 0 && (colours & shard.getColorMask()) == 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean poolHasColours(final Player ai, final SpellAbility untap) {
        return lackingColours(neededColours(untap), inPool(ai)) == 0;
    }

    /** The coloured mana that the cost needs, per colour (white, blue, black, red, green), every symbol counted. */
    public static int[] neededColours(final SpellAbility untap) {
        final int[] needed = new int[5];
        if (untap == null || untap.getPayCosts() == null || untap.getPayCosts().getTotalMana() == null) {
            return needed;
        }
        for (final ManaCostShard shard : untap.getPayCosts().getTotalMana()) {
            for (int i = 0; i < 5; i++) {
                if (shard.getColorMask() == (1 << i)) {
                    needed[i]++;
                }
            }
        }
        return needed;
    }

    /** The coloured mana in the pool, per colour (white, blue, black, red, green). */
    public static int[] inPool(final Player ai) {
        final int[] have = new int[5];
        for (int i = 0; i < 5; i++) {
            have[i] = ai.getManaPool().getAmountOfColor((byte) (1 << i));
        }
        return have;
    }

    /** The colours (as a mask) of which the pool has fewer than the cost needs: two red symbols need two red mana. */
    public static int lackingColours(final int[] needed, final int[] have) {
        int mask = 0;
        for (int i = 0; i < 5; i++) {
            if (have[i] < needed[i]) {
                mask |= 1 << i;
            }
        }
        return mask;
    }

    /** The colour that the pool still lacks for the untap of this creature's loop, for the creature's mana ability to make, or 0. */
    public static byte wantedColor(final Player ai, final SpellAbility tap) {
        final Card host = tap == null ? null : tap.getHostCard();
        if (host == null || !host.isCreature() || !ai.equals(host.getController())) {
            return 0;
        }
        for (final Card attached : host.getAttachedCards()) {
            for (final SpellAbility sa : attached.getSpellAbilities()) {
                if (!untapsOnlyTheHost(sa) || !ai.equals(attached.getController())) {
                    continue;
                }
                final int lacking = lackingColours(neededColours(sa), inPool(ai));
                if (lacking != 0) {
                    return (byte) Integer.lowestOneBit(lacking);
                }
            }
        }
        return 0;
    }

    /**
     * The set-up: an Aura in hand with such an untap is cast on a creature that makes more than the untap costs; an Equipment with
     * one (Sword of the Paruns) is cast from hand, and equipped to such a creature from play.
     */
    private static SpellAbility setUp(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        for (final SpellAbility cast : candidates) {
            final Card card = cast == null ? null : cast.getHostCard();
            if (card == null || !ai.equals(card.getController())) {
                continue;
            }
            final boolean auraInHand = cast.isSpell() && card.isAura() && card.isInZone(ZoneType.Hand);
            final boolean equipmentInHand = cast.isSpell() && card.isEquipment() && card.isInZone(ZoneType.Hand);
            final boolean equip = cast.isEquip() && card.isEquipment() && card.isInZone(ZoneType.Battlefield);
            if (!auraInHand && !equipmentInHand && !equip) {
                continue;
            }
            SpellAbility untap = null;
            for (final SpellAbility sa : card.getSpellAbilities()) {
                if (untapsOnlyTheHost(sa)) {
                    untap = sa;
                }
            }
            if (untap == null) {
                continue;
            }
            for (final Card host : ai.getCreaturesInPlay()) {
                final SpellAbility tap = tapForMana(host);
                if (tap == null || !positive(ai, host, tap, untap) || attachedUntap(host, candidates) != null) {
                    continue;
                }
                if (equipmentInHand) {
                    cast.setActivatingPlayer(ai);
                    cast.resetTargets();
                    if (!RunawayLoop.exceeded(cast, LIMIT) && approve.test(cast)) {
                        VetoLog.note(ai, "aura-untap-loop | " + card.getName() + " cast for " + host.getName());
                        return cast;
                    }
                } else {
                    final SpellAbility step = LoopRunner.aimed(ai, cast, host, approve, LIMIT);
                    if (step != null) {
                        VetoLog.note(ai, "aura-untap-loop | " + card.getName() + " on " + host.getName());
                        return step;
                    }
                }
            }
        }
        return null;
    }
}
