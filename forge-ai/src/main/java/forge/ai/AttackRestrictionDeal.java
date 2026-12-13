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
        /** Bonuses from attack triggers and attacking-only static effects, which still apply when blocked. */
        private final int attackBonus;
        /** Additional bonuses from AttackerUnblocked triggers, which apply only if no blocker is assigned. */
        private final int unblockedBonus;
        /** Damage if it is not blocked, including the bonus that needs that. */
        private final int unblockedDamage;
        private final int minBlockers;
        private final List<Card> compatibleBlockers = new ArrayList<>();
        private final List<Card> assignedBlockers = new ArrayList<>();
        private final boolean canBeBlocked;

        private Attack(final Card attacker, final Player defender, final boolean thisTurn, final int attackBonus,
                final int unblockedBonus, final List<Card> potentialBlockers) {
            this.attacker = attacker;
            this.attackBonus = attackBonus;
            this.unblockedBonus = unblockedBonus;
            // Block assignment must not rely on a bonus that only triggers if no blocker is declared.
            damage = Math.max(0, ComputerUtilCombat.getAttack(attacker)
                    + (attacker.hasDoubleStrike() ? attackBonus * 2 : attackBonus));
            final int allBonus = attackBonus + unblockedBonus;
            unblockedDamage = Math.max(0, ComputerUtilCombat.getAttack(attacker)
                    + (attacker.hasDoubleStrike() ? allBonus * 2 : allBonus));
            minBlockers = CombatUtil.getMinNumBlockersForAttacker(attacker, defender);
            final boolean assignsAsUnblocked = StaticAbilityAssignCombatDamageAsUnblocked
                    .assignCombatDamageAsUnblocked(attacker, false)
                    || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker, true);
            // This list is also the source for blocker assignment later in estimate().
            for (final Card blocker : potentialBlockers) {
                // The current-turn overload rejects phased-out blockers and honours "can block while tapped".
                // For a next-turn forecast, a tapped creature is available only if it can untap by then.
                final boolean available = thisTurn || !blocker.isTapped() || blocker.canUntap(defender, true);
                if (available && CombatUtil.canBlock(attacker, blocker, !thisTurn)) {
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
            return ComputerUtilCombat.damageIfUnblocked(attack.attacker, defender, null, false,
                    attack.attackBonus + attack.unblockedBonus);
        }
        if (attack.attacker.hasKeyword(Keyword.TRAMPLE) && !attack.attacker.isInfectDamage(defender)
                && defender.canLoseLife()) {
            return predictedTrampleDamageThrough(attack, defender);
        }
        return 0;
    }

    /** Total combat damage left over after the assigned blockers, including the predicted attack-trigger bonus. */
    private static int trampleDamageThrough(final Attack attack) {
        return Math.max(0, attack.damage
                - ComputerUtilCombat.totalShieldDamage(attack.attacker, attack.assignedBlockers));
    }

    /** Damage actually reaching the player after trample assignment and damage prevention/replacement. */
    private static int predictedTrampleDamageThrough(final Attack attack, final Player defender) {
        final int damage = trampleDamageThrough(attack);
        if (damage == 0 || ComputerUtilCombat.isCombatDamagePrevented(attack.attacker, defender, damage)) {
            return 0;
        }
        return ComputerUtilCombat.predictDamageTo(defender, damage, attack.attacker, true);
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
            damage += attack.attackBonus + attack.unblockedBonus;
            final int dealt = ComputerUtilCombat.predictDamageTo(defender, damage, attacker, true);
            return attacker.hasDoubleStrike() ? dealt * 2 : dealt;
        }
        if (!attacker.hasKeyword(Keyword.TRAMPLE)) {
            return 0;
        }
        return predictedTrampleDamageThrough(attack, defender);
    }

    /** Poison counters that reach the defending player after the selected blocks. */
    private static int poisonThrough(final Attack attack, final Player defender) {
        if (!defender.canReceiveCounters(CounterEnumType.POISON)) {
            return 0;
        }
        if (attack.assignedBlockers.isEmpty()) {
            return ComputerUtilCombat.poisonIfUnblocked(attack.attacker, defender,
                    attack.attackBonus + attack.unblockedBonus);
        }
        if (!attack.attacker.hasKeyword(Keyword.TRAMPLE)) {
            return 0;
        }

        final int trampleDamage = predictedTrampleDamageThrough(attack, defender);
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
        return rules.hasAppliedVariant(GameType.Commander)
                && !(rules.hasAppliedVariant(GameType.Oathbreaker) || rules.hasAppliedVariant(GameType.TinyLeaders)
                || rules.hasAppliedVariant(GameType.Brawl) || rules.hasAppliedVariant(GameType.DuelCommander));
    }

    /** The damage and poison that the attackers get through after the best blocks, and the commander damage among it. */
    private static final class Estimate {
        private final int through;
        private final int poisonThrough;
        /** Whether one attacking commander reaches 21 commander damage, counting what it has already dealt. */
        private final boolean commanderLethal;
        /** Whether one attacking commander gets a large enough part of what it still needs to reach 21. */
        private final boolean commanderProgress;

        private Estimate(final int through, final int poisonThrough, final boolean commanderLethal,
                final boolean commanderProgress) {
            this.through = through;
            this.poisonThrough = poisonThrough;
            this.commanderLethal = commanderLethal;
            this.commanderProgress = commanderProgress;
        }

        /** Whether the attack advances any way of winning enough to be worth more than a card. */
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

    /**
     * The same bar for life, poison and commander damage: at least a quarter of what the defender has left before losing
     * that way, and never less than 3.
     */
    private static boolean isSignificant(final int amount, final int left) {
        return amount >= Math.max(3, left / 4);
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
        return worthTaking(ai, offerer, thisTurn, true);
    }

    /**
     * Peace in Our Time prevents attacking any opponent, so evaluate the already selected attack target without
     * selecting a preferred defender again. The ordinary attack-restriction deals remain opponent-specific.
     */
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
        final List<Card> plannedAttackers = new ArrayList<>();
        // On the current turn, include permanents that can become creatures before combat. This also accounts for
        // crew costs by removing the creatures that must tap to crew a Vehicle.
        final List<Card> potentialAttackers = thisTurn
                ? AiAttackController.getPotentialCombatCreatures(ai) : ai.getCreaturesInPlay();
        for (final Card c : potentialAttackers) {
            final boolean canAttack = thisTurn ? CombatUtil.canAttack(c, offerer) : CombatUtil.canAttackNextTurn(c, offerer);
            if (canAttack) {
                // Keep zero-power attackers in the group: an attack trigger on one of them can pump another attacker.
                plannedAttackers.add(c);
            }
        }
        if (plannedAttackers.isEmpty()) {
            return null;
        }
        // Reuse one potential-blocker snapshot for both compatibility checks and blocker assignment.
        final List<Card> potentialBlockers = thisTurn
                ? AiAttackController.getPotentialCombatCreatures(offerer) : offerer.getCreaturesInPlay();
        // At beginning of combat there are no declared attackers yet. Predict attack triggers from the whole group
        // that can attack together rather than relying on the live combat snapshot.
        final Combat forecast = new Combat(ai);
        for (final Card attacker : plannedAttackers) {
            // The baseline excludes AttackerUnblocked effects. Those are predicted separately and are used only
            // after blocker assignment confirms that this attacker is actually unblocked.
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
        boolean commanderProgress = false;
        final boolean commanderDamage = commanderDamageApplies(offerer);
        for (final Attack attack : attacks) {
            through += lifeDamageThrough(attack, offerer);
            poisonThrough += poisonThrough(attack, offerer);
            if (commanderDamage && attack.attacker.isCommander()) {
                // commander damage is kept per commander and, unlike life, is not reduced by what the others deal
                final Card commander = attack.attacker.getRealCommander();
                final int damage = combatDamageThrough(attack, offerer);
                if (commander != null && damage > 0) {
                    // each commander has its own total: what it dealt before shrinks what is left to deal
                    final int left = COMMANDER_DAMAGE_TO_LOSE - offerer.getCommanderDamage(commander);
                    commanderLethal |= damage >= left;
                    commanderProgress |= isSignificant(damage, left);
                }
            }
        }
        return new Estimate(through, poisonThrough, commanderLethal, commanderProgress);
    }
}
