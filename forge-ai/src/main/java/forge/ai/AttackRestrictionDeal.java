package forge.ai;

import java.util.ArrayList;
import java.util.List;

import forge.game.GameRules;
import forge.game.GameType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.combat.Combat;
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
        // attack-trigger and attacking-only bonuses, which apply even when blocked
        private final int attackBonus;
        // extra bonus from AttackerUnblocked triggers
        private final int unblockedBonus;
        // damage if unblocked, including that bonus
        private final int unblockedDamage;
        private final int minBlockers;
        private final List<Card> compatibleBlockers = new ArrayList<>();
        private final List<Card> assignedBlockers = new ArrayList<>();
        private final boolean assignsAsUnblocked;
        private final boolean canBeBlocked;

        private Attack(final Card attacker, final Player defender, final boolean thisTurn, final int attackBonus,
                final int unblockedBonus, final List<Card> potentialBlockers) {
            this.attacker = attacker;
            this.attackBonus = attackBonus;
            this.unblockedBonus = unblockedBonus;
            // blocked damage excludes the unblocked bonus
            damage = Math.max(0, ComputerUtilCombat.getAttack(attacker)
                    + (attacker.hasDoubleStrike() ? attackBonus * 2 : attackBonus));
            final int allBonus = attackBonus + unblockedBonus;
            unblockedDamage = Math.max(0, ComputerUtilCombat.getAttack(attacker)
                    + (attacker.hasDoubleStrike() ? allBonus * 2 : allBonus));
            minBlockers = CombatUtil.getMinNumBlockersForAttacker(attacker, defender);
            assignsAsUnblocked = StaticAbilityAssignCombatDamageAsUnblocked
                    .assignCombatDamageAsUnblocked(attacker, false)
                    || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker, true);
            for (final Card blocker : potentialBlockers) {
                // next turn a tapped blocker counts only if it can untap
                final boolean available = thisTurn || !blocker.isTapped() || blocker.canUntap(defender, true);
                if (available && CombatUtil.canBlock(attacker, blocker, !thisTurn)) {
                    compatibleBlockers.add(blocker);
                }
            }
            // blocking one that assigns as unblocked only helps by stopping its unblocked triggers
            canBeBlocked = (!assignsAsUnblocked || unblockedBonus > 0) && minBlockers > 0
                    && compatibleBlockers.size() >= minBlockers
                    && CombatUtil.canAttackerBeBlockedWithAmount(attacker, minBlockers, defender);
        }

        /** Prefer assigning scarce blockers to the attackers with the fewest alternatives. */
        private int blockSlack() {
            return canBeBlocked ? compatibleBlockers.size() - minBlockers : Integer.MAX_VALUE;
        }

        // its damage gets to the player: nothing blocks it, or it may ignore the blockers
        private boolean reachesPlayer() {
            return assignsAsUnblocked || assignedBlockers.isEmpty();
        }

        // the unblocked bonus is lost to any blocker
        private int bonusToPlayer() {
            return assignedBlockers.isEmpty() ? attackBonus + unblockedBonus : attackBonus;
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

    // damage that makes the defender lose life after blocks
    private static int lifeDamageThrough(final Attack attack, final Player defender) {
        if (attack.reachesPlayer()) {
            // also handles double strike and damage prevention
            return ComputerUtilCombat.damageIfUnblocked(attack.attacker, defender, null, false, attack.bonusToPlayer());
        }
        if (attack.attacker.hasKeyword(Keyword.TRAMPLE) && !attack.attacker.isInfectDamage(defender)
                && defender.canLoseLife()) {
            return trampleDamageThrough(attack, defender);
        }
        return 0;
    }

    // trample damage that gets past the blockers, after prevention and replacement
    private static int trampleDamageThrough(final Attack attack, final Player defender) {
        final int damage = Math.max(0, attack.damage
                - ComputerUtilCombat.totalShieldDamage(attack.attacker, attack.assignedBlockers));
        if (damage == 0 || ComputerUtilCombat.isCombatDamagePrevented(attack.attacker, defender, damage)) {
            return 0;
        }
        return ComputerUtilCombat.predictDamageTo(defender, damage, attack.attacker, true);
    }

    // combat damage that reaches the defender, as life loss or poison
    private static int combatDamageThrough(final Attack attack, final Player defender) {
        final Card attacker = attack.attacker;
        if (attack.reachesPlayer()) {
            // like damageIfUnblocked, but Infect damage still counts as commander damage
            int damage = attacker.getNetCombatDamage();
            if (ComputerUtilCombat.isCombatDamagePrevented(attacker, defender, damage)) {
                return 0;
            }
            damage += attack.bonusToPlayer();
            final int dealt = ComputerUtilCombat.predictDamageTo(defender, damage, attacker, true);
            return attacker.hasDoubleStrike() ? dealt * 2 : dealt;
        }
        if (!attacker.hasKeyword(Keyword.TRAMPLE)) {
            return 0;
        }
        return trampleDamageThrough(attack, defender);
    }

    // poison counters that reach the defender after blocks
    private static int poisonThrough(final Attack attack, final Player defender) {
        if (!defender.canReceiveCounters(CounterEnumType.POISON)) {
            return 0;
        }
        if (attack.reachesPlayer()) {
            return ComputerUtilCombat.poisonIfUnblocked(attack.attacker, defender, attack.bonusToPlayer());
        }
        if (!attack.attacker.hasKeyword(Keyword.TRAMPLE)) {
            return 0;
        }

        final int trampleDamage = trampleDamageThrough(attack, defender);
        if (trampleDamage == 0) {
            return 0;
        }
        int poison = attack.attacker.isInfectDamage(defender) ? trampleDamage : 0;
        poison += ComputerUtilCombat.predictExtraPoisonWithDamage(attack.attacker, defender, trampleDamage);
        return poison;
    }

    // commander damage from one commander that loses the game
    private static final int COMMANDER_DAMAGE_TO_LOSE = 21;

    // same formats as Player.addDamage
    private static boolean commanderDamageApplies(final Player defender) {
        final GameRules rules = defender.getGame().getRules();
        return rules.hasAppliedVariant(GameType.Commander)
                && !(rules.hasAppliedVariant(GameType.Oathbreaker) || rules.hasAppliedVariant(GameType.TinyLeaders)
                || rules.hasAppliedVariant(GameType.Brawl) || rules.hasAppliedVariant(GameType.DuelCommander));
    }

    // what the attackers get through after the best blocks
    private static final class Estimate {
        private final int through;
        private final int poisonThrough;
        // one commander reaches 21 in total
        private final boolean commanderLethal;
        // one commander gets a large part of what it still needs
        private final boolean commanderProgress;

        private Estimate(final int through, final int poisonThrough, final boolean commanderLethal,
                final boolean commanderProgress) {
            this.through = through;
            this.poisonThrough = poisonThrough;
            this.commanderLethal = commanderLethal;
            this.commanderProgress = commanderProgress;
        }

        // worth more than a card
        private boolean significant(final Player defender) {
            final int poisonLeft = defender.getGame().getRules().getPoisonCountersToLose() - defender.getPoisonCounters();
            return commanderProgress || isSignificant(through, defender.getLife())
                    || isSignificant(poisonThrough, poisonLeft);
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

    // significant: a quarter of what is left before losing that way, at least 3
    private static boolean isSignificant(final int amount, final int left) {
        return amount >= Math.max(3, left / 4);
    }

    /**
     * @param ai the player who may take the deal
     * @param offerer the player whose permanents ai could not attack after taking it
     * @return whether the deal is worth taking: the attack it gives up is small
     */
    public static boolean worthTaking(final Player ai, final Player offerer) {
        return worthTaking(ai, offerer, false, true);
    }

    // for bans on attacking anyone: judges the given defender, thisTurn meaning the attack about to be declared
    public static boolean worthTakingForGlobalAttackRestriction(final Player ai, final Player offerer,
            final boolean thisTurn) {
        return worthTaking(ai, offerer, thisTurn, false);
    }

    private static boolean worthTaking(final Player ai, final Player offerer, final boolean thisTurn,
            final boolean requirePreferredDefender) {
        if (offerer == null || ai.equals(offerer) || !ai.isOpponentOf(offerer)) {
            return true; // nothing is given up
        }
        if (requirePreferredDefender && ai.getOpponents().size() > 1
                && !offerer.equals(AiAttackController.choosePreferredDefenderPlayer(ai))) {
            return true; // another opponent is the better target anyway
        }
        final Estimate estimate = estimate(ai, offerer, thisTurn);
        if (estimate == null) {
            return true;
        }
        if (estimate.lethal(offerer)) {
            return false;
        }
        return !estimate.significant(offerer);
    }

    // lethal even after the best blocks
    public static boolean attackIsLethal(final Player ai, final Player defender, final boolean thisTurn) {
        if (defender == null || !ai.isOpponentOf(defender)) {
            return false;
        }
        final Estimate estimate = estimate(ai, defender, thisTurn);
        return estimate != null && estimate.lethal(defender);
    }

    // null when none of the creatures of ai can attack
    private static Estimate estimate(final Player ai, final Player offerer, final boolean thisTurn) {
        // next turn it is untapped and no longer sick: what can attack then is what would stay at home
        final List<Attack> attacks = new ArrayList<>();
        final List<Card> plannedAttackers = new ArrayList<>();
        // this turn, permanents that can become creatures count too
        final List<Card> potentialAttackers = thisTurn
                ? AiAttackController.getPotentialCombatCreatures(ai) : ai.getCreaturesInPlay();
        for (final Card c : potentialAttackers) {
            final boolean canAttack = thisTurn ? CombatUtil.canAttack(c, offerer) : CombatUtil.canAttackNextTurn(c, offerer);
            if (canAttack) {
                // zero-power attackers stay: their triggers can pump others
                plannedAttackers.add(c);
            }
        }
        if (plannedAttackers.isEmpty()) {
            return null;
        }
        // one blocker snapshot for compatibility and assignment
        final List<Card> potentialBlockers = thisTurn
                ? AiAttackController.getPotentialCombatCreatures(offerer) : offerer.getCreaturesInPlay();
        // nothing is declared yet, so predict triggers from the whole group
        final Combat forecast = new Combat(ai);
        for (final Card attacker : plannedAttackers) {
            // the unblocked bonus is kept apart until blocks are assigned
            final int attackBonus = ComputerUtilCombat.attackerDamageBonus(attacker, forecast, false,
                    plannedAttackers, offerer, false);
            final int unblockedBonus = ComputerUtilCombat.attackerDamageBonus(attacker, forecast, false,
                    plannedAttackers, offerer, true) - attackBonus;
            final Attack attack = new Attack(attacker, offerer, thisTurn, attackBonus, unblockedBonus, potentialBlockers);
            // an attacker may deal damage only when it isn't blocked
            if (attack.damage > 0 || attack.unblockedDamage > 0) {
                attacks.add(attack);
            }
        }
        if (attacks.isEmpty()) {
            return null;
        }

        // Process attackers with the fewest legal blocking options first, breaking ties by damage. This avoids
        // spending a flexible blocker on an attacker that has no alternative blocker.
        attacks.sort((left, right) -> {
            // blockers go last to attackers whose damage they can't stop
            final int stoppable = Boolean.compare(left.assignsAsUnblocked, right.assignsAsUnblocked);
            if (stoppable != 0) {
                return stoppable;
            }
            final int slack = Integer.compare(left.blockSlack(), right.blockSlack());
            return slack != 0 ? slack : Integer.compare(right.unblockedDamage, left.unblockedDamage);
        });

        final List<Card> availableBlockers = new ArrayList<>(potentialBlockers);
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
            if (attack.attacker.hasKeyword(Keyword.TRAMPLE) && !attack.assignsAsUnblocked) {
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
        boolean commanderProgress = false;
        final boolean commanderDamage = commanderDamageApplies(offerer);
        for (final Attack attack : attacks) {
            through += lifeDamageThrough(attack, offerer);
            poisonThrough += poisonThrough(attack, offerer);
            if (commanderDamage && attack.attacker.isCommander()) {
                // commander damage is tracked per commander
                final Card commander = attack.attacker.getRealCommander();
                final int damage = combatDamageThrough(attack, offerer);
                if (commander != null && damage > 0) {
                    final int left = COMMANDER_DAMAGE_TO_LOSE - offerer.getCommanderDamage(commander);
                    commanderLethal |= damage >= left;
                    commanderProgress |= isSignificant(damage, left);
                }
            }
        }
        return new Estimate(through, poisonThrough, commanderLethal, commanderProgress);
    }
}
