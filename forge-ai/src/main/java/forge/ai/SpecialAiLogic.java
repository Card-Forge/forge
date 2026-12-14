package forge.ai;

import com.google.common.collect.Iterables;
import com.google.common.collect.Sets;

import forge.ai.ability.TokenAi;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.cost.CostPart;
import forge.game.cost.CostSacrifice;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.Expressions;

import java.util.List;

/*
 * This class contains logic which is shared by several cards with different ability types (e.g. AF ChangeZone / AF Destroy)
 * Ideally, the naming scheme for methods in this class should be doXXXLogic, where XXX is the name of the logic,
 * and the signature of the method should be "public static boolean doXXXLogic(final Player ai, final SpellAbility sa),
 * possibly followed with any additional necessary parameters. These AI logic routines generally do all the work, so returning
 * true from them should indicate that the AI has made a decision and configured the spell ability (targeting, etc.) as it
 * deemed necessary.
 */

public class SpecialAiLogic {
    private static boolean isExpendableAristocratFodder(final Player ai, final SpellAbility sa, final Card source, final Card card) {
        if (card.equals(source)) {
            return false;
        }

        return card.hasSVar("SacMe")
                || ComputerUtil.shouldSacrificeThreatenedCard(ai, card, sa)
                || (card.isCreature()
                        ? ComputerUtilCard.isUselessCreature(ai, card)
                                || ComputerUtilCard.evaluateCreature(card) < ComputerUtilCard.evaluateCreature(source)
                        : ManaSacrifice.sacrificeValue(ai, card) < ComputerUtilCard.evaluateCreature(source));
    }

    private static boolean isRoutineAristocratFodder(final Player ai, final Card card) {
        return card.isCreature()
                ? ComputerUtilCard.isUselessCreature(ai, card) || card.hasSVar("SacMe")
                        || ComputerUtilCard.evaluateCreature(card) <= AiProfileUtil.getIntProperty(ai,
                                AiProps.SACRIFICE_DEFAULT_PREF_MAX_CREATURE_EVAL)
                : ManaSacrifice.sacrificeValue(ai, card) <= ManaSacrifice.FODDER_MAX;
    }

