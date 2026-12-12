package forge.ai;

import java.util.ArrayList;
import java.util.List;

import forge.game.GameRules;
import forge.game.GameType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.combat.CombatUtil;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.staticability.StaticAbilityAssignCombatDamageAsUnblocked;

/**
 * "Each player may draw a card / put counters / make a land; each opponent who does can't attack you next turn"
 * (The Second Doctor, Orzhov Advokist, Noble Heritage, Zagorka): a bribe the controller offers. The AI takes the card
 * or the counters when the attack it gives up is not worth much, and refuses when that attack is what it wants to do.
 * Taking it always means a board that never attacks.
 */
public final class AttackRestrictionDeal {
    private AttackRestrictionDeal() { }

    /** A possible attacker and the defenders that can legally block it next turn. */
    private static final class Attack {
        private final Card attacker;
        private final int damage;
        private final int minBlockers;
        private final List<Card> compatibleBlockers = new ArrayList<>();
        private final List<Card> assignedBlockers = new ArrayList<>();
        private final boolean canBeBlocked;

        private Attack(final Card attacker, final Player defender, final boolean thisTurn) {
            this.attacker = attacker;
            // getAttack includes both combat-damage steps for double strike.
            damage = ComputerUtilCombat.getAttack(attacker);
            minBlockers = CombatUtil.getMinNumBlockersForAttacker(attacker, defender);
            final boolean assignsAsUnblocked = StaticAbilityAssignCombatDamageAsUnblocked
                    .assignCombatDamageAsUnblocked(attacker, false)
                    || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker, true);
            for (final Card blocker : defender.getCreaturesInPlay()) {
                // A tapped blocker only matters if it can untap during its controller's next untap step.
                final boolean available = thisTurn ? !blocker.isTapped() : !blocker.isTapped() || blocker.canUntap(defender, true);
                if (available && CombatUtil.canBlock(attacker, blocker, true)) {
                    compatibleBlockers.add(blocker);
                }
            }
            canBeBlocked = !assignsAsUnblocked && minBlockers > 0 && compatibleBlockers.size() >= minBlockers
                    && CombatUtil.canAttackerBeBlockedWithAmount(attacker, minBlockers, defender);
        }

