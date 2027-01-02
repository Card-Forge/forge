/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.ai;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.ai.ability.ChangeZoneAi;
import forge.ai.simulation.ExtraCombatPlan;
import forge.ai.simulation.LegalityGuard;
import org.apache.commons.lang3.StringUtils;
import forge.ai.ability.AnimateAi;
import forge.game.GameEntity;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.ProtectEffect;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.combat.GlobalAttackRestrictions;
import forge.game.cost.Cost;
import forge.game.cost.CostPart;
import forge.game.cost.CostPayment;
import forge.game.cost.CostSacrifice;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.keyword.Protection;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.mana.ManaPool;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityPredicates;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityAssignCombatDamageAsUnblocked;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.zone.ZoneType;
import forge.util.*;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;

import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.mutable.MutableInt;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.concurrent.atomic.AtomicInteger;


/**
 * <p>
 * ComputerUtil_Attack2 class.
 * </p>
 *
 * @author Forge
 * @version $Id$
 */
public class AiAttackController {

    // possible attackers and blockers
    private List<Card> attackers;
    private List<Card> blockers;

    private List<Card> oppList; // holds human player creatures
    private List<Card> myList; // holds computer creatures

    private final Player ai;
    private Player defendingOpponent;
    // set when only one given creature is being judged, so a change of defender doesn't add the others
    private Card onlyAttacker;
    // blockers a caller took out with removeBlocker, which must stay out when the defender changes
    private final List<Card> removedBlockers = new ArrayList<>();

    private int aiAggression = 0; // how aggressive the ai is attack will be depending on circumstances
    private final boolean nextTurn; // include creature that can only attack/block next turn

    /**
     * <p>
     * Constructor for ComputerUtil_Attack2.
     * </p>
     *
     */
    public AiAttackController(final Player ai) {
        this(ai, false);
    } // constructor

    public AiAttackController(final Player ai, boolean nextTurn) {
        this.ai = ai;
        defendingOpponent = choosePreferredDefenderPlayer(ai, true);
        myList = ai.getCreaturesInPlay();
        this.nextTurn = nextTurn;
        refreshCombatants(defendingOpponent);
    } // overloaded constructor to evaluate attackers that should attack next turn

    /** Evaluates attack triggers against the exact set of attackers chosen by a simulation. */
    private AiAttackController(final Player ai, final Collection<Card> plannedAttackers) {
        this.ai = ai;
        this.nextTurn = false;
        this.attackers = new ArrayList<>(plannedAttackers);
    }

    /** An extra attack on {@code defender}, planned with only the {@code free} creatures that earlier passes left at home. */
    private AiAttackController(final Player ai, final Player defender, final List<Card> free, final boolean nextTurn, final Combat combat) {
        this.ai = ai;
        this.nextTurn = nextTurn;
        defendingOpponent = defender;
        myList = CardLists.filter(ai.getCreaturesInPlay(), c -> !combat.isAttacking(c));
        cleared = free;
        refreshCombatants(defender);
        attackers.retainAll(free);
    }

    public AiAttackController(final Player ai, Card attacker) {
        this.ai = ai;
        defendingOpponent = choosePreferredDefenderPlayer(ai, true);
        this.oppList = getOpponentCreatures(defendingOpponent);
        myList = ai.getCreaturesInPlay();
        this.nextTurn = false;
        this.onlyAttacker = attacker;
        this.attackers = new ArrayList<>();
        if (CombatUtil.canAttack(attacker, defendingOpponent) && !isPointlessAttackOnProtectedPlayer(attacker, defendingOpponent)) {
            attackers.add(attacker);
        }
        this.blockers = getPossibleBlockers(oppList, this.attackers, this.nextTurn);
    } // overloaded constructor to evaluate single specified attacker

    void refreshCombatants(GameEntity defender) {
        if (defender instanceof Card card && card.isBattle()) {
            this.oppList = getOpponentCreatures(card.getProtectingPlayer());
        } else {
            this.oppList = getOpponentCreatures(defendingOpponent);
        }
        this.oppList.removeAll(removedBlockers);
        this.attackers = new ArrayList<>();
        for (Card c : myList) {
            if (onlyAttacker != null && c != onlyAttacker) {
                continue;
            }
            if (canAttackWrapper(c, defender) && !isPointlessAttackOnProtectedPlayer(c, defender)) {
                attackers.add(c);
            }
        }
        this.blockers = getPossibleBlockers(oppList, this.attackers, this.nextTurn);
    }

    /**
     * Attacking is legal into a player with protection (e.g. Teferi's Protection: protection from everything), but
     * every point of damage is prevented, so the attack gains nothing and only exposes the creature. Creatures that
     * have to attack anyway stay in the list.
     */
    private boolean isPointlessAttackOnProtectedPlayer(final Card attacker, final GameEntity defender) {
        if (nextTurn || !(defender instanceof Player) || attacker.getSVar("MustAttack").equals("True")) {
            return false;
        }
        return isDamageProtected((Player) defender, attacker);
    }

    /** @return true if the player has protection (from everything, a colour, a type ...) that prevents damage from the source. */
    public static boolean isDamageProtected(final Player p, final Card source) {
        for (final KeywordInterface kw : p.getKeywords()) {
            final String orig = kw.getOriginal();
            if (!orig.startsWith("Protection")) {
                continue;
            }
            final String valid = Protection.getProtectionValid(orig, true);
            // getProtectionValid is a comma list ("Card.ControlledBy Player.PlayerUID_1,Emblem.ControlledBy ..."): one restriction each
            if (valid.isEmpty() || source.isValid(valid.split(","), p, p.getKeywordCard(), null)) {
                return true;
            }
        }
        return false;
    }

    public static List<Card> getOpponentCreatures(final Player defender) {
        return getPotentialCombatCreatures(defender);
    }

    // Creatures the player can field this combat, counting what it can animate, crew or transform.
    public static List<Card> getPotentialCombatCreatures(final Player player) {
        // payment probes write to the AI's shared cost memory, so save it and put it back afterwards
        final CardCollection previousTappedCosts = remembered(player, AiCardMemory.MemorySet.PAYS_TAP_COST);
        final CardCollection previousSacrificeCosts = remembered(player, AiCardMemory.MemorySet.PAYS_SAC_COST);
        final Set<ManaCostBeingPaid> unpaidCosts = AiCardMemory.getMemorySet(player, AiCardMemory.MemorySetMana.UNPAID_COSTS);
        final List<ManaCostBeingPaid> previousUnpaidCosts = unpaidCosts == null ? null : new ArrayList<>(unpaidCosts);
        try {
            return getPotentialCombatCreaturesInternal(player, previousTappedCosts, previousSacrificeCosts);
        } finally {
            restore(player, AiCardMemory.MemorySet.PAYS_TAP_COST, previousTappedCosts);
            restore(player, AiCardMemory.MemorySet.PAYS_SAC_COST, previousSacrificeCosts);
            if (unpaidCosts != null) {
                unpaidCosts.clear();
                unpaidCosts.addAll(previousUnpaidCosts);
            }
        }
    }

    private static CardCollection remembered(final Player player, final AiCardMemory.MemorySet set) {
        final Set<Card> cards = AiCardMemory.getMemorySet(player, set);
        return cards == null ? new CardCollection() : new CardCollection(cards);
    }

    private static void restore(final Player player, final AiCardMemory.MemorySet set, final Iterable<Card> cards) {
        AiCardMemory.clearMemorySet(player, set);
        for (final Card card : cards) {
            AiCardMemory.rememberCard(player, card, set);
        }
    }

    private static List<Card> getPotentialCombatCreaturesInternal(final Player player,
            final Collection<Card> reservedTappedCards, final Collection<Card> reservedSacrificedCards) {
        final List<Card> defenders = player.getCreaturesInPlay();
        // payment sources carry over: what paid for one projection is not free for the next
        final CardCollection usedManaSources = new CardCollection();
        final List<Mana> usedFloatingMana = new ArrayList<>();
        final MutableInt committedLife = new MutableInt();
        final CardCollection tappedCombatants = new CardCollection(reservedTappedCards);
        final CardCollection sacrificedCombatants = new CardCollection(reservedSacrificedCards);
        final Map<Card, Card> projectedCreatures = new HashMap<>();
        defenders.removeIf(d -> tappedCombatants.contains(d) || sacrificedCombatants.contains(d));
        final Predicate<Card> canAnimate = c -> !c.isTapped() && !c.isCreature() && !c.isPlaneswalker();

        for (final Card c : CardLists.filter(player.getCardsIn(ZoneType.Battlefield), canAnimate)) {
            if (sacrificedCombatants.contains(c)) {
                continue;
            }
            for (final SpellAbility sa : IterableUtil.filter(c.getSpellAbilities(), SpellAbilityPredicates.isApi(ApiType.Animate))) {
                if (sa.usesTargeting() || !"Self".equals(sa.getParamOrDefault("Defined", "Self"))) {
                    continue;
                }
                sa.setActivatingPlayer(player);
                if (!canActivateForForecast(sa, player)) {
                    continue;
                }
                if (!reserveProjectedCombatResources(player, sa, usedManaSources, usedFloatingMana, committedLife,
                        tappedCombatants, sacrificedCombatants, projectedCreatures, defenders)) {
                    if (sacrificedCombatants.contains(c)) {
                        break;
                    }
                    continue;
                }

                final Card animatedCopy = AnimateAi.becomeAnimated(c, sa);
                if (animatedCopy.isCreature()) {
                    // a source that paid for itself stays tapped
                    if (tappedCombatants.contains(c)) {
                        animatedCopy.setTapped(true);
                    }
                    defenders.add(animatedCopy);
                    projectedCreatures.put(c, animatedCopy);
                    break;
                }
            }
            // drop creatures tapped to pay, but keep projected ones, which are marked tapped
            defenders.removeIf(d -> tappedCombatants.contains(d) && !projectedCreatures.containsKey(d));
            defenders.removeAll(sacrificedCombatants);

            // Transform (e.g. Incubator tokens), with the same payment accounting
            for (final SpellAbility sa : IterableUtil.filter(c.getSpellAbilities(), SpellAbilityPredicates.isApi(ApiType.SetState))) {
                if (sacrificedCombatants.contains(c)) {
                    break;
                }
                sa.setActivatingPlayer(player);
                if (!canActivateForForecast(sa, player)) {
                    continue;
                }
                final Card transformedCopy = ComputerUtilCombat.canTransform(c);
                if (!transformedCopy.isCreature()) {
                    continue;
                }
                if (!reserveProjectedCombatResources(player, sa, usedManaSources, usedFloatingMana, committedLife,
                        tappedCombatants, sacrificedCombatants, projectedCreatures, defenders)) {
                    if (sacrificedCombatants.contains(c)) {
                        break;
                    }
                    continue;
                }
                if (tappedCombatants.contains(c)) {
                    transformedCopy.setTapped(true);
                }
                defenders.add(transformedCopy);
                projectedCreatures.put(c, transformedCopy);
                break;
            }
        }
        return defenders;
    }

    // whether the player could activate and pay the ability right now
    private static boolean canActivateForForecast(final SpellAbility sa, final Player player) {
        if (!sa.canPlay() || !sa.checkRestrictions(sa.getHostCard(), player)
                || !CostPayment.canPayAdditionalCosts(sa.getPayCosts(), sa, false, player)) {
            return false;
        }
        // canPayCost never counts the host's own mana ability
        return ComputerUtilCost.canPayCost(sa, player, false) || ComputerUtilMana.getManaAbilitiesToPayWithHost(
                ComputerUtilMana.calculateManaCost(sa.getPayCosts(), sa, player, true, 0, false),
                sa, player, false, new CardCollection(), null,
                new CardCollection(), new CardCollection(), 0) != null;
    }

    // reserves what the activation consumes; nothing is kept when any part of the cost fails
    private static boolean reserveProjectedCombatResources(final Player player, final SpellAbility ability,
            final CardCollection usedManaSources, final List<Mana> usedFloatingMana, final MutableInt committedLife,
            final CardCollection tappedCombatants, final CardCollection sacrificedCombatants,
            final Map<Card, Card> projectedCreatures, final List<Card> projectedCombatants) {
        final Card source = ability.getHostCard();
        // an earlier projection may have tapped the host already
        if (ability.getPayCosts().hasTapCost() && tappedCombatants.contains(source)) {
            return false;
        }
        // life paid by earlier projections can't be paid again
        if (!ComputerUtilMana.canPayTestLifeCost(player, ability, committedLife.intValue())) {
            return false;
        }
        int lifeSpent = committedLife.intValue() + ComputerUtilMana.getLifeCost(ability);
        final CardCollection tappedForActivation = new CardCollection(tappedCombatants);
        // choose tap-type costs first so those creatures cannot also tap for mana
        if (!ComputerUtilCost.checkTapTypeCost(player, ability.getPayCosts(), source, ability, tappedForActivation)) {
            return false;
        }
        final ManaCostBeingPaid cost = ComputerUtilMana.calculateManaCost(
                ability.getPayCosts(), ability, player, true, 0, false);
        final CardCollection unavailableSources = new CardCollection();
        unavailableSources.addAll(usedManaSources);
        unavailableSources.addAll(sacrificedCombatants);
        unavailableSources.addAll(tappedForActivation);

        // the host pays only if nothing else can
        final ManaPool manaPool = player.getManaPool();
        final List<Mana> temporarilyRemovedFloatingMana = new ArrayList<>();
        for (final Mana mana : usedFloatingMana) {
            if (manaPool.removeManaNoEvent(mana)) {
                temporarilyRemovedFloatingMana.add(mana);
            }
        }

        // test payments refund floating mana, so hide what earlier projections already spent
        final List<Mana> newlyUsedFloatingMana = new ArrayList<>();
        List<SpellAbility> manaPayment;
        try {
            manaPayment = ComputerUtilMana.getManaAbilitiesToPayCost(
                    cost, ability, player, false, unavailableSources, newlyUsedFloatingMana,
                    tappedForActivation, sacrificedCombatants, lifeSpent);
            if (manaPayment == null) {
                newlyUsedFloatingMana.clear();
                manaPayment = ComputerUtilMana.getManaAbilitiesToPayWithHost(
                        cost, ability, player, false, unavailableSources, newlyUsedFloatingMana,
                        tappedForActivation, sacrificedCombatants, lifeSpent);
            }
        } finally {
            // leave the real mana pool as it was
            for (final Mana mana : temporarilyRemovedFloatingMana) {
                manaPool.addManaNoEvent(mana);
            }
        }
        if (manaPayment == null) {
            return false;
        }

        final CardCollection newlyUsedManaSources = new CardCollection();
        final CardCollection newlySacrificedCombatants = new CardCollection();
        for (final SpellAbility manaAbility : manaPayment) {
            final Card manaSource = manaAbility.getHostCard();
            lifeSpent += ComputerUtilMana.getLifeCost(manaAbility);
            if (!ManaSacrifice.canUseAgainInTest(player, manaAbility)) {
                newlyUsedManaSources.add(manaSource);
            }
            final Cost manaAbilityCost = manaAbility.getPayCosts();
            if (manaAbilityCost != null && manaAbilityCost.hasTapCost()) {
                tappedForActivation.add(manaSource);
            }
            if (manaAbilityCost != null) {
                final CostSacrifice sacrifice = manaAbilityCost.getCostPartByType(CostSacrifice.class);
                if (sacrifice != null && sacrifice.payCostFromSource()) {
                    newlySacrificedCombatants.add(manaSource);
                }
            }
        }

        // mana abilities can tap another permanent, e.g. a tap-type cost
        final Set<Card> tappedForMana = AiCardMemory.getMemorySet(player, AiCardMemory.MemorySet.PAYS_TAP_COST);
        if (tappedForMana != null) {
            tappedForActivation.addAll(tappedForMana);
        }

        // keep earlier sacrifices from being chosen again
        for (final Card alreadySacrificed : sacrificedCombatants) {
            AiCardMemory.rememberCard(player, alreadySacrificed, AiCardMemory.MemorySet.PAYS_SAC_COST);
        }

        // sacrifice costs of the activation itself
        if (!ComputerUtilCost.checkForManaSacrificeCost(player, ability.getPayCosts(), ability, false)) {
            return false;
        }
        final Set<Card> sacrificedForActivation = AiCardMemory.getMemorySet(player, AiCardMemory.MemorySet.PAYS_SAC_COST);
        if (sacrificedForActivation != null) {
            newlySacrificedCombatants.addAll(sacrificedForActivation);
        }
        // only the AI can pick fodder; for others allow just self-sacrifice
        for (final CostPart part : ability.getPayCosts().getCostParts()) {
            if (!(part instanceof CostSacrifice)) {
                continue;
            }
            if (part.payCostFromSource()) {
                newlySacrificedCombatants.add(source);
            } else if (!player.isAI()) {
                return false;
            }
        }

        // the ability's own tap cost leaves the host tapped
        if (ability.getPayCosts().hasTapCost()) {
            tappedForActivation.add(source);
        }

        // commit only now that the whole cost is payable
        usedManaSources.addAll(newlyUsedManaSources);
        usedFloatingMana.addAll(newlyUsedFloatingMana);
        committedLife.setValue(lifeSpent);
        sacrificedCombatants.addAll(newlySacrificedCombatants);
        tappedCombatants.addAll(tappedForActivation);

        for (final Card tapped : tappedForActivation) {
            final Card projected = projectedCreatures.get(tapped);
            if (projected != null) {
                projected.setTapped(true);
            } else {
                projectedCombatants.remove(tapped);
            }
        }
        for (final Card sacrificed : sacrificedCombatants) {
            projectedCombatants.remove(sacrificed);
            final Card projected = projectedCreatures.remove(sacrificed);
            if (projected != null) {
                projectedCombatants.remove(projected);
            }
        }
        return !sacrificedCombatants.contains(source);
    }

