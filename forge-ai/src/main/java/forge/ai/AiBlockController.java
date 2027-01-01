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

import java.util.*;
import java.util.function.Predicate;
import java.util.function.Supplier;

import com.google.common.collect.Table;

import com.google.common.collect.Lists;
import forge.card.CardStateName;
import forge.game.GameEntity;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.card.CounterEnumType;
import forge.game.combat.AttackingBand;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityAssignCombatDamageAsUnblocked;
import forge.game.staticability.StaticAbilityCantAttackBlock;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityMustBlock;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.AITimeoutTracker;
import forge.util.MyRandom;
import forge.util.collect.FCollectionView;


/**
 * <p>
 * ComputerUtil_Block2 class.
 * </p>
 *
 * @author Forge
 * @version $Id$
 */
public class AiBlockController {

    private final Player ai;
    /** Constant <code>attackers</code>. */
    private List<Card> attackers = new ArrayList<>(); // all attackers
    /** Constant <code>attackersLeft</code>. */
    private List<Card> attackersLeft = new ArrayList<>(); // keeps track of all currently unblocked attackers
    /** Constant <code>blockedButUnkilled</code>. */
    private List<Card> blockedButUnkilled = new ArrayList<>(); // blocked attackers that currently wouldn't be destroyed
    /** Constant <code>blockersLeft</code>. */
    private List<Card> blockersLeft = new ArrayList<>(); // keeps track of all unassigned blockers
    private int diff = 0;

    private boolean lifeInDanger = false;

    // set to true when AI is predicting a blocking for another player so it doesn't use hidden information
    private final boolean checkingOther;

    // the AI whose profile decides whether this assignment may take shortcuts
    private final Player decider;

    public AiBlockController(Player p, Player decider) {
        this.checkingOther = decider != p;
        this.decider = decider;
        ai = p;
    }

    /**
     * Blockers that give the same answers to the combat predicates are interchangeable to them,
     * so the expensive ones are evaluated once per class rather than once per card. Built once
     * per assignment, covering every candidate. Null when the deciding AI is not taking
     * shortcuts, and every predicate is then evaluated per card.
     */
    private Map<Card, Integer> blockerClass;