        /** Prefer assigning scarce blockers to the attackers with the fewest alternatives. */
        private int blockSlack() {
            return canBeBlocked ? compatibleBlockers.size() - minBlockers : Integer.MAX_VALUE;
        }
    }

    /** How many not-yet-processed attackers could use this blocker instead. */
    private static int futureBlockOptions(final Card blocker, final List<Attack> attacks, final int firstIndex,
            final List<Card> availableBlockers) {
        int options = 0;
        for (int i = firstIndex; i < attacks.size(); i++) {
            final Attack attack = attacks.get(i);
            if (!attack.canBeBlocked || !attack.compatibleBlockers.contains(blocker)) {
                continue;
            }
            int available = 0;
            for (final Card candidate : attack.compatibleBlockers) {
                if (availableBlockers.contains(candidate)) {
                    available++;
                }
            }
            if (available >= attack.minBlockers) {
                options++;
            }
        }
        return options;
    }

    /** Damage that causes the defending player to lose life after the selected blocks. */
    private static int lifeDamageThrough(final Attack attack, final Player defender) {
        if (attack.assignedBlockers.isEmpty()) {
            // Also handles double strike, damage prevention, and effects that assign damage as unblocked.
            return ComputerUtilCombat.damageIfUnblocked(attack.attacker, defender, null, false);
        }
        if (attack.attacker.hasKeyword(Keyword.TRAMPLE) && !attack.attacker.isInfectDamage(defender)
                && defender.canLoseLife()) {
            return Math.max(0, ComputerUtilCombat.getAttack(attack.attacker)
                    - ComputerUtilCombat.totalShieldDamage(attack.attacker, attack.assignedBlockers));
        }
        return 0;
    }

    /** Combat damage that reaches the defending player, whether it reduces life or gives poison counters. */
    private static int combatDamageThrough(final Attack attack, final Player defender) {
        final Card attacker = attack.attacker;
        if (attack.assignedBlockers.isEmpty()) {
            // Mirror damageIfUnblocked, but keep Infect damage: it still counts as commander damage.
            int damage = attacker.getNetCombatDamage();
            if (ComputerUtilCombat.isCombatDamagePrevented(attacker, defender, damage)) {
                return 0;
            }
            damage += ComputerUtilCombat.attackerDamageBonus(attacker, null, false);
            final int dealt = ComputerUtilCombat.predictDamageTo(defender, damage, attacker, true);
            return attacker.hasDoubleStrike() ? dealt * 2 : dealt;
        }
        if (!attacker.hasKeyword(Keyword.TRAMPLE)) {
            return 0;
        }
        // getAttack already includes both damage steps for double strike; the predicted pump applies in each step too.
        final int attackDamage = ComputerUtilCombat.getAttack(attacker);
        int attackBonus = ComputerUtilCombat.attackerDamageBonus(attacker, null, false);
        if (attacker.hasDoubleStrike()) {
            attackBonus *= 2;
        }
        final int trampleDamage = Math.max(0, attackDamage + attackBonus
                - ComputerUtilCombat.totalShieldDamage(attacker, attack.assignedBlockers));
        if (trampleDamage == 0 || ComputerUtilCombat.isCombatDamagePrevented(attacker, defender, trampleDamage)) {
            return 0;
        }
        return ComputerUtilCombat.predictDamageTo(defender, trampleDamage, attacker, true);
    }

    /** Poison counters that reach the defending player after the selected blocks. */
    private static int poisonThrough(final Attack attack, final Player defender) {
        if (!defender.canReceiveCounters(CounterEnumType.POISON)) {
            return 0;
        }
        if (attack.assignedBlockers.isEmpty()) {
            return ComputerUtilCombat.poisonIfUnblocked(attack.attacker, defender);
        }
        if (!attack.attacker.hasKeyword(Keyword.TRAMPLE)) {
            return 0;
        }

        final int trampleDamage = Math.max(0, ComputerUtilCombat.getAttack(attack.attacker)
                - ComputerUtilCombat.totalShieldDamage(attack.attacker, attack.assignedBlockers));
        if (trampleDamage == 0) {
            return 0;
        }
        int poison = attack.attacker.isInfectDamage(defender) ? trampleDamage : 0;
        poison += ComputerUtilCombat.predictExtraPoisonWithDamage(attack.attacker, defender, trampleDamage);
        return poison;
    }

    /** The commander damage from a single commander that makes a player lose the game. */
    private static final int COMMANDER_DAMAGE_TO_LOSE = 21;

    /** The same formats that Player.addDamage leaves commander damage out for. */
    private static boolean commanderDamageApplies(final Player defender) {
        final GameRules rules = defender.getGame().getRules();
        return !(rules.hasAppliedVariant(GameType.Oathbreaker) || rules.hasAppliedVariant(GameType.TinyLeaders)
                || rules.hasAppliedVariant(GameType.Brawl) || rules.hasAppliedVariant(GameType.DuelCommander));
    }

    /** The damage and poison that the attackers get through after the best blocks, and the commander damage among it. */
    private static final class Estimate {
        private final int through;
        private final int poisonThrough;
        /** Whether one attacking commander reaches 21 commander damage, counting what it has already dealt. */
        private final boolean commanderLethal;

        private Estimate(final int through, final int poisonThrough, final boolean commanderLethal) {
            this.through = through;
            this.poisonThrough = poisonThrough;
            this.commanderLethal = commanderLethal;
        }

        private boolean lethal(final Player defender) {
            if (commanderLethal) {
                return true;
            }
            if (through >= defender.getLife()) {
                return true; // the damage that gets through could kill, after legal blocks are assigned
            }
            final int poisonToLose = defender.getGame().getRules().getPoisonCountersToLose();
            return poisonToLose > defender.getPoisonCounters()
                    && poisonThrough >= poisonToLose - defender.getPoisonCounters();
        }
    }

    /**
     * @param ai the player who may take the deal
     * @param offerer the player whose permanents ai could not attack after taking it
     * @return whether the deal is worth taking: the attack it gives up is small
     */
    public static boolean worthTaking(final Player ai, final Player offerer) {
        return worthTaking(ai, offerer, false);
    }

    /**
     * @param thisTurn whether the attack that is given up is the one of the current turn (it is declared right after
     * the choice, so only what can attack now counts) and not the one of the next turn
     */
    public static boolean worthTaking(final Player ai, final Player offerer, final boolean thisTurn) {
        if (offerer == null || ai.equals(offerer) || !ai.isOpponentOf(offerer)) {
            return true; // nothing is given up
        }
        if (ai.getOpponents().size() > 1 && !offerer.equals(AiAttackController.choosePreferredDefenderPlayer(ai))) {
            return true; // another opponent is the better target anyway
        }
        final Estimate estimate = estimate(ai, offerer, thisTurn);
        if (estimate == null) {
            return true;
        }
        if (estimate.lethal(offerer)) {
            return false;
        }
        return estimate.through < Math.max(3, offerer.getLife() / 4);
    }

    /** Whether the attack of ai on defender is lethal even after the best blocks, so it should not be given up. */
    public static boolean attackIsLethal(final Player ai, final Player defender, final boolean thisTurn) {
        if (defender == null || !ai.isOpponentOf(defender)) {
            return false;
        }
        final Estimate estimate = estimate(ai, defender, thisTurn);
        return estimate != null && estimate.lethal(defender);
    }

    /** @return what the creatures of ai can get through against offerer, or null when none of them can attack */
    private static Estimate estimate(final Player ai, final Player offerer, final boolean thisTurn) {
        // next turn it is untapped and no longer sick: what can attack then is what would stay at home
        final List<Attack> attacks = new ArrayList<>();
        for (final Card c : ai.getCreaturesInPlay()) {
            final boolean canAttack = thisTurn ? CombatUtil.canAttack(c, offerer) : CombatUtil.canAttackNextTurn(c, offerer);
            if (ComputerUtilCombat.getAttack(c) > 0 && canAttack) {
                attacks.add(new Attack(c, offerer, thisTurn));
            }
        }
        if (attacks.isEmpty()) {
            return null;
        }

        // Process attackers with the fewest legal blocking options first, breaking ties by damage. This avoids
        // spending a flexible blocker on an attacker that has no alternative blocker.
        attacks.sort((left, right) -> {
            final int slack = Integer.compare(left.blockSlack(), right.blockSlack());
            return slack != 0 ? slack : Integer.compare(right.damage, left.damage);
        });

        final List<Card> availableBlockers = new ArrayList<>(offerer.getCreaturesInPlay());
        for (int i = 0; i < attacks.size(); i++) {
            final Attack attack = attacks.get(i);
            if (!attack.canBeBlocked) {
                continue;
            }

            final List<Card> candidates = new ArrayList<>();
            for (final Card blocker : attack.compatibleBlockers) {
                if (availableBlockers.contains(blocker)) {
                    candidates.add(blocker);
                }
            }
            if (candidates.size() < attack.minBlockers) {
                continue;
            }

            // Of this attacker's legal blockers, use the ones least useful for the remaining attackers first.
            final int firstUnassignedAttack = i + 1;
            candidates.sort((left, right) -> Integer.compare(
                    futureBlockOptions(left, attacks, firstUnassignedAttack, availableBlockers),
                    futureBlockOptions(right, attacks, firstUnassignedAttack, availableBlockers)));
            for (int j = 0; j < attack.minBlockers; j++) {
                final Card blocker = candidates.get(j);
                attack.assignedBlockers.add(blocker);
                availableBlockers.remove(blocker);
            }

            // A defender may assign more than the minimum number of blockers to a trampler. Use additional
            // compatible blockers when they reduce damage through; otherwise the estimate treats every
            // trampler as though only one blocker could be assigned.
            if (attack.attacker.hasKeyword(Keyword.TRAMPLE)) {
                int shieldDamage = ComputerUtilCombat.totalShieldDamage(attack.attacker, attack.assignedBlockers);
                for (int j = attack.minBlockers; j < candidates.size() && shieldDamage < attack.damage; j++) {
                    final Card blocker = candidates.get(j);
                    final int extraShield = ComputerUtilCombat.shieldDamage(attack.attacker, blocker);
                    if (extraShield <= 0) {
                        continue;
                    }
                    attack.assignedBlockers.add(blocker);
                    availableBlockers.remove(blocker);
                    shieldDamage += extraShield;
                }
            }
        }

        int through = 0;
        int poisonThrough = 0;
        boolean commanderLethal = false;
        final boolean commanderDamage = commanderDamageApplies(offerer);
        for (final Attack attack : attacks) {
            through += lifeDamageThrough(attack, offerer);
            poisonThrough += poisonThrough(attack, offerer);
            if (commanderDamage && attack.attacker.isCommander()) {
                // commander damage is kept per commander and, unlike life, is not reduced by what the others deal
                final Card commander = attack.attacker.getRealCommander();
                final int damage = combatDamageThrough(attack, offerer);
                commanderLethal |= commander != null && damage > 0
                        && offerer.getCommanderDamage(commander) + damage >= COMMANDER_DAMAGE_TO_LOSE;
            }
        }
        return new Estimate(through, poisonThrough, commanderLethal);
    }
}