    public void removeBlocker(Card blocker) {
        removedBlockers.add(blocker);
        this.oppList.remove(blocker);
        this.blockers.remove(blocker);
    }

    private boolean canAttackWrapper(final Card attacker, final GameEntity defender) {
        if (nextTurn) {
            return CombatUtil.canAttackNextTurn(attacker, defender);
        }
        return CombatUtil.canAttack(attacker, defender);
    }

    /**
     * Choose opponent for AI to attack here. Expand as necessary.
     * No strategy to secure a second place instead, since Forge has no variant for that
     */
    public static Player choosePreferredDefenderPlayer(Player ai) {
        return choosePreferredDefenderPlayer(ai, false);
    }
    public static Player choosePreferredDefenderPlayer(Player ai, boolean forCombatDmg) {
        return choosePreferredDefenderPlayer(ai, forCombatDmg, ai.getOpponents());
    }
    private static Player choosePreferredDefenderPlayer(Player ai, boolean forCombatDmg, PlayerCollection opponents) {
        if (opponents.size() < 2) {
            return opponents.getFirst();
        }

        Map<Player, Integer> threatScores = Maps.newHashMap();
        for (Player opp : opponents) {
            final int life = opp.getLife();
            int score = ComputerUtil.evaluateBoardPosition(ai, opp);
            int lowLifeThreshold = Math.min(20, opp.getStartingLife());
            if (life > 0 && life < lowLifeThreshold) {
                // TODO commander damage
                int lifeDeficit = lowLifeThreshold - life;
                score += lifeDeficit * lifeDeficit;
            }
            if (forCombatDmg) {
                if (opp.isMonarch() && ai.canBecomeMonarch()) {
                    score += 80;
                }
                if (opp.hasInitiative()) {
                    score += 80;
                }
                if (!opp.canLoseLife()) {
                    score -= 100;
                }
                if (opp.cantLoseForZeroOrLessLife()) {
                    score -= 50;
                }
            }
            threatScores.put(opp, score);
        }
        // round away slightly so a single land drop doesn't mean players with earlier turn order are predictably attacked
        // grows with game age since by then threat ranges become less narrow
        int threatLimit = Collections.max(threatScores.values()) - 10 - ai.getGame().getPhaseHandler().getTurn();
        threatScores.values().removeIf(e -> e < threatLimit);
        // TODO should we cache the random for each turn? some functions like shouldPumpCard base their decisions on the assumption who will be attacked
        return Aggregates.random(threatScores.keySet());
    }

    public static List<Card> sortAttackers(final List<Card> in) {
        final List<Card> result = new ArrayList<>();

        // Cards with triggers should come first (for Battle Cry)
        for (final Card attacker : in) {
            for (final Trigger trigger : attacker.getTriggers()) {
                if (trigger.getMode() == TriggerType.Attacks) {
                    result.add(attacker);
                    break;
                }
            }
        }

        for (final Card attacker : in) {
            if (!result.contains(attacker)) {
                result.add(attacker);
            }
        }

        return result;
    }

    /**
     * @return true if a permanent the AI controls prevents the attacker's damage to the defender and replaces it with
     * an effect of its own ("prevent that damage and each opponent mills that many cards").
     */
    private static boolean hasOwnDamageConversion(final Player ai, final Card attacker, final GameEntity defender) {
        for (final Card c : ai.getCardsIn(Arrays.asList(ZoneType.Battlefield, ZoneType.Command))) {
            for (final ReplacementEffect re : c.getReplacementEffects()) {
                // combat damage only ("IsCombat$ False" is for noncombat damage); the valid lists are comma separated and matchesValidParam tries each
                if (re.getMode() == ReplacementType.DamageDone && re.hasParam("ReplaceWith") && !"False".equals(re.getParam("IsCombat"))
                        && re.matchesValidParam("ValidSource", attacker) && re.matchesValidParam("ValidTarget", defender)) {
                    return true;
                }
            }
        }
        return false;
    }