    /**
     * Tests that other cards apply to a blocker: attackers' block requirements, damage prevention
     * and block costs. Blockers in one class must pass the same ones. A filter hosted by the blocker
     * itself is skipped, because its own abilities are already keyed by name and granted traits.
     */
    private List<Predicate<Card>> collectBlockerFilters(final CardCollectionView combatants) {
        final List<Predicate<Card>> filters = new ArrayList<>();
        for (final Card a : combatants) {
            for (final KeywordInterface inst : a.getKeywords()) {
                final String kw = inst.getOriginal();
                final String valid = kw.startsWith("MustBeBlockedBy ") ? kw.substring("MustBeBlockedBy ".length())
                        : kw.startsWith("MustBeBlockedByAll") ? kw.split(":")[1] : null;
                if (valid != null) {
                    filters.add(c -> c.isValid(valid, null, null, null));
                }
            }
        }
        for (final Card host : ai.getGame().getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)) {
            for (final ReplacementEffect re : host.getReplacementEffects()) {
                if (!ReplacementType.DamageDone.equals(re.getMode())
                        || (!re.hasParam("PreventionEffect") && !re.hasParam("Prevent"))) {
                    continue;
                }
                for (final String param : List.of("ValidTarget", "ValidSource")) {
                    if (re.hasParam(param)) {
                        filters.add(c -> c != host && re.matchesValidParam(param, c));
                    }
                }
                if (re.hasParam("RelativeToSource")) {
                    // the blocker may be the damaged card or the source, against each attacker
                    final String[] relative = re.getParam("RelativeToSource").split(",");
                    for (final Card a : combatants) {
                        filters.add(c -> c != host && re.matchesValid(c, relative, a));
                        filters.add(c -> c != host && re.matchesValid(a, relative, c));
                    }
                }
            }
            for (final StaticAbility st : host.getStaticAbilities()) {
                if (st.checkMode(StaticAbilityMode.CantBlockUnless) && st.hasParam("ValidCard")) {
                    filters.add(c -> c != host && st.matchesValidParam("ValidCard", c));
                }
            }
        }
        for (final Card host : ai.getCardsIn(ZoneType.Battlefield)) {
            for (final SpellAbility sa : host.getSpellAbilities()) {
                if (sa.getApi() == ApiType.PreventDamage && sa.hasParam("Defined")) {
                    final CardCollection named = AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa);
                    filters.add(c -> c != host && named.contains(c));
                }
            }
        }
        return filters;
    }

    Map<Card, Integer> buildBlockerClasses(final Combat combat, final List<Card> possibleBlockers) {
        final CardCollectionView combatants = combat.getAttackers();
        final List<Predicate<Card>> filters = collectBlockerFilters(combatants);
        final Map<String, Integer> ids = new HashMap<>();
        final Map<Card, Integer> classes = new IdentityHashMap<>();
        for (final Card b : possibleBlockers) {
            classes.put(b, ids.computeIfAbsent(signature(b, combatants, filters), k -> ids.size()));
        }
        return classes;
    }

    /**
     * Everything the block predicates read that does not change during one assignment. The
     * engine's own legality answers cover evasion and restrictions; the rest is state the
     * combat arithmetic reads but no legality answer reflects, such as marked damage.
     */
    private String signature(final Card c, final CardCollectionView combatants, final List<Predicate<Card>> filters) {
        // anything carrying its own attachments or hidden identity stands on its own
        if (!c.getAttachedCards().isEmpty() || c.isFaceDown() || c.hasPerpetual()) {
            return "self" + c.getId();
        }
        final StringBuilder sb = new StringBuilder();
        sb.append(c.getName()).append('|').append(c.getNetPower()).append('/').append(c.getNetToughness());
        sb.append('|').append(c.getNetCombatDamage());
        sb.append('|').append(ComputerUtilCombat.combatantCantBeDestroyed(ai, c) ? 1 : 0);
        sb.append('|').append(c.getDamage()).append('+').append(c.getTotalAssignedDamage());
        sb.append('|').append(c.getCounters());
        sb.append('|').append(c.getType());
        sb.append('|').append(c.canBlockAny() ? 1 : 0).append('/').append(c.canBlockAdditional());
        for (final Card m : c.getMustBlockCards()) {
            sb.append('|').append(m.getId());
        }
        final List<KeywordInterface> kws = c.getKeywords();
        final String[] text = new String[kws.size()];
        for (int i = 0; i < kws.size(); i++) {
            text[i] = kws.get(i).getOriginal();
        }
        Arrays.sort(text);
        sb.append('|').append(Arrays.toString(text));
        final List<String> hidden = new ArrayList<>();
        for (final String h : c.getHiddenExtrinsicKeywords()) {
            hidden.add(h);
        }
        Collections.sort(hidden);
        sb.append('|').append(hidden);
        // granted triggers and abilities are keyed by the effect granting them, which every card it affects shares
        for (final Table<Long, Long, ?> traits : List.<Table<Long, Long, ?>>of(c.getChangedCardTraitsByText(), c.getChangedCardTraits())) {
            for (final Table.Cell<Long, Long, ?> t : traits.cellSet()) {
                sb.append('|').append(t.getRowKey()).append(':').append(t.getColumnKey());
            }
            sb.append('/');
        }
        for (final Card a : combatants) {
            sb.append(CombatUtil.canBlock(a, c) ? '1' : '0');
        }
        sb.append('|');
        for (final Predicate<Card> f : filters) {
            sb.append(f.test(c) ? '1' : '0');
        }
        return sb.toString();
    }

    /**
     * Class plus the part of the blocker's state that moves as blockers are assigned: which
     * attackers it is already committed to.
     */
    private String memoKey(final Combat combat, final Card blocker) {
        List<Integer> committed = Collections.emptyList();
        if (combat != null) {
            final CardCollection blocked = combat.getAttackersBlockedBy(blocker);
            if (!blocked.isEmpty()) {
                committed = new ArrayList<>(blocked.size());
                for (final Card a : blocked) {
                    committed.add(a.getId());
                }
                Collections.sort(committed);
            }
        }
        return blockerClass.get(blocker) + "#" + committed;
    }

    private boolean memo(final String predicate, final Combat combat, final Card blocker, final Supplier<Boolean> exact) {
        if (blockerClass == null) {
            return exact.get();
        }
        return AiCache.memo(AiCache.Scope.CALL, predicate, memoKey(combat, blocker), exact);
    }

    // finds the creatures able to block the attacker
    private List<Card> getPossibleBlockers(final Combat combat, final Card attacker, final List<Card> blockersLeft, final boolean solo) {
        final List<Card> blockers = new ArrayList<>();
        AiCache.clear(AiCache.Scope.CALL);

        for (final Card blocker : blockersLeft) {
            // if the blocker can block a creature with lure it can't block a creature without
            // canBlock with a combat also reads how far the blocker is already committed, so
            // that goes in the key while the class covers everything stable about the card
            final boolean answer = memo("canBlock", combat, blocker,
                    () -> CombatUtil.canBlock(attacker, blocker, combat));
            if (answer) {
                boolean cantBlockAlone = blocker.hasKeyword("CARDNAME can't attack or block alone.") || blocker.hasKeyword("CARDNAME can't block alone.");
                if (solo && cantBlockAlone) {
                    continue;
                }
                blockers.add(blocker);
            }
        }

        return blockers;
    }

    // finds blockers that won't be destroyed
    private List<Card> getSafeBlockers(final Combat combat, final Card attacker, final List<Card> blockersLeft) {
        final List<Card> blockers = new ArrayList<>();

        // Usually don't check attacker static abilities at this point since the attackers have already attacked and, thus,
        // their P/T modifiers are active and are counted as a part of getNetPower/getNetToughness unless we're simulating an outcome outside of real combat
        AiCache.clear(AiCache.Scope.CALL);
        for (final Card b : blockersLeft) {
            final boolean answer = memo("blockerSurvives", combat, b,
                    () -> !ComputerUtilCombat.canDestroyBlocker(ai, b, attacker, combat, false, attacker.getGame().getPhaseHandler().inCombat()));
            if (answer) {
                blockers.add(b);
            }
        }
        return blockers;
    }

    // finds blockers that destroy the attacker
    private List<Card> getKillingBlockers(final Combat combat, final Card attacker, final List<Card> blockersLeft) {
        final List<Card> blockers = new ArrayList<>();

        // Usually don't check attacker static abilities at this point since the attackers have already attacked and, thus,
        // their P/T modifiers are active and are counted as a part of getNetPower/getNetToughness unless we're simulating an outcome outside of real combat
        AiCache.clear(AiCache.Scope.CALL);
        for (final Card b : blockersLeft) {
            final boolean answer = memo("blockerKills", combat, b,
                    () -> ComputerUtilCombat.canDestroyAttacker(ai, attacker, b, combat, false, attacker.getGame().getPhaseHandler().inCombat()));
            if (answer) {
                blockers.add(b);
            }
        }

        return blockers;
    }

    private List<Card> sortPotentialAttackers(final Combat combat) {
        final CardCollection sortedAttackers = new CardCollection();
        CardCollection firstAttacker = new CardCollection();
        final FCollectionView<GameEntity> defenders = combat.getDefenders();
        final List<Card> attackingCmd = ComputerUtilCombat.getLifeThreateningCommanders(ai, combat);

        Comparator<Card> poisonThreat = Comparator.comparing(c -> {
            int dmg = c.getNetCombatDamage();
            int poisonLethal = ai.getGame().getRules().getPoisonCountersToLose() - ai.getPoisonCounters();
            return dmg > 0 && poisonLethal > 0 && c.hasKeyword(Keyword.INFECT) && poisonLethal - dmg < 2;
        });

        // If I don't have any planeswalkers then sorting doesn't really matter
        if (defenders.size() == 1 || !attackingCmd.isEmpty()) {
            final CardCollection attackers = ComputerUtilCombat.attackersOfTeam(ai, combat);
            // Begin with the attackers that pose the biggest threat
            ComputerUtilCard.sortByEvaluateCreature(attackers);
            CardLists.sortByPowerDesc(attackers);
            attackers.sort(poisonThreat.reversed());
            //move cards like Phage the Untouchable to the front
            attackers.sort((o1, o2) -> {
                if (o1.hasSVar("MustBeBlocked") && !o2.hasSVar("MustBeBlocked")) {
                    return -1;
                }
                if (!o1.hasSVar("MustBeBlocked") && o2.hasSVar("MustBeBlocked")) {
                    return 1;
                }
                if (attackingCmd.contains(o1) && !attackingCmd.contains(o2)) {
                    return -1;
                }
                if (!attackingCmd.contains(o1) && attackingCmd.contains(o2)) {
                    return 1;
                }
                return 0;
            });
            return attackers;
        }

        // CR 805.10d: under shared team turns the AI defends its whole team
        final Predicate<Player> defends = ai::sharesTeamWith;
        // TODO Add creatures attacking Planeswalkers in order of which we want to protect
        // defend planeswalkers with more loyalty before planeswalkers with less loyalty,
        // defend battles with fewer defense counters before battles with more defense counters,
        // if planeswalker/battle will be too difficult to defend don't even bother
        for (GameEntity defender : defenders) {
            if ((defender instanceof Card card1 && defends.test(card1.getController()))
                    || (defender instanceof Card card2 && card2.isBattle() && defends.test(card2.getProtectingPlayer()))) {
                final CardCollection ccAttackers = combat.getAttackersOf(defender);
                // Begin with the attackers that pose the biggest threat
                CardLists.sortByPowerDesc(ccAttackers);
                sortedAttackers.addAll(ccAttackers);
            } else if (defender instanceof Player p && defends.test(p)) {
                firstAttacker.addAll(combat.getAttackersOf(defender));
            }
        }
        CardLists.sortByPowerDesc(firstAttacker);

        if (!sortedAttackers.isEmpty() && !firstAttacker.isEmpty() && ComputerUtilCombat.lifeInDanger(ai, combat)) {
            // add creatures attacking the Player to the front of the list
            firstAttacker.sort(poisonThreat.reversed());
            sortedAttackers.addAll(0, firstAttacker);
        } else {
            sortedAttackers.addAll(firstAttacker);
        }
        return sortedAttackers;
    }

    // Good Blocks means a good trade or no trade
    private void makeGoodBlocks(final Combat combat) {
        AITimeoutTracker.check();
        for (final Card attacker : Lists.newArrayList(attackersLeft)) {
            AITimeoutTracker.check();
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) > 1) {
                continue;
            }

            Card blocker = null;
            final List<Card> blockers = getPossibleBlockers(combat, attacker, blockersLeft, true);

            final List<Card> safeBlockers = getSafeBlockers(combat, attacker, blockers);
            List<Card> killingBlockers;

            if (!safeBlockers.isEmpty()) {
                // 1.Blockers that can destroy the attacker but won't get destroyed
                killingBlockers = getKillingBlockers(combat, attacker, safeBlockers);
                if (!killingBlockers.isEmpty()) {
                    if (ComputerUtilCombat.attackerHasThreateningAfflict(attacker, ai)) {
                        continue;
                    }
                    blocker = ComputerUtilCard.getWorstCreatureAI(killingBlockers);
                // 2.Blockers that won't get destroyed
                } else if (!StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker)
                    && !ComputerUtilCombat.attackerHasThreateningAfflict(attacker, ai)) {
                    blocker = ComputerUtilCard.getWorstCreatureAI(safeBlockers);
                    // check whether it's better to block a creature without trample to absorb more damage
                    if (attacker.hasKeyword(Keyword.TRAMPLE)) {
                        boolean doNotBlock = false;
                        for (Card other : attackersLeft) {
                            if (other.equals(attacker) || !CombatUtil.canBlock(other, blocker)
                                    || other.hasKeyword(Keyword.TRAMPLE)
                                    || ComputerUtilCombat.attackerHasThreateningAfflict(other, ai)
                                    || ComputerUtilCombat.canDestroyBlocker(ai, blocker, other, combat, false)
                                    || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(other)) {
                                continue;
                            }

                            if (other.getNetCombatDamage() > blocker.getLethalDamage()) {
                                doNotBlock = true;
                                break;
                            }
                        }
                        if (doNotBlock) {
                            continue;
                        }
                    }
                    blockedButUnkilled.add(attacker);
                }
            } // no safe blockers
            else {
                // 3.Blockers that can destroy the attacker and have an upside when dying
                killingBlockers = getKillingBlockers(combat, attacker, blockers);
                for (Card b : killingBlockers) {
                    if ((b.hasKeyword(Keyword.UNDYING) && b.getCounters(CounterEnumType.P1P1) == 0) || b.hasSVar("SacMe")
                            || (b.hasKeyword(Keyword.VANISHING) && b.getCounters(CounterEnumType.TIME) == 1)
                            || (b.hasKeyword(Keyword.FADING) && b.getCounters(CounterEnumType.FADE) == 0)
                            || b.hasSVar("EndOfTurnLeavePlay")) {
                        blocker = b;
                        break;
                    }
                }
                // 4.Blockers that have a big upside when dying
                // 4a.Blockers that are profitable to sacrifice even in the event of an unfavorable block
                if (blocker == null) {
                    for (Card b : blockers) {
                        if ((b.hasSVar("SacMe") && Integer.parseInt(b.getSVar("SacMe")) > 3) ||
                                (b.hasSVar("SacMeAfterBlock") && !attacker.hasKeyword(Keyword.TRAMPLE) && !attacker.hasKeyword(Keyword.BANDING))) {
                            blocker = b;
                            if (!ComputerUtilCombat.canDestroyAttacker(ai, attacker, blocker, combat, false)) {
                                blockedButUnkilled.add(attacker);
                            }
                            break;
                        }
                    }
                }
                // 5.Blockers that can destroy the attacker and are worth less
                if (blocker == null && !killingBlockers.isEmpty()) {
                    final Card worst = ComputerUtilCard.getWorstCreatureAI(killingBlockers);
                    int value = ComputerUtilCard.evaluateCreature(attacker);

                    // check for triggers when unblocked
                    for (Trigger trigger : attacker.getTriggers()) {
                        TriggerType mode = trigger.getMode();

                        if (!trigger.requirementsCheck(attacker.getGame())) {
                            continue;
                        }

                        if (mode == TriggerType.DamageDone) {
                            if (trigger.matchesValidParam("ValidSource", attacker)
                                    && !"False".equals(trigger.getParam("CombatDamage")) && attacker.getNetCombatDamage() > 0
                                    && trigger.matchesValidParam("ValidTarget", combat.getDefenderByAttacker(attacker))) {
                                value += 50;
                            }
                        } else if (mode == TriggerType.AttackerUnblocked) {
                            if (trigger.matchesValidParam("ValidCard", attacker)) {
                                value += 50;
                            }
                        }
                    }

                    if (ComputerUtilCard.evaluateCreature(worst) + diff < value) {
                        blocker = worst;
                    }
                }
            }
            if (blocker != null) {
                attackersLeft.remove(attacker);
                combat.addBlocker(attacker, blocker);
            }
        }

        // 6. Blockers that don't survive until the next turn anyway
        for (final Card attacker : Lists.newArrayList(attackersLeft)) {
            AITimeoutTracker.check();
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) > 1) {
                continue;
            }

            Card blocker = null;
            final List<Card> blockers = getPossibleBlockers(combat, attacker, blockersLeft, true);

            for (Card b : blockers) {
                if ((b.hasKeyword(Keyword.VANISHING) && b.getCounters(CounterEnumType.TIME) == 1)
                        || (b.hasKeyword(Keyword.FADING) && b.getCounters(CounterEnumType.FADE) == 0)
                        || b.hasSVar("EndOfTurnLeavePlay")) {
                    blocker = b;
                    if (!ComputerUtilCombat.canDestroyAttacker(ai, attacker, blocker, combat, false)) {
                        blockedButUnkilled.add(attacker);
                    }
                    break;
                }
            }
            if (blocker != null) {
                attackersLeft.remove(attacker);
                combat.addBlocker(attacker, blocker);
            }
        }
    }

    private Predicate<Card> rampagesOrNeedsManyToBlock(final Combat combat) {
        return CardPredicates.hasKeyword(Keyword.RAMPAGE).or(input -> {
            // select creature that has a max blocker
            return StaticAbilityCantAttackBlock.getMinMaxBlocker(input, combat.getDefenderPlayerByAttacker(input)).getRight() < Integer.MAX_VALUE;
        });
    }

    private Predicate<Card> changesPTWhenBlocked(final boolean onlyForDefVsTrample) {
        return card -> {
            for (final Trigger tr : card.getTriggers()) {
                if (tr.getMode() == TriggerType.AttackerBlocked) {
                    SpellAbility ab = tr.getOverridingAbility();
                    if (ab != null) {
                        if (ab.getApi() == ApiType.Pump && "Self".equals(ab.getParam("Defined"))) {
                            String rawP = ab.getParam("NumAtt");
                            String rawT = ab.getParam("NumDef");
                            if ("+X".equals(rawP) && "+X".equals(rawT) && card.getSVar("X").startsWith("Count$Valid Creature.blockingTriggeredAttacker")) {
                                return true;
                            }
                            // TODO: maybe also predict calculated bonus above certain threshold?
                        } else if (ab.getApi() == ApiType.PumpAll && ab.hasParam("ValidCards")
                            && ab.getParam("ValidCards").startsWith("Creature.blockingSource")) {
                            int pBonus = AbilityUtils.calculateAmount(card, ab.getParam("NumAtt"), ab);
                            int tBonus = AbilityUtils.calculateAmount(card, ab.getParam("NumDef"), ab);
                            return (!onlyForDefVsTrample && pBonus < 0) || tBonus < 0;
                        }
                    }
                }
            }
            return false;
        };
    }

    // Good Gang Blocks means a good trade or no trade
    /**
     * <p>
     * makeGangBlocks.
     * </p>
     *
     * @param combat a {@link forge.game.combat.Combat} object.
     */
    private void makeGangBlocks(final Combat combat) {
        AITimeoutTracker.check();
        List<Card> currentAttackers = CardLists.filter(attackersLeft, rampagesOrNeedsManyToBlock(combat).negate());
        List<Card> blockers;

        // Try to block an attacker without first strike with a gang of first strikers
        for (final Card attacker : attackersLeft) {
            AITimeoutTracker.check();
            if (ComputerUtilCombat.combatantCantBeDestroyed(ai, attacker)) {
                // don't bother with gang blocking if the attacker will regenerate or is indestructible
                continue;
            }
            if (!ComputerUtilCombat.dealsFirstStrikeDamage(attacker, false, combat)) {
                blockers = getPossibleBlockers(combat, attacker, blockersLeft, false);
                final List<Card> firstStrikeBlockers = new ArrayList<>();
                final List<Card> blockGang = new ArrayList<>();
                for (Card blocker : blockers) {
                    if (ComputerUtilCombat.canDestroyBlockerBeforeFirstStrike(blocker, attacker, false)) {
                        continue;
                    }
                    if (blocker.hasFirstStrike() || blocker.hasDoubleStrike()) {
                        firstStrikeBlockers.add(blocker);
                    }
                }

                if (firstStrikeBlockers.size() > 1) {
                    CardLists.sortByPowerDesc(firstStrikeBlockers);
                    for (final Card blocker : firstStrikeBlockers) {
                        final int damageNeeded = ComputerUtilCombat.getDamageToKill(attacker, false)
                                + ComputerUtilCombat.predictToughnessBonusOfAttacker(attacker, blocker, combat, false);
                        // if the total damage of the blockgang was not enough
                        // without but is enough with this blocker finish the blockgang
                        if (ComputerUtilCombat.totalFirstStrikeDamageOfBlockers(attacker, blockGang) < damageNeeded
                                || CombatUtil.getMinNumBlockersForAttacker(attacker, ai) > blockGang.size()) {
                            blockGang.add(blocker);
                            if (ComputerUtilCombat.totalFirstStrikeDamageOfBlockers(attacker, blockGang) >= damageNeeded) {
                                currentAttackers.remove(attacker);
                                for (final Card b : blockGang) {
                                    if (CombatUtil.canBlock(attacker, blocker, combat)) {
                                        combat.addBlocker(attacker, b);
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        attackersLeft = new ArrayList<>(currentAttackers);

        boolean considerTripleBlock = true;

        // Try to block an attacker with two blockers of which only one will die
        for (final Card attacker : attackersLeft) {
            AITimeoutTracker.check();
            if (ComputerUtilCombat.combatantCantBeDestroyed(ai, attacker)) {
                // don't bother with gang blocking if the attacker will regenerate or is indestructible
                continue;
            }

            // AI can't handle good blocks with more than three creatures yet
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, ai) > (considerTripleBlock ? 3 : 2)) {
                continue;
            }

            blockers = getPossibleBlockers(combat, attacker, blockersLeft, false);
            // Try to add blockers that could be destroyed, but are worth less than the attacker
            // Don't use blockers without First Strike or Double Strike if attacker has it
            List<Card> usableBlockers = CardLists.filter(blockers, c -> {
                if (ComputerUtilCombat.dealsFirstStrikeDamage(attacker, false, combat)
                        && !ComputerUtilCombat.dealsFirstStrikeDamage(c, false, combat)) {
                    return false;
                }
                // a blocker destroyed before it deals its damage can't help the gang kill the attacker
                return (lifeInDanger || wouldLikeToRandomlyTrade(attacker, c, combat)
                        || ComputerUtilCard.evaluateCreature(c) + diff < ComputerUtilCard.evaluateCreature(attacker))
                        && !ComputerUtilCombat.canDestroyBlockerBeforeFirstStrike(c, attacker, false);
            });
            if (usableBlockers.size() < 2) {
                return;
            }

            final Card leader = ComputerUtilCard.getBestCreatureAI(usableBlockers);
            final List<Card> blockGang = new ArrayList<>();
            blockGang.add(leader);
            usableBlockers.remove(leader);
            int absorbedDamage = ComputerUtilCombat.getEnoughDamageToKill(leader, attacker.getNetCombatDamage(), attacker, true);
            int currentValue = ComputerUtilCard.evaluateCreature(leader);
            int evalAttackerValue = ComputerUtilCard.evaluateCreature(attacker);

            boolean foundDoubleBlock = false;
            // consider a double block
            for (final Card blocker : usableBlockers) {
                AITimeoutTracker.check();
                // Add an additional blocker if the current blockers are not
                // enough and the new one would deal the remaining damage
                final int currentDamage = ComputerUtilCombat.totalDamageOfBlockers(attacker, blockGang);
                final int additionalDamage = ComputerUtilCombat.dealsDamageAsBlocker(attacker, blocker);
                final int absorbedDamage2 = ComputerUtilCombat.getEnoughDamageToKill(blocker, attacker.getNetCombatDamage(), attacker, true);
                final int addedValue = ComputerUtilCard.evaluateCreature(blocker);
                final int damageNeeded = ComputerUtilCombat.getDamageToKill(attacker, false)
                        + ComputerUtilCombat.predictToughnessBonusOfAttacker(attacker, blocker, combat, false);
                if ((damageNeeded > currentDamage || CombatUtil.getMinNumBlockersForAttacker(attacker, ai) > blockGang.size())
                        && !(damageNeeded > currentDamage + additionalDamage)
                        // The attacker will be killed
                        && (absorbedDamage2 + absorbedDamage > attacker.getNetCombatDamage()
                        // only one blocker can be killed
                        || currentValue + addedValue - 50 <= evalAttackerValue
                        // or attacker is worth more
                        || (lifeInDanger && ComputerUtilCombat.lifeInDanger(ai, combat)))
                        // or life is in danger
                        && CombatUtil.canBlock(attacker, blocker, combat)) {
                    // this is needed for attackers that can't be blocked by more than 1
                    currentAttackers.remove(attacker);
                    combat.addBlocker(attacker, blocker);
                    if (CombatUtil.canBlock(attacker, leader, combat)) {
                        combat.addBlocker(attacker, leader);
                    }
                    foundDoubleBlock = true;
                    break;
                }
                if (!foundDoubleBlock && (currentDamage + additionalDamage >= damageNeeded)) {
                    // a double block was tested which resulted in a potential kill but it was dismissed,
                    // no need to test for a triple block then to avoid suboptimal plays.
                    considerTripleBlock = false;
                }
            }

            if (foundDoubleBlock || !considerTripleBlock) {
                continue;
            }

            // consider a triple block if a double block was not found
            blockerLoop:
            for (final Card secondBlocker : usableBlockers) {
                AITimeoutTracker.check();
                // consider the properties of the second blocker
                final int currentDamage = ComputerUtilCombat.totalDamageOfBlockers(attacker, blockGang);
                final int additionalDamage2 = ComputerUtilCombat.dealsDamageAsBlocker(attacker, secondBlocker);
                final int absorbedDamage2 = ComputerUtilCombat.getEnoughDamageToKill(secondBlocker, attacker.getNetCombatDamage(), attacker, true);
                final int addedValue2 = ComputerUtilCard.evaluateCreature(secondBlocker);
                final int damageNeeded = ComputerUtilCombat.getDamageToKill(attacker, false)
                        + ComputerUtilCombat.predictToughnessBonusOfAttacker(attacker, secondBlocker, combat, false);

                List<Card> usableBlockersAsThird = new ArrayList<>(usableBlockers);
                usableBlockersAsThird.remove(secondBlocker);

                // loop over the remaining blockers in search of a good third blocker candidate
                for (Card thirdBlocker : usableBlockersAsThird) {
                    final int additionalDamage3 = ComputerUtilCombat.dealsDamageAsBlocker(attacker, thirdBlocker);
                    final int absorbedDamage3 = ComputerUtilCombat.getEnoughDamageToKill(thirdBlocker, attacker.getNetCombatDamage(), attacker, true);
                    final int addedValue3 = ComputerUtilCard.evaluateCreature(secondBlocker);
                    final int netCombatDamage = attacker.getNetCombatDamage();

                    if ((damageNeeded > currentDamage || CombatUtil.getMinNumBlockersForAttacker(attacker, ai) > blockGang.size())
                            && !(damageNeeded > currentDamage + additionalDamage2 + additionalDamage3)
                            // The attacker will be killed
                            && ((absorbedDamage2 + absorbedDamage > netCombatDamage && absorbedDamage3 + absorbedDamage > netCombatDamage
                            && absorbedDamage3 + absorbedDamage2 > netCombatDamage)
                            // only one blocker can be killed
                            || currentValue + addedValue2 + addedValue3 - 50 <= evalAttackerValue
                            // or attacker is worth more
                            || (thirdBlocker.isToken() && absorbedDamage2 + absorbedDamage > netCombatDamage)
                            // or third blocker is a token and no more than two blockers will die, one of which is the third blocker (token)
                            || (lifeInDanger && ComputerUtilCombat.lifeInDanger(ai, combat)))
                            // or life is in danger
                            && CombatUtil.canBlock(attacker, secondBlocker, combat)
                            && CombatUtil.canBlock(attacker, thirdBlocker, combat)) {
                        // this is needed for attackers that can't be blocked by more than 1
                        currentAttackers.remove(attacker);
                        combat.addBlocker(attacker, thirdBlocker);
                        if (CombatUtil.canBlock(attacker, secondBlocker, combat)) {
                            combat.addBlocker(attacker, secondBlocker);
                        }
                        if (CombatUtil.canBlock(attacker, leader, combat)) {
                            combat.addBlocker(attacker, leader);
                        }
                        break blockerLoop;
                    }
                }
            }
        }

        attackersLeft = currentAttackers;
    }

    private void makeGangNonLethalBlocks(final Combat combat) {
        AITimeoutTracker.check();
        List<Card> blockers;

        // Try to block a Menace attacker with two blockers, neither of which will die
        for (final Card attacker : Lists.newArrayList(attackersLeft)) {
            AITimeoutTracker.check();
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) != 2) {
                continue;
            }

            blockers = getPossibleBlockers(combat, attacker, blockersLeft, false);
            List<Card> usableBlockers = getSafeBlockers(combat, attacker, blockers);
            if (usableBlockers.size() < 2) {
                return;
            }

            final Card leader = ComputerUtilCard.getWorstCreatureAI(usableBlockers);
            final List<Card> blockGang = new ArrayList<>();
            blockGang.add(leader);
            usableBlockers.remove(leader);
            int absorbedDamage = ComputerUtilCombat.getEnoughDamageToKill(leader, attacker.getNetCombatDamage(), attacker, true);

            // consider a double block
            for (final Card blocker : usableBlockers) {
                AITimeoutTracker.check();
                final int absorbedDamage2 = ComputerUtilCombat.getEnoughDamageToKill(blocker, attacker.getNetCombatDamage(), attacker, true);
                // only do it if neither blocking creature will die
                if (absorbedDamage > attacker.getNetCombatDamage() && absorbedDamage2 > attacker.getNetCombatDamage()) {
                    attackersLeft.remove(attacker);
                    combat.addBlocker(attacker, blocker);
                    if (CombatUtil.canBlock(attacker, leader, combat)) {
                        combat.addBlocker(attacker, leader);
                    }
                    break;
                }
            }
        }
    }

    // Bad Trade Blocks (should only be made if life is in danger)
    // Random Trade Blocks (performed randomly if enabled in profile and only when in favorable conditions)
    /**
     * <p>
     * makeTradeBlocks.
     * </p>
     *
     * @param combat a {@link forge.game.combat.Combat} object.
     */
    private void makeTradeBlocks(final Combat combat) {
        AITimeoutTracker.check();
        List<Card> killingBlockers;
        boolean needsRefresh = false;

        for (final Card attacker : Lists.newArrayList(attackersLeft)) {
            AITimeoutTracker.check();
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) > 1) {
                continue;
            }
            if (ComputerUtilCombat.attackerHasThreateningAfflict(attacker, ai)) {
                continue;
            }

            List<Card> possibleBlockers = getPossibleBlockers(combat, attacker, blockersLeft, true);
            killingBlockers = getKillingBlockers(combat, attacker, possibleBlockers);

            if (!killingBlockers.isEmpty()) {
                final Card blocker = ComputerUtilCard.getWorstCreatureAI(killingBlockers);

                if (lifeInDanger && needsRefresh) {
                    // is it very likely to end up in danger again if we weren't already?
                    lifeInDanger = ComputerUtilCombat.lifeInDanger(ai, combat);
                }

                // Randomly trade creatures with lower power and [hopefully] worse abilities, if enabled in profile
                if (lifeInDanger || wouldLikeToRandomlyTrade(attacker, blocker, combat)) {
                    combat.addBlocker(attacker, blocker);
                    attackersLeft.remove(attacker);
                    needsRefresh = true;
                }
            }
        }
    }

    // Chump Blocks (should only be made if life is in danger)
    private void makeChumpBlocks(final Combat combat) {
        List<Card> currentAttackers = new ArrayList<>(attackersLeft);

        makeChumpBlocks(combat, currentAttackers);

        if (lifeInDanger) {
            makeMultiChumpBlocks(combat);
        }
    }

    private void makeChumpBlocks(final Combat combat, List<Card> attackers) {
        makeChumpBlocks(combat, attackers, true);
    }

    // recheckDanger: lifeInDanger runs a full combat damage prediction, so only
    // re-evaluate it when a blocker was assigned since the last check - skipping
    // an attacker leaves the combat unchanged and the previous result still holds
    private void makeChumpBlocks(final Combat combat, List<Card> attackers, boolean recheckDanger) {
        AITimeoutTracker.check();
        if (recheckDanger && !ComputerUtilCombat.lifeInDanger(ai, combat)) {
            lifeInDanger = false;
            return;
        }
        if (attackers.isEmpty()) {
            return;
        }

        Card attacker = attackers.get(0);

        if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) > 1
            || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker)
            || ComputerUtilCombat.attackerHasThreateningAfflict(attacker, ai)) {
            attackers.remove(0);
            makeChumpBlocks(combat, attackers, false);
            return;
        }

        List<Card> chumpBlockers = getPossibleBlockers(combat, attacker, blockersLeft, true);
        if (attacker.hasKeyword(Keyword.TRAMPLE)) {
            // a blocker that dies before combat damage soaks up none of it, so a trampling
            // attacker connects for full anyway and the chump block is spent for nothing
            chumpBlockers.removeIf(c -> ComputerUtilCombat.shieldDamage(attackers.get(0), c) == 0);
        }
        if (!chumpBlockers.isEmpty()) {
            final Card blocker = ComputerUtilCard.getWorstCreatureAI(chumpBlockers);

            // check if it's better to block a creature with lower power and without trample
            if (attacker.hasKeyword(Keyword.TRAMPLE)) {
                final int damageAbsorbed = blocker.getLethalDamage();
                if (attacker.getNetCombatDamage() > damageAbsorbed) {
                    for (Card other : attackers) {
                        if (other.equals(attacker)) {
                            continue;
                        }
                        if (other.getNetCombatDamage() >= damageAbsorbed
                                && !other.hasKeyword(Keyword.TRAMPLE)
                                && !StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(other)
                                && !ComputerUtilCombat.attackerHasThreateningAfflict(other, ai)
                                && CombatUtil.canBlock(other, blocker, combat)) {
                            attacker = other;
                            break;
                        }
                    }
                }
            }

            combat.addBlocker(attacker, blocker);
            attackersLeft.remove(attacker);
            blockedButUnkilled.add(attacker);
        }
        attackers.remove(attacker);
        makeChumpBlocks(combat, attackers, !chumpBlockers.isEmpty());
    }

    // Block creatures with "can't be blocked except by two or more creatures"
    private void makeMultiChumpBlocks(final Combat combat) {
        AITimeoutTracker.check();
        for (final Card attacker : Lists.newArrayList(attackersLeft)) {
            AITimeoutTracker.check();
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) <= 1) {
                continue;
            }
            List<Card> possibleBlockers = getPossibleBlockers(combat, attacker, blockersLeft, true);
            if (!CombatUtil.canAttackerBeBlockedWithAmount(attacker, possibleBlockers.size(), combat)) {
                continue;
            }
            List<Card> usedBlockers = new ArrayList<>();
            for (Card blocker : possibleBlockers) {
                if (CombatUtil.canBlock(attacker, blocker, combat)) {
                    combat.addBlocker(attacker, blocker);
                    usedBlockers.add(blocker);
                    if (CombatUtil.canAttackerBeBlockedWithAmount(attacker, usedBlockers.size(), combat)) {
                        attackersLeft.remove(attacker);
                        usedBlockers.clear();
                        break;
                    }
                }
            }
            for (Card blocker : usedBlockers) {
                combat.removeBlockAssignment(attacker, blocker);
            }
        }
    }

    /** Reinforce blockers blocking attackers with trample (should only be made if life is in danger) */
    private void reinforceBlockersAgainstTrample(final Combat combat) {
        AITimeoutTracker.check();
        List<Card> chumpBlockers;

        List<Card> tramplingAttackers = CardLists.getKeyword(attackers, Keyword.TRAMPLE);
        tramplingAttackers = CardLists.filter(tramplingAttackers, rampagesOrNeedsManyToBlock(combat).negate());

        // TODO - Instead of filtering out rampage-like and similar triggers, make the AI properly count P/T and
        // reinforce when actually possible without losing material.
        tramplingAttackers = CardLists.filter(tramplingAttackers, changesPTWhenBlocked(true).negate());

        for (final Card attacker : tramplingAttackers) {
            AITimeoutTracker.check();
            if (CombatUtil.getMinNumBlockersForAttacker(attacker, combat.getDefenderPlayerByAttacker(attacker)) > combat.getBlockers(attacker).size()) {
                continue;
            }

            boolean needsMoreChumpBlockers = true;

            if (AttackingBand.isValidBand(combat.getBlockers(attacker), true)) {
                continue;
            }

            chumpBlockers = getPossibleBlockers(combat, attacker, blockersLeft, false);
            chumpBlockers.removeAll(combat.getBlockers(attacker));

            // See if there's a Banding blocker that can tank the damage
            for (final Card blocker : chumpBlockers) {
                if ((blocker.hasKeyword(Keyword.BANDING) || blocker.hasKeyword(Keyword.BANDSWITH)) &&
                        ComputerUtilCombat.getAttack(attacker) > ComputerUtilCombat.totalShieldDamage(attacker, combat.getBlockers(attacker))
                        && ComputerUtilCombat.shieldDamage(attacker, blocker) > 0
                        && CombatUtil.canBlock(attacker, blocker, combat) && ComputerUtilCombat.lifeInDanger(ai, combat)) {
                    combat.addBlocker(attacker, blocker);
                    needsMoreChumpBlockers = false;
                    break;

                }
            }

            if (!needsMoreChumpBlockers || StaticAbilityAssignCombatDamageAsUnblocked.assignCombatDamageAsUnblocked(attacker)) {
                continue;
            }

            if (needsMoreChumpBlockers) {
                for (final Card blocker : chumpBlockers) {
                    // Add an additional blocker if the current blockers are not
                    // enough and the new one would suck some of the damage
                    if (ComputerUtilCombat.getAttack(attacker) > ComputerUtilCombat.totalShieldDamage(attacker, combat.getBlockers(attacker))
                            && ComputerUtilCombat.shieldDamage(attacker, blocker) > 0
                            && CombatUtil.canBlock(attacker, blocker, combat) && ComputerUtilCombat.lifeInDanger(ai, combat)) {
                        combat.addBlocker(attacker, blocker);
                    }
                }
            }
        }
    }

    /** Support blockers not destroying the attacker with more blockers to try to kill the attacker */
    private void reinforceBlockersToKill(final Combat combat) {
        AITimeoutTracker.check();
        List<Card> safeBlockers;
        List<Card> blockers;
        List<Card> targetAttackers = CardLists.filter(blockedButUnkilled, rampagesOrNeedsManyToBlock(combat).negate());

        // TODO - Instead of filtering out rampage-like and similar triggers, make the AI properly count P/T and
        // reinforce when actually possible without losing material.
        targetAttackers = CardLists.filter(targetAttackers, changesPTWhenBlocked(false).negate());

        for (final Card attacker : targetAttackers) {
            AITimeoutTracker.check();
            blockers = getPossibleBlockers(combat, attacker, blockersLeft, false);
            blockers.removeAll(combat.getBlockers(attacker));

            // Don't add any blockers that won't kill the attacker because the damage would be prevented by a static effect
            blockers = CardLists.filter(blockers, blocker -> !ComputerUtilCombat.isCombatDamagePrevented(blocker, attacker, blocker.getNetCombatDamage()));

            // Try to use safe blockers first
            if (blockers.size() > 0) {
                safeBlockers = getSafeBlockers(combat, attacker, blockers);
                for (final Card blocker : safeBlockers) {
                    final int damageNeeded = ComputerUtilCombat.getDamageToKill(attacker, false)
                            + ComputerUtilCombat.predictToughnessBonusOfAttacker(attacker, blocker, combat, false);
                    // Add an additional blocker if the current blockers are not
                    // enough and the new one would deal additional damage
                    if (damageNeeded > ComputerUtilCombat.totalDamageOfBlockers(attacker, combat.getBlockers(attacker))
                            && ComputerUtilCombat.dealsDamageAsBlocker(attacker, blocker) > 0
                            && CombatUtil.canBlock(attacker, blocker, combat)) {
                        combat.addBlocker(attacker, blocker);
                    }
                    blockers.remove(blocker); // Don't check them again next
                }
            }
            // don't try to kill what can't be killed
            if (ComputerUtilCombat.combatantCantBeDestroyed(ai, attacker)) {
                continue;
            }

            // Try to add blockers that could be destroyed, but are worth less than the attacker
            // Don't use blockers without First Strike or Double Strike if attacker has it
            if (ComputerUtilCombat.dealsFirstStrikeDamage(attacker, false, combat)) {
                safeBlockers = CardLists.getKeyword(blockers, Keyword.FIRST_STRIKE);
                safeBlockers.addAll(CardLists.getKeyword(blockers, Keyword.DOUBLE_STRIKE));
            } else {
                safeBlockers = new ArrayList<>(blockers);
            }

            for (final Card blocker : safeBlockers) {
                final int damageNeeded = ComputerUtilCombat.getDamageToKill(attacker, false)
                        + ComputerUtilCombat.predictToughnessBonusOfAttacker(attacker, blocker, combat, false);
                // Add an additional blocker if the current blockers are not
                // enough and the new one would deal the remaining damage
                final int currentDamage = ComputerUtilCombat.totalDamageOfBlockers(attacker, combat.getBlockers(attacker));
                final int additionalDamage = ComputerUtilCombat.dealsDamageAsBlocker(attacker, blocker);
                if (damageNeeded > currentDamage
                        && damageNeeded <= currentDamage + additionalDamage
                        && ComputerUtilCard.evaluateCreature(blocker) + diff < ComputerUtilCard.evaluateCreature(attacker)
                        && CombatUtil.canBlock(attacker, blocker, combat)
                        && !ComputerUtilCombat.canDestroyBlockerBeforeFirstStrike(blocker, attacker, false)) {
                    combat.addBlocker(attacker, blocker);
                    blockersLeft.remove(blocker);
                }
            }
        }
    }

    private void makeChumpBlocksToSavePW(Combat combat) {
        AITimeoutTracker.check();
        if (lifeInDanger) {
            // most likely not worth trying to protect planeswalkers when at threateningly low life
            return;
        }

        final int evalThresholdToken = AiProfileUtil.getIntProperty(ai, AiProps.THRESHOLD_TOKEN_CHUMP_TO_SAVE_PLANESWALKER);
        final int evalThresholdNonToken = AiProfileUtil.getIntProperty(ai, AiProps.THRESHOLD_NONTOKEN_CHUMP_TO_SAVE_PLANESWALKER);
        final boolean onlyIfLethal = AiProfileUtil.getBoolProperty(ai, AiProps.CHUMP_TO_SAVE_PLANESWALKER_ONLY_ON_LETHAL);

        if (evalThresholdToken > 0 || evalThresholdNonToken > 0) {
            // detect how much damage is threatened to each of the planeswalkers, see which ones would be
            // worth protecting according to the AI profile properties
            CardCollection threatenedPWs = new CardCollection();
            for (final Card attacker : attackers) {
                GameEntity def = combat.getDefenderByAttacker(attacker);
                if (def instanceof Card card) {
                    if (!onlyIfLethal) {
                        threatenedPWs.add(card);
                    } else {
                        int damageToPW = 0;
                        for (final Card pwatkr : combat.getAttackersOf(def)) {
                            if (!combat.isBlocked(pwatkr)) {
                                damageToPW += ComputerUtilCombat.predictDamageTo(def, pwatkr.getNetCombatDamage(), pwatkr, true);
                            }
                        }
                        if ((!onlyIfLethal && damageToPW > 0) || damageToPW >= def.getCounters(CounterEnumType.LOYALTY)) {
                            threatenedPWs.add((Card) def);
                        }
                    }
                }
            }

            CardCollection pwsWithChumpBlocks = new CardCollection();
            CardCollection chosenChumpBlockers = new CardCollection();
            CardCollection chumpPWDefenders = CardLists.filter(this.blockersLeft,
                    card -> ComputerUtilCard.evaluateCreature(card) <= (card.isToken() ? evalThresholdToken : evalThresholdNonToken)
            );
            CardLists.sortByPowerAsc(chumpPWDefenders);
            if (!chumpPWDefenders.isEmpty()) {
                for (final Card attacker : attackers) {
                    if (attacker.hasKeyword(Keyword.TRAMPLE)) {
                        // don't bother trying to chump a trampling creature
                        continue;
                    }
                    if (!combat.getBlockers(attacker).isEmpty()) {
                        // already blocked by something, no need to chump
                        continue;
                    }
                    GameEntity def = combat.getDefenderByAttacker(attacker);
                    if (def instanceof Card card && threatenedPWs.contains(def)) {
                        Card blockerDecided = null;
                        for (final Card blocker : chumpPWDefenders) {
                            if (CombatUtil.canBlock(attacker, blocker, combat)) {
                                combat.addBlocker(attacker, blocker);
                                pwsWithChumpBlocks.add(card);
                                chosenChumpBlockers.add(blocker);
                                blockerDecided = blocker;
                                blockersLeft.remove(blocker);
                                break;
                            }
                        }
                        chumpPWDefenders.remove(blockerDecided);
                    }
                }
                // check to see if we managed to cover all the blockers of the planeswalker; if not, bail
                for (final Card pw : pwsWithChumpBlocks) {
                    CardCollection pwAttackers = combat.getAttackersOf(pw);
                    if (!pwAttackers.isEmpty()) {
                        CardCollection pwDefenders = new CardCollection();
                        boolean isFullyBlocked = true;
                        int damageToPW = 0;
                        for (Card pwAtk : pwAttackers) {
                            if (!combat.getBlockers(pwAtk).isEmpty()) {
                                pwDefenders.addAll(combat.getBlockers(pwAtk));
                            } else {
                                isFullyBlocked = false;
                                damageToPW += ComputerUtilCombat.predictDamageTo(pw, pwAtk.getNetCombatDamage(), pwAtk, true);
                            }
                        }
                        if (!isFullyBlocked && damageToPW >= pw.getCounters(CounterEnumType.LOYALTY)) {
                            for (Card chump : pwDefenders) {
                                if (chosenChumpBlockers.contains(chump)) {
                                    combat.removeFromCombat(chump);
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private void makeRequiredBlocks(Combat combat) {
        // assign blockers that have to block
        final CardCollection chumpBlockers = new CardCollection();
        // if an attacker with lure attacks - all that can block
        for (final Card blocker : blockersLeft) {
            if (CombatUtil.mustBlockAnAttacker(blocker, combat, null) ||
                    StaticAbilityMustBlock.blocksEachCombatIfAble(blocker)) {
                chumpBlockers.add(blocker);
            }
        }
        if (!chumpBlockers.isEmpty()) {
            for (final Card attacker : attackers) {
                List<Card> blockers = getPossibleBlockers(combat, attacker, chumpBlockers, false);
                for (final Card blocker : blockers) {
                    if (CombatUtil.canBlock(attacker, blocker, combat) && blockersLeft.contains(blocker)
                            && (CombatUtil.mustBlockAnAttacker(blocker, combat, null)
                                    || StaticAbilityMustBlock.blocksEachCombatIfAble(blocker))) {
                        combat.addBlocker(attacker, blocker);
                        if (!blocker.getMustBlockCards().isEmpty()) {
                            int mustBlockAmt = blocker.getMustBlockCards().size();
                            final CardCollectionView blockedSoFar = combat.getAttackersBlockedBy(blocker);
                            boolean canBlockAnother = CombatUtil.canBlockMoreCreatures(blocker, blockedSoFar);
                            if (!canBlockAnother || mustBlockAmt == blockedSoFar.size()) {
                                blockersLeft.remove(blocker);
                            }
                        } else {
                            blockersLeft.remove(blocker);
                        }
                    }
                }
            }
        }
    }

    private void clearBlockers(final Combat combat, final List<Card> possibleBlockers) {
        for (final Card blocker : CardLists.filterControlledBy(combat.getAllBlockers(), ai)) {
            // don't touch other player's blockers
            combat.removeFromCombat(blocker);
        }

        attackersLeft = new ArrayList<>(attackers);
        blockersLeft = new ArrayList<>(possibleBlockers);
        blockedButUnkilled = new ArrayList<>();
    }

    /** Assigns blockers for the provided combat instance (in favor of player passes to ctor) */
    public void assignBlockersForCombat(final Combat combat) {
        assignBlockersForCombat(combat, null);
    }

    /**
     * Fallback used when the AI ran out of time mid-assignment: make sure creatures that MUST block
     * (lure effects, "blocks each combat if able", must-block-this-creature) still do, using whatever
     * blockers are not already blocking. Cheap and deliberately not subject to the AI deadline.
     */
    public void completeRequiredBlocks(final Combat combat) {
        attackers = sortPotentialAttackers(combat);
        if (attackers.isEmpty()) {
            removeIllegalBlocks(combat);
            return;
        }
        // makeRequiredBlocks/makeChumpBlocks iterate attackersLeft, which assignBlockersForCombat has not (fully) set up
        attackersLeft = new ArrayList<>(attackers);
        final CardCollectionView alreadyBlocking = combat.getAllBlockers();
        blockersLeft = new ArrayList<>();
        for (final Card b : ai.getCreaturesInPlay()) {
            if (!alreadyBlocking.contains(b) && CombatUtil.canBlock(b, combat)) {
                blockersLeft.add(b);
            }
        }
        makeRequiredBlocks(combat);

        // Out of time while still facing lethal damage: at least chump the unblocked attackers greedily.
        // Cheap, and deliberately runs outside the AI deadline (the caller disarmed it).
        final List<Card> unblocked = new ArrayList<>();
        for (final Card a : attackers) {
            if (!combat.isBlocked(a)) {
                unblocked.add(a);
            }
        }
        attackersLeft = unblocked;
        lifeInDanger = ComputerUtilCombat.lifeInDanger(ai, combat);
        if (lifeInDanger && !unblocked.isEmpty()) {
            makeChumpBlocks(combat, new ArrayList<>(unblocked));
        }

        // makeRequiredBlocks, makeChumpBlocksToSavePW and the trample attacker switch add single blockers without looking at the
        // attacker's block restrictions; master repairs that at the end of assignBlockers, but an Expired thrown earlier skips it
        // and the engine does not validate AI blocks for blocker count.
        removeIllegalBlocks(combat);
    }

    /** Same repair as the "Check for validity of blocks" loop at the end of assignBlockers (menace, "no more than N blockers" ...). */
    private void removeIllegalBlocks(final Combat combat) {
        for (final Card attacker : combat.getAttackers()) {
            final List<Card> mine = CardLists.filterControlledBy(combat.getBlockers(attacker), ai);
            if (mine.isEmpty()) {
                continue;
            }
            if (!CombatUtil.canAttackerBeBlockedWithAmount(attacker, combat.getBlockers(attacker).size(), combat)) {
                for (final Card blocker : mine) {
                    // don't touch other player's blockers
                    combat.removeFromCombat(blocker);
                }
            }
        }
    }
    public void assignBlockersForCombat(final Combat combat, final CardCollection excludedBlockers) {
        // TODO plan blocks together with teammates (CR 805.10d)
        List<Card> possibleBlockers = ai.getCreaturesInPlay();
        if (excludedBlockers != null && !excludedBlockers.isEmpty()) {
            possibleBlockers.removeAll(excludedBlockers);
        }
        attackers = sortPotentialAttackers(combat);
        assignBlockers(combat, possibleBlockers);
    }
    /**
     * assignBlockersForCombat() with additional and possibly "virtual" blockers.
     * @param combat combat instance
     * @param blockers blockers to add in addition to creatures already in play
     */
    public void assignAdditionalBlockers(final Combat combat, CardCollectionView blockers) {
        List<Card> possibleBlockers = ai.getCreaturesInPlay();
        for (Card c : blockers) {
            if (!possibleBlockers.contains(c)) {
                possibleBlockers.add(c);
            }
        }
        attackers = sortPotentialAttackers(combat);
        assignBlockers(combat, possibleBlockers);
    }

    /**
     * assignBlockersForCombat() with specific and possibly "virtual" attackers. No other creatures, even if
     * they have already been declared in the combat instance, will be considered.
     * @param combat combat instance
     * @param givenAttackers specific attackers to consider
     */
    public void assignBlockersGivenAttackers(final Combat combat, List<Card> givenAttackers) {
        List<Card> possibleBlockers = ai.getCreaturesInPlay();
        attackers = givenAttackers;
        assignBlockers(combat, possibleBlockers);
    }

    /**
     * Core blocker assignment algorithm.
     * @param combat combat instance
     * @param possibleBlockers list of blockers to be considered
     */
    private void assignBlockers(final Combat combat, List<Card> possibleBlockers) {
        if (attackers.isEmpty()) {
            return;
        }
        blockerClass = decider.getController() instanceof PlayerControllerAi aic && aic.takesShortcuts(attackers.size() * possibleBlockers.size())
                ? buildBlockerClasses(combat, possibleBlockers) : null;

        clearBlockers(combat, possibleBlockers);

        diff = (ai.getLife() * 2) - 5; // This is the minimal gain for an unnecessary trade
        if (diff > 0 && AiProfileUtil.getBoolProperty(ai, AiProps.PLAY_AGGRO)) {
            diff = 0;
        }

        // remove all attackers that can't be blocked anyway
        for (final Card a : attackers) {
            if (!CombatUtil.canBeBlocked(a, null, ai)) { // pass null to skip redundant checks for performance
                attackersLeft.remove(a);
            }
        }

        if (attackersLeft.isEmpty()) {
            return;
        }

        // remove all blockers that can't block anyway
        for (final Card b : possibleBlockers) {
            if (!CombatUtil.canBlock(b, combat)) {
                blockersLeft.remove(b);
            }
        }

        // Begin with the weakest blockers
        CardLists.sortByPowerAsc(blockersLeft);

        // == 1. choose best blocks first ==
        makeGoodBlocks(combat);
        makeGangBlocks(combat);

        // When the AI holds some Fog effect, don't bother about lifeInDanger
        if (!ComputerUtil.hasAFogEffect(ai, ai, checkingOther)) {
            lifeInDanger = ComputerUtilCombat.lifeInDanger(ai, combat);
            makeTradeBlocks(combat);

            if (lifeInDanger) {
                makeChumpBlocks(combat);
            }

            // Reinforce blockers blocking attackers with trample if life is still in danger
            if (lifeInDanger && ComputerUtilCombat.lifeInDanger(ai, combat)) {
                reinforceBlockersAgainstTrample(combat);
            } else {
                lifeInDanger = false;
            }
            // Support blockers not destroying the attacker with more blockers
            // to try to kill the attacker
            if (!lifeInDanger) {
                reinforceBlockersToKill(combat);
            }

            // TODO could be made more accurate if this would be inside each blocker choosing loop instead
            if (removeUnpayableBlocks(combat) || lifeInDanger) {
                lifeInDanger = ComputerUtilCombat.lifeInDanger(ai, combat);
            }

            // == 2. If the AI life would still be in danger make a safer approach ==
            if (lifeInDanger) {
                clearBlockers(combat, possibleBlockers); // reset every block assignment
                makeTradeBlocks(combat);
                makeGoodBlocks(combat);
                // choose necessary chump blocks if life is still in danger
                makeChumpBlocks(combat);

                // Reinforce blockers blocking attackers with trample if life is still in danger
                if (lifeInDanger && ComputerUtilCombat.lifeInDanger(ai, combat)) {
                    reinforceBlockersAgainstTrample(combat);
                } else {
                    lifeInDanger = false;
                }

                makeGangBlocks(combat);
                reinforceBlockersToKill(combat);
            }

            // == 3. If the AI life would be in serious danger make an even safer approach ==
            if (lifeInDanger && ComputerUtilCombat.lifeInSeriousDanger(ai, combat)) {
                clearBlockers(combat, possibleBlockers);
                makeChumpBlocks(combat);

                if (lifeInDanger && ComputerUtilCombat.lifeInDanger(ai, combat)) {
                    makeTradeBlocks(combat);
                } else {
                    lifeInDanger = false;
                }

                if (lifeInDanger && ComputerUtilCombat.lifeInDanger(ai, combat)) {
                    reinforceBlockersAgainstTrample(combat);
                } else {
                    lifeInDanger = false;
                }

                if (!lifeInDanger) {
                    makeGoodBlocks(combat);
                }

                makeGangBlocks(combat);
                reinforceBlockersToKill(combat);
            }
        }

        // block requirements
        // TODO because this isn't done earlier, sometimes a good block will enforce a restriction that prevents another for the requirement
        makeRequiredBlocks(combat);

        // check to see if it's possible to defend a Planeswalker under attack with a chump block,
        // unless life is low enough to be more worried about saving preserving the life total
        if (ai.getController().isAI()) {
            makeChumpBlocksToSavePW(combat);
        }

        // if there are still blockers left, see if it's possible to block Menace creatures with
        // non-lethal blockers that won't kill the attacker but won't die to it as well
        makeGangNonLethalBlocks(combat);

        //Check for validity of blocks in case something slipped through
        for (Card attacker : attackers) {
            if (!CombatUtil.canAttackerBeBlockedWithAmount(attacker, combat.getBlockers(attacker).size(), combat)) {
                for (final Card blocker : CardLists.filterControlledBy(combat.getBlockers(attacker), ai)) {
                    // don't touch other player's blockers
                    combat.removeFromCombat(blocker);
                }
            }
        }
    }

    public static CardCollection orderBlockers(Card attacker, CardCollection blockers) {
        // ordering of blockers, sort by evaluate, then try to kill the best
        int damage = attacker.getNetCombatDamage();
        ComputerUtilCard.sortByEvaluateCreature(blockers);
        final CardCollection first = new CardCollection();
        final CardCollection last = new CardCollection();
        for (Card blocker : blockers) {
            int lethal = ComputerUtilCombat.getEnoughDamageToKill(blocker, damage, attacker, true);
            if (lethal > damage) {
                last.add(blocker);
            } else {
                first.add(blocker);
                damage -= lethal;
            }
        }
        first.addAll(last);

        // TODO: Take total damage, and attempt to maximize killing the greatest evaluation of creatures
        // It's probably generally better to kill the largest creature, but sometimes its better to kill a few smaller ones

        return first;
    }

    /**
     * Orders a blocker that put onto the battlefield blocking. Depends heavily
     * on the implementation of orderBlockers().
     */
    public static CardCollection orderBlocker(final Card attacker, final Card blocker, final CardCollection oldBlockers) {
        // add blocker to existing ordering
        // sort by evaluate, then insert it appropriately
        // relies on current implementation of orderBlockers()
        final CardCollection allBlockers = new CardCollection(oldBlockers);
        allBlockers.add(blocker);
        ComputerUtilCard.sortByEvaluateCreature(allBlockers);
        final int newBlockerIndex = allBlockers.indexOf(blocker);

        int damage = attacker.getNetCombatDamage();

        final CardCollection result = new CardCollection();
        boolean newBlockerIsAdded = false;
        // The new blocker comes right after this one
        final Card newBlockerRightAfter = newBlockerIndex == 0 ? null : allBlockers.get(newBlockerIndex - 1);
        if (newBlockerRightAfter == null
                && damage >= ComputerUtilCombat.getEnoughDamageToKill(blocker, damage, attacker, true)) {
            result.add(blocker);
            newBlockerIsAdded = true;
        }
        // Don't bother to keep damage up-to-date after the new blocker is
        // added, as we can't modify the order of the other cards anyway
        for (final Card c : oldBlockers) {
            final int lethal = ComputerUtilCombat.getEnoughDamageToKill(c, damage, attacker, true);
            damage -= lethal;
            result.add(c);
            if (!newBlockerIsAdded && c == newBlockerRightAfter
                    && damage <= ComputerUtilCombat.getEnoughDamageToKill(blocker, damage, attacker, true)) {
                // If blocker is right after this card in priority and we have
                // sufficient damage to kill it, add it here
                result.add(blocker);
                newBlockerIsAdded = true;
            }
        }
        // We don't have sufficient damage, just add it at the end!
        if (!newBlockerIsAdded) {
            result.add(blocker);
        }

        return result;
    }

    public static CardCollection orderAttackers(Card blocker, CardCollection attackers) {
        // This shouldn't really take trample into account, but otherwise should be pretty similar to orderBlockers
        // ordering of blockers, sort by evaluate, then try to kill the best
        int damage = blocker.getNetCombatDamage();
        ComputerUtilCard.sortByEvaluateCreature(attackers);
        final CardCollection first = new CardCollection();
        final CardCollection last = new CardCollection();
        for (Card attacker : attackers) {
            int lethal = ComputerUtilCombat.getEnoughDamageToKill(attacker, damage, blocker, true);
            if (lethal > damage) {
                last.add(attacker);
            } else {
                first.add(attacker);
                damage -= lethal;
            }
        }
        first.addAll(last);

        // TODO: Take total damage, and attempt to maximize killing the greatest evaluation of creatures
        // It's probably generally better to kill the largest creature, but sometimes its better to kill a few smaller ones

        return first;
    }

    private boolean wouldLikeToRandomlyTrade(Card attacker, Card blocker, Combat combat) {
        // Determines if the AI would like to randomly trade its blocker for the attacker in given combat
        boolean enableRandomTrades = false;
        boolean randomTradeIfBehindOnBoard = false;
        boolean randomTradeIfCreatInHand = false;
        int chanceModForEmbalm = 0;
        int chanceToTradeToSaveWalker = 0;
        int chanceToTradeDownToSaveWalker = 0;
        int minRandomTradeChance = 0;
        int maxRandomTradeChance = 0;
        int maxCreatDiff = 0;
        int maxCreatDiffWithRepl = 0;
        int aiCreatureCount = 0;
        int oppCreatureCount = 0;
        if (ai.getController().isAI()) {
            AiController aic = ((PlayerControllerAi) ai.getController()).getAi();
            // simulation must get same results or it may crash
            if (!aic.usesFullSimulation()) {
                enableRandomTrades = aic.getBoolProperty(AiProps.ENABLE_RANDOM_FAVORABLE_TRADES_ON_BLOCK);
                randomTradeIfBehindOnBoard = aic.getBoolProperty(AiProps.RANDOMLY_TRADE_EVEN_WHEN_HAVE_LESS_CREATS);
                randomTradeIfCreatInHand = aic.getBoolProperty(AiProps.ALSO_TRADE_WHEN_HAVE_A_REPLACEMENT_CREAT);
                minRandomTradeChance = aic.getIntProperty(AiProps.MIN_CHANCE_TO_RANDOMLY_TRADE_ON_BLOCK);
                maxRandomTradeChance = aic.getIntProperty(AiProps.MAX_CHANCE_TO_RANDOMLY_TRADE_ON_BLOCK);
                chanceModForEmbalm = aic.getIntProperty(AiProps.CHANCE_DECREASE_TO_TRADE_VS_EMBALM);
                maxCreatDiff = aic.getIntProperty(AiProps.MAX_DIFF_IN_CREATURE_COUNT_TO_TRADE);
                maxCreatDiffWithRepl = aic.getIntProperty(AiProps.MAX_DIFF_IN_CREATURE_COUNT_TO_TRADE_WITH_REPL);
                chanceToTradeToSaveWalker = aic.getIntProperty(AiProps.CHANCE_TO_TRADE_TO_SAVE_PLANESWALKER);
                chanceToTradeDownToSaveWalker = aic.getIntProperty(AiProps.CHANCE_TO_TRADE_DOWN_TO_SAVE_PLANESWALKER);
            }
        }

        if (!enableRandomTrades) {
            return false;
        }

        aiCreatureCount = ComputerUtil.countUsefulCreatures(ai);

        if (!attackersLeft.isEmpty()) {
            oppCreatureCount = ComputerUtil.countUsefulCreatures(attackersLeft.get(0).getController());
        }

        if (attacker.getOwner().equals(ai) && "6".equals(attacker.getSVar("SacMe"))) {
            // Temporarily controlled object - don't trade with it
            // TODO: find a more reliable way to figure out that control will be reestablished next turn
            return false;
        }

        int numSteps = Math.max(1, ai.getStartingLife() - 5); // e.g. 15 steps between 5 life and 20 life
        float chanceStep = (maxRandomTradeChance - minRandomTradeChance) / numSteps;
        int chance = (int)Math.max(minRandomTradeChance, (maxRandomTradeChance - (Math.max(5, ai.getLife() - 5)) * chanceStep));
        if (chance > maxRandomTradeChance) {
            chance = maxRandomTradeChance;
        }

        int evalAtk = ComputerUtilCard.evaluateCreature(attacker, true, false);
        boolean atkEmbalm = (attacker.hasKeyword(Keyword.EMBALM) || attacker.hasKeyword(Keyword.ETERNALIZE)) && !attacker.isToken();
        boolean blkEmbalm = (blocker.hasKeyword(Keyword.EMBALM) || blocker.hasKeyword(Keyword.ETERNALIZE)) && !blocker.isToken();

        if (atkEmbalm && !blkEmbalm) {
            // The opponent will eventually get his creature back, while the AI won't
            chance = Math.max(0, chance - chanceModForEmbalm);
        }

        int evalBlk;
        if (blocker.isFaceDown() && blocker.getView().canFaceDownBeShownTo(ai.getView()) && blocker.getState(CardStateName.Original).getType().isCreature()) {
            // if the blocker is a face-down creature (e.g. cast via Morph, Manifest), evaluate it
            // in relation to the original state, not to the Morph state
            evalBlk = ComputerUtilCard.evaluateCreature(Card.fromPaperCard(blocker.getPaperCard(), ai), false, true);
        } else {
            evalBlk = ComputerUtilCard.evaluateCreature(blocker, true, false);
        }
        int chanceToSavePW = chanceToTradeDownToSaveWalker > 0 && evalAtk + 1 < evalBlk ? chanceToTradeDownToSaveWalker : chanceToTradeToSaveWalker;
        boolean powerParityOrHigher = blocker.getNetCombatDamage() <= attacker.getNetCombatDamage();
        boolean creatureParityOrAllowedDiff = aiCreatureCount
                + (randomTradeIfBehindOnBoard ? maxCreatDiff : 0) >= oppCreatureCount;
        boolean wantToTradeWithCreatInHand = !checkingOther && randomTradeIfCreatInHand
                && ai.getZone(ZoneType.Hand).contains(CardPredicates.CREATURES)
                && aiCreatureCount + maxCreatDiffWithRepl >= oppCreatureCount;
        boolean wantToSavePlaneswalker = MyRandom.percentTrue(chanceToSavePW)
                && combat.getDefenderByAttacker(attacker) instanceof Card card
                && card.isPlaneswalker();
        boolean wantToTradeDownToSavePW = chanceToTradeDownToSaveWalker > 0;

        return ((evalBlk <= evalAtk + 1) || (wantToSavePlaneswalker && wantToTradeDownToSavePW)) // "1" accounts for tapped.
                && powerParityOrHigher
                && (creatureParityOrAllowedDiff || wantToTradeWithCreatInHand)
                && (MyRandom.percentTrue(chance) || wantToSavePlaneswalker);
    }

    private boolean removeUnpayableBlocks(final Combat combat) {
        int myFreeMana = ComputerUtilMana.getAvailableManaEstimate(ai);
        int currentBlockTax = 0;
        List<Card> oldBlockers = CardLists.filterControlledBy(combat.getAllBlockers(), ai);
        CardLists.sortByPowerDesc(oldBlockers);
        boolean modified = false;

        for (final Card blocker : oldBlockers) {
            // TODO check all blocked attackers
            Cost tax = CombatUtil.getBlockCost(blocker.getGame(), blocker, combat.getAttackersBlockedBy(blocker).get(0));
            int taxCMC = tax != null ? tax.getCostMana().getMana().getCMC() : 0;
            if (myFreeMana < currentBlockTax + taxCMC) {
                combat.removeFromCombat(blocker);
                modified = true;
                continue;
            }
            currentBlockTax += taxCMC;
        }
        return modified;
    }
}
