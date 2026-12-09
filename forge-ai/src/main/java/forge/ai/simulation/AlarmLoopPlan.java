package forge.ai.simulation;

import forge.ai.RunawayLoop;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.token.TokenInfo;
import forge.game.combat.CombatUtil;
import forge.game.cost.CostPart;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostTap;
import forge.game.cost.CostTapType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * Intruder Alarm (and every permanent like it) with a creature that taps to make a creature: Krenko, Mob Boss, Selesnya
 * Evangel, Kazandu Tuskcaller, Voice of the Woods, Puppet Conjurer.
 * <p>
 * Recognised by what the cards do, not by their names:
 * <ul>
 * <li>the <b>engine</b> is a permanent of the AI's with a trigger "whenever a creature enters, untap all creatures";</li>
 * <li>the <b>maker</b> is an activated ability that creates creature tokens for the AI, and whose cost is a tap (of itself or
 * of other creatures) and mana, nothing else: every token that enters untaps the maker, which makes the next one.</li>
 * </ul>
 * The loop goes round until the creatures the AI controls (the tokens will not be summoning sick on its next turn) are lethal
 * through every blocker the opponent has: the biggest attackers are taken as blocked, the rest have to be enough. With no
 * maker ready, an engine in the hand is cast ahead of a maker whose cost is a tap alone. A trigger that is switched off
 * (Torpor Orb, Hushbringer) leaves the maker tapped after the first token, and the plan has nothing to do.
 * <p>
 * One step at a time, like the other plans, at an empty stack in the AI's own main phase. Not covered: copy makers (Kiki-Jiki,
 * Splinter Twin) and engines that need a creature spell cast.
 */
public final class AlarmLoopPlan {
    private static final int LIMIT = 60;

    private AlarmLoopPlan() {
    }