    // Is there any reward for attacking? (for 0/1 creatures there is not)
    /**
     * <p>
     * isEffectiveAttacker.
     * </p>
     *
     * @param attacker
     *            a {@link forge.game.card.Card} object.
     * @param combat
     *            a {@link forge.game.combat.Combat} object.
     * @return a boolean.
     */
    public final boolean isEffectiveAttacker(final Player ai, final Card attacker, final Combat combat, final GameEntity defender) {
        AITimeoutTracker.check();
        // if the attacker will die when attacking don't attack
        if (attacker.getNetToughness() + ComputerUtilCombat.predictToughnessBonusOfAttacker(attacker, null, combat, true) <= 0) {
            return false;
        }

        if ("TRUE".equals(attacker.getSVar("HasAttackEffect"))) {
            return true;
        }

        // Damage opponent if unblocked
        final int dmgIfUnblocked = ComputerUtilCombat.damageIfUnblocked(attacker, defender, combat, true);
        if (dmgIfUnblocked > 0) {
            boolean onlyIfExalted = false;
            if (combat.getAttackers().isEmpty() && countExaltedBonus(ai) > 0
                    && dmgIfUnblocked - countExaltedBonus(ai) == 0) {
                // Make sure we're not counting on the Exalted bonus when the AI is planning to attack with more than one creature
                onlyIfExalted = true;
            }

            if (!onlyIfExalted || this.attackers.size() == 1 || aiAggression == 6 /* 6 is Exalted attack */) {
                return true;
            }
        }
        // The Mindskinner: no damage gets through, but a replacement we control turns it into an effect (a mill), so the attack still does something
        if (defender instanceof Player && hasOwnDamageConversion(ai, attacker, defender)) {
            return true;
        }
        // Poison opponent if unblocked
        if (defender instanceof Player player
                && ComputerUtilCombat.poisonIfUnblocked(attacker, player) > 0) {
            return true;
        }

        // TODO check if that makes sense
        int exalted = countExaltedBonus(ai);
        if (this.attackers.size() == 1 && exalted > 0
                && ComputerUtilCombat.predictDamageTo(defender, exalted, attacker, true) > 0) {
            return true;
        }

        final CardCollectionView controlledByCompy = ai.getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES);
        for (final Card c : controlledByCompy) {
            for (final Trigger trigger : c.getTriggers()) {
                if (ComputerUtilCombat.combatTriggerWillTrigger(attacker, null, trigger, combat, this.attackers)
                        && attackTriggerReaches(attacker, trigger)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether an attack trigger that {@link ComputerUtilCombat#combatTriggerWillTrigger} reports does something for this
     * attacker. That method also reports "Whenever ~ attacks" of a creature that is already attacking for every other
     * candidate (battle cry pumps the others), so a Goblin Guide in the attack would make a 0/4 Spellskite look like
     * worth attacking with. Only an effect that reaches the other attackers may do that.
     */
    static boolean attackTriggerReaches(final Card attacker, final Trigger trigger) {
        if (!TriggerType.Attacks.equals(trigger.getMode()) || !trigger.hasParam("ValidCard")
                || trigger.matchesValidParam("ValidCard", attacker)) {
            return true; // the trigger is about this attacker (or about any attacker): nothing to filter
        }
        for (SpellAbility sa = trigger.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
            if (ApiType.PumpAll.equals(sa.getApi()) || ApiType.PutCounterAll.equals(sa.getApi())) {
                return true;
            }
            // "another target attacking creature gets +X/+X" (Wildwood Mentor), "put two +1/+1 counters on another target
            // attacking creature" (Goliath Truck): a targeted effect reaches this candidate when it is a legal target for it
            if ((ApiType.Pump.equals(sa.getApi()) || ApiType.PutCounter.equals(sa.getApi())) && addsPower(trigger, sa)
                    && canBeTargetedOnceAttacking(attacker, trigger, sa)) {
                return true;
            }
        }
        return false;
    }

    /** Trigger params that decide whether it fires: those of CardTraitBase, Trigger and TriggerAttacks. */
    private static final java.util.Set<String> CONDITION_KEYS = java.util.Set.of(
            "Condition", "CheckDefinedPlayer", "CheckSVar", "CheckSecondSVar", "IsPresent", "IsPresent2",
            "Metalcraft", "Delirium", "Threshold", "Hellbent", "Bloodthirst", "FatefulHour", "Monarch", "Revolt", "Blessing",
            "EnduringStory", "DayTime", "Adamant", "LifeTotal", "ManaSpent", "ManaNotSpent", "ClassLevel",
            "WerewolfTransformCondition", "WerewolfUntransformCondition",
            "APlayerHasMoreLifeThanEachOther", "APlayerHasMostCardsInHand",
            "ResolvedLimit", "ActivationLimit", "GameActivationLimit",
            "Phase", "PhaseCount", "PlayerTurn", "NotPlayerTurn", "OpponentTurn", "FirstCombat", "TurnCount",
            "Attacked", "Alone", "FirstAttack", "DefendingPlayerPoisoned", "AttackDifferentPlayers");

    /** Whether a trigger param decides if it fires (see CONDITION_KEYS). */
    static boolean isConditionKey(final String key) {
        return CONDITION_KEYS.contains(key);
    }

    /**
     * An intervening-if on the trigger, or a condition or "unless" cost on the effect or any ability above it in the chain:
     * whether it removes anything is not known beforehand.
     */
    private static boolean isConditional(final Trigger trigger, final SpellAbility sa) {
        if (trigger.getMapParams().keySet().stream().anyMatch(CONDITION_KEYS::contains)) {
            return true;
        }
        for (SpellAbility link = sa; link != null; link = link.getParent()) {
            if (link.getMapParams().keySet().stream()
                    .anyMatch(key -> key.startsWith("Condition") || "UnlessCost".equals(key))) {
                return true;
            }
        }
        return false;
    }

    /**
     * "Whenever ~ attacks, exile (or return to hand) up to N target creatures/permanents": the blockers that trigger takes out
     * of the way. Only those the AI's targeting really picks, since it may prefer another permanent (its own to blink, a
     * planeswalker or other non-creature), and nothing from a trigger with a condition.
     */
    static CardCollection blockersRemovedByAttackTrigger(final Card attacker, final CardCollectionView blockers,
            final Player defendingPlayer) {
        final CardCollection removed = new CardCollection();
        final Player ai = attacker.getController();
        for (final Trigger trigger : attacker.getTriggers()) {
            if (!TriggerType.Attacks.equals(trigger.getMode()) || !trigger.hasParam("ValidCard")
                    || !trigger.matchesValidParam("ValidCard", attacker)) {
                continue;
            }
            for (SpellAbility sa = trigger.ensureAbility(); sa != null; sa = sa.getSubAbility()) {
                final String dest = sa.getParam("Destination");
                if (!ApiType.ChangeZone.equals(sa.getApi()) || !"Battlefield".equals(sa.getParam("Origin"))
                        || !("Exile".equals(dest) || "Hand".equals(dest)) || !sa.usesTargeting()
                        || isConditional(trigger, sa)) {
                    continue;
                }
                sa.setActivatingPlayer(ai);
                // Which creatures will attack is still open, and that changes what the targeting sees as a blocker. Count only
                // what it picks both when this creature attacks alone and when everything that can attacks with it.
                final CardCollection everyAttacker = CardLists.filter(ai.getCreaturesInPlay(),
                        c -> CombatUtil.canAttack(c, defendingPlayer));
                if (!everyAttacker.contains(attacker)) {
                    everyAttacker.add(attacker);
                }
                final CardCollection alone = ChangeZoneAi.predictAttackTriggerTargets(ai, sa, new CardCollection(attacker),
                        defendingPlayer);
                final CardCollection together = ChangeZoneAi.predictAttackTriggerTargets(ai, sa, everyAttacker,
                        defendingPlayer);
                for (final Card target : alone) {
                    if (together.contains(target) && blockers.contains(target) && !removed.contains(target)) {
                        removed.add(target);
                    }
                }
            }
        }
        return removed;
    }

    /**
     * Whether the effect adds power: only that makes a creature without any worth attacking for (a 0/4 that gets flying from
     * Aerial Guide, a -1/-1, a loyalty or charge counter deal no damage). Power from "+X" is judged by the trigger's source.
     */
    private static boolean addsPower(final Trigger trigger, final SpellAbility sa) {
        final Card host = trigger.getHostCard();
        if (host == null) {
            return false;
        }
        if (ApiType.Pump.equals(sa.getApi())) {
            return amount(host, sa, "NumAtt") > 0;
        }
        final String counterType = sa.getParamOrDefault("CounterType", "");
        return ("P1P1".equals(counterType) || "P2P2".equals(counterType)) && amount(host, sa, "CounterNum") > 0;
    }

    private static int amount(final Card host, final SpellAbility sa, final String param) {
        String value = sa.getParamOrDefault(param, "0").trim();
        if (value.startsWith("+")) {
            value = value.substring(1);
        }
        return AbilityUtils.calculateAmount(host, value, sa);
    }

    /**
     * Whether the candidate would be a legal target of a targeted ability of an attack trigger once it is attacking: the
     * trigger is evaluated while the candidate is still at home, so the "attacking" part of the restriction is left out.
     */
    private static boolean canBeTargetedOnceAttacking(final Card attacker, final Trigger trigger, final SpellAbility sa) {
        if (!sa.usesTargeting() || sa.getTargetRestrictions() == null || trigger.getHostCard() == null) {
            return false;
        }
        final Card host = trigger.getHostCard();
        for (final String valid : sa.getTargetRestrictions().getValidTgts()) {
            if (attacker.isValid(valid.replace(".attacking+", ".").replace("+attacking", "").replace(".attacking", ""), host.getController(), host, sa)) {
                return true;
            }
        }
        return false;
    }

    /**
     * An attacker with no damage to deal and no effect when it attacks (a 0/4 Spellskite) only gets tapped and exposed
     * by attacking. The rollouts of the Monte Carlo attack search must not add it either.
     */
    static boolean isPointlessAttacker(final Player ai, final Card attacker, final GameEntity defender,
                                       final Map<Card, GameEntity> plannedAttackers) {
        // The candidate is not yet attacking, but its teammates' attack triggers can still affect it.
        final Combat otherAttackers = new Combat(ai);
        for (final Map.Entry<Card, GameEntity> entry : plannedAttackers.entrySet()) {
            if (entry.getKey() != attacker) {
                otherAttackers.addAttacker(entry.getKey(), entry.getValue());
            }
        }
        return !new AiAttackController(ai, plannedAttackers.keySet())
                .isEffectiveAttacker(ai, attacker, otherAttackers, defender);
    }

    public final static List<Card> getPossibleBlockers(final List<Card> blockers, final List<Card> attackers, final boolean nextTurn) {
        return CardLists.filter(blockers, c -> canBlockAnAttacker(c, attackers, nextTurn));
    }

    public final static boolean canBlockAnAttacker(final Card c, final List<Card> attackers, final boolean nextTurn) {
        return getCardCanBlockAnAttacker(c, attackers, nextTurn) != null;
    }

    public final static Card getCardCanBlockAnAttacker(final Card c, final List<Card> attackers, final boolean nextTurn) {
        final List<Card> attackerList = new ArrayList<>(attackers);
        if (!c.isCreature()) {
            return null;
        }
        for (final Card attacker : attackerList) {
            if (CombatUtil.canBlock(attacker, c, nextTurn)) {
                return attacker;
            }
        }
        return null;
    }

    // this checks to make sure that the computer player doesn't lose when the human player attacks
    public final List<Card> notNeededAsBlockers(final List<Card> currentAttackers, final List<Card> potentialAttackers) {
        AITimeoutTracker.check();
        // check for time walks
        if (ai.getGame().getPhaseHandler().isPlayerNextTurn(ai)) {
            return potentialAttackers;
        }
        // no need to block (already holding mana to cast fog next turn)
        if (!AiCardMemory.isMemorySetEmpty(ai, AiCardMemory.MemorySet.CHOSEN_FOG_EFFECT)) {
            // Don't send the card that'll do the fog effect to attack, it's unsafe!

            List<Card> toRemove = Lists.newArrayList();
            for (Card c : potentialAttackers) {
                if (AiCardMemory.isRememberedCard(ai, c, AiCardMemory.MemorySet.CHOSEN_FOG_EFFECT)) {
                    toRemove.add(c);
                }
            }
            potentialAttackers.removeAll(toRemove);
            return potentialAttackers;
        }

        if (ai.isCardInPlay("Masako the Humorless")) {
            // "Tapped creatures you control can block as though they were untapped."
            return potentialAttackers;
        }

        final CardCollection notNeededAsBlockers = new CardCollection(potentialAttackers);

        final List<Card> vigilantes = new ArrayList<>();
        for (final Card c : Iterables.concat(currentAttackers, potentialAttackers)) {
            // no need to block if an effect is in play which untaps all creatures
            // (pseudo-Vigilance akin to Awakening or Prophet of Kruphix)
            if (c.hasKeyword(Keyword.VIGILANCE) || ComputerUtilCard.willUntap(ai, c)) {
                vigilantes.add(c);
            } else if (currentAttackers.contains(c)) {
                // already attacking so can't block
                notNeededAsBlockers.add(c);
            }
        }
        // reduce the search space
        final List<Card> opponentsAttackers = CardLists.filter(ai.getOpponents().getCreaturesInPlay(), c -> {
            if (c.hasSVar("EndOfTurnLeavePlay")) {
                return false;
            }
            int dmg = c.getNetCombatDamage();
            if (dmg <= 0 && ComputerUtilCombat.attackerDamageBonus(c, null, true) - dmg <= 0) {
                return false;
            }
            return ComputerUtilCombat.canAttackNextTurn(c);
        });

        // don't hold back creatures that can't block any of the human creatures
        final List<Card> blockers = getPossibleBlockers(potentialAttackers, opponentsAttackers, true);
        if (cleared != null) {
            blockers.removeAll(cleared);
        }

        if (!blockers.isEmpty()) {
            notNeededAsBlockers.removeAll(blockers);

            boolean playAggro = false;
            boolean pilotsNonAggroDeck = false;
            if (ai.getController().isAI()) {
                PlayerControllerAi aic = ((PlayerControllerAi) ai.getController());
                pilotsNonAggroDeck = aic.pilotsNonAggroDeck();
                playAggro = !pilotsNonAggroDeck || aic.getAi().getBoolProperty(AiProps.PLAY_AGGRO);
            }
            // TODO make switchable via AI property
            int thresholdMod = 0;
            int lastAcceptableBaselineLife = 0;
            if (pilotsNonAggroDeck) {
                lastAcceptableBaselineLife = ComputerUtil.predictNextCombatsRemainingLife(ai, playAggro, pilotsNonAggroDeck, 0, notNeededAsBlockers);
                if (!ai.isCardInPlay("Laboratory Maniac")) {
                    // AI is getting milled out
                    thresholdMod += 3 - Math.min(ai.getCardsIn(ZoneType.Library).size(), 3);
                }
                if (aiAggression > 4) {
                    thresholdMod += 1;
                }
            }

            // try to use strongest as attacker first
            CardLists.sortByPowerDesc(blockers);
            // TODO predict the chance a vigilant creature might die if attacking
            blockers.removeAll(vigilantes);

            // a quarter of the remaining time stays for choosing the attack
            final long deadline = System.nanoTime() + AITimeoutTracker.remainingNanos() / 4 * 3;
            if (pilotsNonAggroDeck) {
                for (Card c : blockers) {
                    notNeededAsBlockers.add(c);
                    int currentBaselineLife = remainingLifeWithout(notNeededAsBlockers, playAggro, true, deadline);
                    // AI doesn't know from what it will lose, so it might still keep an unnecessary blocker back sometimes
                    if (currentBaselineLife == Integer.MIN_VALUE) {
                        notNeededAsBlockers.remove(c);
                        break;
                    }

                    int ownAttackerDmg = c.getNetCombatDamage();
                    // TODO maybe add performance switch to skip these predictions?
                    if (c.toughnessAssignsDamage()) {
                        ownAttackerDmg += ComputerUtilCombat.predictToughnessBonusOfAttacker(c, null, null, true);
                    } else {
                        ownAttackerDmg += ComputerUtilCombat.predictPowerBonusOfAttacker(c, null, null, true);
                    }
                    if (c.hasDoubleStrike()) {
                        ownAttackerDmg *= 2;
                    }
                    ownAttackerDmg += thresholdMod;
                    // bail if it would cause AI more life loss from counterattack than the damage it provides as attacker
                    if (Math.abs(currentBaselineLife - lastAcceptableBaselineLife) > ownAttackerDmg) {
                        notNeededAsBlockers.remove(c);
                        // try find more
                        continue;
                    } else if (Math.abs(currentBaselineLife - lastAcceptableBaselineLife) == ownAttackerDmg) {
                        // TODO add non sim-AI property for life trade chance that scales down with amount and when difference increases
                    }
                    lastAcceptableBaselineLife = currentBaselineLife;
                }
            } else {
                // in Aggro Decks AI wants to deal as much damage as it can
                int safe = 0;
                int unsafe = blockers.size() + 1;
                int count = blockers.size();
                // binary search is possible since the safe amounts will be ordered first (barring very niche board states)
                while (safe < count && count < unsafe) {
                    final CardCollection released = new CardCollection(notNeededAsBlockers);
                    released.addAll(blockers.subList(0, count));
                    if (remainingLifeWithout(released, playAggro, false, deadline) == Integer.MIN_VALUE) {
                        unsafe = count;
                    } else {
                        safe = count;
                    }
                    count = safe == 0 && unsafe == blockers.size() ? 1 : (safe + unsafe) / 2;
                }
                notNeededAsBlockers.addAll(blockers.subList(0, safe));
            }
        }

        // these creatures will be available to block anyway
        notNeededAsBlockers.addAll(vigilantes);

        // remove those that were only included to ensure a full picture for the baseline
        notNeededAsBlockers.removeAll(currentAttackers);

        // Increase the total number of blockers needed by 1 if Finest Hour in play
        // (human will get an extra first attack with a creature that untaps)
        // In addition, if the computer guesses it needs no blockers, make sure
        // that it won't be surprised by Exalted
        final int humanExaltedBonus = countExaltedBonus(defendingOpponent);
        int blockersNeeded = potentialAttackers.size() - notNeededAsBlockers.size();

        if (humanExaltedBonus > 0) {
            final boolean finestHour = defendingOpponent.isCardInPlay("Finest Hour");

            if ((blockersNeeded <= 0 || finestHour) && !this.oppList.isEmpty()) {
                // total attack = biggest creature + exalted, *2 if Rafiq is in play
                int humanBasePower = ComputerUtilCombat.getAttack(this.oppList.get(0)) + humanExaltedBonus;
                if (finestHour) {
                    // For Finest Hour, one creature could attack and get the bonus TWICE
                    humanBasePower += humanExaltedBonus;
                }
                final int totalExaltedAttack = defendingOpponent.isCardInPlay("Rafiq of the Many") ? 2 * humanBasePower
                        : humanBasePower;
                if (!ai.cantLoseForZeroOrLessLife() && ai.getLife() - 3 <= totalExaltedAttack) {
                    // We will lose if there is an Exalted attack -- keep one blocker
                    if (blockersNeeded == 0 && !notNeededAsBlockers.isEmpty()) {
                        notNeededAsBlockers.remove(0);
                    }

                    // Finest Hour allows a second Exalted attack: keep a blocker for that too
                    if (finestHour && !notNeededAsBlockers.isEmpty()) {
                        notNeededAsBlockers.remove(0);
                    }
                }
            }
        }
        return notNeededAsBlockers;
    }

    /** {@link ComputerUtil#predictNextCombatsRemainingLife}, which also counts as lost when it can't be predicted by the deadline. */
    private int remainingLifeWithout(final CardCollection excludedBlockers, final boolean serious, final boolean checkDiff, final long deadline) {
        final Object limit = AITimeoutTracker.arm(deadline, false);
        try {
            return ComputerUtil.predictNextCombatsRemainingLife(ai, serious, checkDiff, 0, excludedBlockers);
        } catch (AITimeoutTracker.Expired e) {
            return Integer.MIN_VALUE;
        } finally {
            AITimeoutTracker.disarm(limit);
        }
    }

    public void reinforceWithBanding(final Combat combat) {
        reinforceWithBanding(combat, null);
    }
    public void reinforceWithBanding(final Combat combat, final Card test) {
        AITimeoutTracker.check();
        CardCollection attackers = combat.getAttackers();
        if (attackers.isEmpty()) {
            return;
        }

        // respect global attack constraints
        GlobalAttackRestrictions restrict = combat.getAttackConstraints().getGlobalRestrictions();
        Integer attackMax = restrict.getMax();
        if (attackMax != null && attackMax >= attackers.size()) {
            return;
        }

        List<Card> bandingCreatures = null;
        if (test == null) {
            bandingCreatures = CardLists.filter(myList, card -> card.hasKeyword(Keyword.BANDING) || card.hasKeyword(Keyword.BANDSWITH));

            // filter out anything that can't legally attack or is already declared as an attacker
            bandingCreatures = CardLists.filter(bandingCreatures, card -> !combat.isAttacking(card) && CombatUtil.canAttack(card));

            bandingCreatures = notNeededAsBlockers(attackers, bandingCreatures);
        } else if (test.hasKeyword(Keyword.BANDING) || test.hasKeyword(Keyword.BANDSWITH)) {
            // Test a specific creature for Banding
            bandingCreatures = new CardCollection(test);
        }

        if (bandingCreatures != null) {
            List<String> evasionKeywords = Arrays.asList("Flying", "Horsemanship", "Shadow", "Landwalk:Plains", "Landwalk:Island",
                    "Landwalk:Forest", "Landwalk:Mountain", "Landwalk:Swamp");

            // TODO: Assign to band with the best attacker for now, but needs better logic.
            for (Card c : bandingCreatures) {
                Card bestBand = null;

                if (c.getNetCombatDamage() <= 0) {
                    // Don't band a zero power creature if there's already a banding creature in a band
                    attackers = CardLists.filter(attackers, card -> combat.getBandOfAttacker(card).getAttackers().size() == 1);
                }

                Card bestAttacker = ComputerUtilCard.getBestCreatureAI(attackers);

                // TODO how should this work with multiple bands with other abilities?
                if (c.hasKeyword(Keyword.BANDSWITH)) {
                    for (KeywordInterface kw : c.getKeywords(Keyword.BANDSWITH)) {
                        final String o = kw.getOriginal();
                        String m[] = o.split(":");
                        CardCollection bandPartner = CardLists.getValidCards(attackers, m[1], c.getController(), c, null);
                        bestBand = ComputerUtilCard.getBestCreatureAI(bandPartner);
                        break; // ?
                    }
                } else if (!c.hasAnyKeyword(evasionKeywords) && bestAttacker != null && bestAttacker.hasAnyKeyword(evasionKeywords)) {
                    bestBand = ComputerUtilCard.getBestCreatureAI(CardLists.filter(attackers, card -> !card.hasAnyKeyword(evasionKeywords)));
                } else {
                    bestBand = bestAttacker;
                }

                if (c.getNetCombatDamage() <= 0) {
                    attackers = combat.getAttackers(); // restore the unfiltered attackers
                }

                if (bestBand != null) {
                    GameEntity defender = combat.getDefenderByAttacker(bestBand);

                    Integer bandingMax = ObjectUtils.firstNonNull(attackMax, restrict.getDefenderMax().get(defender));

                    if ((attackMax == null || attackMax > combat.getAttackers().size()) &&
                            (bandingMax == null || bandingMax > combat.getAttackersOf(defender).size())) {
                        if (CombatUtil.canAttack(c, defender)) {
                            combat.addAttacker(c, defender, combat.getBandOfAttacker(bestBand));
                        }
                    }
                }
            }
        }
    }

    private boolean doAssault() {
        if (ai.cantWin()) {
            return false;
        }

        if (ai.isCardInPlay("Beastmaster Ascension") && this.attackers.size() > 1) {
            final CardCollectionView beastions = ai.getCardsIn(ZoneType.Battlefield, "Beastmaster Ascension");
            int minCreatures = 7;
            for (final Card beastion : beastions) {
                final int counters = beastion.getCounters(CounterType.getType("QUEST"));
                minCreatures = Math.min(minCreatures, 7 - counters);
            }
            if (this.attackers.size() >= minCreatures) {
                return true;
            }
        }

        // the real AI (running this AttackController) doesn't track if cards only get revealed to a subset of players
        // - therefore in the few cases AI runs this for others conclusions might be wrong
        if (ComputerUtil.hasAFogEffect(defendingOpponent, ai, true)) {
            return false;
        }

        CardLists.sortByPowerDesc(this.attackers);

        final CardCollection unblockedAttackers = new CardCollection();
        final CardCollection blockedAttackers = new CardCollection();
        final CardCollection remainingAttackers = new CardCollection(this.attackers);
        final CardCollection remainingBlockers = new CardCollection(this.blockers);

        int maxBlockersAfterCrew = remainingBlockers.size();
        if (defendingOpponent.isCardInPlay("Peacewalker Colossus")) {
            // can activate other vehicles for {1}{W}
            // TODO: the AI should ideally predict how many times it can activate
            // for now, unless the opponent is tapped out, break at this point
            // and do not predict the blocker limit (which is safer)
            if (defendingOpponent.getLandsInPlay().anyMatch(CardPredicates.UNTAPPED)) {
                maxBlockersAfterCrew += CardLists.count(CardLists.getNotType(defendingOpponent.getCardsIn(ZoneType.Battlefield), "Creature"),
                        CardPredicates.isType("Vehicle").and(CardPredicates.UNTAPPED));
            }
        }

        // if true, the AI will attempt to identify which blockers will already be taken,
        // thus attempting to predict how many creatures with evasion can actively block
        boolean predictEvasion = AiProfileUtil.getBoolProperty(ai, AiProps.COMBAT_ASSAULT_ATTACK_EVASION_PREDICTION);
        List<Card> categorizedAttackers;
        if (predictEvasion) {
            // split categorizedAttackers such that the ones with evasion come first and
            // can be properly accounted for. Note that at this point the attackers need
            // to be sorted by power already (see the Collections.sort call above).
            categorizedAttackers = ComputerUtilCombat.categorizeAttackersByEvasion(this.attackers);
        } else {
            categorizedAttackers = Lists.newArrayList(this.attackers);
        }

        Map<Card, Integer> attackCosts = Maps.newHashMap();
        for (Card attacker : categorizedAttackers) {
            Cost tax = CombatUtil.getAttackCost(ai.getGame(), attacker, defendingOpponent);
            if (tax != null && tax.getCostMana().getMana().getCMC() > 0) {
                // TODO might sort by quotient of dmg/cost for best combination
                attackCosts.put(attacker, tax.getCostMana().getMana().getCMC());
            }
        }
        int myFreeMana = 0;
        if (!attackCosts.isEmpty()) {
            // TODO might want to factor in isManaSourceReserved
            myFreeMana = ComputerUtilMana.getAvailableManaEstimate(ai, !nextTurn);
            if (Aggregates.sum(attackCosts.values()) <= myFreeMana) {
                // can afford everything
                attackCosts.clear();
            }
        }

        // when an attacker gets taxed the best priority to pay for damage is usually: 1. unblockable 2. trample 3. normal
        CardCollection accountedBlockers = new CardCollection(this.blockers);
        while (!categorizedAttackers.isEmpty()) {
            Card attacker = categorizedAttackers.get(0);
            int cost = attackCosts.getOrDefault(attacker, 0);
            if (cost > myFreeMana) {
                // skip attackers exceeding the attack tax that's payable
                // (this prevents the AI from only making a partial attack that could backfire)
                remainingAttackers.remove(attacker);
                categorizedAttackers.remove(attacker);
                attackCosts.remove(attacker);
                continue;
            }
            if (!CombatUtil.canBeBlocked(attacker, accountedBlockers, null)
                    || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker)) {
                unblockedAttackers.add(attacker);
            } else if (cost > 0 && !attacker.hasKeyword(Keyword.TRAMPLE) && attackCosts.keySet().stream().anyMatch(c -> c.hasKeyword(Keyword.TRAMPLE))) {
                // still another trampler that can be checked first
                categorizedAttackers.add(categorizedAttackers.remove(0));
                continue;
            } else if (predictEvasion) {
                accountedBlockers.removeAll(CombatUtil.getPotentialBestBlockers(attacker, accountedBlockers, null));
            }
            myFreeMana -= cost;
            categorizedAttackers.remove(attacker);
            attackCosts.remove(attacker);
        }
        remainingAttackers.removeAll(unblockedAttackers);
        // TODO need to sort attackers AI shouldn't pay for to the end

        for (Card blocker : this.blockers) {
            if (blocker.canBlockAny()) {
                for (Card attacker : this.attackers) {
                    if (CombatUtil.canBlock(attacker, blocker)) {
                        remainingAttackers.remove(attacker);
                        blockedAttackers.add(attacker);
                    }
                }
                remainingBlockers.remove(blocker);
            }
        }

        // presumes the Human will block
        for (Card blocker : remainingBlockers) {
            if (remainingAttackers.isEmpty() || maxBlockersAfterCrew == 0) {
                break;
            }

            int numExtraBlocks = blocker.canBlockAdditional();
            // TODO should be limited to how much getBlockCost the opp can pay
            while (numExtraBlocks-- > 0 && !remainingAttackers.isEmpty()) {
                blockedAttackers.add(remainingAttackers.remove(0));
            }

            if (remainingAttackers.isEmpty()) {
                break;
            }
            blockedAttackers.add(remainingAttackers.remove(0));
            maxBlockersAfterCrew--;
        }
        unblockedAttackers.addAll(remainingAttackers);

        Map<Card, Integer> trampleDmg = Maps.newHashMap();
        CardCollection tramplers = CardLists.getKeyword(blockedAttackers, Keyword.TRAMPLE);
        CardCollection infecterTramplers = tramplers.filter(c -> c.isInfectDamage(defendingOpponent));
        tramplers.removeAll(infecterTramplers);
        // in most cases avoiding more poison would come first
        for (Card attacker : Iterables.concat(infecterTramplers, tramplers)) {
            int dmg = ComputerUtilCombat.getAttack(attacker);
            for (Card blocker : remainingBlockers.threadSafeIterable()) {
                if (dmg < 1) {
                    break;
                }
                if (CombatUtil.canBlock(attacker, blocker)) {
                    dmg -= ComputerUtilCombat.shieldDamage(attacker, blocker);
                    remainingBlockers.remove(blocker);
                }
            }
            if (dmg > 0) {
                trampleDmg.put(attacker, dmg);
            }
        }

        if (defendingOpponent.getLife() > 0 && !defendingOpponent.cantLoseForZeroOrLessLife()) {
            int totalCombatDamage = tramplers.stream().map(c -> trampleDmg.getOrDefault(c, 0)).reduce(0, Integer::sum);
            // TODO include lifelink negating
            if (totalCombatDamage >= defendingOpponent.getLife()) {
                return true;
            }
            totalCombatDamage += ComputerUtilCombat.sumDamageIfUnblocked(unblockedAttackers, defendingOpponent);
            if (totalCombatDamage >= defendingOpponent.getLife()) {
                return true;
            }
            totalCombatDamage += ComputerUtil.possibleNonCombatDamage(ai, defendingOpponent);
            if (totalCombatDamage >= defendingOpponent.getLife()) {
                return true;
            }
        }

        int totalPoisonDamage = ComputerUtilCombat.sumPoisonIfUnblocked(unblockedAttackers, defendingOpponent);
        if (totalPoisonDamage >= defendingOpponent.getGame().getRules().getPoisonCountersToLose() - defendingOpponent.getPoisonCounters()) {
            return true;
        }
        for (Card trampler : trampleDmg.keySet()) {
            int dmg = trampleDmg.get(trampler);
            if (infecterTramplers.contains(trampler)) {
                totalPoisonDamage += dmg;
            }
            totalPoisonDamage += ComputerUtilCombat.predictExtraPoisonWithDamage(trampler, defendingOpponent, dmg);
            if (totalPoisonDamage >= defendingOpponent.getGame().getRules().getPoisonCountersToLose() - defendingOpponent.getPoisonCounters()) {
                return true;
            }
        }

        return false;
    }

    private GameEntity chooseDefender(final Combat c, final boolean bAssault) {
        final FCollectionView<GameEntity> defs = c.getDefenders();
        if (defs.size() == 1) {
            return defs.getFirst();
        }
        GameEntity prefDefender = defs.contains(defendingOpponent) ? defendingOpponent : defs.get(0);

        // 1. assault the opponent if you can kill him
        if (bAssault) {
            return prefDefender;
        }

        // 2. attack the chosen opponent's planeswalkers (unless Sanctum Lurker keeps them alive)
        List<Card> pwDefending = c.getDefendingPlaneswalkers().filter(pw -> defendingOpponent.sharesTeamWith(pw.getController())
                && pw.getCounters(CounterEnumType.LOYALTY) > 0);
        if (!pwDefending.isEmpty()) {
            final Card pwNearUlti = ComputerUtilCard.getBestPlaneswalkerToDamage(pwDefending);
            return pwNearUlti != null ? pwNearUlti : ComputerUtilCard.getBestPlaneswalkerAI(pwDefending);
        }

        // 3. Get the preferred battle (prefer own battles, then ally battles)
        final CardCollection defBattles = c.getDefendingBattles();
        List<Card> ownBattleDefending = CardLists.filter(defBattles, CardPredicates.isController(ai));
        List<Card> allyBattleDefending = CardLists.filter(defBattles, CardPredicates.isControlledByAnyOf(ai.getAllies()));
        List<Card> prefBattleList = ownBattleDefending.isEmpty() ? allyBattleDefending : ownBattleDefending;
        // not a battle whose back is a legend the AI already has (see LegalityGuard.redundantDefeat)
        final int battleDamage = ComputerUtilCombat.totalCombatDamage(attackers);
        prefBattleList = CardLists.filter(prefBattleList,
                b -> !LegalityGuard.redundantDefeat(ai, b, battleDamage));
        if (!prefBattleList.isEmpty()) {
            // TODO try to be less predictable here, should really check if something would make the back uncastable
            return Collections.min(prefBattleList, CardPredicates.compareByCounterType(CounterEnumType.DEFENSE));
        }

        return prefDefender;
    }

    /**
     * Whom the attack logic would send its attackers at if it declared them now: the opponent, or the planeswalker or battle
     * that {@link #chooseDefender} prefers over him when the AI is not making an all-out assault. For plans that count on combat
     * damage to a player, which an attack on a planeswalker or a battle does not deal.
     */
    public GameEntity predictDefender() {
        return chooseDefender(new Combat(ai), doAssault());
    }

    final boolean LOG_AI_ATTACKS = false;

    private List<Card> left = List.of();
    // creatures an earlier pass found are not needed to block
    private List<Card> cleared;

    /**
     * <p>
     * Getter for the field <code>attackers</code>.
     * </p>
     *
     * @return a {@link forge.game.combat.Combat} object.
     */
    public final int declareAttackers(final Combat combat) {
        switchToKillableOpponent();
        final int aggression = declareAttackersOn(combat);
        final PlayerCollection others = ai.getOpponents();
        others.remove(defendingOpponent);
        List<Card> free = left;
        // creatures that stayed home rather than attack the preferred opponent are offered to the other opponents in threat order
        // TODO consider politics if sparing them might be better
        while (!free.isEmpty() && !others.isEmpty()) {
            final Player next = choosePreferredDefenderPlayer(ai, true, others);
            others.remove(next);
            final AiAttackController pass = new AiAttackController(ai, next, free, nextTurn, combat);
            if (pass.attackers.isEmpty()) {
                continue;
            }
            pass.declareAttackersOn(combat);
            free = pass.left;
        }
        return aggression;
    }

    /**
     * The preferred opponent is picked by threat before anyone checks for lethal, so the AI could send a huge attacker at a
     * defended player while another opponent with no blockers and little life could be killed. Switch to an opponent the
     * attackers can kill, if the preferred one can't be; among several, the most threatening.
     */
    private void switchToKillableOpponent() {
        if (defendingOpponent == null || doAssault()) {
            return;
        }
        final Player preferred = defendingOpponent;
        final List<Card> savedAttackers = attackers;
        final List<Card> savedBlockers = blockers;
        final List<Card> savedOppList = oppList;
        final PlayerCollection killable = new PlayerCollection();
        for (final Player p : ai.getOpponents()) {
            if (p == preferred) {
                continue;
            }
            defendingOpponent = p;
            refreshCombatants(p);
            if (!attackers.isEmpty() && doAssault()) {
                killable.add(p);
            }
        }
        if (!killable.isEmpty()) {
            defendingOpponent = killable.size() == 1 ? killable.getFirst() : choosePreferredDefenderPlayer(ai, true, killable);
            refreshCombatants(defendingOpponent);
            return;
        }
        // nobody can be killed: put back exactly what the caller set up
        defendingOpponent = preferred;
        attackers = savedAttackers;
        blockers = savedBlockers;
        oppList = savedOppList;
    }

    private int declareAttackersOn(final Combat combat) {
        left = List.of();
        // TODO plan the attack with teammates, so lethal that needs both players' creatures is found (CR 805.10b)
        final long id = AITimeoutTracker.key(ai.getGame().getId(), ai.getId());
        final long timeoutNanos = TimeUnit.SECONDS.toNanos(ai.getGame().getAITimeout());
        // predicting a HUMAN player's attack must not light up that player's timer bar
        final boolean trackTimer = ai.getController().isAI();
        if (trackTimer) {
            AITimeoutTracker.begin(id, timeoutNanos);
        }
        try {
            // something prevents attacking, try another
            if (this.attackers.isEmpty() && ai.getOpponents().size() > 1) {
                final PlayerCollection opps = ai.getOpponents();
                opps.remove(defendingOpponent);
                defendingOpponent = Aggregates.random(opps);
                refreshCombatants(defendingOpponent);
            }

            // TODO ideally requirements and attackMax are calculated first. so AI knows which attackers can't contribute
            final boolean bAssault = doAssault();

            // Determine who will be attacked
            GameEntity defender = chooseDefender(combat, bAssault);

            // decided to attack another defender so related lists need to be updated
            // (though usually rather try to avoid this situation for performance reasons)
            if (defender != defendingOpponent) {
                if (defender instanceof Player p) {
                    defendingOpponent = p;
                } else if (defender instanceof Card defCard) {
                    if (defCard.isBattle()) {
                        defendingOpponent = defCard.getProtectingPlayer();
                    } else {
                        // TODO: assume Planeswalker for now, may need to be updated later if more unique mechanics appear like Battle
                        defendingOpponent = defCard.getController();
                    }
                }
                refreshCombatants(defender);
            }
            if (this.attackers.isEmpty()) {
                return aiAggression;
            }

            GlobalAttackRestrictions restrict = combat.getAttackConstraints().getGlobalRestrictions();
            // check with the local limitations vs. the chosen defender
            // could still be null
            Integer attackMax = ObjectUtils.firstNonNull(restrict.getMax(), restrict.getDefenderMax().get(defender));
            if (attackMax != null && attackMax == 0) {
                // can't attack anymore
                return aiAggression;
            }

            // Aggro options
            boolean playAggro = false;
            int chanceToAttackToTrade = 0;
            boolean tradeIfTappedOut = false;
            int extraChanceIfOppHasMana = 0;
            boolean tradeIfLowerLifePressure = false;
            boolean predictEvasion = false;
            boolean simAI = false;
            if (ai.getController().isAI()) {
                AiController aic = ((PlayerControllerAi) ai.getController()).getAi();
                simAI = aic.usesFullSimulation();
                if (!simAI) {
                    playAggro = aic.getBoolProperty(AiProps.PLAY_AGGRO);
                    chanceToAttackToTrade = aic.getIntProperty(AiProps.CHANCE_TO_ATTACK_INTO_TRADE);
                    tradeIfTappedOut = aic.getBoolProperty(AiProps.ATTACK_INTO_TRADE_WHEN_TAPPED_OUT);
                    extraChanceIfOppHasMana = aic.getIntProperty(AiProps.CHANCE_TO_ATKTRADE_WHEN_OPP_HAS_MANA);
                    tradeIfLowerLifePressure = aic.getBoolProperty(AiProps.RANDOMLY_ATKTRADE_ONLY_ON_LOWER_LIFE_PRESSURE);
                    predictEvasion = aic.getBoolProperty(AiProps.COMBAT_ATTRITION_ATTACK_EVASION_PREDICTION);
                }
            }

            // TODO: detect Lightmine Field by presence of a card with a specific trigger
            final boolean lightmineField = ai.getGame().isCardInPlay("Lightmine Field");
            // TODO: detect Season of the Witch by presence of a card with a specific trigger
            final boolean seasonOfTheWitch = ai.getGame().isCardInPlay("Season of the Witch");

            final Queue<Card> attackersLeft = new ConcurrentLinkedQueue<>(this.attackers);

            // Attackers that don't really have a choice
            final AtomicInteger numForcedAttackers = new AtomicInteger(0);
            // nextTurn is now only used by effect from Oracle en-Vec, which can skip check must attack,
            // because creatures not chosen can't attack.
            if (!nextTurn) {
                ExecutorService executor = Executors.newFixedThreadPool(
                    Runtime.getRuntime().availableProcessors(), r -> {
                        Thread t = Executors.defaultThreadFactory().newThread(r);
                        t.setDaemon(true);
                        return t;
                    }
                );
                List<Callable<Integer>> tasks = new ArrayList<>();
                final long deadline = AITimeoutTracker.deadlineNanos(id, timeoutNanos);
                final AtomicBoolean combatClosed = new AtomicBoolean(false);

                for (final Card attacker : this.attackers) {
                    final GameEntity finalDefender = defender;
                    tasks.add(withDeadline(deadline, () -> {
                        GameEntity mustAttackDef = null;
                        if (attacker.getSVar("MustAttack").equals("True")) {
                            mustAttackDef = finalDefender;
                        } else if (attacker.hasSVar("EndOfTurnLeavePlay")
                                && isEffectiveAttacker(ai, attacker, combat, finalDefender)) {
                            mustAttackDef = finalDefender;
                        } else if (seasonOfTheWitch) {
                            //TODO: if there are other ways to tap this creature (like mana creature), then don't need to attack
                            mustAttackDef = finalDefender;
                        } else {
                            if (combat.getAttackConstraints().getRequirements().get(attacker) == null) return 0;
                            // check defenders in order of maximum requirements
                            List<Pair<GameEntity, Integer>> reqs = combat.getAttackConstraints().getRequirements().get(attacker).getSortedRequirements();
                            final GameEntity def = finalDefender;
                            reqs.sort((r1, r2) -> {
                                if (r1.getValue() == r2.getValue()) {
                                    // try to attack the designated defender
                                    if (r1.getKey().equals(def) && !r2.getKey().equals(def)) {
                                        return -1;
                                    }
                                    if (r2.getKey().equals(def) && !r1.getKey().equals(def)) {
                                        return 1;
                                    }
                                    // otherwise PW
                                    if (r1.getKey() instanceof Card && r2.getKey() instanceof Player) {
                                        return -1;
                                    }
                                    if (r2.getKey() instanceof Card && r1.getKey() instanceof Player) {
                                        return 1;
                                    }
                                    // or weakest player
                                    if (r1.getKey() instanceof Player p1 && r2.getKey() instanceof Player p2) {
                                        return p1.getLife() - p2.getLife();
                                    }
                                }
                                return r2.getValue() - r1.getValue();
                            });
                            for (Pair<GameEntity, Integer> e : reqs) {
                                if (e.getRight() == 0) continue;
                                GameEntity mustAttackDefMaybe = e.getLeft();
                                if (canAttackWrapper(attacker, mustAttackDefMaybe) && CombatUtil.getAttackCost(ai.getGame(), attacker, mustAttackDefMaybe) == null) {
                                    mustAttackDef = mustAttackDefMaybe;
                                    break;
                                }
                            }
                        }
                        if (mustAttackDef != null) {
                            // combat is shared across these parallel futures and its attacker
                            // multimap is not thread-safe; unsynchronized addAttacker calls
                            // collide (ConcurrentModificationException, dropped attackers)
                            synchronized (combat) {
                                if (combatClosed.get()) {
                                    return 0; // timed out: the caller already moved on, never touch combat after that
                                }
                                combat.addAttacker(attacker, mustAttackDef);
                                attackersLeft.remove(attacker);
                                numForcedAttackers.incrementAndGet();
                            }
                        }
                        return 0;
                    }));
                }

                try {
                    executor.invokeAll(tasks, Math.max(1L, AITimeoutTracker.remainingNanos(id, timeoutNanos)), TimeUnit.NANOSECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    synchronized (combat) {
                        combatClosed.set(true); // late workers must not add attackers after we move on
                    }
                    executor.shutdownNow();
                }

                if (attackersLeft.isEmpty()) {
                    return aiAggression;
                }
            }

            // Lightmine Field: make sure the AI doesn't wipe out its own creatures
            if (lightmineField) {
                doLightmineFieldAttackLogic(attackersLeft, numForcedAttackers.get(), playAggro);
            }
            // Revenge of Ravens: make sure the AI doesn't kill itself and doesn't damage itself unnecessarily
            if (!doRevengeOfRavensAttackLogic(defender, attackersLeft, numForcedAttackers.get(), attackMax)) {
                return aiAggression;
            }

            // Only do decisive attacks against token-generating players
            if (!bAssault && defender instanceof Player opp &&
                    CardLists.count(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals("Rabble Rousing"))
                            - CardLists.count(opp.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals("Darien, King of Kjeldor"))
                            - CardLists.count(opp.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals("Kazuul, Tyrant of the Cliffs")) < 0) {
                return aiAggression;
            }

            if (bAssault && defender == defendingOpponent) { // in case we are forced to attack someone else
                if (LOG_AI_ATTACKS)
                    System.out.println("Assault");
                List<Card> ordered = new ArrayList<>(attackersLeft);
                CardLists.sortByPowerDesc(ordered);
                for (Card attacker : ordered) {
                    if (attackMax != null && combat.getAttackers().size() >= attackMax)
                        return aiAggression;

                    // TODO if lifeInDanger use chance to hold back some (especially in multiplayer)
                    if (canAttackWrapper(attacker, defender) && isEffectiveAttacker(ai, attacker, combat, defender)) {
                        combat.addAttacker(attacker, defender);
                    }
                }
                // no more creatures to attack
                return aiAggression;
            }

            // Cards that are remembered to attack anyway (e.g. temporarily stolen creatures)
            if (ai.getController().isAI()) {
                // Only do this if |ai| is actually an AI - as we could be trying to predict how the human will attack.
                for (Card attacker : this.attackers) {
                    if (AiCardMemory.isRememberedCard(ai, attacker, AiCardMemory.MemorySet.TRICK_ATTACKERS)) {
                        combat.addAttacker(attacker, defender);
                        attackersLeft.remove(attacker);
                    }
                }
            }

            // Exalted
            if (combat.getAttackers().isEmpty()) {
                boolean exalted = countExaltedBonus(ai) > 2;

                if (!exalted) {
                    for (Card c : ai.getCardsIn(ZoneType.Battlefield)) {
                        if (c.getName().equals("Rafiq of the Many") || c.getName().equals("Battlegrace Angel")) {
                            exalted = true;
                            break;
                        }
                        if (c.getName().equals("Finest Hour") && ai.getGame().getPhaseHandler().isFirstCombat()) {
                            exalted = true;
                            break;
                        }
                    }
                }
                if (exalted) {
                    CardLists.sortByPowerDesc(this.attackers);
                    if (LOG_AI_ATTACKS)
                        System.out.println("Exalted");
                    aiAggression = 6;
                    for (Card attacker : this.attackers) {
                        if (canAttackWrapper(attacker, defender) && shouldAttack(attacker, this.blockers, combat, defender, true)) {
                            combat.addAttacker(attacker, defender);
                            return aiAggression;
                        }
                    }
                }
            }

            if (attackMax != null) {
                // should attack with only max if able.
                CardLists.sortByPowerDesc(this.attackers);
                aiAggression = 6;
                for (Card attacker : this.attackers) {
                    // reached max, breakup
                    if (combat.getAttackers().size() >= attackMax)
                        break;
                    if (canAttackWrapper(attacker, defender) && shouldAttack(attacker, this.blockers, combat, defender)) {
                        combat.addAttacker(attacker, defender);
                    }
                }
                // no more creatures to attack
                return aiAggression;
            }

            // TODO move this lower so it can also switch defender
            if (simAI && ComputerUtilCard.isNonDisabledCardInPlay(ai, "Reconnaissance")) {
                for (Card attacker : attackersLeft) {
                    if (canAttackWrapper(attacker, defender)) {
                        // simulation will decide if attacker stays in combat based on blocks
                        combat.addAttacker(attacker, defender);
                    }
                }
                // safe to exert
                aiAggression = 6;
                return aiAggression;
            }

            // *******************
            // Evaluate the creature forces
            // *******************

            int computerForces = 0;
            int humanForces = 0;
            int humanForcesForAttritionalAttack = 0;

            // examine the potential forces
            final List<Card> nextTurnAttackers = new ArrayList<>();
            int candidateCounterAttackDamage = 0;

            // get the potential damage and strength of the AI forces
            final List<Card> candidateAttackers = new ArrayList<>();
            int candidateUnblockedDamage = 0;
            for (final Card pCard : myList) {
                AITimeoutTracker.check();
                // if the creature can attack then it's a potential attacker this
                // turn, assume summoning sickness creatures will be able to
                // TODO: Account for triggered power boosts.
                if (ComputerUtilCombat.canAttackNextTurn(pCard) && (pCard.getNetCombatDamage() > 0 || "TRUE".equals(pCard.getSVar("HasAttackEffect")))) {
                    candidateAttackers.add(pCard);
                    candidateUnblockedDamage += ComputerUtilCombat.damageIfUnblocked(pCard, defendingOpponent, null, false);
                    computerForces++;
                }
            }

            CardCollection categorizedOppList = new CardCollection();
            if (predictEvasion) {
                // If predicting evasion, make sure that attackers with evasion are considered first
                // (to avoid situations where the AI would predict his non-flyers to be blocked with
                // flying creatures and then believe that flyers will necessarily be left unblocked)
                categorizedOppList.addAll(ComputerUtilCombat.categorizeAttackersByEvasion(this.oppList));
            } else {
                categorizedOppList.addAll(this.oppList);
            }

            for (final Card pCard : categorizedOppList) {
                AITimeoutTracker.check();
                // if the creature can attack next turn add it to counter attackers list
                if (pCard.getNetCombatDamage() > 0 && ComputerUtilCombat.canAttackNextTurn(pCard)) {
                    nextTurnAttackers.add(pCard);
                    candidateCounterAttackDamage += pCard.getNetCombatDamage();
                    humanForces++; // player forces they might use to attack
                }
                // increment player forces that are relevant to an attritional attack - includes walls

                Card potentialOppBlocker = getCardCanBlockAnAttacker(pCard, candidateAttackers, true);
                if (potentialOppBlocker != null) {
                    humanForcesForAttritionalAttack++;
                    if (predictEvasion) {
                        candidateAttackers.remove(potentialOppBlocker);
                    }
                }
            }

            // find the potential counter attacking damage compared to AI life total
            double aiLifeToPlayerDamageRatio = 1000000;
            if (candidateCounterAttackDamage > 0 && !ai.cantLoseForZeroOrLessLife()) {
                aiLifeToPlayerDamageRatio = (double) ai.getLife() / candidateCounterAttackDamage;
            }

            // find the potential damage ratio the AI can cause
            double humanLifeToDamageRatio = 1000000;
            if (candidateUnblockedDamage > 0 && !defendingOpponent.cantLoseForZeroOrLessLife()) {
                humanLifeToDamageRatio = (double) (defendingOpponent.getLife() - ComputerUtil.possibleNonCombatDamage(ai, defendingOpponent)) / candidateUnblockedDamage;
            }

            // determine if the ai outnumbers the player
            final int outNumber = computerForces - humanForces;

            for (Card blocker : this.blockers) {
                if (blocker.canBlockAny()) {
                    aiLifeToPlayerDamageRatio--;
                }
            }

            // compare the ratios, higher = better for ai
            final double ratioDiff = aiLifeToPlayerDamageRatio - humanLifeToDamageRatio;

            // *********************
            // if outnumber and superior ratio work out whether attritional all out
            // attacking will work  attritional attack will expect some creatures to die but to achieve
            // victory by sheer weight of numbers attacking turn after turn. It's not calculate very
            // carefully, the accuracy can probably be improved
            // *********************
            boolean doAttritionalAttack = false;
            // get list of attackers ordered from low power to high
            CardLists.sortByPowerAsc(this.attackers);
            // get player life total
            int humanLife = defendingOpponent.getLife();
            // get the list of attackers up to the first blocked one
            final List<Card> attritionalAttackers = new ArrayList<>();
            for (int x = 0; x < (this.attackers.size() - humanForces); x++) {
                attritionalAttackers.add(this.attackers.get(x));
            }
            // until the attackers are used up or the player would run out of life
            int attackRounds = 1;
            while (!defendingOpponent.cantLoseForZeroOrLessLife() && !attritionalAttackers.isEmpty()
                    && humanLife > 0 && attackRounds < 99) {
                // sum attacker damage
                int damageThisRound = 0;
                for (Card attritionalAttacker : attritionalAttackers) {
                    damageThisRound += attritionalAttacker.getNetCombatDamage();
                }
                // remove from player life
                humanLife -= damageThisRound;
                // shorten attacker list by the length of the blockers - assuming
                // all blocked are killed for convenience
                for (int z = 0; z < humanForcesForAttritionalAttack; z++) {
                    if (!attritionalAttackers.isEmpty()) {
                        attritionalAttackers.remove(attritionalAttackers.size() - 1);
                    }
                }
                attackRounds++;
                doAttritionalAttack = humanLife <= 0;
            }
            // *********************
            // end attritional attack calculation
            // *********************

            // *********************
            // see how long until unblockable attackers will be fatal
            // *********************
            double unblockableDamage = 0;
            double nextUnblockableDamage = 0;
            double turnsUntilDeathByUnblockable = 0;
            boolean doUnblockableAttack = false;
            for (final Card attacker : this.attackers) {
                AITimeoutTracker.check();
                boolean isUnblockableCreature = true;
                // check blockers individually, as the bulk canBeBlocked doesn't
                // check all circumstances
                for (final Card blocker : this.blockers) {
                    if (CombatUtil.canBlock(attacker, blocker)) {
                        isUnblockableCreature = false;
                        break;
                    }
                }
                if (isUnblockableCreature) {
                    unblockableDamage += ComputerUtilCombat.damageIfUnblocked(attacker, defendingOpponent, combat, false);
                }
            }
            for (final Card attacker : nextTurnAttackers) {
                AITimeoutTracker.check();
                boolean isUnblockableCreature = true;
                // check blockers individually, as the bulk canBeBlocked doesn't
                // check all circumstances
                for (final Card blocker : myList) {
                    if (CombatUtil.canBlock(attacker, blocker, true)) {
                        isUnblockableCreature = false;
                        break;
                    }
                }
                if (isUnblockableCreature) {
                    nextUnblockableDamage += ComputerUtilCombat.damageIfUnblocked(attacker, defendingOpponent, null, false);
                }
            }
            if (unblockableDamage > 0 && !defendingOpponent.cantLoseForZeroOrLessLife() && defendingOpponent.canLoseLife()) {
                turnsUntilDeathByUnblockable = 1 + (defendingOpponent.getLife() - unblockableDamage) / nextUnblockableDamage;
            }
            if (!defendingOpponent.cantLoseForZeroOrLessLife() && defendingOpponent.canLoseLife()) {
                doUnblockableAttack = true;
            }
            // *****************
            // end see how long until unblockable attackers will be fatal
            // *****************

            // decide on attack aggression based on a comparison of forces, life
            // totals and other considerations some bad "magic numbers" here
            // TODO replace with nice descriptive variable names
            if (ratioDiff > 0 && doAttritionalAttack) {
                aiAggression = 5; // attack at all costs
            } else if ((ratioDiff >= 1 && this.attackers.size() > 1 && (humanLifeToDamageRatio < 2 || outNumber > 0))
                    || (playAggro && MyRandom.percentTrue(chanceToAttackToTrade) && humanLifeToDamageRatio > 1)) {
                aiAggression = 4; // attack expecting to trade or damage player.
            } else if (MyRandom.percentTrue(chanceToAttackToTrade) && humanLifeToDamageRatio > 1
                    && defendingOpponent != null
                    && ComputerUtil.countUsefulCreatures(ai) > ComputerUtil.countUsefulCreatures(defendingOpponent)
                    && (ai.cantLoseForZeroOrLessLife() || ai.getLife() > defendingOpponent.getLife())
                    && !ComputerUtilCombat.lifeInDanger(ai, combat) // this isn't really doing anything unless the attacking player in combat isn't the AI (which currently isn't used like that)
                    // our own mana: ATTACK_INTO_TRADE_WHEN_TAPPED_OUT lets us swing while tapped out,
                    // otherwise we want mana open so we can bluff or use a trick
                    && (ComputerUtilMana.getAvailableManaEstimate(ai) > 0 || tradeIfTappedOut)
                    // the opponent's mana: safe when they're tapped out, otherwise take the extra roll
                    // for the risk of walking into a trick
                    && (ComputerUtilMana.getAvailableManaEstimate(defendingOpponent) == 0
                    || MyRandom.percentTrue(extraChanceIfOppHasMana))
                    && (!tradeIfLowerLifePressure || (ai.getLifeLostLastTurn() + ai.getLifeLostThisTurn() <
                    defendingOpponent.getLifeLostLastTurn() + defendingOpponent.getLifeLostThisTurn()))) {
                aiAggression = 4; // random (chance-based) attack expecting to trade or damage player.
            } else if (ratioDiff >= 0 && this.attackers.size() > 1) {
                aiAggression = 3; // attack expecting to make good trades or damage player.
            } else if (ratioDiff + outNumber >= -1 || aiLifeToPlayerDamageRatio > 1
                    || ratioDiff * -1 < turnsUntilDeathByUnblockable) {
                // at 0 ratio expect to potentially gain an advantage by attacking first
                // if the ai has a slight advantage
                // or the ai has a significant advantage numerically but only a slight disadvantage damage/life
                aiAggression = 2; // attack expecting to destroy creatures/be unblockable
            } else if (doUnblockableAttack) {
                aiAggression = 1;
                // look for unblockable creatures that might be
                // able to attack for a bit of fatal damage even if the player is significantly better
            } else {
                aiAggression = 0;
            } // stay at home to block

            if ( LOG_AI_ATTACKS )
                System.out.println(aiAggression + " = ai aggression");

            // ****************
            // Evaluation the end
            // ****************

            if ( LOG_AI_ATTACKS )
                System.out.println("Normal attack");

            left = new ArrayList<>(attackersLeft);
            left = notNeededAsBlockers(combat.getAttackers(), left);
            left = sortAttackers(left);

            if ( LOG_AI_ATTACKS )
                System.out.println("attackersLeft = " + left);

            FCollection<GameEntity> possibleDefenders = new FCollection<>(defendingOpponent);
            // a planeswalker with no loyalty left that stays in play (Sanctum Lurker) is a waste of an attack
            possibleDefenders.addAll(CardLists.filter(defendingOpponent.getPlaneswalkersInPlay(),
                    pw -> pw.getCounters(CounterEnumType.LOYALTY) > 0));

            while (!left.isEmpty()) {
                AITimeoutTracker.check();
                CardCollection attackersAssigned = new CardCollection();
                for (int i = 0; i < left.size(); i++) {
                    AITimeoutTracker.check();
                    final Card attacker = left.get(i);
                    if (aiAggression < 5 && !attacker.hasFirstStrike() && !attacker.hasDoubleStrike()
                            && ComputerUtilCombat.getTotalFirstStrikeBlockPower(attacker, defendingOpponent)
                            >= ComputerUtilCombat.getDamageToKill(attacker, false)
                            // a first strike deathtouch blocker takes only one attacker: the rest are for shouldAttack to judge
                            && !(aiAggression >= 2 && worthTheDeathtouchTax(attacker, this.blockers, combat))) {
                        continue;
                    }

                    // TODO logic for Questing Beast to prefer players

                    if (shouldAttack(attacker, this.blockers, combat, defender) && canAttackWrapper(attacker, defender)) {
                        combat.addAttacker(attacker, defender);
                        attackersAssigned.add(attacker);

                        // check if attackers are enough to finish the attacked planeswalker
                        if (i < left.size() - 1 && defender instanceof Card card) {
                            final int blockNum = this.blockers.size();
                            int attackNum = 0;
                            int damage = 0;
                            List<Card> attacking = combat.getAttackersOf(defender);
                            CardLists.sortByPowerDesc(attacking);
                            for (Card atta : attacking) {
                                if (attackNum >= blockNum || !CombatUtil.canBeBlocked(atta, this.blockers, combat)) {
                                    damage += ComputerUtilCombat.damageIfUnblocked(atta, defender, null, false);
                                } else {
                                    attackNum++;
                                }
                            }
                            // if enough damage: switch to next planeswalker
                            if (damage >= ComputerUtilCombat.getDamageToKill(card, true)) {
                                break;
                            }
                        }
                    }
                }

                left.removeAll(attackersAssigned);
                possibleDefenders.remove(defender);
                if (left.isEmpty() || possibleDefenders.isEmpty()) {
                    break;
                }
                CardCollection pwDefending = new CardCollection(IterableUtil.filter(possibleDefenders, Card.class));
                if (pwDefending.isEmpty()) {
                    defender = defendingOpponent;
                } else {
                    final Card pwNearUlti = ComputerUtilCard.getBestPlaneswalkerToDamage(pwDefending);
                    defender = pwNearUlti != null ? pwNearUlti : ComputerUtilCard.getBestPlaneswalkerAI(pwDefending);
                }
            }

            // a creature whose first attack adds a combat phase (Aurelia, Godo) goes when nothing kills it
            for (final Card engine : ExtraCombatPlan.engines(ai, this.attackers)) {
                if (!combat.isAttacking(engine) && defendingOpponent != null && canAttackWrapper(engine, defendingOpponent)
                        && ExtraCombatPlan.safeToAttack(engine, this.blockers)) {
                    combat.addAttacker(engine, defendingOpponent);
                }
            }

            return aiAggression;
        } finally {
            if (trackTimer) {
                AITimeoutTracker.end(id);
            }
        }
    }

    /** Runs a worker task armed with the AI deadline (and interrupt), so pool threads stop instead of running on as zombies. */
    private static Callable<Integer> withDeadline(final long deadlineNanos, final Callable<Integer> task) {
        return () -> {
            final Object limit = AITimeoutTracker.arm(deadlineNanos, true);
            try {
                return task.call();
            } catch (AITimeoutTracker.Expired e) {
                return 0;
            } finally {
                AITimeoutTracker.disarm(limit); // pooled threads must not inherit the limit
            }
        };
    }

    private class SpellAbilityFactors {
        Card attacker = null;
        boolean canBeKilled = false; // indicates if the attacker can be killed
        boolean canBeKilledByOne = false; // indicates if the attacker can be killed by a single blocker
        boolean canKillAll = true; // indicates if the attacker can kill all single blockers
        boolean canKillAllDangerous = true; // indicates if the attacker can kill all single blockers with wither or infect
        boolean isWorthLessThanAllKillers = true;
        boolean hasAttackEffect = false;
        boolean hasCombatEffect = false;
        boolean dangerousBlockersPresent = false;
        boolean canTrampleOverDefenders = false;
        int numberOfPossibleBlockers = 0;
        int defPower = 0;

        SpellAbilityFactors(Card c) {
            attacker = c;
        }

        private boolean canBeBlocked() {
            return numberOfPossibleBlockers > 2
                    || (numberOfPossibleBlockers >= 1 && CombatUtil.canAttackerBeBlockedWithAmount(attacker, 1, defendingOpponent))
                    || (numberOfPossibleBlockers == 2 && CombatUtil.canAttackerBeBlockedWithAmount(attacker, 2, defendingOpponent));
        }

        private void calculate(final List<Card> defenders, final Combat combat) {
            hasAttackEffect = attacker.getSVar("HasAttackEffect").equals("TRUE") || attacker.hasKeyword(Keyword.ANNIHILATOR);
            // is there a gain in attacking even when the blocker is not killed (Lifelink, Wither,...)
            hasCombatEffect = attacker.getSVar("HasCombatEffect").equals("TRUE") || "Blocked".equals(attacker.getSVar("HasAttackEffect"))
                    || attacker.isWitherDamage() || attacker.hasKeyword(Keyword.LIFELINK) || attacker.hasKeyword(Keyword.AFFLICT);

            // contains only the defender's blockers that can actually block the attacker
            CardCollection validBlockers = CardLists.filter(defenders, defender1 -> CombatUtil.canBlock(attacker, defender1));
            // an attack trigger that exiles/bounces a creature (Phelia, #13090) takes the best blocker out of the way
            if (!validBlockers.isEmpty()) {
                validBlockers.removeAll(blockersRemovedByAttackTrigger(attacker, validBlockers, defendingOpponent));
            }

            canTrampleOverDefenders = attacker.hasKeyword(Keyword.TRAMPLE) && attacker.getNetCombatDamage() > Aggregates.sum(validBlockers, Card::getNetToughness);

            // used to check that CanKillAllDangerous check makes sense in context where creatures with dangerous abilities are present
            dangerousBlockersPresent = validBlockers.anyMatch(
                    CardPredicates.hasKeyword(Keyword.LIFELINK)
                    .or(Card::isWitherDamage)
            );

            // total power of the defending creatures, used in predicting whether a gang block can kill the attacker
            defPower = ComputerUtilCombat.totalCombatDamage(validBlockers); // Doran: toughness, not power

            // look at the attacker in relation to the blockers to establish a
            // number of factors about the attacking context that will be relevant
            // to the attackers decision according to the selected strategy
            for (final Card blocker : validBlockers) {
                // if both isWorthLessThanAllKillers and canKillAllDangerous are false there's nothing more to check
                if (isWorthLessThanAllKillers || canKillAllDangerous || numberOfPossibleBlockers < 2) {
                    numberOfPossibleBlockers += 1;
                    if (isWorthLessThanAllKillers && ComputerUtilCombat.canDestroyAttacker(ai, attacker, blocker, combat, false)
                            && !(attacker.hasKeyword(Keyword.UNDYING) && attacker.getCounters(CounterEnumType.P1P1) == 0)) {
                        canBeKilledByOne = true; // there is a single creature on the battlefield that can kill the creature
                        // see if the defending creature is of higher or lower
                        // value. We don't want to attack only to lose value
                        if (isWorthLessThanAllKillers && !attacker.hasSVar("SacMe")
                                && ComputerUtilCard.evaluateCreature(blocker) <= ComputerUtilCard.evaluateCreature(attacker)) {
                            isWorthLessThanAllKillers = false;
                        }
                    }
                    // see if this attacking creature can destroy this defender, if
                    // not record that it can't kill everything
                    if (canKillAllDangerous && !ComputerUtilCombat.canDestroyBlocker(ai, blocker, attacker, combat, false)) {
                        canKillAll = false;

                        if (blocker.getSVar("HasCombatEffect").equals("TRUE") || blocker.getSVar("HasBlockEffect").equals("TRUE")
                                || blocker.isWitherDamage() || blocker.hasKeyword(Keyword.LIFELINK)) {
                            canKillAllDangerous = false;
                            // there is a creature that can survive an attack from this creature
                            // and combat will have negative effects
                        }

                        // Check if maybe we are too reckless in adding this attacker
                        if (canKillAllDangerous) {
                            boolean avoidAttackingIntoBlock = ai.getController().isAI()
                                    && ((PlayerControllerAi) ai.getController()).getAi().getBoolProperty(AiProps.TRY_TO_AVOID_ATTACKING_INTO_CERTAIN_BLOCK);
                            boolean attackerWillDie = defPower >= attacker.getNetToughness();
                            boolean uselessAttack = !hasCombatEffect && !hasAttackEffect;
                            boolean noContributionToAttack = attackers.size() <= defenders.size() || attacker.getNetCombatDamage() <= 0;

                            // We are attacking too recklessly if we can't kill a single blocker and:
                            // - our creature will die for sure (chump attack)
                            // - our attack will not do anything special (no attack/combat effect to proc)
                            // - we can't deal damage to our opponent with sheer number of attackers and/or our attacker's power is 0 or less
                            if (attackerWillDie || (avoidAttackingIntoBlock && uselessAttack && noContributionToAttack)) {
                                canKillAllDangerous = false;
                            }
                        }
                    }
                }
            }

            // performance-wise it doesn't seem worth it to check attackVigilance() instead (only includes a single niche card)
            if (!attacker.hasKeyword(Keyword.VIGILANCE) && ComputerUtilCard.canBeKilledByRoyalAssassin(ai, attacker)) {
                canKillAllDangerous = false;
                canBeKilled = true;
                canBeKilledByOne = true;
                isWorthLessThanAllKillers = false;
                hasCombatEffect = false;
            } else if ((canKillAllDangerous || !canBeKilled) && ComputerUtilCard.canBeBlockedProfitably(defendingOpponent, attacker, true)) {
                canKillAllDangerous = false;
                canBeKilled = true;
            }
        }
    }

    /**
     * <p>
     * shouldAttack.
     * </p>
     *
     * @param attacker
     *            a {@link forge.game.card.Card} object.
     * @param defenders
     *            a object.
     * @param combat
     *            a {@link forge.game.combat.Combat} object.
     * @return a boolean.
     */
    public final boolean shouldAttack(final Card attacker, final List<Card> defenders, final Combat combat, final GameEntity defender) {
        return shouldAttack(attacker, defenders, combat, defender, false);
    }

    /** The dedicated Exalted solo-attacker path is the only strategy allowed to bypass the animated-land gift check. */
    private final boolean shouldAttack(final Card attacker, final List<Card> defenders, final Combat combat, final GameEntity defender,
                                       final boolean exaltedStrategy) {
        AITimeoutTracker.check();
        // Is it a creature that has a more valuable ability with a tap cost than what it can do by attacking?
        if (holdsBackForTapAbility(attacker)) {
            return false;
        }

        if (!isEffectiveAttacker(ai, attacker, combat, defender)) {
            return false;
        }

        // a creature that pays off every upkeep (Nut Collector) is not traded away unless the attack can win
        if (isUpkeepEngine(attacker) && canBeKilledByABlocker(attacker, defenders, combat) && !isAttackLethal(attacker, combat, defender)) {
            return false;
        }

        // a creature that is sacrificed for attacking (decayed, "sacrifice it at end of combat") is not "free damage" while
        // nothing can block it, so it goes in only when that sacrifice buys something (otherwise the Monte Carlo
        // refinement would call the attack back)
        if (isLostByAttacking(attacker) && !lostAttackerIsWorthIt(attacker, combat, defender)) {
            return false;
        }

        // Aggression 6 is also used by attack-limit and Reconnaissance paths; only the explicit Exalted path may bypass this.
        if (shouldDeclineLandGift(ai, attacker, combat, defender, exaltedStrategy)) {
            return false;
        }

        SpellAbilityFactors saf = new SpellAbilityFactors(attacker);
        if (aiAggression != 5) {
            saf.calculate(defenders, combat);
        }

        // if the creature cannot block and can kill all opponents they might as
        // well attack, they do nothing staying back
        if (saf.canKillAll && saf.isWorthLessThanAllKillers && !CombatUtil.canBlock(attacker)) {
            if (LOG_AI_ATTACKS)
                System.out.println(attacker.getName() + " = attacking because they can't block, expecting to kill or damage player");
            return true;
        }
        if (!saf.canBeKilled && !saf.dangerousBlockersPresent && saf.canTrampleOverDefenders) {
            if (LOG_AI_ATTACKS)
                System.out.println(attacker.getName() + " = expecting to survive and get some Trample damage through");
            return true;
        }

        // a deathtouch blocker kills what it blocks, but it blocks one attacker, dies to it, and costs the opponent a card:
        // it is a tax on the attack, not a wall
        if (aiAggression >= 2 && aiAggression < 5 && worthTheDeathtouchTax(attacker, defenders, combat)) {
            if (LOG_AI_ATTACKS)
                System.out.println(attacker.getName() + " = attacking into deathtouch: more attackers than they have deathtouch blockers");
            return true;
        }

        // decide if the creature should attack based on the prevailing strategy choice in aiAggression
        switch (aiAggression) {
            case 6: // Exalted: expecting to at least kill a creature of equal value or not be blocked
                if ((saf.canKillAll && saf.isWorthLessThanAllKillers) || !saf.canBeBlocked()) {
                    if (LOG_AI_ATTACKS)
                        System.out.println(attacker.getName() + " = attacking expecting to kill creature, or is unblockable");
                    return true;
                }
                break;
            case 5: // all out attacking
                if (LOG_AI_ATTACKS)
                    System.out.println(attacker.getName() + " = all out attacking");
                return true;
            case 4: // expecting to at least trade with something, or can attack "for free", expecting no counterattack
                if (saf.canKillAll || (saf.dangerousBlockersPresent && saf.canKillAllDangerous && !saf.canBeKilledByOne) || !saf.canBeBlocked()
                        || saf.defPower == 0) {
                    if (LOG_AI_ATTACKS)
                        System.out.println(attacker.getName() + " = attacking expecting to at least trade with something");
                    return true;
                }
                break;
            case 3: // expecting to at least kill a creature of equal value or not be blocked
                if ((saf.canKillAll && saf.isWorthLessThanAllKillers)
                        || (((saf.dangerousBlockersPresent && saf.canKillAllDangerous) || saf.hasAttackEffect || saf.hasCombatEffect) && !saf.canBeKilledByOne)
                        || !saf.canBeBlocked()) {
                    if (LOG_AI_ATTACKS)
                        System.out.println(attacker.getName() + " = attacking expecting to kill creature or cause damage, or is unblockable");
                    return true;
                }
                break;
            case 2: // attack expecting to attract a group block or destroying a single blocker and surviving
                if (!saf.canBeBlocked() || ((saf.canKillAll || saf.hasAttackEffect || saf.hasCombatEffect) && !saf.canBeKilledByOne &&
                        ((saf.dangerousBlockersPresent && saf.canKillAllDangerous) || !saf.canBeKilled))) {
                    if (LOG_AI_ATTACKS)
                        System.out.println(attacker.getName() + " = attacking expecting to survive or attract group block");
                    return true;
                }
                break;
            case 1: // unblockable creatures only
                if (!saf.canBeBlocked() || (saf.numberOfPossibleBlockers == 1 && saf.canKillAll && !saf.canBeKilledByOne)) {
                    if (LOG_AI_ATTACKS)
                        System.out.println(attacker.getName() + " = attacking expecting not to be blocked");
                    return true;
                }
                break;
            default:
                break;
        }
        return false; // don't attack
    }

    /**
     * The opponent holds deathtouch blockers (a 1/1 with Gorgon's Head is enough). Each blocks as many attackers as it is able
     * to (one, unless it can block additional creatures), so what it costs the AI is an assignment, not a wall: see
     * {@link #deathtouchPlan}. Whether this attacker is one of those that go in.
     */
    private boolean worthTheDeathtouchTax(final Card attacker, final List<Card> defenders, final Combat combat) {
        return deathtouchPlan(defenders, combat).go.contains(attacker);
    }

    /** The attackers that the deathtouch blockers leave alone (or trade evenly with), worked out once per combat evaluation. */
    private static final class DeathtouchPlan {
        static final DeathtouchPlan NONE = new DeathtouchPlan();
        final Set<Card> go = new HashSet<>();
    }

    private DeathtouchPlan dtPlan;
    private List<Card> dtPlanDefenders;
    private Combat dtPlanCombat;

    private DeathtouchPlan deathtouchPlan(final List<Card> defenders, final Combat combat) {
        if (dtPlan != null && dtPlanDefenders == defenders && dtPlanCombat == combat) {
            return dtPlan;
        }
        dtPlan = computeDeathtouchPlan(defenders, combat);
        dtPlanDefenders = defenders;
        dtPlanCombat = combat;
        return dtPlan;
    }

    /**
     * The opponent takes the most valuable attackers that its deathtouch blockers can block and kill (a maximum matching, a
     * blocker that takes an attacker and lives, first strike or indestructible, is preferred; a blocker that can block several
     * creatures holds several). An attacker that the opponent would take goes in only as an even trade: the blocker dies to it
     * and is worth about as much. The attackers that are not taken go in, whatever kills the one that is taken. The matching is
     * then worked out again for the attackers that go: if the blockers take all of them (the valuable creature stays home and
     * the small one would be sent into its blocker), nothing goes in. Nor does anything when another blocker of theirs (not
     * deathtouch) kills the attacker: that is for the ordinary checks.
     */
    private DeathtouchPlan computeDeathtouchPlan(final List<Card> defenders, final Combat combat) {
        boolean anyDeathtouch = false;
        for (final Card blocker : defenders) {
            if (blocker.hasKeyword(Keyword.DEATHTOUCH)) {
                anyDeathtouch = true;
                break;
            }
        }
        if (!anyDeathtouch) {
            return DeathtouchPlan.NONE;
        }
        final Map<Card, List<Card>> takes = new HashMap<>(); // the deathtouch blockers that can block and kill each attacker
        for (final Card a : attackers) {
            final List<Card> killers = new ArrayList<>();
            boolean otherKiller = false;
            for (final Card blocker : defenders) {
                if (!CombatUtil.canBlock(a, blocker) || !ComputerUtilCombat.canDestroyAttacker(ai, a, blocker, combat, false)) {
                    continue;
                }
                if (!blocker.hasKeyword(Keyword.DEATHTOUCH)) {
                    otherKiller = true; // something else kills it
                    break;
                }
                killers.add(blocker);
            }
            if (otherKiller || killers.isEmpty()) {
                continue;
            }
            // the ones that live first: the opponent prefers to take an attacker for free
            killers.sort((x, y) -> Boolean.compare(ComputerUtilCombat.canDestroyBlocker(ai, x, a, combat, false),
                    ComputerUtilCombat.canDestroyBlocker(ai, y, a, combat, false)));
            takes.put(a, killers);
        }
        final DeathtouchPlan plan = new DeathtouchPlan();
        final List<Card> exposed = new ArrayList<>(takes.keySet());
        exposed.sort((x, y) -> ComputerUtilCard.evaluateCreature(y) - ComputerUtilCard.evaluateCreature(x));
        final Map<Card, List<Card>> held = new HashMap<>(); // blocker -> the attackers that it takes
        final List<Card> going = new ArrayList<>();
        for (final Card a : exposed) {
            if (!takeAttacker(a, takes, held, new HashSet<>())) {
                going.add(a); // the opponent has no blocker left for it
            }
        }
        addFavorableDeathtouchGroupTrades(plan, held);
        for (final Map.Entry<Card, List<Card>> e : held.entrySet()) {
            for (final Card a : e.getValue()) {
                final Card b = e.getKey();
                // a taken attacker goes in only as an even trade: the blocker dies to it and is worth about as much
                if (ComputerUtilCombat.canDestroyBlocker(ai, b, a, combat, false)
                        && ComputerUtilCard.evaluateCreature(a) <= ComputerUtilCard.evaluateCreature(b) + 40) {
                    going.add(a);
                }
            }
        }
        // The taken attackers that stay home free their blockers: the ones that go must still leave something unblocked,
        // or they only feed the blockers that were meant for the others (a small creature sent in beside a Wurm that stays).
        final Map<Card, List<Card>> heldByGoing = new HashMap<>();
        boolean someGetThrough = false;
        for (final Card a : going) {
            if (!takeAttacker(a, takes, heldByGoing, new HashSet<>())) {
                someGetThrough = true;
            }
        }
        if (someGetThrough) {
            plan.go.addAll(going);
        }
        return plan.go.isEmpty() ? DeathtouchPlan.NONE : plan;
    }

    /**
     * A deathtouch blocker can block multiple creatures, but it must still assign at least one damage to each creature
     * it wants to kill. If the blocked group kills it and it cannot assign lethal damage to every attacker, the group
     * can be a favorable trade: the blocker dies, while only its damage-assignment capacity is lost.
     *
     * This handles the ordinary damage step. Strike-step groups remain on the existing per-attacker path because their
     * damage assignment depends on which creatures survive the first-strike step.
     */
    private void addFavorableDeathtouchGroupTrades(final DeathtouchPlan plan,
            final Map<Card, List<Card>> held) {
        for (final Map.Entry<Card, List<Card>> entry : held.entrySet()) {
            final Card blocker = entry.getKey();
            final List<Card> blockedAttackers = entry.getValue();
            final int killCapacity = Math.max(0, blocker.getNetCombatDamage());
            if (blockedAttackers.size() <= killCapacity || blocker.hasFirstStrike() || blocker.hasDoubleStrike()) {
                continue;
            }

            boolean hasStrikeAttacker = false;
            for (final Card attacker : blockedAttackers) {
                if (attacker.hasFirstStrike() || attacker.hasDoubleStrike()) {
                    hasStrikeAttacker = true;
                    break;
                }
            }
            if (hasStrikeAttacker) {
                continue;
            }

            // The defending player assigns the blocker's limited damage to the most valuable attackers first.
            final List<Card> likelyKilled = new ArrayList<>(blockedAttackers);
            likelyKilled.sort((x, y) -> Integer.compare(ComputerUtilCard.evaluateCreature(y),
                    ComputerUtilCard.evaluateCreature(x)));
            int attackersLostValue = 0;
            for (int i = 0; i < killCapacity; i++) {
                attackersLostValue += ComputerUtilCard.evaluateCreature(likelyKilled.get(i));
            }
            if (attackersLostValue > ComputerUtilCard.evaluateCreature(blocker) + 40) {
                continue;
            }

            // Reuse the combat damage estimator with all of these attackers assigned to this blocker. A single
            // attacker is not enough to kill (for example) a 1/4 Palace Guard, but their combined damage is.
            final Combat groupCombat = new Combat(ai);
            final Player defender = blocker.getController();
            for (final Card attacker : blockedAttackers) {
                groupCombat.addAttacker(attacker, defender);
                groupCombat.addBlocker(attacker, blocker);
            }
            for (final Card attacker : blockedAttackers) {
                if (ComputerUtilCombat.canDestroyBlocker(ai, blocker, attacker, groupCombat, false)) {
                    plan.go.addAll(blockedAttackers);
                    break;
                }
            }
        }
    }

    /** How many attackers this blocker can take: one, more with an effect that lets it block additional creatures or any number. */
    private static int blockCapacity(final Card blocker) {
        return blocker.canBlockAny() ? Integer.MAX_VALUE : 1 + Math.max(0, blocker.canBlockAdditional());
    }

    /** One step of the matching of attackers to the blockers that take them (augmenting path: a taken attacker may be moved). */
    private static boolean takeAttacker(final Card attacker, final Map<Card, List<Card>> takes, final Map<Card, List<Card>> held,
                                        final Set<Card> visited) {
        for (final Card blocker : takes.get(attacker)) {
            if (!visited.add(blocker)) {
                continue;
            }
            final List<Card> current = held.computeIfAbsent(blocker, k -> new ArrayList<>(1));
            if (current.size() < blockCapacity(blocker)) {
                current.add(attacker);
                return true;
            }
            for (int i = 0; i < current.size(); i++) {
                if (takeAttacker(current.get(i), takes, held, visited)) {
                    current.set(i, attacker);
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Some creature of theirs can block the attacker and kill it without dying, and the attacker has no effect that would
     * make that worth it: attacking just hands the blocker a free kill.
     */
    static boolean shouldDeclineLandGift(final Player ai, final Card attacker, final Combat combat,
                                         final GameEntity defender, final boolean exaltedStrategy) {
        return attacker.isLand() && !exaltedStrategy && isGiftToABlocker(ai, attacker, combat, defender);
    }

    /** Shared blocker check used by the attack decision and report scenarios. */
    static boolean isGiftToABlocker(final Player ai, final Card attacker, final Combat combat, final GameEntity defender) {
        if (attacker.hasSVar("SacMe") || attacker.hasSVar("HasAttackEffect") || attacker.hasSVar("HasCombatEffect")) {
            return false;
        }
        final Player defendingPlayer;
        if (defender instanceof Player) {
            defendingPlayer = (Player) defender;
        } else if (defender instanceof Card) {
            final Card defendingCard = (Card) defender;
            defendingPlayer = defendingCard.isBattle() ? defendingCard.getProtectingPlayer() : defendingCard.getController();
        } else {
            return false;
        }
        if (defendingPlayer == null) {
            return false;
        }
        for (final Player opp : ai.getOpponents()) {
            // In free-for-all only the chosen defender can block. Under shared team turns, any member of
            // the defending team can block an attack directed at one of its players or permanents.
            if (!defendingPlayer.sharesTeamWith(opp)) {
                continue;
            }
            for (final Card blocker : opp.getCreaturesInPlay()) {
                if (CombatUtil.canBlock(attacker, blocker) && ComputerUtilCombat.canDestroyAttacker(ai, attacker, blocker, combat, false)
                        && !ComputerUtilCombat.canDestroyBlocker(ai, blocker, attacker, combat, false)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A creature that has a more valuable ability with a tap cost than what it can do by attacking stays home: for each
     * level of NonCombatPriority the enemy has to have life as much as the creature's power, and the ability has to be
     * one the AI can pay for.
     */
    private boolean holdsBackForTapAbility(final Card attacker) {
        if (attacker.hasSVar("NonCombatPriority") && !attacker.hasKeyword(Keyword.VIGILANCE)) {
            // the lower the priority, the less willing the AI is to use the creature for attacking.
            // TODO Somehow subtract expected damage of other attacking creatures from enemy life total
            if (Math.max(0, attacker.getNetCombatDamage()) * Integer.parseInt(attacker.getSVar("NonCombatPriority")) < ai.getOpponentsSmallestLifeTotal()) {
                // Check if the card actually has an ability the AI can and wants to play, if not, attacking is fine!
                for (SpellAbility sa : attacker.getSpellAbilities()) {
                    // Do not attack if we can afford using the ability.
                    if (sa.isActivatedAbility() && sa.getPayCosts().hasTapCost()) {
                        if (ComputerUtilCost.canPayCost(sa, ai, false)) {
                            return true;
                        }
                        // TODO Eventually The Ai will need to learn to predict if they have any use for the ability before next untap or not.
                        // TODO abilities that tap enemy creatures should probably only be saved if the enemy has nonzero creatures? Haste can be a threat though...
                    }
                }
            }
        }
        return false;
    }

    /** Makes a token or draws a card at each of its controller's upkeeps, and gets nothing out of attacking. */
    static boolean isUpkeepEngine(final Card c) {
        if (c.hasSVar("SacMe") || c.hasSVar("HasAttackEffect") || c.hasSVar("HasCombatEffect")) {
            return false;
        }
        for (final Trigger t : c.getTriggers()) {
            if (TriggerType.Phase.equals(t.getMode()) && "Upkeep".equals(t.getParam("Phase"))
                    && "You".equals(t.getParam("ValidPlayer"))) {
                final SpellAbility effect = t.ensureAbility();
                if (effect == null || (effect.getApi() != ApiType.Token && effect.getApi() != ApiType.Draw)) {
                    continue;
                }
                // The trigger is useful only when the tokens or cards go to this creature's controller.
                final String definedParam = effect.getApi() == ApiType.Token ? "TokenOwner" : "Defined";
                final String defined = effect.usesTargeting() && !effect.hasParam(definedParam)
                        ? "TargetedPlayer" : effect.getParamOrDefault(definedParam, "You");
                final PlayerCollection recipients = AbilityUtils.getDefinedPlayers(c, defined, effect);
                final Player controller = c.getController();
                if (!recipients.isEmpty() && recipients.stream().allMatch(controller::equals)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Whether a blocker kills the attacker alone, or all the creatures that can block it kill it together in a gang block. */
    private boolean canBeKilledByABlocker(final Card attacker, final List<Card> defenders, final Combat combat) {
        final List<Card> canBlock = new ArrayList<>();
        for (final Card blocker : defenders) {
            if (!CombatUtil.canBlock(attacker, blocker)) {
                continue;
            }
            if (ComputerUtilCombat.canDestroyAttacker(ai, attacker, blocker, combat, false)) {
                return true;
            }
            canBlock.add(blocker);
        }
        if (canBlock.size() < 2 || attacker.hasKeyword(Keyword.INDESTRUCTIBLE)) {
            return false;
        }
        final int damage = gangDamage(attacker, canBlock);
        return damage > 0 && damage >= ComputerUtilCombat.getDamageToKill(attacker, true);
    }

    /**
     * What a gang block deals to the attacker over both combat damage steps. Every blocker is its own damage source: what
     * it deals is already reduced by what the attacker prevents from that very source (protection, damage prevention), so
     * the amounts can just be added up. (Deathtouch and wither are single-source kills, which the check before covers.)
     * An attacker that strikes first (or twice) uses its first damage to kill the blockers that do not strike first,
     * most dangerous for the damage needed first, and what survives that deals its damage in the regular step.
     */
    static int gangDamage(final Card attacker, final List<Card> blockers) {
        // what a blocker deals, in the step where it strikes first and in the regular one (a double striker in both)
        final Set<Card> killedFirst = new HashSet<>();
        if (attacker.hasFirstStrike() || attacker.hasDoubleStrike()) {
            int power = Math.max(0, attacker.getNetCombatDamage());
            // killing a blocker in the first strike step only takes damage away from it when it has some left to deal:
            // a creature that is not a first striker deals nothing (all of it is lost), a double striker only its second hit,
            // and a plain first striker deals its damage at the same time as the attacker anyway
            final List<Card> order = new ArrayList<>();
            for (final Card b : blockers) {
                if (!b.hasFirstStrike() || b.hasDoubleStrike()) {
                    order.add(b);
                }
            }
            order.sort((x, y) -> Double.compare(
                    (double) lostIfKilledFirst(attacker, y) / killNeeded(attacker, y),
                    (double) lostIfKilledFirst(attacker, x) / killNeeded(attacker, x)));
            for (final Card b : order) {
                final int needed = killNeeded(attacker, b);
                if (power >= needed && ComputerUtilCombat.predictDamageTo(b, power, attacker, true) >= needed) {
                    killedFirst.add(b);
                    power -= needed;
                }
            }
        }
        int damage = 0;
        for (final Card b : blockers) {
            damage += Math.max(0, ComputerUtilCombat.dealsDamageAsBlocker(attacker, b));
            if (killedFirst.contains(b)) {
                damage -= lostIfKilledFirst(attacker, b);
            }
        }
        return damage;
    }

    /** What a blocker no longer deals to the attacker when it is killed in the first strike step: all of it, or only the second hit of a double striker. */
    private static int lostIfKilledFirst(final Card attacker, final Card blocker) {
        final int total = Math.max(0, ComputerUtilCombat.dealsDamageAsBlocker(attacker, blocker));
        return blocker.hasDoubleStrike() ? total / 2 : total;
    }

    /** The damage the attacker has to assign to kill the blocker. */
    private static int killNeeded(final Card attacker, final Card blocker) {
        return attacker.hasKeyword(Keyword.DEATHTOUCH) ? 1 : Math.max(1, ComputerUtilCombat.getDamageToKill(blocker, true));
    }

    /** Whether some creature of an opponent of {@code attacker}'s controller could block it. */
    static boolean canBeBlockedByAnyOpponent(final Card attacker) {
        for (final Player opp : attacker.getController().getOpponents()) {
            for (final Card blocker : opp.getCreaturesInPlay()) {
                if (CombatUtil.canBlock(attacker, blocker)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** The creature is sacrificed, destroyed or exiled by its own attack (decayed, or a mandatory self trigger on attack / at end of combat). */
    static boolean isLostByAttacking(final Card attacker) {
        if (attacker.hasKeyword(Keyword.DECAYED)) {
            return true;
        }
        for (final Trigger t : attacker.getTriggers()) {
            final boolean onAttack = TriggerType.Attacks.equals(t.getMode()) && "Card.Self".equals(t.getParam("ValidCard"));
            final boolean atEndOfCombat = TriggerType.Phase.equals(t.getMode()) && "End of Combat".equals(t.getParam("Phase"));
            if (!(onAttack || atEndOfCombat) || t.hasParam("OptionalDecider")) {
                continue;
            }
            if (removesItself(t.ensureAbility(), 0)) {
                return true;
            }
        }
        return false;
    }

    private static boolean removesItself(final SpellAbility sa, final int depth) {
        if (sa == null || depth > 4) {
            return false;
        }
        if (!sa.hasParam("UnlessCost") && !sa.hasParam("Optional") && !sa.hasParam("OptionalDecider") && !sa.hasParam("ConditionCheckSVar")
                && !sa.hasParam("ConditionPresent")) {
            if (ApiType.Sacrifice.equals(sa.getApi()) && "Self".equals(sa.getParam("SacValid"))) {
                return true;
            }
            if ((ApiType.Destroy.equals(sa.getApi()) || ApiType.ChangeZone.equals(sa.getApi())) && "Self".equals(sa.getParam("Defined"))
                    && (ApiType.Destroy.equals(sa.getApi()) || "Battlefield".equals(sa.getParam("Origin")))) {
                return true;
            }
        }
        return removesItself(sa.getSubAbility(), depth + 1);
    }

    /**
     * Whether giving up an attacker that its attack costs pays: it wants to die (SacMe) or has an attack effect, or the
     * attackers that the blockers cannot all stop are lethal on the defending player.
     */
    private boolean lostAttackerIsWorthIt(final Card attacker, final Combat combat, final GameEntity defender) {
        // not aggression 5: "attack at all costs" is a war of attrition, which a creature that is gone after one attack
        // cannot wage (an empty opposing board is enough to set it)
        if (attacker.hasSVar("SacMe") || attacker.hasSVar("HasAttackEffect")) {
            return true;
        }
        // a token nothing can block is damage for nothing (it can't block either, or it would not be lost for attacking)
        if (aiAggression >= 4 && attacker.isToken() && !canBeBlockedByAnyOpponent(attacker)) {
            return true;
        }
        return isAttackLethal(attacker, combat, defender);
    }

    /**
     * The hard reasons {@link #shouldAttack} turns a creature down, without the ones that need the lethal calculation (that
     * would be recursive): it stays home for a tap ability, it gains nothing by attacking, it would just be a gift to a
     * blocker (animated land), or it is lost by attacking. The last one is only a reason when {@code lostCounts} is false:
     * such a creature only goes when the attack wins anyway, so {@link #isAttackLethal} asks without them first and then
     * once more with them, and a lethal answer for the whole group is then also the reason for each of them to go.
     */
    private boolean canJoinAttackGroup(final Card c, final Combat combat, final GameEntity defender, final boolean lostCounts) {
        return !holdsBackForTapAbility(c) && isEffectiveAttacker(ai, c, combat, defender)
                && (lostCounts || !isLostByAttacking(c)) && !shouldDeclineLandGift(ai, c, combat, defender, false);
    }

    /**
     * The attackers that will really go for the defender together with the attacker that is being judged: not the ones
     * already sent at another defender, not the ones that stay home for a tap ability, and not the ones that gain
     * nothing by attacking.
     */
    private List<Card> attackGroup(final Card attacker, final Combat combat, final GameEntity defender, final boolean lostCounts) {
        final List<Card> group = new ArrayList<>();
        for (final Card c : this.attackers) {
            if (c.equals(attacker)) {
                continue;
            }
            if (combat != null && combat.isAttacking(c) && !defender.equals(combat.getDefenderByAttacker(c))) {
                continue;
            }
            if (!canJoinAttackGroup(c, combat, defender, lostCounts)) {
                continue;
            }
            group.add(c);
        }
        group.add(attacker);
        return group;
    }

    /**
     * Whether the attackers that go for the defender together with {@code attacker} (see {@link #attackGroup}) are
     * lethal on it (a player's life or poison, a planeswalker's loyalty or a battle's defense) however the defending
     * player blocks (as the AI's blocking code would block).
     */
    boolean isAttackLethal(final Card attacker, final Combat combat, final GameEntity defender) {
        final int toSurvive;
        if (defender instanceof Player) {
            toSurvive = ((Player) defender).getLife();
        } else if (defender instanceof Card && ((Card) defender).isPlaneswalker()) {
            toSurvive = ((Card) defender).getCurrentLoyalty();
        } else if (defender instanceof Card && ((Card) defender).isBattle()) {
            toSurvive = ((Card) defender).getCounters(CounterEnumType.DEFENSE);
        } else {
            return false;
        }
        // the creatures that are lost by attacking only count when the attack is lethal with them: ask both ways
        final List<Card> group = attackGroup(attacker, combat, defender, false);
        if (isLethalAfterBlocks(group, defender, toSurvive)) {
            return true;
        }
        final List<Card> withLost = attackGroup(attacker, combat, defender, true);
        return withLost.size() > group.size() && isLethalAfterBlocks(withLost, defender, toSurvive);
    }

    /** The player who blocks for the defender: the player, the protector of a battle, or the controller of a planeswalker. */
    static Player defendingPlayerOf(final GameEntity defender) {
        if (defender instanceof Player) {
            return (Player) defender;
        }
        if (defender instanceof Card) {
            final Card card = (Card) defender;
            return card.isBattle() ? card.getProtectingPlayer() : card.getController();
        }
        return null;
    }

    /**
     * Whether the group is lethal on the defender once the defending player has blocked. The blocks are the ones the AI's
     * own blocking code makes in a mock combat, and the outcome is read from it, so that everything combat knows about is
     * included (trample, infect and poison, menace and other minimum numbers of blockers, who can block whom, first
     * strike) instead of being estimated again here. {@code toSurvive} is the loyalty or defense of a permanent.
     */
    private boolean isLethalAfterBlocks(final List<Card> group, final GameEntity defender, final int toSurvive) {
        final Combat mock = new Combat(ai);
        for (final Card a : group) {
            a.setCombatLKI(null); // avoid removing the original attacker, like ComputerUtilCard.canBeBlockedProfitably
            if (canAttackWrapper(a, defender)) {
                mock.addAttacker(a, defender);
            }
        }
        // the blockers are the ones of the player who protects a battle (not necessarily its controller)
        final Player defendingPlayer = defendingPlayerOf(defender);
        if (defendingPlayer == null) {
            return false;
        }
        new AiBlockController(defendingPlayer, true).assignBlockersForCombat(mock);

        if (defender instanceof Player) {
            final Player p = (Player) defender;
            return ComputerUtilCombat.lifeThatWouldRemain(p, mock) <= 0
                    || ComputerUtilCombat.resultingPoison(p, mock) >= ai.getGame().getRules().getPoisonCountersToLose();
        }
        // a planeswalker or a battle: damage by every attacker, infect included (it is damage to a permanent)
        int damage = 0;
        for (final Card a : mock.getAttackers()) {
            final List<Card> blockers = mock.getBlockers(a);
            if (blockers.isEmpty()) {
                damage += damageToPermanent(a, defender, mock);
            } else if (a.hasKeyword(Keyword.TRAMPLE)) {
                damage += blockedTramplerDamage(a, blockers, mock);
            }
        }
        return damage >= toSurvive;
    }

    /**
     * What a blocked attacker with trample deals to the permanent it attacks (a planeswalker or a battle).
     * getAttack() is the damage of every strike (a double striker's power twice) and the blockers soak up their lethal
     * damage once, as damage stays marked on them between the two steps: (P - s) in the first strike step and P in the
     * regular one once the blocker is gone is 2P - s, as is P - s' with what is left over after a blocker that survived
     * the first step. That holds as long as the attacker lives to strike twice: a blocker that kills it in the first strike
     * step (first strike or double strike with enough damage, or deathtouch) leaves the double striker only the damage of
     * the first step, and an attacker without first strike no damage at all.
     */
    static int blockedTramplerDamage(final Card attacker, final List<Card> blockers, final Combat combat) {
        final int shield = lethalDamageToBlockers(attacker, blockers);
        for (final Card blocker : blockers) {
            // destroyed by a trigger before any damage is dealt
            if (ComputerUtilCombat.canDestroyAttackerBeforeFirstStrike(attacker, blocker, combat, false)) {
                return 0;
            }
        }
        if (diesInFirstStrikeStep(attacker, blockers, combat)) {
            if (attacker.hasDoubleStrike()) {
                return Math.max(0, attacker.getNetCombatDamage() - shield);
            }
            if (!attacker.hasFirstStrike()) {
                return 0;
            }
            // a first striker deals its (only) damage at the same time as the blockers that strike first
        }
        return Math.max(0, ComputerUtilCombat.getAttack(attacker) - shield);
    }

    /**
     * The damage the attacker has to assign to the blockers before the rest can trample over: the lethal damage of each of
     * them, and no more than 1 for each when the attacker has deathtouch (any damage is lethal then, indestructible or not).
     */
    private static int lethalDamageToBlockers(final Card attacker, final List<Card> blockers) {
        final boolean deathtouch = attacker.hasKeyword(Keyword.DEATHTOUCH);
        int total = 0;
        for (final Card blocker : blockers) {
            final int lethal = ComputerUtilCombat.shieldDamage(attacker, blocker);
            total += deathtouch ? Math.min(1, lethal) : lethal;
        }
        return total;
    }

    /** Whether the blockers that deal first strike damage (or double strike) destroy the attacker in the first strike step. */
    static boolean diesInFirstStrikeStep(final Card attacker, final List<Card> blockers, final Combat combat) {
        // only a creature that stays in combat after the damage is not "killed" here: an indestructible one, or one with a
        // shield counter. One that regenerates is tapped and removed from combat, so it deals no regular damage either
        // (combatantCantBeDestroyed also says yes to regeneration, which is why it is not used)
        if (attacker.hasKeyword(Keyword.INDESTRUCTIBLE) || attacker.getCounters(CounterEnumType.SHIELD) > 0) {
            return false;
        }
        int damage = 0;
        for (final Card blocker : blockers) {
            if (!ComputerUtilCombat.dealsFirstStrikeDamage(blocker, false, combat)) {
                continue;
            }
            final int total = Math.max(0, ComputerUtilCombat.dealsDamageAsBlocker(attacker, blocker));
            final int hit = blocker.hasDoubleStrike() ? total / 2 : total; // dealsDamageAsBlocker has both hits of a double striker
            if (hit > 0 && (ComputerUtilCombat.hasKeyword(blocker, "Deathtouch", false, combat) || attacker.hasSVar("DestroyWhenDamaged"))) {
                return true;
            }
            damage += hit;
        }
        return damage > 0 && damage >= ComputerUtilCombat.getDamageToKill(attacker, false);
    }

    private static int damageToPermanent(final Card attacker, final GameEntity defender, final Combat combat) {
        if (!attacker.hasKeyword(Keyword.INFECT)) {
            return ComputerUtilCombat.damageIfUnblocked(attacker, defender, combat, false);
        }
        final int dmg = attacker.getNetCombatDamage() + ComputerUtilCombat.attackerDamageBonus(attacker, combat, false);
        final int predicted = ComputerUtilCombat.predictDamageTo(defender, dmg, attacker, true);
        return attacker.hasDoubleStrike() ? predicted * 2 : predicted;
    }

    public static List<Card> exertAttackers(final List<Card> attackers, int aggression) {
        List<Card> exerters = Lists.newArrayList();
        for (Card c : attackers) {
            boolean shouldExert = false;

            if (c.hasSVar("EndOfTurnLeavePlay")) {
                // creature would leave the battlefield
                // no pain in exerting it
                shouldExert = true;
            } else if (c.hasKeyword(Keyword.VIGILANCE) || ComputerUtilCard.willUntap(c.getController(), c)) {
                // Free exert - why not?
                shouldExert = true;
            }

            // if card has a Exert Trigger which would target,
            // but there are no creatures it can target, no need to exert with it
            boolean missTarget = false;
            for (StaticAbility st : c.getStaticAbilities()) {
                if (!st.checkMode(StaticAbilityMode.OptionalAttackCost)) {
                    continue;
                }
                SpellAbility sa = st.getPayingTrigSA();
                if (sa == null) {
                    // not the delayed variant
                    for (Trigger t : c.getTriggers()) {
                        if (!TriggerType.Exerted.equals(t.getMode())) {
                            continue;
                        }
                        sa = t.ensureAbility();
                        if (c.getController().isAI()) {
                            PlayerControllerAi aic = ((PlayerControllerAi) c.getController().getController());
                            sa.setActivatingPlayer(c.getController());
                            if (!aic.getAi().doTrigger(sa, false)) {
                                missTarget = true;
                                break;
                            }
                        }
                    }
                    break;
                }
                if (sa.usesTargeting()) {
                    sa.setActivatingPlayer(c.getController());
                    List<Card> validTargets = CardUtil.getValidCardsToTarget(sa);
                    if (validTargets.isEmpty()) {
                        missTarget = true;
                        break;
                    }
                    if (sa.isCurse() && validTargets.stream().noneMatch(
                            CardPredicates.isControlledByAnyOf(c.getController().getOpponents()))) {
                        // e.g. Ahn-Crop Crasher - the effect is only good when aimed at opponent's creatures
                        missTarget = true;
                        break;
                    }
                }
            }

            if (missTarget) {
                continue;
            }

            if (!shouldExert) {
                // TODO Improve when the AI wants to use Exert powers
                shouldExert = aggression > 3;
            }

            // A specific AI condition for Exert: if specified on the card, the AI will always
            // exert creatures that meet this condition
            if (!shouldExert && c.hasSVar("AIExertCondition")) {
                if (!c.getSVar("AIExertCondition").isEmpty()) {
                    final String needsToExert = c.getSVar("AIExertCondition");
                    String sVar = needsToExert.split(" ")[0];
                    String comparator = needsToExert.split(" ")[1];
                    String compareTo = comparator.substring(2);

                    int x = AbilityUtils.calculateAmount(c, sVar, null);
                    int y = AbilityUtils.calculateAmount(c, compareTo, null);
                    if (Expressions.compare(x, comparator, y)) {
                        shouldExert = true;
                    }
                }
            }

            if (shouldExert) {
                exerters.add(c);
            }
        }

        return exerters;
    }

    /**
     * Find a protection type that will make an attacker unblockable.
     * @param sa ability belonging to ApiType.Protection
     * @return colour string or "artifacts", null if no possible choice exists
     */
    public String toProtectAttacker(SpellAbility sa) {
        //AiAttackController is created with the selected attacker as the only entry in "attackers"
        if (sa.getApi() != ApiType.Protection || oppList.isEmpty() || getPossibleBlockers(oppList, attackers, nextTurn).isEmpty()) {
            return null; //not protection sa or attacker is already unblockable
        }
        final List<String> choices = ProtectEffect.getProtectionList(sa);
        String color = ComputerUtilCard.getMostProminentColor(getPossibleBlockers(oppList, attackers, nextTurn)), artifact = null;
        if (choices.contains("artifacts")) {
            artifact = "artifacts"; //flag to indicate that protection from artifacts is available
        }
        if (!choices.contains(color)) {
            color = null;
        }
        for (Card c : oppList) { //find a blocker that ignores the currently selected protection
            if (artifact != null && !c.isArtifact()) {
                artifact = null;
            }
            if (color != null) {
                switch (color) {
                    case "black":
                        if (!c.isBlack()) {
                            color = null;
                        }
                        break;
                    case "blue":
                        if (!c.isBlue()) {
                            color = null;
                        }
                        break;
                    case "green":
                        if (!c.isGreen()) {
                            color = null;
                        }
                        break;
                    case "red":
                        if (!c.isRed()) {
                            color = null;
                        }
                        break;
                    case "white":
                        if (!c.isWhite()) {
                            color = null;
                        }
                        break;
                }
            }
            if (color == null && artifact == null) { //nothing can make the attacker unblockable
                return null;
            }
        }
        if (color != null) {
            return color;
        }
        if (artifact != null) {
            return artifact;
        }
        return null; //should never get here
    }

    private void doLightmineFieldAttackLogic(final Queue<Card> attackersLeft, int numForcedAttackers, boolean playAggro) {
        CardCollection attSorted = new CardCollection(attackersLeft);
        CardCollection attUnsafe = new CardCollection();
        CardLists.sortByToughnessDesc(attSorted);

        int i = numForcedAttackers;
        int refPowerValue = 0; // Aggro profiles do not account for the possible blockers' power, conservative profiles do.

        if (!playAggro && this.blockers.size() > 0) {
            // Conservative play: check to ensure that the card can't be killed off while damaged
            // TODO: currently sorting a copy of this.blockers, but it looks safe to operate on this.blockers directly?
            // Also, this should ideally somehow account for double blocks, unblockability, etc. Difficult to do without
            // running simulations.
            CardCollection blkSorted = new CardCollection(this.blockers);
            CardLists.sortByPowerDesc(blkSorted);
            refPowerValue += Math.max(0, blkSorted.get(0).getNetCombatDamage());
        }

        for (Card cre : attSorted) {
            i++;
            if (i + refPowerValue >= cre.getCurrentToughness()) {
                attUnsafe.add(cre);
            }
        }

        attackersLeft.removeAll(attUnsafe);
    }

    private boolean doRevengeOfRavensAttackLogic(final GameEntity defender, final Queue<Card> attackersLeft, int numForcedAttackers, Integer maxAttack) {
        int lifeLossPerAttacker = lifeLostPerAttacker(defender);
        if (lifeLossPerAttacker <= 0) {
            return true;
        }

        int life = ai.canLoseLife() && !ai.cantLoseForZeroOrLessLife() ? ai.getLife() : Integer.MAX_VALUE;
        maxAttack = Objects.requireNonNullElse(maxAttack, Integer.MAX_VALUE - 1);
        if (lifeLossPerAttacker * Math.min(maxAttack, numForcedAttackers) >= life) {
            return false;
        }

        // Remove all attackers whose damage wouldn't outweigh the life we pay to send them
        // TODO: improve to account for possible combat effects coming from attackers like that
        CardCollection attUnsafe = new CardCollection();
        for (Card attacker : attackersLeft) {
            if (attacker.getNetCombatDamage() <= lifeLossPerAttacker) {
                attUnsafe.add(attacker);
            }
        }
        attackersLeft.removeAll(attUnsafe);
        if (lifeLossPerAttacker * Math.min(maxAttack, attackersLeft.size()) >= life) {
            return false;
        }

        return true;
    }

    /**
     * How much life the AI loses for each creature it sends at this defender, from cards like
     * Revenge of Ravens, Hissing Miasma, Blood Reckoning and Marchesa's Decree.
     *
     * Found by looking for the trigger rather than by card name: an Attacks trigger on the
     * defending player's battlefield whose effect makes the attacking player lose life. Cards that
     * punish the creature instead of its controller, such as Circle of Flame, deliberately do not
     * count here, since the cost of attacking is paid by the creature and is already handled by the
     * usual combat evaluation.
     */
    private static int lifeLostPerAttacker(final GameEntity defender) {
        final Player defendingPlayer;
        if (defender instanceof Player player) {
            defendingPlayer = player;
        } else if (defender instanceof Card card) {
            defendingPlayer = card.getController();
        } else {
            return 0;
        }

        int total = 0;
        for (Card c : defendingPlayer.getCardsIn(ZoneType.Battlefield)) {
            for (Trigger t : c.getTriggers()) {
                if (t.getMode() != TriggerType.Attacks || !t.hasParam("Attacked")) {
                    continue;
                }
                if (!t.zonesCheck(c.getGame().getZoneOf(c))) {
                    continue;
                }
                total += lifeLossFromTriggerEffect(t.ensureAbility());
            }
        }
        return total;
    }

    /** Walks the trigger's ability chain looking for life loss aimed at the attacking player. */
    private static int lifeLossFromTriggerEffect(SpellAbility sa) {
        int total = 0;
        for (SpellAbility part = sa; part != null; part = part.getSubAbility()) {
            if (part.getApi() != ApiType.LoseLife
                    || !"TriggeredAttackerController".equals(part.getParam("Defined"))) {
                continue;
            }
            // only trust a plain number; anything computed could depend on state we can't evaluate
            // here, and guessing it would make the AI refuse to attack for no reason
            String amount = part.getParamOrDefault("LifeAmount", "1");
            if (!StringUtils.isNumeric(amount)) {
                continue;
            }
            total += Integer.parseInt(amount);
        }
        return total;
    }

    public final static int countExaltedBonus(Player p) {
        return CardLists.getAmountOfKeyword(p.getCardsIn(ZoneType.Battlefield), Keyword.EXALTED);
    }

}