    static CardCollection aristocratSacrificeOptions(final Player ai, final SpellAbility sa, final CardCollection options) {
        final Card source = sa.getHostCard();
        final CardCollection legal = new CardCollection();
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostSacrifice sacrifice && !part.payCostFromSource()) {
                legal.addAll(CardLists.getValidCards(options, sacrifice.getType().split(";"), ai, source, sa));
            }
        }
        legal.removeIf(c -> c.equals(source) || !c.canBeSacrificedBy(sa, false));
        CardCollection protectedOptions = ComputerUtilCost.paymentChoicesWithoutTargets(legal, sa, ai);
        final String logic = sa.getParamOrDefault("AILogic", "");
        final Combat combat = ai.getGame().getCombat();
        final boolean inCombat = ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS) && combat != null;
        final List<GameObject> threatened = ComputerUtil.predictThreatenedObjects(ai, null, true);
        final SpellAbility top = ai.getGame().getStack().isEmpty() ? null : ai.getGame().getStack().peekAbility();
        final boolean gainsProtection = sa.getParamOrDefault("KW", "").contains("Indestructible")
                && !source.hasKeyword(Keyword.INDESTRUCTIBLE)
                && (inCombat && ComputerUtilCombat.combatantWouldBeDestroyed(ai, source, combat)
                        || threatened.contains(source) && top != null
                                && (top.getApi() == ApiType.DealDamage || top.getApi() == ApiType.DamageAll
                                        || top.getApi() == ApiType.Destroy || top.getApi() == ApiType.DestroyAll));
        if (logic.contains(".") && !gainsProtection) {
            protectedOptions = CardLists.filter(protectedOptions, CardPredicates.isType(logic.substring(logic.indexOf('.') + 1)));
        }
        if (inCombat && combat.isAttacking(source) && combat.getBlockers(source).isEmpty()) {
            return protectedOptions; // The lethal-attack calculation may spend otherwise valuable creatures.
        }
        final boolean protectingSource = inCombat && (combat.isAttacking(source) || combat.isBlocking(source))
                || gainsProtection && ComputerUtil.predictThreatenedObjects(ai, null, true).contains(source);
        return CardLists.filter(protectedOptions, c -> threatened.contains(c) || ComputerUtil.shouldSacrificeThreatenedCard(ai, c, sa)
                        || protectingSource && (isExpendableAristocratFodder(ai, sa, source, c)
                                || inCombat && c.isCreature() && ComputerUtilCombat.combatantWouldBeDestroyed(ai, c, combat))
                        || !protectingSource && isRoutineAristocratFodder(ai, c));
    }

    // A logic for cards like Pongify, Crib Swap, Angelic Ascension
    public static boolean doPongifyLogic(final Player ai, final SpellAbility sa) {
        Card source = sa.getHostCard();
        Game game = source.getGame();
        PhaseHandler ph = game.getPhaseHandler();
        boolean isDestroy = ApiType.Destroy.equals(sa.getApi());
        SpellAbility tokenSA = sa.findSubAbilityByType(ApiType.Token);
        if (tokenSA == null) {
            // Used wrong AI logic?
            return false;
        }

        List<Card> targetable = CardUtil.getValidCardsToTarget(sa);

        CardCollection listOpp = CardLists.filterControlledBy(targetable, ai.getOpponents());
        if (isDestroy) {
            listOpp = CardLists.getNotKeyword(listOpp, Keyword.INDESTRUCTIBLE);
            // TODO add handling for cards like targeting dies
        }

        Card choice = null;
        if (!listOpp.isEmpty()) {
            choice = ComputerUtilCard.getMostExpensivePermanentAI(listOpp);
            // can choice even be null?

            if (choice != null) {
                final Card token = TokenAi.spawnToken(choice.getController(), tokenSA);
                if (!token.isCreature() || token.getNetToughness() < 1) {
                    sa.resetTargets();
                    sa.getTargets().add(choice);
                    return true;
                }
                if (choice.isPlaneswalker()) {
                    if (choice.getCurrentLoyalty() * 35 > ComputerUtilCard.evaluateCreature(token)) {
                        sa.resetTargets();
                        sa.getTargets().add(choice);
                        return true;
                    } else {
                        return false;
                    }
                }
                if ((!choice.isCreature() || choice.isTapped()) && ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_BLOCKERS) && ph.isPlayerTurn(ai) // prevent surprise combatant
                        || ComputerUtilCard.evaluateCreature(choice) < 1.5 * ComputerUtilCard.evaluateCreature(token)) {
                    choice = null;
                }
            }
        }

        // See if we have anything we can upgrade
        if (choice == null) {
            CardCollection listOwn = CardLists.filterControlledBy(targetable, ai);
            final Card token = TokenAi.spawnToken(ai, tokenSA);

            Card bestOwnCardToUpgrade = null;
            if (isDestroy) {
                // just choose any Indestructible
                // TODO maybe filter something that doesn't like to be targeted, or does something benefit by targeting
                bestOwnCardToUpgrade = Iterables.getFirst(CardLists.getKeyword(listOwn, Keyword.INDESTRUCTIBLE), null);
            }
            if (bestOwnCardToUpgrade == null) {
                bestOwnCardToUpgrade = ComputerUtilCard.getWorstCreatureAI(CardLists.filter(listOwn, card -> card.isCreature()
                        && (ComputerUtilCard.isUselessCreature(ai, card)
                        || ComputerUtilCard.evaluateCreature(token) > 2 * ComputerUtilCard.evaluateCreature(card))
                ));
            }
            if (bestOwnCardToUpgrade != null) {
                if (ComputerUtilCard.isUselessCreature(ai, bestOwnCardToUpgrade) || (ph.getPhase().isAfter(PhaseType.COMBAT_END) || !ph.isPlayerTurn(ai))) {
                    choice = bestOwnCardToUpgrade;
                }
            }
        }

        if (choice != null) {
            sa.resetTargets();
            sa.getTargets().add(choice);
            return true;
        }

        return false;
    }

    // A logic for cards that say "Sacrifice a creature: CARDNAME gets +X/+X until EOT"
    public static boolean doAristocratLogic(final Player ai, final SpellAbility sa) {
        final Game game = ai.getGame();
        final Combat combat = game.getCombat();
        final Card source = sa.getHostCard();
        final int numOtherCreats = Math.max(0, ai.getCreaturesInPlay().size() - 1);
        final int powerBonus = sa.hasParam("NumAtt") ? AbilityUtils.calculateAmount(source, sa.getParam("NumAtt"), sa) : 0;
        final int toughnessBonus = sa.hasParam("NumDef") ? AbilityUtils.calculateAmount(source, sa.getParam("NumDef"), sa) : 0;
        final boolean indestructible = sa.hasParam("KW") && sa.getParam("KW").contains("Indestructible");
        final int selfEval = ComputerUtilCard.evaluateCreature(source);
        final boolean isThreatened = ComputerUtil.predictThreatenedObjects(ai, null, true).contains(source);

        if (numOtherCreats == 0) {
            return false;
        }

        // Try to protect the card from damage or destruction.
        if (isThreatened && (toughnessBonus > 0 || indestructible)) {
            SpellAbility saTop = game.getStack().peekAbility();

            final boolean destroy = saTop.getApi() == ApiType.Destroy || saTop.getApi() == ApiType.DestroyAll;
            if (saTop.getApi() == ApiType.DealDamage || saTop.getApi() == ApiType.DamageAll || indestructible && destroy) {
                int dmg = destroy ? 0 : AbilityUtils.calculateAmount(saTop.getHostCard(), saTop.getParam("NumDmg"), saTop) + source.getDamage();
                final int numCreatsToSac = indestructible ? 1 : Math.max(1, (int)Math.ceil((dmg - source.getNetToughness() + 1) / toughnessBonus));

                if (numCreatsToSac > 1) { // probably not worth sacrificing too much
                    return false;
                }

                if (indestructible || (source.getNetToughness() <= dmg && source.getNetToughness() + toughnessBonus * numCreatsToSac > dmg)) {
                    final CardCollection sacFodder = CardLists.filter(ai.getCreaturesInPlay(),
                            card -> ComputerUtilCard.isUselessCreature(ai, card)
                                    || card.hasSVar("SacMe")
                                    || ComputerUtilCard.evaluateCreature(card) < selfEval // Maybe around 150 is OK?
                    );
                    return sacFodder.size() >= numCreatsToSac;
                }
            }

            return false;
        }

        if (combat == null) {
            return false;
        }

        if (combat.isAttacking(source)) {
            if (combat.getBlockers(source).isEmpty()) {
                // Unblocked. Check if able to deal lethal, then sac'ing everything is fair game if
                // the opponent is tapped out or if we're willing to risk it (will currently risk it
                // in case it sacs less than half its creatures to deal lethal damage)

                // TODO: also teach the AI to account for Trample, but that's trickier (needs to account fully
                // for potential damage prevention, various effects like reducing damage to 0, etc.)

                final Player defPlayer = combat.getDefendingPlayerRelatedTo(source);
                final boolean defTappedOut = ComputerUtilMana.getAvailableManaEstimate(defPlayer) == 0;

                final boolean isInfect = source.hasKeyword(Keyword.INFECT); // Flesh-Eater Imp
                int lethalDmg = isInfect ? defPlayer.getGame().getRules().getPoisonCountersToLose() - defPlayer.getPoisonCounters() : defPlayer.getLife();

                if (isInfect && !combat.getDefenderByAttacker(source).canReceiveCounters(CounterEnumType.POISON)) {
                    lethalDmg = Integer.MAX_VALUE; // won't be able to deal poison damage to kill the opponent
                }

                final int numCreatsToSac = indestructible ? 1 : (lethalDmg - source.getNetCombatDamage()) / (powerBonus != 0 ? powerBonus : 1);

                if (defTappedOut || numCreatsToSac < numOtherCreats / 2) {
                    return source.getNetCombatDamage() < lethalDmg
                            && source.getNetCombatDamage() + numOtherCreats * powerBonus >= lethalDmg;
                } else {
                    return false;
                }
            } else {
                // We have already attacked. Thus, see if we have a creature to sac that is worse to lose
                // than the card we attacked with.
                final CardCollection sacTgts = CardLists.filter(ai.getCreaturesInPlay(),
                        card -> ComputerUtilCard.isUselessCreature(ai, card)
                                || ComputerUtilCard.evaluateCreature(card) < selfEval
                );

                if (sacTgts.isEmpty()) {
                    return false;
                }

                final int minDefT = Aggregates.min(combat.getBlockers(source), Card::getNetToughness);
                final int DefP = indestructible ? 0 : Aggregates.sum(combat.getBlockers(source), Card::getNetPower);

                // Make sure we don't over-sacrifice, only sac until we can survive and kill a creature
                return source.getNetToughness() - source.getDamage() <= DefP || source.getNetCombatDamage() < minDefT;
            }
        } else {
            // We can't deal lethal, check if there's any sac fodder than can be used for other circumstances
            final CardCollection sacFodder = CardLists.filter(ai.getCreaturesInPlay(),
                    card -> isExpendableAristocratFodder(ai, sa, source, card)
            );

            return !sacFodder.isEmpty();
        }
    }

    // A logic for cards that say "Sacrifice a creature: put X +1/+1 counters on CARDNAME" (e.g. Falkenrath Aristocrat)
    public static AiAbilityDecision doAristocratWithCountersLogic(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final String logic = sa.getParam("AILogic"); // should not even get here unless there's an Aristocrats logic applied
        final boolean isDeclareBlockers = ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS);
        final Game game = ai.getGame();
        final Combat combat = game.getCombat();

        final CardCollection legalFodder = aristocratSacrificeOptions(ai, sa, new CardCollection(ai.getCardsIn(ZoneType.Battlefield)));
        if (legalFodder.isEmpty()) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }

        final boolean gainsProtection = sa.getParamOrDefault("KW", "").contains("Indestructible")
                && !source.hasKeyword(Keyword.INDESTRUCTIBLE);
        if (gainsProtection && isDeclareBlockers && combat != null
                && ComputerUtilCombat.combatantWouldBeDestroyed(ai, source, combat)
                && legalFodder.anyMatch(c -> isExpendableAristocratFodder(ai, sa, source, c))) {
            return new AiAbilityDecision(100, AiPlayDecision.ImpactCombat);
        }

        // Stack responses and combat protection are independent of routine counter growth.
        final boolean isThreatened = ComputerUtil.predictThreatenedObjects(ai, null, true).contains(source);
        if (isThreatened && gainsProtection) {
            if (doAristocratLogic(ai, sa)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }

        // Check if anything is to be gained from the PutCounter subability
        SpellAbility countersSa = null;
        if (sa.getSubAbility() == null || sa.getSubAbility().getApi() != ApiType.PutCounter) {
            if (sa.getApi() == ApiType.PutCounter) {
                // called directly from CountersPutAi
                countersSa = sa;
            }
        } else {
            countersSa = sa.getSubAbility();
        }

        if (countersSa == null) {
            // Shouldn't get here if there is no PutCounter subability (wrong AI logic specified?)
            System.err.println("Warning: AILogic AristocratCounters was specified on " + source + ", but there was no PutCounter SA in chain!");
            return new AiAbilityDecision(0, AiPlayDecision.CantPlaySa);
        }

        String typeToGainCtr = "";
        if (logic.contains(".")) {
            typeToGainCtr = logic.substring(logic.indexOf(".") + 1);
        }
        CardCollection relevantPermanents = typeToGainCtr.isEmpty() ? legalFodder
                : CardLists.filter(legalFodder, CardPredicates.isType(typeToGainCtr));
        if (relevantPermanents.isEmpty()) {
            // No relevant permanents to sac
            return new AiAbilityDecision(0, AiPlayDecision.MissingNeededCards);
        }

        int numCtrs = AbilityUtils.calculateAmount(source, countersSa.getParam("CounterNum"), countersSa);
        if (numCtrs <= 0) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (isDeclareBlockers && combat != null && combat.isBlocking(source)) {
            return aristocratCombatGrowth(ai, sa, relevantPermanents, combat.getAttackersBlockedBy(source), numCtrs, combat);
        }

        if (combat != null && combat.isAttacking(source) && isDeclareBlockers) {
            if (combat.getBlockers(source).isEmpty()) {
                // Unblocked. Check if we can deal lethal after receiving counters.
                final Player defPlayer = combat.getDefendingPlayerRelatedTo(source);
                final boolean defTappedOut = ComputerUtilMana.getAvailableManaEstimate(defPlayer) == 0;

                final boolean isInfect = source.hasKeyword(Keyword.INFECT);
                int lethalDmg = isInfect ? defPlayer.getGame().getRules().getPoisonCountersToLose() - defPlayer.getPoisonCounters() : defPlayer.getLife();

                if (isInfect && !combat.getDefenderByAttacker(source).canReceiveCounters(CounterEnumType.POISON)) {
                    lethalDmg = Integer.MAX_VALUE; // won't be able to deal poison damage to kill the opponent
                }

                // Check if there's anything that will die anyway that can be eaten to gain a perma-bonus
                final CardCollection forcedSacTgts = CardLists.filter(relevantPermanents,
                        card -> ComputerUtil.predictThreatenedObjects(ai, null, true).contains(card)
                                || (combat.isAttacking(card) && combat.isBlocked(card) && ComputerUtilCombat.combatantWouldBeDestroyed(ai, card, combat))
                );
                if (!forcedSacTgts.isEmpty()) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }

                final int numCreatsToSac = Math.max(0, (lethalDmg - source.getNetCombatDamage()) / numCtrs);

                if (defTappedOut || numCreatsToSac < relevantPermanents.size() / 2) {
                    if (source.getNetCombatDamage() < lethalDmg
                            && source.getNetCombatDamage() + relevantPermanents.size() * numCtrs >= lethalDmg) {
                        return new AiAbilityDecision(100, AiPlayDecision.ImpactCombat);
                    }

                    return new AiAbilityDecision(0, AiPlayDecision.DoesntImpactCombat);
                } else {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            } else {
                return aristocratCombatGrowth(ai, sa, relevantPermanents, combat.getBlockers(source), numCtrs, combat);
            }
        } else {
            // We can't deal lethal, check if there's any sac fodder than can be used for other circumstances
            final CardCollection rawThreatenedFodder = CardLists.filter(relevantPermanents,
                    card -> ComputerUtil.predictThreatenedObjects(card.getController(), null, true).contains(card)
            );

            if (!rawThreatenedFodder.isEmpty()) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            final CardCollection threatenedFodder = CardLists.filter(relevantPermanents,
                    card -> ComputerUtil.shouldSacrificeThreatenedCard(ai, card, sa)
            );

            if (!threatenedFodder.isEmpty()) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            final CardCollection sacFodder = CardLists.filter(relevantPermanents,
                    card -> isRoutineAristocratFodder(ai, card)
            );

            if (sacFodder.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.MissingNeededCards);
            }

            final PhaseHandler ph = game.getPhaseHandler();
            if (!ph.isPlayerTurn(ai) || !ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
                return new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
            }

            if (source.getAbilityActivatedThisTurn().getActivators(sa).contains(ai)) {
                return new AiAbilityDecision(0, AiPlayDecision.StopRunawayActivations);
            }

            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
    }

    private static AiAbilityDecision aristocratCombatGrowth(final Player ai, final SpellAbility sa,
            final CardCollection fodder, final List<Card> enemies, final int counters, final Combat combat) {
        final Card source = sa.getHostCard();
        final CardCollection suitable = CardLists.filter(fodder,
                c -> isExpendableAristocratFodder(ai, sa, source, c)
                        || ComputerUtilCombat.combatantWouldBeDestroyed(ai, c, combat));
        final boolean sourceCantDie = ComputerUtilCombat.combatantCantBeDestroyed(ai, source);
        final int needed;
        if (!sourceCantDie && enemies.stream().anyMatch(enemy -> enemy.hasKeyword(Keyword.DEATHTOUCH)
                && ComputerUtilCombat.predictDamageTo(source, enemy.getNetCombatDamage(), enemy, true) > 0)) {
            needed = aristocratSacrificesAgainstDeathtouch(ai, source, enemies, counters, suitable.size(), combat);
        } else {
            final int damage = sourceCantDie ? 0 : Aggregates.sum(enemies, Card::getNetCombatDamage);
            final int sacsToSurvive = sourceCantDie ? 0
                    : Math.max(0, (int) Math.ceil((damage - source.getNetToughness() + source.getDamage() + 1) / (double) counters));
            final int sacsToKill = Math.max(0, (int) Math.ceil(
                    (Aggregates.min(enemies, Card::getLethalDamage) - source.getNetCombatDamage()) / (double) counters));
            needed = Math.max(sacsToSurvive, sacsToKill);
        }
        return needed > 0 && suitable.size() >= needed
                ? new AiAbilityDecision(100, AiPlayDecision.ImpactCombat)
                : new AiAbilityDecision(0, AiPlayDecision.DoesntImpactCombat);
    }

    private static int aristocratSacrificesAgainstDeathtouch(final Player ai, final Card source,
            final List<Card> enemies, final int counters, final int maxSacrifices, final Combat combat) {
        final int unaffordable = maxSacrifices + 1;
        if (source.assignNoCombatDamage()) {
            return unaffordable;
        }

        int earlyDamage = 0;
        boolean earlyDeathtouch = false;
        for (final Card enemy : enemies) {
            if (ComputerUtilCombat.dealsFirstStrikeDamage(enemy, true, combat)) {
                final int damage = ComputerUtilCombat.predictDamageTo(source, enemy.getNetCombatDamage(), enemy, true);
                earlyDamage += damage;
                earlyDeathtouch |= damage > 0 && enemy.hasKeyword(Keyword.DEATHTOUCH);
            }
        }

        final boolean strikesEarly = ComputerUtilCombat.dealsFirstStrikeDamage(source, true, combat);
        if (earlyDeathtouch && !strikesEarly) {
            return unaffordable;
        }
        final CardCollection killable = CardLists.filter(enemies,
                enemy -> source.isWitherDamage() || !ComputerUtilCombat.combatantCantBeDestroyed(ai, enemy));
        final int damagePerCounter = !source.toughnessAssignsDamage() && source.negateCombatAssignedDamage() ? -1 : 1;
        for (int needed = 0; needed <= maxSacrifices; needed++) {
            final int growth = needed * counters;
            final boolean strikesLate = source.hasSecondStrike() && !earlyDeathtouch
                    && earlyDamage < source.getNetToughness() - source.getDamage() + growth;
            // A lethal hit in a damage step doesn't stop the outlet from dealing damage in that same step.
            final int hits = (strikesEarly ? 1 : 0) + (strikesLate ? 1 : 0);
            final int damagePerHit = source.getNetCombatDamage() + growth * damagePerCounter;
            if (hits == 0 || damagePerHit <= 0) {
                continue;
            }
            for (final Card enemy : killable) {
                final int damage = ComputerUtilCombat.predictDamageTo(enemy, damagePerHit, source, true);
                if (damage > 0 && (source.hasKeyword(Keyword.DEATHTOUCH)
                        || damage * hits >= ComputerUtilCombat.getDamageToKill(enemy, false))) {
                    return needed;
                }
            }
        }
        return unaffordable;
    }

    // AF Branch Counterspell with UnlessCost logic (Bring the Ending, Anticognition)
    public static boolean doBranchCounterspellLogic(final Player ai, final SpellAbility sa) {
        // TODO: this is an ugly hack that needs a rewrite if more cards are added with different SA setups or
        // if this is to be made more generic in the future.
        SpellAbility top = ComputerUtilAbility.getTopSpellAbilityOnStack(ai.getGame(), sa);
        if (top == null || !sa.canTarget(top)) {
            return false;
        }
        Card host = sa.getHostCard();

        // pre-target the object to calculate the branch condition SVar, then clean up before running the real check
        sa.getTargets().add(top);
        int value = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("BranchConditionSVar"), sa);
        sa.resetTargets();

        String branchCompare = sa.getParamOrDefault("BranchConditionSVarCompare", "GE1");
        String operator = branchCompare.substring(0, 2);
        String operand = branchCompare.substring(2);
        final int operandValue = AbilityUtils.calculateAmount(host, operand, sa);
        boolean conditionMet = Expressions.compare(value, operator, operandValue);

        SpellAbility falseSub = sa.getAdditionalAbility("FalseSubAbility"); // this ability has the UnlessCost part
        boolean willPlay = false;
        if (!conditionMet && falseSub.hasParam("UnlessCost")) {
            // FIXME: We're emulating the UnlessCost on the SA to run the proper checks.
            // This is hacky, but it works. Perhaps a cleaner way exists?
            sa.getMapParams().put("UnlessCost", falseSub.getParam("UnlessCost"));
            willPlay = SpellApiToAi.Converter.get(ApiType.Counter).canPlayWithSubs(ai, sa).willingToPlay();
            sa.getMapParams().remove("UnlessCost");
        } else {
            willPlay = SpellApiToAi.Converter.get(ApiType.Counter).canPlayWithSubs(ai, sa).willingToPlay();
        }
        return willPlay;
    }

    public static boolean preferHasteForRiot(SpellAbility sa, Player player) {
        // returning true means preferring Haste, returning false means preferring a +1/+1 counter
        final Card host = sa.getHostCard();
        final Game game = host.getGame();
        final Card copy = CardCopyService.getLKICopy(host);
        copy.setLastKnownZone(player.getZone(ZoneType.Battlefield));

        // check state it would have on the battlefield
        CardCollection preList = new CardCollection(copy);
        game.getAction().checkStaticAbilities(false, Sets.newHashSet(copy), preList);
        // reset again?
        game.getAction().checkStaticAbilities(false);

        // can't gain counters, use Haste
        if (!copy.canReceiveCounters(CounterEnumType.P1P1)) {
            return true;
        }

        // already has Haste, use counter
        if (copy.hasKeyword(Keyword.HASTE)) {
            return false;
        }

        // not AI turn
        if (!game.getPhaseHandler().isPlayerTurn(player)) {
            return false;
        }

        // not before Combat
        if (!game.getPhaseHandler().getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return false;
        }

        // TODO check other opponents too if able
        final Player opp = player.getWeakestOpponent();
        if (opp != null) {
            // TODO add predict Combat Damage?
            return opp.getLife() < copy.getNetPower();
        }

        // haste might not be good enough?
        return false;
    }
}