    static SpellAbility next(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final forge.game.phase.PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ai.getGame().getStack().isEmpty()
                || !(ph.is(PhaseType.MAIN1) || ph.is(PhaseType.MAIN2))) {
            return null;
        }
        final Player opp = weakest(ai);
        if (opp == null || lethalNextTurn(ai, opp)) {
            return null;
        }
        boolean engine = false;
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            engine |= untapsOnEntry(c);
        }
        if (engine) {
            return make(ai, candidates, approve);
        }
        return cast(ai, candidates, approve);
    }

    private static Player weakest(final Player ai) {
        Player best = null;
        for (final Player p : ai.getOpponents()) {
            if (p.getLife() > 0 && (best == null || p.getLife() < best.getLife())) {
                best = p;
            }
        }
        return best;
    }

    // ------------------------------------------------------------------------------------------------ the loop

    /** The best maker that can be activated now. */
    private static SpellAbility make(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        final List<SpellAbility> makers = new ArrayList<>();
        for (final SpellAbility sa : candidates) {
            if (sa != null && isMaker(ai, sa) && ready(sa) && !RunawayLoop.exceeded(sa, LIMIT)) {
                makers.add(sa);
            }
        }
        // the biggest tokens first
        makers.sort((a, b) -> Integer.compare(worth(ai, b), worth(ai, a)));
        for (final SpellAbility sa : makers) {
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            if (approve.test(sa)) {
                VetoLog.note(ai, "alarm-loop | " + sa.getHostCard().getName() + " makes a creature, the Alarm untaps it");
                return sa;
            }
        }
        return null;
    }

    /** An engine in the hand, cast when a maker that costs nothing but a tap is ready to use it. */
    private static SpellAbility cast(final Player ai, final List<SpellAbility> candidates, final Predicate<SpellAbility> approve) {
        boolean free = false;
        for (final SpellAbility sa : candidates) {
            free |= sa != null && isMaker(ai, sa) && ready(sa) && !hasMana(sa);
        }
        if (!free) {
            return null;
        }
        for (final SpellAbility sa : candidates) {
            final Card host = sa == null ? null : sa.getHostCard();
            if (host == null || !sa.isSpell() || !host.isInZone(ZoneType.Hand) || !ai.equals(host.getController())
                    || host.isCreature() || !untapsOnEntry(host)) {
                continue;
            }
            sa.setActivatingPlayer(ai);
            sa.resetTargets();
            if (approve.test(sa)) {
                VetoLog.note(ai, "alarm-loop | " + host.getName() + " is cast with a maker ready");
                return sa;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------------------------------------ recognition

    /** A permanent with "whenever a creature enters, untap all creatures". */
    static boolean untapsOnEntry(final Card c) {
        try {
            for (final Trigger t : c.getTriggers()) {
                final String valid = String.valueOf(t.getParam("ValidCard"));
                if (!"ChangesZone".equals(t.getParam("Mode")) || !"Battlefield".equals(t.getParam("Destination"))
                        || !valid.contains("Creature") || valid.contains("Self") || valid.contains("!token")
                        || valid.contains("nontoken") || valid.contains("OppCtrl")) {
                    continue;
                }
                for (SpellAbility sa = t.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
                    if (sa.getApi() == ApiType.UntapAll && String.valueOf(sa.getParam("ValidCards")).contains("Creature")
                            && !String.valueOf(sa.getParam("ValidCards")).contains("OppCtrl")) {
                        return true;
                    }
                }
            }
        } catch (final RuntimeException e) {
            return false;
        }
        return false;
    }

    /** An activated ability of a creature of the AI's that creates creature tokens for the AI at the cost of a tap and mana. */
    private static boolean isMaker(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null || !ai.equals(host.getController()) || !host.isInZone(ZoneType.Battlefield)
                || !sa.isActivatedAbility() || sa.getApi() != ApiType.Token || sa.getPayCosts() == null
                || !"You".equals(sa.getParamOrDefault("TokenOwner", "You"))) {
            return false;
        }
        boolean taps = false;
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostTap) {
                if (!host.isCreature()) {
                    return false; // Myr Turbine taps itself, and the Alarm only untaps creatures
                }
                taps = true;
            } else if (part instanceof CostTapType) {
                if (!tapsCreatures(part.getType())) {
                    return false;
                }
                taps = true;
            } else if (!(part instanceof CostPartMana)) {
                return false; // a sacrifice, life or a discard: not a loop for free
            }
        }
        return taps && tokenPower(ai, sa) >= 0;
    }

    /** Whether the type of what is tapped is creatures: "Creature.Other", or a creature type like "Elf". */
    private static boolean tapsCreatures(final String type) {
        if (type == null) {
            return false;
        }
        for (final String token : type.split("[.,+]")) {
            if ("Creature".equals(token) || forge.card.CardType.isACreatureType(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the ability can be paid with the creatures as they are: a tap of its own host needs it untapped and not sick, and a
     * tap of other creatures (Voice of the Woods: five untapped Elves) needs that many of them untapped now.
     */
    private static boolean ready(final SpellAbility sa) {
        final Card host = sa.getHostCard();
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostTap && (host.isTapped() || host.isSick())) {
                return false;
            }
            if (part instanceof CostTapType) {
                try {
                    final Integer amount = part.convertAmount();
                    final Integer available = ((CostTapType) part).getMaxAmountX(sa, host.getController(), false);
                    if (available == null || available < (amount == null ? 1 : amount)) {
                        return false;
                    }
                } catch (final RuntimeException e) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean hasMana(final SpellAbility sa) {
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostPartMana) {
                return true;
            }
        }
        return false;
    }

    /** The power of the token the ability makes, or -1 when it does not make a creature. */
    private static int tokenPower(final Player ai, final SpellAbility sa) {
        try {
            final Card token = TokenInfo.getProtoType(sa.getParamOrDefault("TokenScript", "").split(",")[0], sa, ai, false);
            return token == null || !token.isCreature() ? -1 : Math.max(0, token.getNetPower());
        } catch (final RuntimeException e) {
            return -1;
        }
    }

    private static int worth(final Player ai, final SpellAbility sa) {
        int amount = 1;
        try {
            amount = Integer.parseInt(sa.getParamOrDefault("TokenAmount", "1"));
        } catch (final NumberFormatException e) {
            // a variable amount: one is what is certain
        }
        return amount * (1 + tokenPower(ai, sa));
    }

    // ------------------------------------------------------------------------------------------------ the goal

    /**
     * Whether the AI's creatures are lethal on its next turn whatever the opponent blocks with: each blocker stops the
     * biggest attacker left, and what gets through has to be the opponent's life.
     */
    static boolean lethalNextTurn(final Player ai, final Player opp) {
        final List<Integer> powers = new ArrayList<>();
        for (final Card c : ai.getCreaturesInPlay()) {
            if (!c.isPhasedOut() && c.getNetPower() > 0 && CombatUtil.canAttackNextTurn(c, opp)) {
                powers.add(c.getNetPower());
            }
        }
        Collections.sort(powers);
        int through = 0;
        final int blocked = opp.getCreaturesInPlay().size();
        for (int i = 0; i < powers.size() - blocked; i++) {
            through += powers.get(i);
        }
        return through >= opp.getLife();
    }
}
