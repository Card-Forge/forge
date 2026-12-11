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

import com.google.common.collect.*;

import forge.ai.AiCardMemory.MemorySet;
import forge.ai.ability.ProtectAi;
import forge.ai.ability.TokenAi;
import forge.ai.simulation.ElfLoop;
import forge.ai.simulation.OpeningHand;
import forge.ai.simulation.RampPlan;
import forge.card.CardStateName;
import forge.card.CardType;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.*;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.CharmEffect;
import forge.game.card.*;
import forge.game.card.sticker.AppliedSticker;
import forge.game.card.sticker.StickerKind;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.*;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordWithTypeInterface;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.GameLossReason;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.spellability.TargetRestrictions;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.trigger.WrappedAbility;
import forge.game.zone.MagicStack;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.MyRandom;
import forge.util.StreamUtil;
import forge.util.collect.FCollection;
import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * <p>
 * ComputerUtil class.
 * </p>
 *
 * @author Forge
 * @version $Id$
 */
public class ComputerUtil {
    private static final double DEVOUR_SACRIFICE_VALUE_FACTOR = 0.8;

    public static boolean handlePlayingSpellAbility(final Player ai, SpellAbility sa, Consumer<SpellAbility> chooseTargets) {
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        if (!ComputerUtilCost.canPaySourceStateCost(sa, ai)) {
            return false; // whoever chose it, a tapped or summoning-sick source cannot pay its own {T}: no free activation
        }
        RunawayLoop.note(ai, sa);
        if (!sa.isCopied() && !sa.isTrigger() && ai.getController() instanceof PlayerControllerAi pc) {
            if (pc.getAi().hasFailedToCast(sa)) {
                return false;
            }
            // Costs must not be paid for something that can't go on the stack: if the targets are not legal now, they
            // won't be after paying either. A caller that chooses the targets itself (chooseTargets) does that later.
            if (chooseTargets == null && !game.getStack().hasLegalTargeting(sa)) {
                pc.getAi().noteFailedCast(AiController.castKey(sa));
                game.fireEvent(new forge.game.event.GameEventAddLog(forge.game.GameLogEntryType.STACK_ADD,
                        source + " - [AI did not cast, no legal targets] - " + sa.getDescription()));
                return false;
            }
        }
        final Card host = sa.getHostCard();
        final Zone hz = host.isCopiedSpell() ? null : host.getZone();
        boolean movedToStack = false;
        source.setSplitStateToPlayAbility(sa);

        if (sa.isSpell() && !source.isCopiedSpell()) {
            sa = AbilityUtils.addSpliceEffects(sa);
            if (sa.getSplicedCards() != null && !sa.getSplicedCards().isEmpty() && ai.getController().isAI()) {
                // we need to reconsider and retarget the SA after additional SAs have been added onto it via splice,
                // otherwise the AI will fail to add the card to stack and that'll knock it out of the game
                sa.resetTargets();
                if (((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa) != AiPlayDecision.WillPlay) {
                    // for whatever reason the AI doesn't want to play the thing with the spliced subs anymore,
                    // proceeding past this point may result in an illegal play
                    return false;
                }
            }

            sa.setHostCard(game.getAction().moveToStack(source, sa));
            movedToStack = true;
        }

        if (!sa.isCopied()) {
            sa.resetPaidHash();
            sa.setPaidLife(0);
        }

        sa = GameActionUtil.addExtraKeywordCost(sa);

        if (sa.getApi() == ApiType.Charm && !CharmEffect.makeChoices(sa)) {
            // 603.3c If no mode is chosen, the ability is removed from the stack.
            abandonCast(game, sa, hz, movedToStack, new CostPayment(sa.getPayCosts(), sa));
            return false;
        }
        if (chooseTargets != null) {
            chooseTargets.accept(sa);
            if (!sa.isTargetNumberValid()) {
                // the spell is already in the stack zone: it has to go back, or it is lost
                abandonCast(game, sa, hz, movedToStack, new CostPayment(sa.getPayCosts(), sa));
                return false;
            }
        }
        // Spell Permanents inherit their cost from Mana Cost
        final Cost cost = sa.getPayCosts();
        // Read the adjusted cost before payment: a reducer may be part of a cost that changes while it is paid.
        final boolean freeEquip = RunawayLoop.isFreeEquip(ai, sa);

        final boolean refreeze = game.getStack().isFrozen();
        game.getStack().freezeStack(sa);

        final CostPayment pay = new CostPayment(cost, sa);
        if (pay.payComputerCosts(new AiCostDecision(ai, sa, false))) {
            RunawayLoop.noteEquip(ai, sa, freeEquip);
            game.getStack().addAndUnfreeze(sa);
            if (sa.getSplicedCards() != null && !sa.getSplicedCards().isEmpty()) {
                game.getAction().reveal(sa.getSplicedCards(), ai, true, "Computer reveals spliced cards from ");
            }
            return true;
        }
        // Should not arrive here: the costs could not be paid after all. What was paid is given back and the card goes
        // back to where it was cast from (it used to stay in the stack zone, gone from the game).
        System.out.println("[" + sa.getActivatingPlayer() + "] AI failed to play " + sa.getHostCard() + " [" + sa.getHostCard().getZone() + "]");
        if (!refreeze) {
            game.getStack().unfreezeStack();
        }
        sa.setSkip(true);
        final Card back = abandonCast(game, sa, hz, movedToStack, pay);
        if (back != null) {
            for (SpellAbility csa : back.getSpellAbilities()) {
                csa.setSkip(true);
            }
        }
        return false;
    }

    /**
     * Takes back a cast that stops before the spell is on the stack: what was paid is refunded, and a spell that was
     * already moved to the stack zone goes back to the zone it came from.
     *
     * @return the card as it is now
     */
    private static Card abandonCast(final Game game, final SpellAbility sa, final Zone fromZone,
                                    final boolean movedToStack, final CostPayment pay) {
        pay.refundPayment();
        final Card onStack = sa.getHostCard();
        if (movedToStack && fromZone != null && onStack != null && onStack.isInZone(ZoneType.Stack)) {
            return game.getStack().returnStrandedSpell(onStack, fromZone);
        }
        return onStack;
    }

    private static boolean hasDiscardHandCost(final Cost cost) {
        if (cost == null) {
            return false;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostDiscard) {
                final CostDiscard disc = (CostDiscard) part;
                if (disc.getType().equals("Hand")) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int counterSpellRestriction(final Player ai, final SpellAbility sa) {
        // Restriction Level is Based off a handful of factors

        int restrict = 0;

        final Card source = sa.getHostCard();
        final TargetRestrictions tgt = sa.getTargetRestrictions();

        // Play higher costing spells first?
        final Cost cost = sa.getPayCosts();

        // Consider the costs here for relative "scoring"
        if (hasDiscardHandCost(cost)) {
            // Null Brooch aid
            restrict -= ai.getCardsIn(ZoneType.Hand).size() * 20;
        }

        // Abilities before Spells (card advantage)
        if (sa.isActivatedAbility()) {
            restrict += 40;
        }

        // TargetValidTargeting gets biggest bonus
        if (tgt.getSAValidTargeting() != null) {
            restrict += 35;
        }

        // Unless Cost gets significant bonus + 10-Payment Amount
        final String unless = sa.getParam("UnlessCost");
        if (unless != null && !unless.endsWith(">")) {
            final int amount = AbilityUtils.calculateAmount(source, unless, sa);

            // this is enough as long as the AI is only smart enough to target top of stack
            final int usableManaSources = ComputerUtilMana.getAvailableManaSources(ComputerUtilAbility.getTopSpellAbilityOnStack(ai.getGame(), sa).getActivatingPlayer(), true).size();

            // If the Unless isn't enough, this should be less likely to be used
            if (amount > usableManaSources) {
                restrict += 20 - (2 * amount);
            } else {
                restrict -= (10 - (2 * amount));
            }
        }

        // Then base on Targeting Restriction
        final String[] validTgts = tgt.getValidTgts();
        if (validTgts.length != 1 || !validTgts[0].equals("Card")) {
            restrict += 10;
        }

        // And lastly give some bonus points to least restrictive TargetType
        // (Spell,Ability,Triggered)
        final String tgtType = sa.getParam("TargetType");
        if (tgtType != null) {
            restrict -= 5 * tgtType.split(",").length;
        }
        return restrict;
    }

    public static final boolean playStack(SpellAbility sa, final Player ai, final Game game) {
        if (!ComputerUtilCost.canPayCost(sa, ai, false)) {
            return false;
        }

        final Card source = sa.getHostCard();
        final int waitingMark = game.getTriggerHandler().getWaitingTriggerCount();

        Zone fromZone = game.getZoneOf(source);
        int zonePosition = 0;
        if (fromZone != null) {
            zonePosition = fromZone.getCards().indexOf(source);
        }

        if (sa.isSpell() && !source.isCopiedSpell()) {
            sa.setHostCard(game.getAction().moveToStack(source, sa));
            sa = GameActionUtil.addExtraKeywordCost(sa);
        }

        final Cost cost = sa.getPayCosts();
        final CostPayment pay = new CostPayment(cost, sa);

        // do this after card got added to stack
        if (!sa.checkRestrictions(ai)) {
            GameActionUtil.rollbackAbility(sa, fromZone, zonePosition, pay, source, waitingMark);
            return false;
        }

        if (pay.payComputerCosts(new AiCostDecision(ai, sa, false))) {
            game.getStack().add(sa);
            return true;
        }
        return false;
    }

    public static final boolean playNoStack(final Player ai, SpellAbility sa, final Game game, final boolean effect) {
        // TODO: We should really restrict what doesn't use the Stack
        if (!ComputerUtilCost.canPayCost(sa, ai, effect)) {
            return false;
        }

        final Card source = sa.getHostCard();
        if (!effect && sa.isSpell() && !source.isCopiedSpell()) {
            sa.setHostCard(game.getAction().moveToStack(source, sa));
            sa = GameActionUtil.addExtraKeywordCost(sa);
        }

        final Cost cost = sa.getPayCosts();
        final CostPayment pay = new CostPayment(cost, sa);
        if (pay.payComputerCosts(new AiCostDecision(ai, sa, effect))) {
            AbilityUtils.resolve(sa);
            return true;
        }

        return false;
    }

    public static Card getCardPreference(final Player ai, final Card activate, final String pref, final CardCollection typeList) {
        return getCardPreference(ai, activate, pref, typeList, null);
    }
    public static Card getCardPreference(final Player ai, final Card activate, final String pref, CardCollection typeList, SpellAbility sa) {
        final Game game = ai.getGame();
        final boolean aristocratCounters = pref.contains("SacCost") && sa != null
                && sa.getParamOrDefault("AILogic", "").startsWith("AristocratCounters");
        if (aristocratCounters) {
            typeList = SpecialAiLogic.aristocratSacrificeOptions(ai, sa, typeList);
            final CardCollection threatened = CardLists.filter(typeList,
                    c -> predictThreatenedObjects(ai, null, true).contains(c) || shouldSacrificeThreatenedCard(ai, c, sa));
            if (!threatened.isEmpty()) {
                return ComputerUtilCard.getWorstAI(threatened);
            }
        }
        String prefDef = "";
        if (activate != null) {
            prefDef = activate.getSVar("AIPreference");
            final String[] prefGroups = prefDef.split("\\|");
            for (String prefGroup : prefGroups) {
                final String[] prefValid = prefGroup.trim().split("\\$");
                if (prefValid[0].equals(pref) && !prefValid[1].startsWith("Special:")) {
                    CardCollection overrideList = null;
                    if (activate.hasSVar("AIPreferenceOverride")) {
                        overrideList = CardLists.getValidCards(typeList, activate.getSVar("AIPreferenceOverride"), activate.getController(), activate, null);
                    }

                    for (String validItem : prefValid[1].split(",")) {
                        final CardCollection prefList = CardLists.getValidCards(typeList, validItem, activate.getController(), activate, null);
                        int threshold = getAIPreferenceParameter(activate, "CreatureEvalThreshold", sa);
                        int minNeeded = getAIPreferenceParameter(activate, "MinCreaturesBelowThreshold", sa);

                        if (threshold != -1) {
                            List<Card> toRemove = Lists.newArrayList();
                            for (Card c : prefList) {
                                if (c.isCreature()) {
                                    if (ComputerUtilCard.isUselessCreature(ai, c) || ComputerUtilCard.evaluateCreature(c) <= threshold) {
                                        continue;
                                    }
                                    if (ComputerUtilCard.hasActiveUndyingOrPersist(c)) {
                                        continue;
                                    }
                                    toRemove.add(c);
                                }
                            }
                            prefList.removeAll(toRemove);
                        }
                        if (minNeeded != -1) {
                            if (prefList.size() < minNeeded) {
                                return null;
                            }
                        }

                        if (!prefList.isEmpty() || (overrideList != null && !overrideList.isEmpty())) {
                            if ("true".equalsIgnoreCase(activate.getSVar("AIPreferBestCard"))) {
                                return ComputerUtilCard.getBestAI(overrideList == null ? prefList : overrideList);
                            }
                            return ComputerUtilCard.getWorstAI(overrideList == null ? prefList : overrideList);
                        }
                    }
                }
            }
        }
        if (pref.contains("SacCost")) {
            // search for permanents with SacMe. priority 1 is the lowest, priority 5 the highest
            for (int ip = 0; ip < 6; ip++) {
                final int priority = 6 - ip;
                if (priority == 2 && ai.isCardInPlay("Crucible of Worlds")) {
                    CardCollection landsInPlay = CardLists.getType(typeList, "Land");
                    if (!landsInPlay.isEmpty()) {
                        // Don't need more land.
                        return ComputerUtilCard.getWorstLand(landsInPlay);
                    }
                }
                final CardCollection sacMeList = CardLists.filter(typeList, c -> (c.hasSVar("SacMe") && Integer.parseInt(c.getSVar("SacMe")) == priority)
                        || (priority == 1 && shouldSacrificeThreatenedCard(ai, c, sa))
                );
                if (!sacMeList.isEmpty()) {
                    CardLists.shuffle(sacMeList);
                    return sacMeList.getFirst();
                }
            }

            if (AiProfileUtil.getBoolProperty(ai, AiProps.SACRIFICE_DEFAULT_PREF_ENABLE)) {
                // TODO combine these into a Valid check
                int minCMC = AiProfileUtil.getIntProperty(ai, AiProps.SACRIFICE_DEFAULT_PREF_MIN_CMC);
                int maxCMC = AiProfileUtil.getIntProperty(ai, AiProps.SACRIFICE_DEFAULT_PREF_MAX_CMC);
                int maxCreatureEval = AiProfileUtil.getIntProperty(ai, AiProps.SACRIFICE_DEFAULT_PREF_MAX_CREATURE_EVAL);
                boolean allowTokens = AiProfileUtil.getBoolProperty(ai, AiProps.SACRIFICE_DEFAULT_PREF_ALLOW_TOKENS);
                List<String> dontSac = Arrays.asList("Black Lotus", "Mox Pearl", "Mox Jet", "Mox Emerald", "Mox Ruby", "Mox Sapphire", "Lotus Petal");
                CardCollection allowList = CardLists.filter(typeList, card -> {
                    if (card.isCreature() && ComputerUtilCard.evaluateCreature(card) > maxCreatureEval) {
                        return false;
                    }

                    if (card.hasKeyword(Keyword.DISTURB) || card.hasKeyword(Keyword.ESCAPE)) {
                        return true;
                    }

                    return (allowTokens && card.isToken())
                            || (card.getCMC() >= minCMC && card.getCMC() <= maxCMC && !dontSac.contains(card.getName()));
                });
                if (!allowList.isEmpty()) {
                    CardLists.sortByCmcDesc(allowList);
                    return allowList.getLast();
                }
            }

            // Sac lands
            final CardCollection landsToSac = CardLists.getType(typeList, "Land");
            if (!landsToSac.isEmpty()) {
                final int landsInHand = Math.min(2, CardLists.getType(ai.getCardsIn(ZoneType.Hand), "Land").size());
                final CardCollection nonLandsInHand = CardLists.getNotType(ai.getCardsIn(ZoneType.Hand), "Land");
                nonLandsInHand.addAll(ai.getCardsIn(ZoneType.Library));
                // TODO add +1 for X shards
                final int highestCMC = Math.max(6, Aggregates.max(nonLandsInHand, Card::getCMC));
                if (ai.getLandsInPlay().size() + landsInHand >= highestCMC) {
                    // Don't need more land
                    return ComputerUtilCard.getWorstLand(landsToSac);
                }
            }

            // try everything when about to die
            if (PhaseType.COMBAT_DECLARE_BLOCKERS.equals(game.getPhaseHandler().getPhase()) && ComputerUtil.protectRecursion(sa,
                        () -> ComputerUtilCombat.lifeInSeriousDanger(ai, game.getCombat()), false)) {
                final CardCollection nonCreatures = CardLists.getNotType(typeList, "Creature");
                if (!nonCreatures.isEmpty()) {
                    return ComputerUtilCard.getWorstAI(nonCreatures);
                } else if (!typeList.isEmpty()) {
                    // TODO make sure survival is possible in case the creature blocks a trampler
                    return ComputerUtilCard.getWorstAI(typeList);
                }
            }
            if (aristocratCounters && !typeList.isEmpty()) {
                return ComputerUtilCard.getWorstAI(typeList);
            }
        }
        else if (pref.contains("DiscardCost")) { // search for permanents with DiscardMe
            if (ai.getController() instanceof PlayerControllerAi) {
                final Card madness = ((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai).combos
                        .madnessDiscard(ai, typeList);
                if (madness != null) {
                    return madness; // it comes back as a cheap spell
                }
            }
            for (int ip = 0; ip < 6; ip++) { // priority 0 is the lowest, priority 5 the highest
                final int priority = 6 - ip;
                for (Card c : typeList) {
                    if (priority == 3 && c.isLand() && ai.isCardInPlay("Crucible of Worlds")) {
                        return c;
                    }
                    if (c.hasSVar("DiscardMe") && Integer.parseInt(c.getSVar("DiscardMe")) == priority) {
                        return c;
                    }
                }
            }

            if (activate != null && ComputerUtilCost.isFreeCastAllowedByPermanent(ai, "Discard")) {
                // Dream Halls allows to discard 1 worthless card to cast 1 expensive for free
                // Do it even if nothing marked for discard in hand, if it's worth doing!
                int mana = ComputerUtilMana.getAvailableManaEstimate(ai, false);

                boolean cantAffordSoon = activate.getCMC() > mana + 1;
                boolean wrongColor = !activate.getColor().hasNoColorsExcept(ColorSet.fromNames(ComputerUtilCost.getAvailableManaColors(ai, List.of())).getColor());

                // Only do this for spells, not activated abilities
                // We can't pay for this spell even if we play another land, or have wrong colors
                if (!activate.isInPlay() && (cantAffordSoon || wrongColor)) {
                    CardCollection options = new CardCollection();
                    for (Card c : typeList) {
                        // Try to avoid stupidity by playing cheap spells and paying for them with expensive spells
                        // while the intention was to do things the other way around
                        if (c.isCreature() && activate.isCreature()) {
                            if (ComputerUtilCard.evaluateCreature(c) < ComputerUtilCard.evaluateCreature(activate)) {
                                options.add(c);
                            }
                        } else if (c.getCMC() <= activate.getCMC()) {
                            options.add(c);
                        }
                    }
                    if (!options.isEmpty()) {
                        return ComputerUtilCard.getWorstAI(options);
                    }
                }
            }

            if (prefDef.contains("DiscardCost$Special:SurvivalOfTheFittest")) {
                return SpecialCardAi.SurvivalOfTheFittest.considerDiscardTarget(ai);
            }

            // Discard lands
            final CardCollection landsInHand = CardLists.getType(typeList, "Land");
            if (!landsInHand.isEmpty()) {
                final int numLandsInPlay = CardLists.count(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS_PRODUCING_MANA);
                final CardCollection nonLandsInHand = CardLists.getNotType(ai.getCardsIn(ZoneType.Hand), "Land");
                final int highestCMC = Math.max(6, Aggregates.max(nonLandsInHand, Card::getCMC));
                if (numLandsInPlay >= highestCMC
                        || (numLandsInPlay + landsInHand.size() > 6 && landsInHand.size() > 1)) {
                    // Don't need more land
                    return ComputerUtilCard.getWorstLand(landsInHand);
                }
            }

            CardCollection replayKW = typeList.filter(c -> c.hasKeyword(Keyword.DISTURB) || c.hasKeyword(Keyword.ESCAPE) || c.hasKeyword(Keyword.DISTURB)
                    || c.hasKeyword(Keyword.FLASHBACK));
            if (!replayKW.isEmpty()) {
                return Aggregates.random(replayKW);
            }

            // try everything when about to die
            if (activate != null && "Reality Smasher".equals(activate.getName()) ||
                    game.getPhaseHandler().getPhase().equals(PhaseType.COMBAT_DECLARE_BLOCKERS)
                    && ComputerUtilCombat.lifeInSeriousDanger(ai, game.getCombat())) {
                if (!typeList.isEmpty()) {
                    return ComputerUtilCard.getWorstAI(typeList);
                }
            }
        } else if (pref.contains("DonateMe")) {
            // search for permanents with DonateMe. priority 1 is the lowest, priority 5 the highest
            for (int ip = 0; ip < 6; ip++) {
                final int priority = 6 - ip;
                for (Card c : typeList) {
                    if (c.hasSVar("DonateMe") && Integer.parseInt(c.getSVar("DonateMe")) == priority) {
                        return c;
                    }
                }
            }
        }
        return null;
    }

    public static int getAIPreferenceParameter(final Card c, final String paramName, SpellAbility sa) {
        if (!c.hasSVar("AIPreferenceParams")) {
            return -1;
        }

        String[] params = StringUtils.split(c.getSVar("AIPreferenceParams"), '|');
        for (String param : params) {
            String[] props = StringUtils.split(param, "$");
            String parName = props[0].trim();
            String parValue = props[1].trim();

            switch (parName) {
                case "CreatureEvalThreshold":
                    // Threshold of 150 is just below the level of a 1/1 mana dork or a 2/2 baseline creature with no keywords
                    if (paramName.equals(parName)) {
                        int num = 0;
                        try {
                            num = Integer.parseInt(parValue);
                        } catch (NumberFormatException nfe) {
                            String[] valParts = StringUtils.split(parValue, "/");
                            CardCollection foundCards  = AbilityUtils.getDefinedCards(c, valParts[0], sa);
                            if (!foundCards.isEmpty()) {
                                num = ComputerUtilCard.evaluateCreature(foundCards.get(0));
                            }
                            valParts[0] = Integer.toString(num);
                            if (valParts.length > 1) {
                                num = AbilityUtils.doXMath(num, valParts[1], c, sa);
                            }
                        }
                        return num;
                    }
                    break;
                case "MinCreaturesBelowThreshold":
                    if (paramName.equals(parName)) {
                        return Integer.parseInt(parValue);
                    }
                    break;
                default:
                    System.err.println("Warning: unknown parameter " + parName + " in AIPreferenceParams for card " + c);
                    break;
            }
        }

        return -1;
    }

    public static CardCollection chooseSacrificeType(final Player ai, String type, final SpellAbility ability, final Card target, final boolean effect, final int amount, final CardCollectionView exclude) {
        final Card source = ability.getHostCard();
        boolean differentNames = false;
        if (type.contains("+WithDifferentNames")) {
            differentNames = true;
            type = type.replace("+WithDifferentNames", "");
        }

        CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), type.split(";"), source.getController(), source, ability);
        if (differentNames) {
            final Set<Card> uniqueNameCards = Sets.newLinkedHashSet();
            for (final Card card : typeList) {
                // CR 201.2b Those objects have different names only if each of them has at least one name and no two objects in that group have a name in common
                if (!card.hasNoName()) {
                    uniqueNameCards.add(card);
                }
            }
            typeList.clear();
            typeList.addAll(uniqueNameCards);
        }

        if (exclude != null) {
            typeList.removeAll(exclude);
        }

        typeList = CardLists.filter(typeList, CardPredicates.canBeSacrificedBy(ability, effect));

        // don't sacrifice the card we're pumping
        typeList = ComputerUtilCost.paymentChoicesWithoutTargets(typeList, ability, ai);
        if (ability.getParamOrDefault("AILogic", "").startsWith("AristocratCounters")) {
            typeList = SpecialAiLogic.aristocratSacrificeOptions(ai, ability, typeList);
        }

        // if the source has "Casualty", don't sacrifice cards that may have granted the effect
        // TODO: is there a surefire way to determine which card added Casualty?
        if (source.hasKeyword(Keyword.CASUALTY)) {
            typeList = CardLists.filter(typeList, CardPredicates.hasSVar("AIDontSacToCasualty").negate());
        }

        if (typeList.size() < amount) {
            return null;
        }

        final CardCollection sacList = new CardCollection();
        int count = 0;

        while (count < amount) {
            Card prefCard = getCardPreference(ai, source, "SacCost", typeList, ability);
            if (prefCard == null && ability.isManaAbility()) {
                // paying for mana: give up what the AI would miss least (a token, a creature that comes back)
                prefCard = ManaSacrifice.chooseFodder(ai, typeList);
            }
            if (prefCard == null) {
                prefCard = ComputerUtilCard.getWorstAI(typeList);
            }
            if (prefCard == null) {
                return null;
            }
            sacList.add(prefCard);
            typeList.remove(prefCard);
            count++;
        }
        return sacList;
    }

    public static CardCollection chooseCollectEvidence(final Player ai, CostCollectEvidence cost, final Card activate, int amount, SpellAbility sa, final boolean effect) {
        CardCollection typeList = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), CardPredicates.canExiledBy(sa, effect));

        if (CardLists.getTotalCMC(typeList) < amount) return null;

        typeList.sort(CardLists.CmcComparator);

        // TODO AI needs some improvements here
        // What's the best way to choose evidence to collect?
        // Probably want to filter out cards that have graveyard abilities/castable from graveyard
        // Ideally we remove as few cards as possible "Don't overspend"

        final CardCollection exileList = new CardCollection();
        while (amount > 0) {
            Card c = typeList.remove(0);

            amount -= c.getCMC();

            exileList.add(c);
        }

        return exileList;
    }

    public static CardCollection chooseExileFrom(final Player ai, CostExile cost, final Card activate, final int amount, SpellAbility sa, final boolean effect) {
        CardCollection typeList;
        if (cost.zoneRestriction != 1) {
            typeList = new CardCollection(ai.getGame().getCardsIn(cost.from));
        } else {
            typeList = new CardCollection(ai.getCardsIn(cost.from));
        }
        typeList = CardLists.getValidCards(typeList, cost.getType().split(";"), activate.getController(), activate, sa);

        return chooseExileFromList(ai, typeList, activate, amount, sa, effect);
    }

    public static CardCollection chooseExileFromList(final Player ai, CardCollection typeList, final Card activate, final int amount, SpellAbility sa, final boolean effect) {
        typeList = CardLists.filter(typeList, CardPredicates.canExiledBy(sa, effect));

        // don't exile the card we're pumping
        typeList = ComputerUtilCost.paymentChoicesWithoutTargets(typeList, sa, ai);

        if (typeList.size() < amount) {
            return null;
        }

        if (ai.getController() instanceof PlayerControllerAi) {
            // never pay with the win card of the deck (Grief's evoke must not exile Living End): without anything
            // else to pay with, a cost is not paid at all
            final CardCollection safe = ((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai).combos.withoutProtected(typeList);
            if (safe.size() < typeList.size()) {
                if (safe.size() < amount && !effect) {
                    return null;
                }
                if (safe.size() >= amount) {
                    typeList = safe;
                }
            }
        }

        CardLists.sortByPowerAsc(typeList);
        if (sa.isCraft()) {
            // remove anything above 3 CMC so that high tier stuff doesn't get exiled with this
            CardCollection toRemove = new CardCollection();
            for (Card exileTgt : typeList) {
                if (exileTgt.isInPlay() && exileTgt.getCMC() >= 3) toRemove.add(exileTgt);
            }
            typeList.removeAll(toRemove);

            // TODO sort flashback and the like to end

            if (typeList.size() < amount) return null;

            // FIXME: This is suboptimal, maybe implement a single comparator that'll take care of all of this?
            CardLists.sortByCmcDesc(typeList);
            Collections.reverse(typeList);
            typeList.sort((a, b) -> {
                if (!a.isInPlay() && b.isInPlay()) return -1;
                else if (!b.isInPlay() && a.isInPlay()) return 1;
                else return 0;
            }); // something that's not on the battlefield should come first
        }

        return typeList.subList(0, amount);
    }

    public static CardCollection choosePutToLibraryFrom(final Player ai, final ZoneType zone, final String type, final Card activate,
            final Card target, final int amount, SpellAbility sa) {
        CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(zone), type.split(";"), activate.getController(), activate, sa);

        // don't move the card we're pumping
        typeList = ComputerUtilCost.paymentChoicesWithoutTargets(typeList, sa, ai);

        if (typeList.size() < amount) {
            return null;
        }

        CardLists.sortByPowerAsc(typeList);
        final CardCollection list = new CardCollection();

        if (zone != ZoneType.Hand) {
            Collections.reverse(typeList);
        }

        for (int i = 0; i < amount; i++) {
            list.add(typeList.get(i));
        }
        return list;
    }

    public static CardCollection chooseTapType(final Player ai, final String type, final Card activate, final boolean tap, final int amount, final CardCollectionView exclude, SpellAbility sa) {
        CardCollection all = new CardCollection(ai.getCardsIn(ZoneType.Battlefield));
        all.removeAll(exclude);
        CardCollection typeList = CardLists.getValidCards(all, type.split(";"), activate.getController(), activate, sa);

        typeList = CardLists.filter(typeList, CardPredicates.CAN_TAP);

        if (tap) {
            typeList.remove(activate);
        }

        if (typeList.size() < amount) {
            return null;
        }

        if (sa.isKeyword(Keyword.STATION)) {
            typeList.removeAll(CardLists.filter(typeList, c -> c.getNetPower() <= 0));
        }

        CardLists.sortByPowerAsc(typeList);
        // TODO prefer noncreatures without tap abilities

        final CardCollection tapList = new CardCollection();

        for (int i = 0; i < amount; i++) {
            tapList.add(typeList.get(i));
        }
        return tapList;
    }

    public static CardCollection chooseTapTypeAccumulatePower(final Player ai, final String type, final SpellAbility sa,
            final boolean tap, final int amount, final CardCollectionView exclude) {
        // Used for Crewing vehicles, ideally we sort by useless creatures. Can't Attack/Defender
        int totalPower = 0;
        final Card activate = sa.getHostCard();

        CardCollection all = new CardCollection(ai.getCardsIn(ZoneType.Battlefield));
        all.removeAll(exclude);
        CardCollection typeList = CardLists.getValidCards(all, type.split(";"), activate.getController(), activate, sa);

        typeList = CardLists.filter(typeList, sa.isCrew() ? CardPredicates.CAN_CREW : CardPredicates.CAN_TAP);

        if (tap) {
            typeList.remove(activate);
        }
        ComputerUtilCard.sortByEvaluateCreature(typeList);
        Collections.reverse(typeList);

        final CardCollection tapList = new CardCollection();

        // Accumulate from "worst" creature
        for (Card next : typeList) {
            int pow = next.getNetPower();
            if (pow <= 0) {
                continue;
            }
            if (pow >= amount) {
                // If the power of this creature matches the totalPower needed
                // Might as well only use this creature?
                tapList.clear();
            }
            tapList.add(next);
            totalPower = CardLists.getTotalPower(tapList, sa);
            if (totalPower >= amount) {
                break;
            }
        }

        if (totalPower < amount) {
            return null;
        }
        return tapList;
    }

    public static CardCollection chooseUntapType(final Player ai, final String type, final Card activate, final boolean untap, final int amount, SpellAbility sa) {
        CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), type.split(";"), activate.getController(), activate, sa);

        typeList = CardLists.filter(typeList, c -> c.canUntap(null, false) &&
                (c.getCounters(CounterEnumType.STUN) == 0 || c.canRemoveCounters(CounterEnumType.STUN)));

        if (untap) {
            typeList.remove(activate);
        }

        if (typeList.size() < amount) {
            return null;
        }

        CardLists.sortByPowerDesc(typeList);

        return typeList.subList(0, amount);
    }

    public static CardCollection chooseReturnType(final Player ai, final String type, final Card activate, final Card target, final int amount, SpellAbility sa) {
        CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), type.split(";"), activate.getController(), activate, sa);

        // don't bounce the card we're pumping
        // TODO unless it can be used as a save
        typeList = ComputerUtilCost.paymentChoicesWithoutTargets(typeList, sa, ai);

        if (typeList.size() < amount) {
            return new CardCollection();
        }

        CardLists.sortByPowerAsc(typeList);
        final CardCollection returnList = new CardCollection();

        for (int i = 0; i < amount; i++) {
            returnList.add(typeList.get(i));
        }
        return returnList;
    }

    public static CardCollection choosePermanentsToSacrifice(final Player ai, final CardCollectionView cardlist, final int amount, final SpellAbility source,
            final boolean destroy, final boolean isOptional) {
        CardCollection remaining = new CardCollection(cardlist);
        final CardCollection sacrificed = new CardCollection();
        final Card host = source.getHostCard();
        final int considerSacThreshold = getAIPreferenceParameter(host, "CreatureEvalThreshold", source);

        if ("OpponentOnly".equals(source.getParam("AILogic"))) {
            if (!source.getActivatingPlayer().isOpponentOf(ai)) {
                return sacrificed; // sacrifice none
            }
        } else if ("DesecrationDemon".equals(source.getParam("AILogic"))) {
            if (!SpecialCardAi.DesecrationDemon.considerSacrificingCreature(ai, source)) {
                return sacrificed; // don't sacrifice unless in special conditions specified by DesecrationDemon AI
            }
        } else if ("Lethal".equals(source.getParam("AILogic"))) {
            for (Card c : cardlist) {
                boolean isLethal = false;
                for (Player opp : ai.getOpponents()) {
                    if (opp.canLoseLife() && !opp.cantLoseForZeroOrLessLife() && c.getNetPower() >= opp.getLife()) {
                        isLethal = true;
                        break;
                    }
                }
                for (Card creature : ai.getOpponents().getCreaturesInPlay()) {
                    if (creature.canBeDestroyed() && c.getNetPower() >= creature.getNetToughness()) {
                        isLethal = true;
                        break;
                    }
                }
                if (c.hasSVar("SacMe") || isLethal) {
                    sacrificed.add(c);
                    if (sacrificed.size() == amount) {
                        return sacrificed;
                    }
                }
            }
            if (sacrificed.size() < amount) {
                System.err.println("Warning: AILogic Lethal could not meaningfully select enough cards for the AF Sacrifice on " + source.getHostCard());
            }
        } else if (isOptional && source.getActivatingPlayer().isOpponentOf(ai)) {
            // Check if not sacrificing would result in lethal life loss
            boolean wouldDieFromNotSacrificing = false;
            if (ai.canLoseLife() && !ai.cantLoseForZeroOrLessLife()) {
                // Look for a SubAbility that causes life loss to players who don't sacrifice
                SpellAbility sub = source.getSubAbility();
                while (sub != null) {
                    if (sub.getApi() == ApiType.LoseLife) {
                        String defined = sub.getParamOrDefault("Defined", "");
                        // Check if this targets the AI (e.g., OppNonRememberedController, TriggeredPlayer)
                        if (defined.contains("OppNon") || defined.contains("Opponent") || defined.contains("TriggeredPlayer")) {
                            int lifeAmount = AbilityUtils.calculateAmount(host, sub.getParam("LifeAmount"), sub);
                            if (lifeAmount >= ai.getLife()) {
                                wouldDieFromNotSacrificing = true;
                            }
                        }
                        break;
                    }
                    sub = sub.getSubAbility();
                }
            }
            if (!wouldDieFromNotSacrificing) {
                return sacrificed; // sacrifice none since we won't die from it
            }
            // Otherwise, continue to choose permanents to sacrifice to avoid dying
        }

        if ("Scapeshift".equals(host.getName()) && RampPlan.valakutAccessible(ai)) {
            // Keep the payoff and the existing Mountains needed for the fetched Mountains to trigger it.
            remaining.removeIf(c -> c.getName().startsWith("Valakut"));
            final CardCollection mountains = CardLists.filter(remaining, c -> c.getType().hasSubtype("Mountain"));
            for (int i = 0; i < RampPlan.scapeshiftMountainsToKeep(ai) && !mountains.isEmpty(); i++) {
                final Card keep = ComputerUtilCard.getBestLandAI(mountains);
                if (keep == null) {
                    break;
                }
                remaining.remove(keep);
                mountains.remove(keep);
            }
        }

        boolean exceptSelf = "ExceptSelf".equals(source.getParam("AILogic"));
        boolean removedSelf = false;

        if (isOptional && source.isKeyword(Keyword.DEVOUR)) {
            return chooseDevourSacrifices(source, remaining, ai, amount, considerSacThreshold);
        }
        if (isOptional && source.isKeyword(Keyword.EXPLOIT)) {
            for (Trigger t : host.getTriggers()) {
                if (t.getMode() == TriggerType.Exploited) {
                    final SpellAbility exSA = t.ensureAbility().copy(ai);

                    exSA.setTrigger(t);

                    // Run non-mandatory trigger.
                    // These checks only work if the Executing SpellAbility is an Ability_Sub.
                    if (exSA instanceof AbilitySub && !SpellApiToAi.Converter.get(exSA).doTrigger(ai, exSA, false)) {
                        // AI would not run this trigger if given the chance
                        return sacrificed;
                    }
                }
            }
            remaining = filterOptionalSacrificeCandidates(source, remaining, ai, considerSacThreshold);
        }

        int max = Math.min(remaining.size(), amount);
        if ("Scapeshift".equals(host.getName()) && RampPlan.valakutAccessible(ai)) {
            max = Math.min(max, RampPlan.scapeshiftLandsToSacrifice(ai));
        }

        if (exceptSelf && max < remaining.size()) {
            removedSelf = remaining.remove(host);
        }

        for (int i = 0; i < max; i++) {
            Card c = chooseCardToSacrifice(source, remaining, ai, destroy);
            remaining.remove(c);
            if (c != null) {
                sacrificed.add(c);
            }
        }

        if (sacrificed.isEmpty() && removedSelf) {
            sacrificed.add(host);
        }

        return sacrificed;
    }

    private static CardCollection chooseDevourSacrifices(final SpellAbility source, final CardCollection remaining,
            final Player ai, final int amount, final int considerSacThreshold) {
        final Card host = source.getHostCard();
        final String valid = source.getKeyword() instanceof KeywordWithTypeInterface typed
                ? typed.getValidType() + ".Other" : source.getParamOrDefault("SacValid", "Creature.Other");
        final CardCollection legal = CardLists.getValidCards(remaining, valid, ai, host, source);
        legal.removeIf(c -> !c.canBeSacrificedBy(source, true));
        if (host.isCreature() && ElfLoop.devourAll(ai, host)) {
            final CardCollection sacrificed = new CardCollection();
            for (final Card card : legal) {
                if (sacrificed.size() >= amount) {
                    break;
                }
                if (card.isCreature() && !card.equals(host)) {
                    sacrificed.add(card);
                }
            }
            return sacrificed;
        }
        final CardCollection creatureFodder = filterOptionalSacrificeCandidates(source, legal, ai, considerSacThreshold);
        final CardCollection candidates = CardLists.filter(legal, c -> c.isLand() || creatureFodder.contains(c)
                || (!c.isCreature() && (c.isToken() || getCardPreference(ai, host, "SacCost", new CardCollection(c), source) != null)));
        final CardCollection sacrificed = new CardCollection();

        if (!host.isCreature() || candidates.isEmpty()) {
            return sacrificed;
        }

        final CardCollection nonlands = CardLists.getNotType(ai.getCardsIn(ZoneType.Hand), "Land");
        nonlands.addAll(CardLists.getNotType(ai.getCardsIn(ZoneType.Library), "Land"));
        final int landReserve = Math.max(6, Aggregates.max(nonlands, Card::getCMC));
        final int landsInHand = Math.min(2, CardLists.getType(ai.getCardsIn(ZoneType.Hand), "Land").size());
        int landBudget = Math.max(0, ai.getLandsInPlay().size() + landsInHand - landReserve);
        if (landBudget == 0 && host.getNetToughness() <= 0) {
            landBudget = 1; // A single land can keep an otherwise dead Devour creature alive.
        }

        final int searchLandBudget = landBudget;
        final CardCollection rankedCandidates = new CardCollection(candidates);
        final Map<Card, Integer> sacrificeValues = new HashMap<>();
        for (final Card card : candidates) {
            sacrificeValues.put(card, ManaSacrifice.sacrificeValue(ai, card));
        }

        final int initialScore = evaluateDevourCreature(source, sacrificed);
        final CardCollection prefix = new CardCollection();
        double sacrificeValue = 0;
        double bestGain = 0;
        final int max = Math.min(candidates.size(), amount);

        while (prefix.size() < max && !candidates.isEmpty()) {
            if (landBudget == 0) {
                candidates.removeIf(Card::isLand);
            }
            if (candidates.isEmpty()) {
                break;
            }
            final Card next = chooseCardToSacrifice(source, candidates, ai, false);
            if (next == null) {
                break;
            }
            candidates.remove(next);
            prefix.add(next);
            if (next.isLand()) {
                landBudget--;
            }
            sacrificeValue += sacrificeValues.get(next);
            final double gain = evaluateDevourCreature(source, prefix) - initialScore
                    - sacrificeValue * DEVOUR_SACRIFICE_VALUE_FACTOR;
            if (gain > bestGain) {
                sacrificed.clear();
                sacrificed.addAll(prefix);
                bestGain = gain;
            }
        }

        final int searchCandidateLimit = 6; // At most 63 additional bundle evaluations.
        rankedCandidates.sort(Comparator.comparingInt(sacrificeValues::get));
        final CardCollection searchCandidates = new CardCollection(searchCandidateLimit);
        int searchLands = 0;
        for (final Card card : rankedCandidates) {
            if (card.isLand() && searchLands >= searchLandBudget) {
                continue;
            }
            searchCandidates.add(card);
            if (card.isLand()) {
                searchLands++;
            }
            if (searchCandidates.size() == searchCandidateLimit) {
                break;
            }
        }

        for (int mask = 1; mask < (1 << searchCandidates.size()); mask++) {
            if (Integer.bitCount(mask) > max) {
                continue;
            }
            final CardCollection combination = new CardCollection();
            double combinationValue = 0;
            for (int i = 0; i < searchCandidates.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    final Card card = searchCandidates.get(i);
                    combination.add(card);
                    combinationValue += sacrificeValues.get(card);
                }
            }
            final double gain = evaluateDevourCreature(source, combination) - initialScore
                    - combinationValue * DEVOUR_SACRIFICE_VALUE_FACTOR;
            if (gain > bestGain) {
                sacrificed.clear();
                sacrificed.addAll(combination);
                bestGain = gain;
            }
        }

        return sacrificed;
    }

    private static int evaluateDevourCreature(final SpellAbility source, final CardCollection sacrifices) {
        final Card host = source.getHostCard();
        final Card copy = CardCopyService.getLKICopy(host);
        copy.clearRemembered();
        copy.addRemembered(sacrifices);
        final SpellAbility counter = source.findSubAbilityByType(ApiType.PutCounter).copy(copy, true);
        final int addedCounters = AbilityUtils.calculateAmount(copy, counter.getParam("CounterNum"), counter);
        copy.setCounters(CounterEnumType.P1P1, copy.getCounters(CounterEnumType.P1P1) + addedCounters);
        copy.setZone(host.getZone());
        return copy.getNetToughness() <= 0 ? 0 : ComputerUtilCard.evaluateCreature(copy, true, false);
    }

    private static CardCollection filterOptionalSacrificeCandidates(final SpellAbility source, final CardCollection remaining,
            final Player ai, final int considerSacThreshold) {
        return CardLists.filter(remaining, c -> {
            int sacThreshold = 190;

            String logic = source == null ? "" : source.getParamOrDefault("AILogic", "");
            if (logic.startsWith("SacForDamage")) {
                final int damageAmt = logic.contains("cmc") ? c.getManaCost().getCMC() : c.getNetPower();
                if (damageAmt <= 0) {
                    return false;
                } else if (damageAmt >= ai.getOpponentsSmallestLifeTotal()) {
                    return true;
                } else if (logic.endsWith(".GiantX2") && c.getType().hasCreatureType("Giant")
                        && damageAmt * 2 >= ai.getOpponentsSmallestLifeTotal()) {
                    return true; // TODO: generalize this for any type and actually make the AI prefer giants?
                }
            }

            if ("DesecrationDemon".equals(logic)) {
                sacThreshold = SpecialCardAi.DesecrationDemon.getSacThreshold();
            } else if (considerSacThreshold != -1) {
                sacThreshold = considerSacThreshold;
            }

            if (c.hasSVar("SacMe") || (c.isCreature() && ComputerUtilCard.evaluateCreature(c) < sacThreshold)) {
                return true;
            }

            if (ComputerUtilCard.hasActiveUndyingOrPersist(c)) {
                return true;
            }

            return false;
        });
    }

    // Precondition it wants: remaining are reverse-sorted by CMC
    private static Card chooseCardToSacrifice(final SpellAbility source, CardCollection remaining, final Player ai, final boolean destroy) {
        // If somehow ("Drop of Honey") they suggest to destroy opponent's card - use the chance!
        for (Card c : remaining) { // first compare is fast, second is precise
            if (ai.isOpponentOf(c.getController()))
                return c;
        }

        if (destroy) {
            final CardCollection indestructibles = CardLists.getKeyword(remaining, Keyword.INDESTRUCTIBLE);
            if (!indestructibles.isEmpty()) {
                return indestructibles.get(0);
            }
        }

        for (int prio = 6; prio > 0; prio--) {
            for (Card card : remaining) {
                if (card.hasSVar("SacMe") && Integer.parseInt(card.getSVar("SacMe")) == prio) {
                    return card;
                }
            }
        }

        if (source.isEmerge() || source.isOffering()) {
            // don't sac when cost wouldn't be reduced
            remaining = CardLists.filter(remaining, CardPredicates.greaterCMC(1));
        }

        Card c = null;
        if (CardLists.getNotType(remaining, "Creature").isEmpty()) {
            c = ComputerUtilCard.getWorstCreatureAI(remaining);
        }
        else if (CardLists.getNotType(remaining, "Land").isEmpty()) {
            c = ComputerUtilCard.getWorstLand(CardLists.filter(remaining, CardPredicates.LANDS));
        }
        else {
            c = ComputerUtilCard.getWorstPermanentAI(remaining, false, false, false, false);
        }

        if (c != null && c.isEnchanted()) {
            // TODO: choose "worst" controlled enchanting Aura
            for (Card aura : c.getEnchantedBy()) {
                if (aura.getController().equals(c.getController()) && remaining.contains(aura)) {
                    return aura;
                }
            }
        }
        return c;
    }

    public static boolean canRegenerate(Player ai, final Card card) {
        if (!card.canBeShielded()) {
            return false;
        }

        final Player controller = card.getController();
        final Game game = controller.getGame();
        final CardCollectionView l = controller.getCardsIn(ZoneType.Battlefield);
        for (final Card c : l) {
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (!sa.isActivatedAbility() || sa.getApi() != ApiType.Regenerate) {
                    continue;
                }

                // Combat prediction asks this for many creatures. Rule out
                // unrelated regeneration abilities before evaluating their costs.
                final TargetRestrictions tgt = sa.getTargetRestrictions();
                if (tgt != null) {
                    if (!CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), tgt.getValidTgts(), controller, sa.getHostCard(), sa).contains(card)) {
                        continue;
                    }
                } else if (!AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("Defined"), sa).contains(card)) {
                    continue;
                }

                sa.setActivatingPlayer(controller);
                // Paying the cost can sacrifice a permanent for mana, which asks whether that permanent is
                // threatened, which predicts combat, which asks canRegenerate again: guard against that loop (#13121)
                if (!ComputerUtil.protectRecursion(sa, () -> sa.canPlay() && ComputerUtilCost.canPayCost(sa, controller, false), false)) {
                    continue;
                }

                if (controller == ai) {
                    final Cost abCost = sa.getPayCosts();
                    if (abCost != null) {
                        if (!ComputerUtilCost.checkLifeCost(controller, abCost, c, 4, sa)) {
                            continue; // Won't play ability
                        }

                        if (ComputerUtil.protectRecursion(sa, () -> !ComputerUtilCost.checkSacrificeCost(controller, abCost, c, sa)
                                || !ComputerUtilCost.checkCreatureSacrificeCost(controller, abCost, c, sa), true)) {
                            continue; // Won't play ability
                        }
                    }
                }

                return true;
            }
        }

        return false;
    }

    public static int possibleDamagePrevention(final Card card) {
        int prevented = 0;

        final Player controller = card.getController();
        final Game game = controller.getGame();

        final CardCollectionView l = controller.getCardsIn(ZoneType.Battlefield);
        for (final Card c : l) {
            for (final SpellAbility sa : c.getSpellAbilities()) {
                // if SA is from AF_Counter don't add to getPlayable
                if (!sa.isActivatedAbility() || sa.getApi() != ApiType.PreventDamage) {
                    continue;
                }

                if (!(sa.canPlay() && ComputerUtilCost.canPayCost(sa, controller, false))) {
                    continue;
                }

                if (AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("Defined"), sa).contains(card)) {
                    prevented += AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("Amount"), sa);
                }
                final TargetRestrictions tgt = sa.getTargetRestrictions();
                if (tgt != null) {
                    if (CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), tgt.getValidTgts(), controller, sa.getHostCard(), sa).contains(card)) {
                        prevented += AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("Amount"), sa);
                    }
                }
            }
        }
        return prevented;
    }

    /**
     * Is it OK to cast this for less than the Max Targets?
     * @param source the source Card
     * @return true if it's OK to cast this Card for less than the max targets
     */
    public static boolean shouldCastLessThanMax(final Player ai, final Card source) {
        if (source.getXManaCostPaid() > 0) {
            // If TargetMax is MaxTgts (i.e., an "X" cost), this is fine because AI is limited by payment resources available.
            return true;
        }
        if (aiLifeInDanger(ai, false, 0)) {
            // Otherwise, if life is possibly in danger, then this is fine.
            return true;
        }
        // do not play now.
        return false;
    }

    /**
     * Is this discard probably worse than a random draw?
     * @param discard Card to discard
     * @return boolean
     */
    public static boolean isWorseThanDraw(final Player ai, Card discard) {
        if (discard.hasSVar("DiscardMe")) {
            return true;
        }

        final Game game = ai.getGame();
        final CardCollection landsInPlay = CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS_PRODUCING_MANA);
        final CardCollection landsInHand = CardLists.filter(ai.getCardsIn(ZoneType.Hand), CardPredicates.LANDS);
        final CardCollection nonLandsInHand = CardLists.getNotType(ai.getCardsIn(ZoneType.Hand), "Land");
        final int highestCMC = Math.max(6, Aggregates.max(nonLandsInHand, Card::getCMC));
        final int discardCMC = discard.getCMC();
        if (discard.isLand()) {
            if (landsInPlay.size() >= highestCMC
                    || (landsInPlay.size() + landsInHand.size() > 6 && landsInHand.size() > 1)
                    || (landsInPlay.size() > 3 && nonLandsInHand.size() == 0)) {
                // Don't need more land.
                return true;
            }
        } else { //non-land
            if (discardCMC > landsInPlay.size() + landsInHand.size() + 2) {
                // not castable for some time.
                return true;
            } else if (!game.getPhaseHandler().isPlayerTurn(ai)
                    && game.getPhaseHandler().getPhase().isAfter(PhaseType.MAIN2)
                    && discardCMC > landsInPlay.size() + landsInHand.size()
                    && discardCMC > landsInPlay.size() + 1
                    && nonLandsInHand.size() > 1) {
                // not castable for at least one other turn.
                return true;
            } else if (landsInPlay.size() > 5 && discard.getCMC() <= 1
                    && !discard.hasProperty("hasXCost", ai, null, null)) {
                // Probably don't need small stuff now.
                return true;
            }
        }
        return false;
    }

    // returns true if it's better to wait until blockers are declared
    public static boolean waitForBlocking(final SpellAbility sa) {
        final Game game = sa.getActivatingPlayer().getGame();
        final PhaseHandler ph = game.getPhaseHandler();

        return sa.getHostCard().isCreature()
                && sa.getPayCosts().hasTapCost()
                && (ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_BLOCKERS)
                        && !ph.isPlayerNextTurn(sa.getActivatingPlayer()))
                && !sa.getHostCard().hasSVar("EndOfTurnLeavePlay")
                && !sa.hasParam("ActivationPhases");
    }

    public static boolean castPermanentInMain1(final Player ai, final SpellAbility sa) {
        final Card card = sa.getHostCard();
        final CardState cardState = card.isFaceDown() ? card.getState(CardStateName.Original) : card.getCurrentState();

        if (card.hasSVar("PlayMain1")) {
            if (card.getSVar("PlayMain1").equals("ALWAYS") || sa.getPayCosts().hasNoManaCost()) {
                return true;
            } else if (card.getSVar("PlayMain1").equals("OPPONENTCREATURES")) {
                // Only play these main1 when the opponent has creatures (stealing and giving them haste)
                if (!ai.getOpponents().getCreaturesInPlay().isEmpty()) {
                    return true;
                }
            } else if (!card.getController().getCreaturesInPlay().isEmpty()) {
                return true;
            }
        }

        // cast Backup creatures in main 1 to pump attackers
        if (cardState.hasKeyword(Keyword.BACKUP)) {
            for (Card potentialAtkr: ai.getCreaturesInPlay()) {
                if (ComputerUtilCard.doesCreatureAttackAI(ai, potentialAtkr)) {
                    return true;
                }
            }
        }

        // if AI has no speed, play start your engines on Main1
        if (ai.noSpeed() && cardState.hasKeyword(Keyword.START_YOUR_ENGINES)) {
            return true;
        }

        // cast Blitz in main 1 if the creature attacks
        if (sa.isBlitz() && ComputerUtilCard.doesSpecifiedCreatureAttackAI(ai, card)) {
            return true;
        }

        // try not to cast Raid creatures in main 1 if an attack is likely
        if ("Count$AttackersDeclared".equals(card.getSVar("RaidTest")) && !cardState.hasKeyword(Keyword.HASTE)) {
            for (Card potentialAtkr: ai.getCreaturesInPlay()) {
                if (ComputerUtilCard.doesCreatureAttackAI(ai, potentialAtkr)) {
                    return false;
                }
            }
        }

        // ideally we'd check with cost reducers included
        if (card.getManaCost().isZero()) {
            return true;
        }

        if (cardState.hasKeyword(Keyword.EXALTED) || cardState.hasKeyword(Keyword.EXTORT)) {
            return true;
        }

        // Planning to choose Haste for Riot
        if (cardState.hasKeyword(Keyword.RIOT) && SpecialAiLogic.preferHasteForRiot(sa, ai)) {
            return true;
        }

        // if we have non-persistent mana in our pool, would be good to try to use it and not waste it
        if (ai.getManaPool().willManaBeLostAtEndOfPhase()) {
            // TODO should check if some will be kept and skip those
            boolean canUseToPayCost = false;
            for (byte color : ManaAtom.MANATYPES) {
                // tries to reuse any amount of colorless if cost only has generic
                if (ai.getManaPool().getAmountOfColor(color) > 0 && card.getManaCost().canBePaidWithAvailable(color)) {
                    canUseToPayCost = true;
                    break;
                }
            }

            if (canUseToPayCost) {
                return true;
            }
        }

        if (card.isCreature() && !cardState.hasKeyword(Keyword.DEFENDER)
                && (cardState.hasKeyword(Keyword.HASTE) || hasACardGivingHaste(ai, true) || sa.isDash())) {
            return true;
        }

        // cast equipment in Main1 when there are creatures to equip and no other unequipped equipment
        if (card.isEquipment()) {
            boolean playNow = false;
            for (Card c : card.getController().getCardsIn(ZoneType.Battlefield)) {
                if (c.isEquipment() && !c.isEquipping()) {
                    playNow = false;
                    break;
                }
                if (!playNow && c.isCreature() && ComputerUtilCombat.canAttackNextTurn(c) && c.canBeAttached(card, null)) {
                    playNow = true;
                }
            }
            if (playNow) {
                return true;
            }
        }

        // get all cards the computer controls with BuffedBy
        final CardCollectionView buffed = ai.getCardsIn(ZoneType.Battlefield);
        for (Card buffedcard : buffed) {
            if (buffedcard.hasSVar("BuffedBy")) {
                final String buffedby = buffedcard.getSVar("BuffedBy");
                final String[] bffdby = buffedby.split(",");
                if (card.isValid(bffdby, buffedcard.getController(), buffedcard, sa)) {
                    return true;
                }
            }
            if (card.isCreature()) {
                if (buffedcard.hasKeyword(Keyword.SOULBOND) && !buffedcard.isPaired()) {
                    return true;
                }
                if (buffedcard.hasKeyword(Keyword.EVOLVE)) {
                    if (buffedcard.getNetPower() < card.getNetPower() || buffedcard.getNetToughness() < card.getNetToughness()) {
                        return true;
                    }
                }
            }

            if (ApiType.PermanentNoncreature.equals(sa.getApi()) && buffedcard.hasKeyword(Keyword.PROWESS)) {
                // non creature Permanent spell
                return true;
            }

            if (cardState.hasKeyword(Keyword.SOULBOND) && buffedcard.isCreature() && !buffedcard.isPaired()) {
                return true;
            }
        } // BuffedBy

        // there's a good chance AI will attack weak target
        final CardCollectionView antibuffed = ai.getWeakestOpponent().getCardsIn(ZoneType.Battlefield);
        for (Card buffedcard : antibuffed) {
            if (buffedcard.hasSVar("AntiBuffedBy")) {
                final String buffedby = buffedcard.getSVar("AntiBuffedBy");
                final String[] bffdby = buffedby.split(",");
                if (card.isValid(bffdby, buffedcard.getController(), buffedcard, sa)) {
                    return true;
                }
            }
        } // AntiBuffedBy

        final CardCollectionView vengevines = ai.getCardsIn(ZoneType.Graveyard, "Vengevine");
        if (!vengevines.isEmpty()) {
            final CardCollectionView creatures = ai.getCardsIn(ZoneType.Hand);
            final CardCollection creatures2 = new CardCollection();
            for (int i = 0; i < creatures.size(); i++) {
                if (creatures.get(i).isCreature() && creatures.get(i).getManaCost().getCMC() <= 3) {
                    creatures2.add(creatures.get(i));
                }
            }
            if (((creatures2.size() + CardUtil.getThisTurnCast("Creature.YouCtrl", vengevines.get(0), null, ai).size()) > 1)
                    && card.isCreature() && card.getManaCost().getCMC() <= 3) {
                return true;
            }
        }
        return false;
    }

    public static boolean castSpellInMain1(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final SpellAbility sub = sa.getSubAbility();

        if (source != null && "ALWAYS".equals(source.getSVar("PlayMain1"))) {
            return true;
        }

        // an instant or sorcery before combat pumps a prowess creature that is going to attack
        if (ProwessTiming.worthBeforeCombat(ai, sa)) {
            return true;
        }

        if (sub != null) {
            final ApiType api = sub.getApi();
            if (ApiType.Encode == api && !ai.getCreaturesInPlay().isEmpty()) {
                return true;
            }
            if (ApiType.PumpAll == api && !ai.getCreaturesInPlay().isEmpty()) {
                return true;
            }
            if (ApiType.Pump == api) {
                return true;
            }
        }

        boolean checkThreshold = sa.isSpell() && !ai.hasThreshold() && !source.isInZone(ZoneType.Graveyard);
        final CardCollectionView buffed = ai.getCardsIn(ZoneType.Battlefield);
        for (Card buffedCard : buffed) {
            if (buffedCard.hasSVar("BuffedBy")) {
                final String buffedby = buffedCard.getSVar("BuffedBy");
                final String[] bffdby = buffedby.split(",");
                if (source.isValid(bffdby, buffedCard.getController(), buffedCard, sa)) {
                    return true;
                }
            }
            if (ApiType.PermanentNoncreature.equals(sa.getApi()) && buffedCard.hasKeyword(Keyword.PROWESS)) {
                return true;
            }
            //Fill the graveyard for Threshold
            if (checkThreshold) {
                for (StaticAbility stAb : buffedCard.getStaticAbilities()) {
                    if ("Threshold".equals(stAb.getParam("Condition"))) {
                        return true;
                    }
                }
            }
        }

        // there's a good chance AI will attack weak target
        final CardCollectionView antibuffed = ai.getWeakestOpponent().getCardsIn(ZoneType.Battlefield);
        for (Card buffedcard : antibuffed) {
            if (buffedcard.hasSVar("AntiBuffedBy")) {
                final String buffedby = buffedcard.getSVar("AntiBuffedBy");
                final String[] bffdby = buffedby.split(",");
                if (source.isValid(bffdby, buffedcard.getController(), buffedcard, sa)) {
                    return true;
                }
            }
        } // AntiBuffedBy

        if (sub != null) {
            return castSpellInMain1(ai, sub);
        }

        return false;
    }

    // returns true if the AI should stop using the ability
    public static boolean preventRunAwayActivations(final SpellAbility sa) {
        if (!sa.isActivatedAbility()) {
            return false;
        }

        if (RunawayLoop.exceeded(sa)) {
            return true;
        }

        int activations = sa.getActivationsThisTurn();

        //10 activations should still be acceptable
        if (activations < 10) {
            return false;
        }

        return MyRandom.getRandom().nextFloat() >= Math.pow(.95, activations);
    }

    public static boolean activateForCost(SpellAbility sa, final Player ai) {
        final Cost abCost = sa.getPayCosts();
        final Card source = sa.getHostCard();
        if (abCost == null) {
            return false;
        }
        if (abCost.hasTapCost() && source.hasSVar("AITapDown")) {
            return true;
        }
        if (sa.getRootAbility().isPwAbility() && ai.getGame().getPhaseHandler().is(PhaseType.MAIN2)) {
            for (final CostPart part : sa.getRootAbility().getPayCosts().getCostParts()) {
                if (part instanceof CostPutCounter) {
                    return part.convertAmount() == null || part.convertAmount() > 0 || ai.isCardInPlay("Carth the Lion");
                }
            }
        }
        for (final CostPart part : abCost.getCostParts()) {
            if (part instanceof CostSacrifice sac) {
                final List<Card> typeList = sac.payCostFromSource() ? List.of(source) :
                        CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), sac.getType(), source.getController(), source, sa);
                for (Card c : typeList) {
                    if (c.getSVar("SacMe").equals("6")) {
                        return true;
                    } else if (shouldSacrificeThreatenedCard(ai, c, sa)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    public static boolean hasACardGivingHaste(final Player ai, final boolean checkOpponentCards) {
        final CardCollection all = new CardCollection(ai.getCardsIn(ZoneType.Battlefield, ZoneType.Command));

        // Special for Anger
        if (!ai.getGame().isCardInPlay("Yixlid Jailer")
                && !ai.getCardsIn(ZoneType.Graveyard, "Anger").isEmpty()
                && !CardLists.getType(all, "Mountain").isEmpty()) {
            return true;
        }

        // Special for Odric
        if (ai.isCardInPlay("Odric, Lunarch Marshal")
                && !CardLists.getKeyword(all, Keyword.HASTE).isEmpty()) {
            return true;
        }

        // check for Continuous abilities that grant Haste
        for (final Card c : all) {
            for (StaticAbility stAb : c.getStaticAbilities()) {
                if (stAb.checkMode(StaticAbilityMode.Continuous) && stAb.hasParam("AddKeyword")
                        && stAb.getParam("AddKeyword").contains("Haste")) {
                    if (c.isEquipment() && c.getEquipping() == null) {
                        return true;
                    }

                    final String affected = stAb.getParam("Affected");
                    if (stAb.hasParam("AffectedDefined") || affected == null) {
                        continue;
                    }
                    if (affected.startsWith("Creature") && (affected.contains("YouCtrl") || !affected.contains("."))) {
                        return true;
                    }
                    if (affected.contains("Creature.PairedWith") && !c.isPaired()) {
                        return true;
                    }
                }
            }

            for (Trigger t : c.getTriggers()) {
                Map<String, String> params = t.getMapParams();
                if (!"ChangesZone".equals(params.get("Mode"))
                        || !"Battlefield".equals(params.get("Destination"))
                        || !params.containsKey("ValidCard")) {
                    continue;
                }

                final String valid = params.get("ValidCard");
                if (valid.contains("Creature.YouCtrl") || valid.contains("Other+YouCtrl") ) {
                    final SpellAbility sa = t.getOverridingAbility();
                    if (sa != null && sa.getApi() == ApiType.Pump && sa.hasParam("KW")
                            && sa.getParam("KW").contains("Haste")) {
                        return true;
                    }
                }
            }
        }

        all.addAll(ai.getCardsActivatableInExternalZones(true));
        all.addAll(ai.getCardsIn(ZoneType.Hand));

        for (final Card c : all) {
            if (c.getZone().getPlayer() != null && c.getZone().getPlayer() != ai && c.mayPlay(ai).isEmpty()) {
                continue;
            }
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (sa.getApi() == ApiType.Pump && sa.hasParam("KW") && sa.getParam("KW").contains("Haste")) {
                    return true;
                }
            }
        }

        if (checkOpponentCards) {
            // Check if the opponents have any cards giving Haste to all creatures on the battlefield
            CardCollection opp = new CardCollection();
            opp.addAll(ai.getOpponents().getCardsIn(ZoneType.Battlefield));
            opp.addAll(ai.getOpponents().getCardsIn(ZoneType.Command));

            for (final Card c : opp) {
                for (StaticAbility stAb : c.getStaticAbilities()) {
                    if (stAb.checkMode(StaticAbilityMode.Continuous) && stAb.hasParam("AddKeyword")
                            && stAb.getParam("AddKeyword").contains("Haste")
                            && !stAb.hasParam("AffectedDefined") && stAb.hasParam("Affected")) {
                        final ArrayList<String> affected = Lists.newArrayList(stAb.getParam("Affected").split(","));
                        if (affected.contains("Creature")) {
                            return true;
                        }
                    }
                }
            }
        }

        return false;
    }

    public static boolean hasAFogEffect(final Player defender, final Player ai, boolean checkingOther) {
        final CardCollection all = new CardCollection(defender.getCardsIn(ZoneType.Battlefield));

        all.addAll(defender.getCardsActivatableInExternalZones(true));
        // TODO check if cards can be viewed instead
        if (!checkingOther) {
            all.addAll(defender.getCardsIn(ZoneType.Hand));
        }

        Set<Card> revealed = AiCardMemory.getMemorySet(ai, MemorySet.REVEALED_CARDS);
        if (revealed != null) {
            for (Card c : revealed) {
                // if the card moved to a hidden zone depending on the circumstances the AI could not have noticed...?
                if (c.isInZone(ZoneType.Hand) && c.getOwner() == defender) {
                    all.add(c);
                }
            }
        }

        for (final Card c : all) {
            // check if card is at least available to be played
            // further improvements might consider if AI has options to steal the spell by making it playable first
            if (c.getZone() != null && c.getZone().getPlayer() != null && c.getZone().getPlayer() != defender && c.mayPlay(defender).isEmpty()) {
                continue;
            }
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (sa.getApi() != ApiType.Fog) {
                    continue;
                }

                if ((c.hasKeyword(Keyword.CONVOKE) || c.hasKeyword(Keyword.IMPROVISE)) && sa.isSpell() && !c.getController().isAI()) {
                    // TODO skipping for now else this will lead to GUI interaction
                    continue;
                }

                if (!ComputerUtilCost.canPayCost(sa, defender, false)) {
                    continue;
                }
                return true;
            }
        }
        return false;
    }

    public static int possibleNonCombatDamage(final Player ai, final Player enemy) {
        int damage = 0;
        final CardCollection all = new CardCollection(ai.getCardsIn(ZoneType.Battlefield));
        all.addAll(ai.getCardsActivatableInExternalZones(true));
        all.addAll(CardLists.filter(ai.getCardsIn(ZoneType.Hand), CardPredicates.PERMANENTS.negate()));

        for (final Card c : all) {
            if (c.getZone().getPlayer() != null && c.getZone().getPlayer() != ai && c.mayPlay(ai).isEmpty()) {
                continue;
            }
            for (final SpellAbility sa : c.getSpellAbilities()) {
                if (sa.getApi() != ApiType.DealDamage) {
                    continue;
                }
                sa.setActivatingPlayer(ai);
                final String numDam = sa.getParam("NumDmg");
                int dmg = AbilityUtils.calculateAmount(sa.getHostCard(), numDam, sa);
                if (dmg <= damage) {
                    continue;
                }
                if (!sa.usesTargeting()) {
                    continue;
                }
                if (!sa.canTarget(enemy)) {
                    continue;
                }
                if (!ComputerUtilCost.canPayCost(sa, ai, false)) {
                    continue;
                }
                if (!GameActionUtil.getOptionalCostValues(sa).isEmpty()) {
                    continue; // we can't rely on the AI being always willing and able to pay the optional cost to deal extra damage
                }
                damage = dmg;
            }

            if (c.isCreature() && c.isInPlay() && CombatUtil.canAttack(c)) {
                for (final Trigger t : c.getTriggers()) {
                    if (TriggerType.Attacks.equals(t.getMode())) {
                        SpellAbility sa = t.ensureAbility();
                        if (sa == null) {
                            continue;
                        }
                        if (sa.getApi() == ApiType.LoseLife && sa.getParamOrDefault("Defined", "").contains("Opponent")) {
                            damage += AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("LifeAmount"), sa);
                        }
                    }
                }
            }
        }

        return damage;
    }

    /**
     * Overload of predictThreatenedObjects that evaluates the full stack
     */
    public static List<GameObject> predictThreatenedObjects(final Player ai, final SpellAbility sa) {
        return predictThreatenedObjects(ai, sa, false);
    }

    /**
     * Returns list of objects threatened by effects on the stack
     *
     * @param ai
     *            calling player
     * @param sa
     *            SpellAbility to exclude
     * @param top
     *            only evaluate the top of the stack for threatening effects
     * @return list of threatened objects
     */
    public static List<GameObject> predictThreatenedObjects(final Player ai, SpellAbility sa, boolean top) {
        final MagicStack stack = ai.getGame().getStack();
        final List<GameObject> objects = new ArrayList<>();
        if (stack.isEmpty()) {
            return objects;
        }

        SpellAbility saviour = sa;
        // currently confirming optional threat ability:
        // need to ignore it so AI doesn't think some of its objects are already taken care of
        if (stack.isResolving() && sa == null) {
            sa = stack.getResolvingAbility();
            saviour = null;
        }

        // check stack for something that will kill this
        for (SpellAbilityStackInstance si : stack) {
            // iterate from top of stack to find SpellAbility, including sub-abilities,
            // that does not match "sa"
            SpellAbility spell = si.getSpellAbility(), sub = spell.getSubAbility();
            if (spell.isWrapper()) {
                spell = ((WrappedAbility) spell).getWrappedAbility();
            }
            // account for copied abilities on the stack as well
            SpellAbility original = spell;
            if (spell.getOriginalAbility() != null && spell.getOriginalAbility().getHostCard().equals(spell.getHostCard())) {
                original = spell.getOriginalAbility();
            }
            while (sub != null && sub != sa) {
                sub = sub.getSubAbility();
            }
            if (sa == null || (sa != spell && sa != original && sa != sub)) {
                predictThreatenedObjects(ai, saviour, spell).forEach(objects::add);
            }
            if (top) {
                break;
            }
        }

        // align threatened with resolve order:
        // matters if stack contains multiple activations (e.g. Temur Sabertooth)
        Collections.reverse(objects);
        return objects;
    }

    private static Iterable<? extends GameObject> predictThreatenedObjects(final Player aiPlayer, final SpellAbility saviour,
            final SpellAbility topStack) {
        Iterable<? extends GameObject> objects = new ArrayList<>();
        final List<GameObject> threatened = new ArrayList<>();
        ApiType saviourApi = saviour == null ? null : saviour.getApi();
        int toughness = 0;
        boolean grantIndestructible = false;
        boolean grantShroud = false;

        if (topStack == null) {
            return objects;
        }

        final Card source = topStack.getHostCard();
        final ApiType threatApi = topStack.getApi();

        // Can only Predict things from AFs
        if (threatApi == null) {
            return threatened;
        }

        if (!topStack.usesTargeting()) {
            if (topStack.hasParam("Defined")) {
                objects = AbilityUtils.getDefinedObjects(source, topStack.getParam("Defined"), topStack);
            } else if (topStack.hasParam("ValidCards")) {
                CardCollectionView battleField = aiPlayer.getCardsIn(ZoneType.Battlefield);
                objects = CardLists.getValidCards(battleField, topStack.getParam("ValidCards"), source.getController(), source, topStack);
            } else {
                return threatened;
            }
        } else {
            final List<GameObject> canBeTargeted = new ArrayList<>();
            for (GameEntity ge : topStack.getTargets().getTargetEntities()) {
                if (ge.canBeTargetedBy(topStack)) {
                    canBeTargeted.add(ge);
                }
            }
            if (canBeTargeted.isEmpty()) {
                return threatened;
            }
            objects = canBeTargeted;
        }

        SpellAbility saviorWithSubs = saviour;
        ApiType saviorWithSubsApi = saviorWithSubs == null ? null : saviorWithSubs.getApi();
        while (saviorWithSubs != null) {
            ApiType curApi = saviorWithSubs.getApi();
            if (curApi == ApiType.Pump || curApi == ApiType.PumpAll) {
                toughness = saviorWithSubs.hasParam("NumDef") ?
                        AbilityUtils.calculateAmount(saviorWithSubs.getHostCard(), saviorWithSubs.getParam("NumDef"), saviour) : 0;
                final List<String> keywords = saviorWithSubs.hasParam("KW") ?
                        Arrays.asList(saviorWithSubs.getParam("KW").split(" & ")) : new ArrayList<>();
                if (keywords.contains("Indestructible")) {
                    grantIndestructible = true;
                }
                if (keywords.contains("Hexproof") || keywords.contains("Shroud")) {
                    grantShroud = true;
                }
                break;
            }
            // Consider pump in subabilities, e.g. Bristling Hydra hexproof subability
            saviorWithSubs = saviorWithSubs.getSubAbility();
        }

        if (saviourApi == ApiType.PutCounter || saviourApi == ApiType.PutCounterAll) {
            if (saviour != null && saviour.hasParam("CounterType") && saviour.getParam("CounterType").equals("P1P1")) {
                toughness = AbilityUtils.calculateAmount(saviour.getHostCard(), saviour.getParamOrDefault("CounterNum", "1"), saviour);
            } else {
                return threatened;
            }
        }

        // Determine if Defined Objects are "threatened" will be destroyed
        // due to this SA

        // Lethal Damage => prevent damage/regeneration/bounce/shroud
        if (threatApi == ApiType.DealDamage || threatApi == ApiType.DamageAll) {
            // If PredictDamage is >= Lethal Damage
            final int dmg = AbilityUtils.calculateAmount(source, topStack.getParam("NumDmg"), topStack);
            final SpellAbility sub = topStack.getSubAbility();
            boolean noRegen = false;
            if (sub != null && sub.getApi() == ApiType.Effect && sub.hasParam("AILogic") && sub.getParam("AILogic").equals("CantRegenerate")) {
                noRegen = true;
            }
            for (final Object o : objects) {
                if (o instanceof Card c) {
                    if (c.hasKeyword(Keyword.INDESTRUCTIBLE)) {
                        continue;
                    }

                    if (c.getCounters(CounterEnumType.SHIELD) > 0) {
                        continue;
                    }

                    // already regenerated
                    if (c.getShieldCount() > 0) {
                        continue;
                    }

                    // don't use it on creatures that can't be regenerated
                    if ((saviourApi == ApiType.Regenerate) &&
                            (!c.canBeShielded() || noRegen)) {
                        continue;
                    }

                    if (saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll) {
                        if (saviour.usesTargeting() && !saviour.canTarget(c)) {
                            continue;
                        } else if (saviour.getPayCosts() != null && saviour.getPayCosts().hasSpecificCostType(CostSacrifice.class)
                                && (!ComputerUtilCost.isSacrificeSelfCost(saviour.getPayCosts())) || c == source) {
                            continue;
                        }

                        boolean canSave = ComputerUtilCombat.predictDamageTo(c, dmg - toughness, source, false) < ComputerUtilCombat.getDamageToKill(c, false);
                        if ((!topStack.usesTargeting() && !grantIndestructible && !canSave)
                                || (!grantIndestructible && !grantShroud && !canSave)) {
                            continue;
                        }
                    }

                    if (saviourApi == ApiType.PutCounter || saviourApi == ApiType.PutCounterAll) {
                        if (saviour.usesTargeting() && !saviour.canTarget(c)) {
                            continue;
                        } else if (saviour.getPayCosts() != null && saviour.getPayCosts().hasSpecificCostType(CostSacrifice.class)
                                && (!ComputerUtilCost.isSacrificeSelfCost(saviour.getPayCosts())) || c == source) {
                            continue;
                        }

                        boolean canSave = ComputerUtilCombat.predictDamageTo(c, dmg - toughness, source, false) < ComputerUtilCombat.getDamageToKill(c, false);
                        if (!canSave) {
                            continue;
                        }
                    }

                    // cannot protect against source
                    if (saviourApi == ApiType.Protection && ProtectAi.toProtectFrom(source, saviour) == null) {
                        continue;
                    }

                    // don't bounce or blink a permanent that the human
                    // player owns or is a token
                    if (saviourApi == ApiType.ChangeZone && (c.getOwner().isOpponentOf(aiPlayer) || c.isToken())) {
                        continue;
                    }

                    if (ComputerUtilCombat.predictDamageTo(c, dmg, source, false) >= ComputerUtilCombat.getDamageToKill(c, false)) {
                        threatened.add(c);
                    }
                } else if (o instanceof Player p) {
                    if (source.hasKeyword(Keyword.INFECT)) {
                        if (p.canReceiveCounters(CounterEnumType.POISON) && ComputerUtilCombat.predictDamageTo(p, dmg, source, false) >= p.getGame().getRules().getPoisonCountersToLose() - p.getPoisonCounters()) {
                            threatened.add(p);
                        }
                    } else if (ComputerUtilCombat.predictDamageTo(p, dmg, source, false) >= p.getLife()) {
                        threatened.add(p);
                    }
                }
            }
        }
        // -Toughness Curse
        else if ((threatApi == ApiType.Pump || threatApi == ApiType.PumpAll && topStack.isCurse())
                && (saviourApi == ApiType.ChangeZone || saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll
                || saviourApi == ApiType.Protection || saviourApi == ApiType.PutCounter || saviourApi == ApiType.PutCounterAll
                || saviourApi == null)) {
            final int dmg = -AbilityUtils.calculateAmount(source, topStack.getParam("NumDef"), topStack);
            for (final Object o : objects) {
                if (o instanceof Card c) {
                    final boolean canRemove = (c.getNetToughness() <= dmg)
                            || (!c.hasKeyword(Keyword.INDESTRUCTIBLE) && c.getShieldCount() == 0 && dmg >= ComputerUtilCombat.getDamageToKill(c, false));
                    if (!canRemove) {
                        continue;
                    }

                    if (saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll) {
                        final boolean cantSave = c.getNetToughness() + toughness <= dmg
                                || (!c.hasKeyword(Keyword.INDESTRUCTIBLE) && c.getShieldCount() == 0 && !grantIndestructible
                                        && (dmg >= toughness + ComputerUtilCombat.getDamageToKill(c, false)));
                        if (cantSave && (!topStack.usesTargeting() || !grantShroud)) {
                            continue;
                        }
                    }

                    if (saviourApi == ApiType.PutCounter || saviourApi == ApiType.PutCounterAll) {
                        boolean canSave = c.getNetToughness() + toughness > dmg;
                        if (!canSave) {
                            continue;
                        }
                    }

                    if (saviourApi == ApiType.Protection) {
                        if (!topStack.usesTargeting() || ProtectAi.toProtectFrom(source, saviour) == null) {
                            continue;
                        }
                    }

                    // don't bounce or blink a permanent that the human
                    // player owns or is a token
                    if (saviourApi == ApiType.ChangeZone && (c.getOwner().isOpponentOf(aiPlayer) || c.isToken())) {
                        continue;
                    }

                    threatened.add(c);
                }
            }
        }
        // Destroy => regeneration/bounce/shroud
        else if ((threatApi == ApiType.Destroy || threatApi == ApiType.DestroyAll)
                && ((saviourApi == ApiType.Regenerate && !topStack.hasParam("NoRegen"))
                || saviourApi == ApiType.ChangeZone
                || saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll
                || saviourApi == ApiType.Protection || saviourApi == null
                || saviorWithSubsApi == ApiType.Pump || saviorWithSubsApi == ApiType.PumpAll)) {
            for (final Object o : objects) {
                if (o instanceof Card c) {
                    if (c.hasKeyword(Keyword.INDESTRUCTIBLE)) {
                        continue;
                    }

                    if (c.getCounters(CounterEnumType.SHIELD) > 0) {
                        continue;
                    }

                    // already regenerated
                    if (c.getShieldCount() > 0) {
                        continue;
                    }

                    if (saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll
                            || saviorWithSubsApi == ApiType.Pump
                            || saviorWithSubsApi == ApiType.PumpAll) {
                        if ((!topStack.usesTargeting() && !grantIndestructible)
                                || (!grantShroud && !grantIndestructible)) {
                            continue;
                        }
                    }
                    if (saviourApi == ApiType.Protection) {
                        if (!topStack.usesTargeting() || ProtectAi.toProtectFrom(source, saviour) == null) {
                            continue;
                        }
                    }

                    // don't bounce or blink a permanent that the human
                    // player owns or is a token
                    if (saviourApi == ApiType.ChangeZone && (c.getOwner().isOpponentOf(aiPlayer) || c.isToken())) {
                        continue;
                    }

                    // don't use it on creatures that can't be regenerated
                    if (saviourApi == ApiType.Regenerate && !c.canBeShielded()) {
                        continue;
                    }

                    threatened.add(c);
                }
            }
        }
        // Exiling => bounce/shroud
        else if ((threatApi == ApiType.ChangeZone || threatApi == ApiType.ChangeZoneAll)
                && (saviourApi == ApiType.ChangeZone || saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll
                || saviourApi == ApiType.Protection || saviourApi == null)
                && "Exile".equals(topStack.getParam("Destination"))) {
            for (final Object o : objects) {
                if (o instanceof Card c) {
                    // give Shroud to targeted creatures
                    if ((saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll) && (!topStack.usesTargeting() || !grantShroud)) {
                        continue;
                    }
                    if (saviourApi == ApiType.Protection) {
                        if (!topStack.usesTargeting() || ProtectAi.toProtectFrom(source, saviour) == null) {
                            continue;
                        }
                    }

                    // don't bounce or blink a permanent that the human
                    // player owns or is a token
                    if (saviourApi == ApiType.ChangeZone && (c.getOwner().isOpponentOf(aiPlayer) || c.isToken())) {
                        continue;
                    }

                    threatened.add(c);
                }
            }
        }
        //GainControl
        else if ((threatApi == ApiType.GainControl
                    || (threatApi == ApiType.Attach && topStack.hasParam("AILogic") && topStack.getParam("AILogic").equals("GainControl") ))
                && (saviourApi == ApiType.ChangeZone || saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll
                || saviourApi == ApiType.Protection || saviourApi == null)) {
            for (final Object o : objects) {
                if (o instanceof Card c) {
                    // give Shroud to targeted creatures
                    if ((saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll) && (!topStack.usesTargeting() || !grantShroud)) {
                        continue;
                    }
                    if (saviourApi == ApiType.Protection) {
                        if (!topStack.usesTargeting() || ProtectAi.toProtectFrom(source, saviour) == null) {
                            continue;
                        }
                    }

                    threatened.add(c);
                }
            }
        }
        //Generic curse auras
        else if ((threatApi == ApiType.Attach && (topStack.isCurse() || "Curse".equals(topStack.getParam("AILogic"))))
                && (saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll
                || saviourApi == ApiType.Protection || saviourApi == null)) {
            boolean enableCurseAuraRemoval = AiProfileUtil.getBoolProperty(aiPlayer, AiProps.ACTIVELY_DESTROY_IMMEDIATELY_UNBLOCKABLE);
            if (enableCurseAuraRemoval) {
                for (final Object o : objects) {
                    if (o instanceof Card c) {
                        // give Shroud to targeted creatures
                        if ((saviourApi == ApiType.Pump || saviourApi == ApiType.PumpAll) && (!topStack.usesTargeting() || !grantShroud)) {
                            continue;
                        }
                        if (saviourApi == ApiType.Protection) {
                            if (!topStack.usesTargeting() || ProtectAi.toProtectFrom(source, saviour) == null) {
                                continue;
                            }
                        }

                        threatened.add(c);
                    }
                }
            }
        }

        predictThreatenedObjects(aiPlayer, saviour, topStack.getSubAbility()).forEach(threatened::add);
        return threatened;
    }

    /**
     * Returns true if the specified creature will die this turn either from lethal damage in combat
     * or from a killing spell on stack.
     * TODO: This currently does not account for the fact that spells on stack can be countered, can be improved.
     *
     * @param creature
     *            A creature to check
     * @return true if the creature dies according to current board position.
     */
    public static boolean predictCreatureWillDieThisTurn(final Player ai, final Card creature, final SpellAbility excludeSa) {
        return predictCreatureWillDieThisTurn(ai, creature, excludeSa, false);
    }
    public static boolean predictCreatureWillDieThisTurn(final Player ai, final Card creature, final SpellAbility excludeSa, final boolean nonCombatOnly) {
        final Game game = ai.getGame();

        boolean noStackCheck = false;
        if (AiProfileUtil.getBoolProperty(ai, AiProps.DONT_EVAL_KILLSPELLS_ON_STACK_WITH_PERMISSION)) {
            // See if permission is on stack and ignore this check if there is and the relevant AI flag is set
            // TODO: improve this so that this flag is not needed and the AI can properly evaluate spells in presence of counterspells.
            for (SpellAbilityStackInstance si : game.getStack()) {
                SpellAbility sa = si.getSpellAbility();
                if (sa.getApi() == ApiType.Counter) {
                    noStackCheck = true;
                    break;
                }
            }
        }

        boolean willDieFromSpell = !noStackCheck && predictThreatenedObjects(creature.getController(), excludeSa).contains(creature);
        if (nonCombatOnly || willDieFromSpell) {
            return willDieFromSpell;
        }
        return game.getPhaseHandler().inCombat() && ComputerUtilCombat.combatantWouldBeDestroyed(creature.getController(), creature, game.getCombat());
    }

    /**
     * Returns a list of cards excluding any creatures that will die in active combat or from a spell on stack.
     * Works only on AI profiles which have AVOID_TARGETING_CREATS_THAT_WILL_DIE enabled, otherwise returns
     * the original list.
     *
     * @param ai
     *            The AI player performing this evaluation
     * @param list
     *            The list of cards to work with
     * @return a filtered list with no dying creatures in it
     */
    public static CardCollection filterCreaturesThatWillDieThisTurn(final Player ai, final CardCollection list) {
        if (AiProfileUtil.getBoolProperty(ai, AiProps.AVOID_TARGETING_CREATS_THAT_WILL_DIE)) {
            // Try to avoid targeting creatures that are dead on board
            List<Card> willBeKilled = CardLists.filter(list, card -> card.isCreature() && predictCreatureWillDieThisTurn(ai, card, null));
            list.removeAll(willBeKilled);
        }
        return list;
    }

    public static boolean playImmediately(Player ai, SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Zone zone = source.getZone();
        final Game game = source.getGame();

        if (sa.isTrigger() || zone == null || sa.isCopied()) {
            return true;
        }

        if (zone.getZoneType() == ZoneType.Battlefield) {
            if (predictThreatenedObjects(ai, null).contains(source)) {
                return true;
            }
            if (game.getPhaseHandler().inCombat() &&
                    ComputerUtilCombat.combatantWouldBeDestroyed(ai, source, game.getCombat())) {
                return true;
            }
        } else if (zone.getZoneType() == ZoneType.Exile && sa.getMayPlay() != null) {
            // play cards in exile that can only be played that turn
            if (game.getPhaseHandler().getPhase() == PhaseType.MAIN2) {
                if (source.mayPlay(sa.getMayPlay()) != null) {
                    return true;
                }
            }
        }
        return false;
    }

    public static int scoreHand(CardCollectionView handList, Player ai, int cardsToReturn) {
        // TODO Improve hand scoring in relation to cards to return.
        // If final hand size is 5, score a hand based on what that 5 would be.
        // Or if this is really really fast, determine what the 5 would be based on scoring
        // All of the possibilities

        final AiController aic = ((PlayerControllerAi)ai.getController()).getAi();
        int currentHandSize = handList.size();
        int finalHandSize = currentHandSize - cardsToReturn;

        // don't mulligan when already too low
        if (finalHandSize < aic.getIntProperty(AiProps.MULLIGAN_THRESHOLD)) {
            return finalHandSize;
        }

        CardCollectionView library = ai.getCardsIn(ZoneType.Library);
        int landsInDeck = CardLists.count(library, CardPredicates.LANDS);

        // no land deck, can't do anything better
        if (landsInDeck == 0) {
            return finalHandSize;
        }

        // When cards will be bottomed, PlayerControllerAi checks the actual retained hand after choosing them.
        if (cardsToReturn == 0 && OpeningHand.hasOnlyLandsAndCreatureAuras(handList)) {
            return 0; // the classic mulligan path must not count creature Auras as playable without a creature (#12929)
        }

        // a free artifact stands in for a land only if it makes mana with nothing else: not a Memnite or a Mox Diamond
        final CardCollectionView lands = CardLists.filter(handList, c -> c.getManaCost().getCMC() <= 0 && !c.hasSVar("NeedsToPlay")
                && (c.isLand() || c.isArtifact() && OpeningHand.isFreeManaSource(c)));

        final int handSize = handList.size();
        final int landSize = lands.size();
        int score = handList.size();
        //adjust score for Living End decks
        final CardCollectionView livingEnd = CardLists.filter(handList, c -> "Living End".equalsIgnoreCase(c.getName()));
        if (livingEnd.size() > 0)
            score = -(livingEnd.size() * 10);

        if (handSize/2 == landSize || handSize/2 == landSize +1) {
            score += 10;
        }

        final CardCollectionView castables = CardLists.filter(handList, c -> c.getManaCost().getCMC() <= 0 || c.getManaCost().getCMC() <= landSize);

        score += castables.size() * 2;

        // Improve score for perceived mana efficiency of the hand

        // if at mulligan threshold, and we have any lands accept the hand
        if (handSize == aic.getIntProperty(AiProps.MULLIGAN_THRESHOLD) && landSize > 0) {
            return score;
        }

        // otherwise, reject bad hands or return score
        if (landSize < 2) {
            // BAD Hands, 0 or 1 lands
            if (landsInDeck == 0 || library.size()/landsInDeck > 6) {
                // Heavy spell deck it's ok
                return handSize;
            }
            return 0;
        } else if (landSize == handSize) {
            if (library.size()/landsInDeck < 2) {
                // Heavy land deck/Momir Basic it's ok
                return handSize;
            }
            return 0;
        } else if (handSize >= 7 && landSize >= handSize-1) {
            // BAD Hands - Mana flooding

            if (library.size()/landsInDeck < 2) {
                // Heavy land deck/Momir Basic it's ok
                return handSize;
            }
            return 0;
        }
        return score;
    }

    // Computer mulligans if there are no cards with converted mana cost of 0 in its hand
    public static boolean wantMulligan(Player ai, int cardsToReturn) {
        final CardCollectionView handList = ai.getCardsIn(ZoneType.Hand);
        return !handList.isEmpty() && scoreHand(handList, ai, cardsToReturn) <= 0;
    }

    public static CardCollection getPartialParisCandidates(Player ai) {
        // Commander no longer uses partial paris.
        final CardCollection candidates = new CardCollection();
        final CardCollectionView handList = ai.getCardsIn(ZoneType.Hand);

        final CardCollection lands = CardLists.getValidCards(handList, "Card.Land", ai, null, null);
        final CardCollection nonLands = CardLists.getValidCards(handList, "Card.nonLand", ai, null, null);
        CardLists.sortByCmcDesc(nonLands);

        if (lands.size() >= 3 && lands.size() <= 4) {
            return candidates;
        }
        if (lands.size() < 3) {
            //Not enough lands!
            int tgtCandidates = Math.max(Math.abs(lands.size()-nonLands.size()), 3);
            System.out.println("Partial Paris: " + ai.getName() + " lacks lands, aiming to exile " + tgtCandidates + " cards.");

            for (int i=0;i<tgtCandidates;i++) {
                candidates.add(nonLands.get(i));
            }
        } else {
            //Too many lands!
            //Init
            int cntColors = MagicColor.WUBRG.length;
            List<CardCollection> numProducers = new ArrayList<>(cntColors);
            for (byte col : MagicColor.WUBRG) {
                numProducers.add(col, new CardCollection());
            }

            for (Card c : lands) {
                for (SpellAbility sa : c.getManaAbilities()) {
                    for (byte col : MagicColor.WUBRG) {
                        if (sa.canProduce(MagicColor.toLongString(col))) {
                            numProducers.get(col).add(c);
                        }
                    }
                }
            }
        }

        System.out.print("Partial Paris: " + ai.getName() + " may exile ");
        for (Card c : candidates) {
            System.out.print(c.toString() + ", ");
        }
        System.out.println();

        if (candidates.size() < 2) {
            candidates.clear();
        }
        return candidates;
    }

    public static boolean scryWillMoveCardToBottomOfLibrary(Player player, Card c) {
        boolean bottom = false;

        // AI profile-based toggles
        int maxLandsToScryLandsToTop = AiProfileUtil.getIntProperty(player, AiProps.SCRY_NUM_LANDS_TO_STILL_NEED_MORE);
        int minLandsToScryLandsAway = AiProfileUtil.getIntProperty(player, AiProps.SCRY_NUM_LANDS_TO_NOT_NEED_MORE);
        int minCreatsToScryCreatsAway = AiProfileUtil.getIntProperty(player, AiProps.SCRY_NUM_CREATURES_TO_NOT_NEED_SUBPAR_ONES);
        int minCreatEvalThreshold = AiProfileUtil.getIntProperty(player, AiProps.SCRY_EVALTHR_TO_SCRY_AWAY_LOWCMC_CREATURE);
        int lowCMCThreshold = AiProfileUtil.getIntProperty(player, AiProps.SCRY_EVALTHR_CMC_THRESHOLD);
        int maxCreatsToScryLowCMCAway = AiProfileUtil.getIntProperty(player, AiProps.SCRY_EVALTHR_CREATCOUNT_TO_SCRY_AWAY_LOWCMC);
        boolean uncastablesToBottom = AiProfileUtil.getBoolProperty(player, AiProps.SCRY_IMMEDIATELY_UNCASTABLE_TO_BOTTOM);
        int uncastableCMCThreshold = AiProfileUtil.getIntProperty(player, AiProps.SCRY_IMMEDIATELY_UNCASTABLE_CMC_DIFF);

        CardCollectionView allCards = player.getAllCards();
        CardCollectionView cardsInHand = player.getCardsIn(ZoneType.Hand);
        CardCollectionView cardsOTB = player.getCardsIn(ZoneType.Battlefield);

        CardCollection landsOTB = CardLists.filter(cardsOTB, CardPredicates.LANDS_PRODUCING_MANA);
        CardCollection thisLandOTB = CardLists.filter(cardsOTB, CardPredicates.nameEquals(c.getName()));
        CardCollection landsInHand = CardLists.filter(cardsInHand, CardPredicates.LANDS_PRODUCING_MANA);
        // valuable mana-producing artifacts that may be equated to a land
        List<String> manaArts = Arrays.asList("Mox Pearl", "Mox Sapphire", "Mox Jet", "Mox Ruby", "Mox Emerald");

        // evaluate creatures available in deck
        CardCollectionView allCreatures = CardLists.filter(allCards, CardPredicates.CREATURES, CardPredicates.isOwner(player));
        int numCards = allCreatures.size();

        if (landsOTB.size() < maxLandsToScryLandsToTop && landsInHand.isEmpty()) {
            if ((!c.isLand() && !manaArts.contains(c.getName()))
                    || (c.getManaAbilities().isEmpty() && !c.hasABasicLandType())) {
                // scry away non-lands and non-manaproducing lands in situations when the land count
                // on the battlefield is low, to try to improve the mana base early
                bottom = true;
            }
        }

        if (c.isLand()) {
            if (landsOTB.size() >= minLandsToScryLandsAway) {
                // probably enough lands not to urgently need another one, so look for more gas instead
                bottom = true;
            } else if (landsInHand.size() >= Math.max(cardsInHand.size() / 2, 2)) {
                // scry lands to the bottom if we already have enough lands in hand
                bottom = true;
            }

            if (c.isBasicLand()) {
                if (landsOTB.size() > 5 && thisLandOTB.size() >= 2) {
                    // if we control more than 5 lands, 2 or more of them of the basic type in question,
                    // scry to the bottom if it's a basic land
                    bottom = true;
                }
            }
        } else if (c.isCreature()) {
            CardCollection creaturesOTB = CardLists.filter(cardsOTB, CardPredicates.CREATURES);
            int avgCreatureValue = numCards != 0 ? ComputerUtilCard.evaluateCreatureList(allCreatures) / numCards : 0;
            int maxControlledCMC = Aggregates.max(creaturesOTB, Card::getCMC);

            if (ComputerUtilCard.evaluateCreature(c) < avgCreatureValue) {
                if (creaturesOTB.size() > minCreatsToScryCreatsAway) {
                    // if there are more than five creatures and the creature is question is below average for
                    // the deck, scry it to the bottom
                    bottom = true;
                } else if (creaturesOTB.size() > maxCreatsToScryLowCMCAway && c.getCMC() <= lowCMCThreshold
                        && maxControlledCMC >= lowCMCThreshold + 1 && ComputerUtilCard.evaluateCreature(c) <= minCreatEvalThreshold) {
                    // if we are already at a stage when we have 4+ CMC creatures on the battlefield,
                    // probably worth it to scry away very low value creatures with low CMC
                    bottom = true;
                }
            }
        }

        if (uncastablesToBottom && !c.isLand()) {
            int cmc = c.isSplitCard() ? Math.min(c.getCMC(Card.SplitCMCMode.LeftSplitCMC), c.getCMC(Card.SplitCMCMode.RightSplitCMC))
                    : c.getCMC();
            int maxCastable = ComputerUtilMana.getAvailableManaEstimate(player, false) + landsInHand.size();
            if (cmc - maxCastable >= uncastableCMCThreshold) {
                bottom = true;
            }
        }

        return bottom;
    }

    public static CardCollection getCardsToDiscardFromOpponent(Player chooser, Player discarder, SpellAbility sa, CardCollection validCards, int min, int max) {
        // Focus on keycards
        boolean foundKeycard = false;
        List<String> keyCards = discarder.getRegisteredPlayer().getDeck().getKeyCards();
        CardCollection goodChoices = CardLists.filter(validCards, c -> keyCards.contains(c.getName()) && !c.hasSVar("DiscardMeByOpp") && !c.hasSVar("DiscardMe"));
        if (goodChoices.isEmpty()) {
            goodChoices = CardLists.filter(validCards, c -> !c.hasSVar("DiscardMeByOpp") && !c.hasSVar("DiscardMe"));

            if (goodChoices.isEmpty()) {
                goodChoices = validCards;
            }
        } else {
            foundKeycard = true;
            goodChoices.sort(Comparator.comparingInt(c -> {
                int idx = keyCards.indexOf(c.getName());
                return idx == -1 ? Integer.MAX_VALUE : idx;
            }));
        }

        if (min == 1 && max == 1) {
            if (foundKeycard) {
                return new CardCollection(goodChoices.getFirst());
            }

            Card nearTermThreat = getBestNearTermDiscardThreat(discarder, goodChoices);
            if (nearTermThreat != null) {
                return new CardCollection(nearTermThreat);
            }

            if (sa.hasParam("DiscardValid")) {
                final String validString = sa.getParam("DiscardValid");
                if (validString.contains("Creature") && !validString.contains("nonCreature")) {
                    final Card c = ComputerUtilCard.getBestCreatureAI(goodChoices);
                    if (c != null) {
                        return new CardCollection(c);
                    }
                }
            }
        }

        // not enough good choices, need to fill the rest
        int minDiff = min - goodChoices.size();
        if (minDiff > 0) {
            // Filter validCards to the leftover cards not already in goodChoices, then group
            // them by their DiscardMe / DiscardMeByOpp weight (0 when neither SVar is present).
            // Process buckets in ascending weight order so the most-desirable targets are
            // taken first. Add an entire bucket when it fits within what is still needed;
            // otherwise randomly sample the required amount from that bucket.
            List<Card> remaining = validCards.stream()
                    .filter(Predicate.not(goodChoices::contains))
                    .collect(Collectors.toList());

            Map<Integer, List<Card>> weightBuckets = remaining.stream()
                    .collect(Collectors.groupingBy(c -> {
                        if (c.hasSVar("DiscardMeByOpp")) {
                            return Integer.parseInt(c.getSVar("DiscardMeByOpp"));
                        } else if (c.hasSVar("DiscardMe")) {
                            return Integer.parseInt(c.getSVar("DiscardMe"));
                        }
                        return 0;
                    }));

            int needed = minDiff;
            for (int weight : weightBuckets.keySet().stream().sorted().collect(Collectors.toList())) {
                if (needed <= 0) {
                    break;
                }
                List<Card> bucket = weightBuckets.get(weight);
                if (bucket.size() <= needed) {
                    goodChoices.addAll(bucket);
                    needed -= bucket.size();
                } else {
                    goodChoices.addAll(bucket.stream().collect(StreamUtil.random(needed)));
                    needed = 0;
                }
            }

            return goodChoices;
        }

        if (!foundKeycard) {
            goodChoices.sort(CardLists.TextLenComparator);
            CardLists.sortByCmcDesc(goodChoices);
        }

        return goodChoices.subList(0, max);
    }

    private static Card getBestNearTermDiscardThreat(Player discarder, CardCollection goodChoices) {
        int manaSources = ComputerUtilMana.getAvailableManaEstimate(discarder, false);
        if (CardLists.count(discarder.getCardsIn(ZoneType.Hand), CardPredicates.LANDS_PRODUCING_MANA) > 0) {
            manaSources++;
        }

        final int nearTermMana = manaSources + 1;
        CardCollection nearTermChoices = CardLists.filter(goodChoices,
                c -> !c.isLand() && c.getCMC() <= nearTermMana);
        if (nearTermChoices.isEmpty()) {
            return null;
        }

        return ComputerUtilCard.getBestAI(nearTermChoices);
    }

    public static CardCollection getCardsToDiscardFromFriend(Player aiChooser, Player p, SpellAbility sa, CardCollection validCards, int min, int max) {
        if (p == aiChooser) { // ask that ai player what he would like to discard
            final AiController aic = ((PlayerControllerAi)p.getController()).getAi();
            return aic.getCardsToDiscard(min, max, validCards, sa);
        }
        // no special options for human or remote friends
        return getCardsToDiscardFromOpponent(aiChooser, p, sa, validCards, min, max);
    }

    /**
     * The basic land type whose colour the AI needs most. Spells in hand count more because they are the immediate
     * reason to choose a colour; spells in the library provide a longer-term signal. Existing battlefield mana
     * sources reduce the need for a colour only when their mana can be spent on a spell requiring that colour and
     * their non-tap activation costs are payable. A source that is tapped or summoning sick is still part of the
     * long-term mana base and should not be discarded from this calculation.
     *
     * @return the most-needed valid basic land type, or {@code null} when the deck has no coloured requirements
     */
    public static String mostNeededBasicLandType(final Player ai, final Collection<String> validTypes) {
        if (ai == null || validTypes == null || validTypes.isEmpty()) {
            return null;
        }
        // Check activation costs once per ability. canProduceManaFor below checks the actual spell restriction.
        final List<List<SpellAbility>> payableManaSources = new ArrayList<>();
        for (final Card source : ai.getCardsIn(ZoneType.Battlefield)) {
            final List<SpellAbility> payableAbilities = new ArrayList<>();
            for (final SpellAbility mana : source.getManaAbilities()) {
                if (canActivateManaForColorChoice(mana, ai)) {
                    payableAbilities.add(mana);
                }
            }
            if (!payableAbilities.isEmpty()) {
                payableManaSources.add(payableAbilities);
            }
        }
        String best = null;
        double bestScore = 0;
        for (final MagicColor.Color color : MagicColor.Color.values()) {
            final String type = color.getBasicLandType();
            if (type == null || !validTypes.contains(type)) {
                continue;
            }
            final byte mask = color.getColorMask();
            int need = 0;
            final List<Card> spellsNeedingColor = new ArrayList<>();
            for (final Card c : ai.getCardsIn(ZoneType.Hand)) {
                final int pips = coloredPips(c, mask);
                need += 3 * pips;
                if (pips > 0) {
                    spellsNeedingColor.add(c);
                }
            }
            // A Commander is a guaranteed spell source too, even while it is in the command zone.
            for (final Card c : ai.getCardsIn(ZoneType.Command)) {
                final int pips = coloredPips(c, mask);
                need += 3 * pips;
                if (pips > 0) {
                    spellsNeedingColor.add(c);
                }
            }
            for (final Card c : ai.getCardsIn(ZoneType.Library)) {
                final int pips = coloredPips(c, mask);
                need += pips;
                if (pips > 0) {
                    spellsNeedingColor.add(c);
                }
            }
            if (need == 0) {
                continue;
            }

            int have = 0;
            for (final List<SpellAbility> sourceAbilities : payableManaSources) {
                boolean canPaySpell = false;
                for (final SpellAbility mana : sourceAbilities) {
                    for (final Card spell : spellsNeedingColor) {
                        for (final SpellAbility spellAbility : spell.getSpellAbilities()) {
                            if (spellAbility.isSpell() && mana.canProduceManaFor(spellAbility, mask)) {
                                canPaySpell = true;
                                break;
                            }
                        }
                        if (canPaySpell) {
                            break;
                        }
                    }
                    if (canPaySpell) {
                        break;
                    }
                }
                if (canPaySpell) {
                    have++;
                }
            }
            final double score = (double) need / (1 + have);
            if (score > bestScore) {
                bestScore = score;
                best = type;
            }
        }
        return best;
    }

    private static int coloredPips(final Card c, final byte colorMask) {
        if (c.isLand()) {
            return 0;
        }
        int pips = 0;
        for (final ManaCostShard shard : c.getManaCost()) {
            if (!shard.isPhyrexian() && !shard.isOr2Generic() && !shard.isColorless()
                    && (shard.getColorMask() & colorMask) != 0) {
                pips++;
            }
        }
        return pips;
    }

    /**
     * Checks the ability's restrictions and additional costs for long-term colour evaluation. The source's own tap
     * cost is intentionally ignored: tapped permanents untap, and summoning-sick creatures can tap on a later turn.
     *
     * <p>An additional mana cost (the {1} of a Signet) is checked against the projected mana base, i.e. what the other
     * mana sources can produce once they have untapped, and not against the mana that happens to be available right
     * now. All other additional costs (life, sacrifice, ...) are checked as before.</p>
     */
    private static boolean canActivateManaForColorChoice(final SpellAbility mana, final Player ai) {
        if (!canActivateNonManaPartsForColorChoice(mana, ai)) {
            return false;
        }
        final Card source = mana.getHostCard();
        ManaCost manaCost = ManaCost.NO_COST;
        for (final CostPart part : mana.getPayCosts().getCostParts()) {
            if (part instanceof CostPartMana) {
                manaCost = ((CostPartMana) part).getMana();
                break;
            }
        }
        return manaCost.isNoCost() || canPayProjectedMana(manaCost, source, ai, mana);
    }

    /** Restrictions and every additional cost except the source's own {T} and mana. */
    private static boolean canActivateNonManaPartsForColorChoice(final SpellAbility mana, final Player ai) {
        final Card source = mana.getHostCard();
        mana.setActivatingPlayer(ai);
        if (source.isDetained() || mana.isSuppressed() || !mana.getRestrictions().canPlay(source, mana)
                || !mana.checkRestrictions(source, ai)) {
            return false;
        }

        // Keep real additional costs (life, sacrifice, other permanents to tap, etc.), but do not let the source's
        // current tapped/summoning-sick state make it disappear from a permanent colour decision. The mana part is
        // judged separately against the projected mana base, since the mana available right now is temporary.
        final Cost otherCosts = new Cost("0", true);
        otherCosts.getCostParts().clear();
        for (final CostPart part : mana.getPayCosts().getCostParts()) {
            if (!(part instanceof CostTap) && !(part instanceof CostPartMana)) {
                otherCosts.getCostParts().add(part.copy());
            }
        }
        otherCosts.sort();
        return ComputerUtilCost.canPayCost(otherCosts, mana, ai, false);
    }

    /** One other permanent's available mana types, including the subset that can pay generic costs. */
    private record ProjectedSource(int types, int genericTypes, boolean snow) { }

    /** One mana the cost still needs: the mana types that can pay it and its payment restrictions. */
    private record ManaRequirement(int types, boolean snow, boolean generic) { }

    /**
     * Whether {@code cost} could be paid by the AI's other mana sources after they untap, and by life where the cost
     * allows it. Each other permanent counts once, for the mana types its mana abilities can make, as long as its own
     * ability needs no mana (so two Signets do not count on each other) and its other costs are payable. Whether those
     * permanents are tapped right now is ignored. A source that makes more than one mana is counted as one, which can
     * only make this check stricter. When {@code sa} is supplied, each source is also checked against the mana-spending
     * restrictions for the ability whose activation cost is being projected.
     *
     * <p>Every symbol keeps its own payment alternatives: a hybrid or {C/W} symbol takes one mana of any of its types,
     * {2/W} takes one mana of its colour or two mana of any kind, {W/P} takes one mana of its colour or 2 life, {S}
     * takes snow mana and {X} is paid as 0.</p>
     *
     * @param sa the ability whose activation cost is being projected, used for mana-spending and life-payment restrictions
     *            (may be {@code null})
     */
    public static boolean canPayProjectedMana(final ManaCost cost, final Card source, final Player ai,
            final SpellAbility sa) {
        final List<ProjectedSource> sources = new ArrayList<>();
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c == source) {
                continue; // a source cannot pay for its own activation
            }
            int types = 0;
            int genericTypes = 0;
            for (final SpellAbility ability : c.getManaAbilities()) {
                if (ability.getPayCosts().hasManaCost() || !canActivateNonManaPartsForColorChoice(ability, ai)) {
                    continue;
                }
                for (int i = 0; i < ManaAtom.MANATYPES.length; i++) {
                    final byte manaType = ManaAtom.MANATYPES[i];
                    if (ability.canProduceManaFor(sa, manaType)) {
                        types |= manaType;
                    }
                    if (ability.canProduceManaFor(sa, ManaCostShard.GENERIC, manaType)) {
                        genericTypes |= manaType;
                    }
                }
            }
            if (types != 0 || genericTypes != 0) {
                sources.add(new ProjectedSource(types, genericTypes, c.isSnow()));
            }
        }

        final List<ManaRequirement> fixed = new ArrayList<>();
        final List<ManaCostShard> flexible = new ArrayList<>();
        for (final ManaCostShard shard : cost) {
            if (shard.isOfKind(ManaAtom.IS_X)) {
                continue; // X can be 0
            }
            if (shard.isOr2Generic() || shard.isPhyrexian()) {
                flexible.add(shard);
            } else {
                fixed.add(requirementOf(shard));
            }
        }
        return canPayWithAlternatives(flexible, 0, fixed, cost.getGenericCost(), 0, sources, ai, sa);
    }

    /** The mana types that can pay this one symbol (its colours, or colorless too for {C}, {C/W}), or any for the rest. */
    private static ManaRequirement requirementOf(final ManaCostShard shard) {
        int types = 0;
        for (final byte type : ManaAtom.MANATYPES) {
            if (shard.isColor(type)) {
                types |= type;
            }
        }
        return new ManaRequirement(types == 0 ? ManaAtom.ALL_MANA_TYPES : types, shard.isSnow(), false);
    }

    /** Tries both ways of paying each {2/W} or {W/P} symbol: with one mana of its colour, or the alternative. */
    private static boolean canPayWithAlternatives(final List<ManaCostShard> flexible, final int next,
            final List<ManaRequirement> required, final int generic, final int life,
            final List<ProjectedSource> sources, final Player ai, final SpellAbility sa) {
        if (next == flexible.size()) {
            if (life > 0 && !(ai.getLife() >= life && (sa == null || ai.canPayLife(life, false, sa)))) {
                return false;
            }
            return canMatchSources(required, generic, sources);
        }
        final ManaCostShard shard = flexible.get(next);
        final List<ManaRequirement> withMana = new ArrayList<>(required);
        withMana.add(requirementOf(shard));
        if (canPayWithAlternatives(flexible, next + 1, withMana, generic, life, sources, ai, sa)) {
            return true;
        }
        return shard.isPhyrexian()
                ? canPayWithAlternatives(flexible, next + 1, required, generic, life + 2, sources, ai, sa)
                : canPayWithAlternatives(flexible, next + 1, required, generic + 2, life, sources, ai, sa);
    }

    /** Gives every requirement its own source, including generic requirements with their own mana restrictions. */
    private static boolean canMatchSources(final List<ManaRequirement> required, final int generic,
            final List<ProjectedSource> sources) {
        if (generic < 0 || generic > sources.size() - required.size()) {
            return false;
        }
        final List<ManaRequirement> allRequirements = new ArrayList<>(required);
        for (int i = 0; i < generic; i++) {
            allRequirements.add(new ManaRequirement(ManaAtom.ALL_MANA_TYPES, false, true));
        }
        final int[] requirementOf = new int[sources.size()];
        Arrays.fill(requirementOf, -1);
        for (int r = 0; r < allRequirements.size(); r++) {
            if (!matchRequirement(r, allRequirements, sources, requirementOf, new boolean[sources.size()])) {
                return false;
            }
        }
        return true;
    }

    private static boolean matchRequirement(final int r, final List<ManaRequirement> required,
            final List<ProjectedSource> sources, final int[] requirementOf, final boolean[] seen) {
        final ManaRequirement need = required.get(r);
        for (int s = 0; s < sources.size(); s++) {
            final ProjectedSource source = sources.get(s);
            final int availableTypes = need.generic() ? source.genericTypes() : source.types();
            if (seen[s] || (availableTypes & need.types()) == 0 || (need.snow() && !source.snow())) {
                continue;
            }
            seen[s] = true;
            if (requirementOf[s] < 0 || matchRequirement(requirementOf[s], required, sources, requirementOf, seen)) {
                requirementOf[s] = r;
                return true;
            }
        }
        return false;
    }

    public static String chooseSomeType(Player ai, String kindOfType, SpellAbility sa, Collection<String> validTypes) {
        final String logic = sa.getParam("AILogic");

        if (validTypes == null) {
            validTypes = List.of();
        }

        final Game game = ai.getGame();
        String chosen = "";
        if (kindOfType.equals("Letter")) {
            // _____ _____ Rocketship counts its own name stickers starting with the letter
            Map<String, Integer> begins = Maps.newHashMap();
            for (AppliedSticker applied : sa.getHostCard().getStickers()) {
                String letters = applied.getSticker().getLetters();
                if (applied.getKind() != StickerKind.NAME || letters.isEmpty()) {
                    continue;
                }
                begins.merge(letters.substring(0, 1).toUpperCase(), 1, Integer::sum);
            }
            int best = 0;
            for (String letter : validTypes) {
                int n = begins.getOrDefault(letter.toUpperCase(), 0);
                if (n > best) {
                    best = n;
                    chosen = letter;
                }
            }
            return chosen.isEmpty() ? Iterables.getFirst(validTypes, "") : chosen;
        }
        if (kindOfType.equals("Card")) {
            // TODO
            // computer will need to choose a type based on whether it needs a creature or land,
            // otherwise, lib search for most common type left then, reveal chosenType to Human
            if ("Turnabout".equals(logic)) {
                // the lands are what a mana loop untaps
                chosen = validTypes.contains("Land") ? "Land" : "";
            } else if (game.getPhaseHandler().is(PhaseType.UNTAP) && logic == null) { // Storage Matrix
                double amount = 0;
                for (String type : validTypes) {
                    CardCollection list = CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.isType(type), CardPredicates.TAPPED);
                    double i = type.equals("Creature") ? list.size() * 1.5 : list.size();
                    if (i > amount) {
                        amount = i;
                        chosen = type;
                    }
                }
            } else if ("ProtectionFromType".equals(logic)) {
                CardCollectionView evalList = ai.getOpponents().getCardsIn(ZoneType.Battlefield);

                // TODO: protection vs. damage-dealing and milling instants/sorceries in low creature decks and the like?
                // Maybe non-creature artifacts in certain cases?
                // types that make sense to get protected against
                CardType.CoreType chosenCore = ComputerUtilCard.getMostProminentCardType(evalList, List.of(CardType.CoreType.Creature, CardType.CoreType.Planeswalker));
                // if in doubt, choose Creature, I guess
                chosen = chosenCore == null ? "Creature" : chosenCore.toString();
            } else {
                // Are we picking a type to reduce costs for that type?
                boolean reducingCost = false;
                for (StaticAbility s : sa.getHostCard().getStaticAbilities()) {
                    if (s.checkMode(StaticAbilityMode.ReduceCost) && "Card.ChosenType".equals(s.getParam("ValidCard"))) {
                        reducingCost = true;
                        break;
                    }
                }

                if (reducingCost) {
                    List<CardType.CoreType> valid = validTypes.stream().map(s -> CardType.CoreType.valueOf(s)).collect(Collectors.toList());
                    valid.remove(CardType.CoreType.Land); // Lands don't have costs to reduce
                    CardType.CoreType chosenCore = ComputerUtilCard.getMostProminentCardType(ai.getAllCards(), valid);
                    // if in doubt, choose Creature, I guess
                    chosen = chosenCore == null ? "Creature" : chosenCore.toString();
                }
            }
            if (StringUtils.isEmpty(chosen)) {
                chosen = validTypes.isEmpty() ? "Creature" : Aggregates.random(validTypes);
            }
        } else if (kindOfType.equals("Creature")) {
            if (logic != null) {
                if (logic.equals("MostProminentOnBattlefield")) {
                    chosen = ComputerUtilCard.getMostProminentType(game.getCardsIn(ZoneType.Battlefield), validTypes);
                } else if (logic.equals("MostProminentComputerControls")) {
                    chosen = ComputerUtilCard.getMostProminentType(ai.getCardsIn(ZoneType.Battlefield), validTypes);
                } else if (logic.equals("MostProminentComputerControlsOrOwns")) {
                    CardCollectionView list = ai.getCardsIn(ZoneType.Battlefield, ZoneType.Hand);
                    if (list.isEmpty()) {
                        list = ai.getCardsIn(ZoneType.Library);
                    }
                    chosen = ComputerUtilCard.getMostProminentType(list, validTypes);
                } else if (logic.equals("MostProminentOppControls")) {
                    CardCollection list = ai.getOpponents().getCardsIn(ZoneType.Battlefield);
                    chosen = ComputerUtilCard.getMostProminentType(list, validTypes);
                    if (!CardType.isACreatureType(chosen)) {
                        list = CardLists.filterControlledBy(game.getCardsInGame(), ai.getOpponents());
                        chosen = ComputerUtilCard.getMostProminentType(list, validTypes);
                    }
                } else if (logic.startsWith("MostProminentInComputerDeck")) {
                    boolean includeTokens = !logic.endsWith("NonToken");
                    chosen = ComputerUtilCard.getMostProminentType(ai.getAllCards(), validTypes, includeTokens);
                } else if (logic.equals("MostProminentInComputerGraveyard")) {
                    chosen = ComputerUtilCard.getMostProminentType(ai.getCardsIn(ZoneType.Graveyard), validTypes);
                }
            }

            if (!CardType.isACreatureType(chosen)) {
                chosen = validTypes.size() == 1 ? (String) validTypes.toArray()[0] :
                        ComputerUtilCard.getMostProminentType(ai.getAllCards(), validTypes, false);
                //chosen = "Sliver";
            }

        } else if (kindOfType.equals("Basic Land")) {
            if (logic != null) {
                if (logic.equals("MostProminentOppControls")) {
                    CardCollection list = ai.getOpponents().getCardsIn(ZoneType.Battlefield);
                    chosen = ComputerUtilCard.getMostProminentType(list, validTypes);
                } else  if (logic.equals("MostNeededType")) {
                    // Choose a type that is in the deck, but not in hand or on the battlefield
                    final Collection<String> basics = CardType.getBasicTypes();
                    CardCollectionView presentCards = CardCollection.combine(ai.getCardsIn(ZoneType.Battlefield), ai.getCardsIn(ZoneType.Hand));
                    CardCollectionView possibleCards = ai.getAllCards();

                    for (String b : basics) {
                        if (!presentCards.anyMatch(CardPredicates.isType(b)) && possibleCards.anyMatch(CardPredicates.isType(b))) {
                            chosen = b;
                        }
                    }
                    if (chosen.isEmpty()) {
                        for (String b : basics) {
                            if (possibleCards.anyMatch(CardPredicates.isType(b))) {
                                chosen = b;
                            }
                        }
                    }
                }
                else if (logic.equals("ChosenLandwalk")) {
                    for (Card c : AiAttackController.choosePreferredDefenderPlayer(ai).getLandsInPlay()) {
                        for (String t : c.getType().getLandTypes()) {
                            if (CardType.isABasicLandType(t)) {
                                chosen = t;
                                break;
                            }
                        }
                    }
                }
            }

            if (ComputerUtilCard.becomesChosenBasicLandType(sa.getHostCard())
                    && (StringUtils.isBlank(logic) || "MostNeededType".equals(logic))) {
                final String needed = mostNeededBasicLandType(ai, validTypes);
                if (needed != null) {
                    chosen = needed;
                }
            }
            if (!CardType.isABasicLandType(chosen) || !validTypes.contains(chosen)) {
                chosen = "Island";
            }
        }
        else if (kindOfType.equals("Land")) {
            if (logic != null) {
                if (logic.equals("ChosenLandwalk")) {
                    for (Card c : AiAttackController.choosePreferredDefenderPlayer(ai).getLandsInPlay()) {
                        for (String t : c.getType().getLandTypes()) {
                            if (validTypes.contains(t)) {
                                chosen = t;
                                break;
                            }
                        }
                    }
                }
            }
            if (StringUtils.isEmpty(chosen)) {
                chosen = "Island";
            }
        }
        return chosen;
    }

    public static Object vote(Player ai, List<Object> options, SpellAbility sa, Multimap<Object, Player> votes, Player forPlayer) {
        final Card source = sa.getHostCard();
        final Player controller = source.getController();
        final Game game = controller.getGame();

        boolean opponent = controller.isOpponentOf(ai);

        final CounterType p1p1Type = CounterEnumType.P1P1;

        if (!sa.hasParam("AILogic")) {
            return Aggregates.random(options);
        }

        String logic = sa.getParam("AILogic");
        switch (logic) {
        case "Torture":
            return options.get(1);
        case "GraceOrCondemnation":
            List<ZoneType> graceZones = new ArrayList<ZoneType>();
            graceZones.add(ZoneType.Battlefield);
            graceZones.add(ZoneType.Graveyard);
            CardCollection graceCreatures = CardLists.getType(game.getCardsIn(graceZones), "Creature");
            int humanGrace = CardLists.filterControlledBy(graceCreatures, ai.getOpponents()).size();
            int aiGrace = CardLists.filterControlledBy(graceCreatures, ai).size();
            return options.get(aiGrace > humanGrace ? 0 : 1);
        case "CarnageOrHomage":
            CardCollection cardsInPlay = CardLists.getNotType(game.getCardsIn(ZoneType.Battlefield), "Land");
            CardCollection humanlist = CardLists.filterControlledBy(cardsInPlay, ai.getOpponents());
            CardCollection computerlist = ai.getCreaturesInPlay();
            return options.get(ComputerUtilCard.evaluatePermanentList(computerlist) + 3 < ComputerUtilCard.evaluatePermanentList(humanlist) ? 0 : 1);
        case "Judgment":
            if (votes.isEmpty()) {
                CardCollection list = new CardCollection();
                for (Object o : options) {
                    if (o instanceof Card) {
                        list.add((Card) o);
                    }
                }
                return ComputerUtilCard.getBestAI(list);
            }
            return Iterables.getFirst(votes.keySet(), null);
        case "Protection":
            if (votes.isEmpty()) {
                Map<String, SpellAbility> restrictedToColors = Maps.newHashMap();
                for (Object o : options) {
                    if (o instanceof SpellAbility sp) { // TODO check for Color Word Changes
                        restrictedToColors.put(sp.getOriginalDescription(), sp);
                    }
                }
                CardCollection lists = CardLists.filterControlledBy(game.getCardsInGame(), ai.getOpponents());
                return restrictedToColors.get(StringUtils.capitalize(ComputerUtilCard.getMostProminentColor(lists, restrictedToColors.keySet())));
            }
            return Iterables.getFirst(votes.keySet(), null);
        case "FeatherOrQuill":
            SpellAbility feather = (SpellAbility)options.get(0);
            SpellAbility quill = (SpellAbility)options.get(1);
            // try to mill opponent with Quill vote
            if (opponent && !controller.cantLoseCheck(GameLossReason.Milled)) {
                int numQuill = votes.get(quill).size();
                if (numQuill + 1 >= controller.getCardsIn(ZoneType.Library).size()) {
                    return controller.isCardInPlay("Laboratory Maniac") ? feather : quill;
                }
            }
            // is it can't receive counters, choose +1/+1 ones
            if (!source.canReceiveCounters(p1p1Type)) {
                return opponent ? feather : quill;
            }
            // if source is not on the battlefield anymore, choose +1/+1 ones
            if (!game.getCardState(source).isInPlay()) {
                return opponent ? feather : quill;
            }
            // if no hand cards, try to mill opponent
            if (controller.getCardsIn(ZoneType.Hand).isEmpty()) {
                return opponent ? quill : feather;
            }

            // AI has something to discard
            if (ai.equals(controller)) {
                CardCollectionView aiCardsInHand = ai.getCardsIn(ZoneType.Hand);
                if (CardLists.count(aiCardsInHand, CardPredicates.hasSVar("DiscardMe")) >= 1) {
                    return quill;
                }
            }

            // default card draw and discard are better than +1/+1 counter
            return opponent ? feather : quill;
        case "StrengthOrNumbers":
            SpellAbility strength = (SpellAbility)options.get(0);
            SpellAbility numbers = (SpellAbility)options.get(1);
            // similar to fabricate choose +1/+1 or Token
            int numStrength = votes.get(strength).size();
            int numNumbers = votes.get(numbers).size();

            Card token = TokenAi.spawnToken(controller, numbers);

            // is it can't receive counters, choose +1/+1 ones
            if (!source.canReceiveCounters(p1p1Type)) {
                return opponent ? strength : numbers;
            }

            // if source is not on the battlefield anymore
            if (!game.getCardState(source).isInPlay()) {
                return opponent ? strength : numbers;
            }

            // token would not survive
            if (token == null || !token.isCreature()  || token.getNetToughness() < 1) {
                return opponent ? numbers : strength;
            }

            // TODO check for ETB to +1/+1 counters or over another trigger like lifegain

            int tokenScore = ComputerUtilCard.evaluateCreature(token);

            // score check similar to Fabricate
            Card sourceNumbers = CardCopyService.getLKICopy(source);
            Card sourceStrength = CardCopyService.getLKICopy(source);

            sourceNumbers.setCounters(p1p1Type, sourceNumbers.getCounters(p1p1Type) + numStrength);
            sourceNumbers.setZone(source.getZone());

            sourceStrength.setCounters(p1p1Type,
                    sourceStrength.getCounters(p1p1Type) + numStrength + 1);
            sourceStrength.setZone(source.getZone());

            int scoreStrength = ComputerUtilCard.evaluateCreature(sourceStrength) + tokenScore * numNumbers;
            int scoreNumbers = ComputerUtilCard.evaluateCreature(sourceNumbers) + tokenScore * (numNumbers + 1);

            return (scoreNumbers >= scoreStrength) != opponent ? numbers : strength;
        case "SproutOrHarvest":
            SpellAbility sprout = (SpellAbility)options.get(0);
            SpellAbility harvest = (SpellAbility)options.get(1);
            // lifegain would hurt or has no effect
            if (opponent) {
                if (lifegainNegative(controller, source)) {
                    return harvest;
                }
            } else {
                if (lifegainNegative(controller, source)) {
                    return sprout;
                }
            }

            // is it can't receive counters, choose +1/+1 ones
            if (!source.canReceiveCounters(p1p1Type)) {
                return opponent ? sprout : harvest;
            }

            // if source is not on the battlefield anymore
            if (!game.getCardState(source).isInPlay()) {
                return opponent ? sprout : harvest;
            }
            // TODO add Lifegain to +1/+1 counters trigger

            // for now +1/+1 counters are better
            return opponent ? harvest : sprout;
        case "DeathOrTaxes":
            SpellAbility death = (SpellAbility)options.get(0);
            SpellAbility taxes = (SpellAbility)options.get(1);

            int numDeath = votes.get(death).size();
            int numTaxes = votes.get(taxes).size();

            if (opponent) {
                CardCollection aiCreatures = ai.getCreaturesInPlay();
                CardCollectionView aiCardsInHand = ai.getCardsIn(ZoneType.Hand);
                // would need to sacrifice more creatures than AI has
                // sacrifice even more
                if (aiCreatures.size() <= numDeath) {
                    return death;
                }
                // would need to discard more cards than it has
                if (aiCardsInHand.size() <= numTaxes) {
                    return taxes;
                }

                // has cards with SacMe or Token
                if (CardLists.count(aiCreatures, CardPredicates.hasSVar("SacMe").or(CardPredicates.TOKEN)) >= numDeath) {
                    return death;
                }

                // has cards with DiscardMe
                if (CardLists.count(aiCardsInHand, CardPredicates.hasSVar("DiscardMe")) >= numTaxes) {
                    return taxes;
                }

                // discard is probably less worse than sacrifice
                return taxes;
            } else {
                // ai is first voter or ally of controller
                // both are not affected, but if opponents control creatures, sacrifice is worse
                return controller.getOpponents().getCreaturesInPlay().isEmpty() ? taxes : death;
            }
        default:
            return Iterables.getFirst(options, null);
        }
    }

    public static CardCollection getSafeTargets(final Player ai, SpellAbility sa, CardCollectionView validCards) {
        CardCollection safeCards = CardLists.filter(validCards, c -> {
            if (c.getController() == ai) {
                return !c.getSVar("Targeting").equals("Dies") && !c.getSVar("Targeting").equals("Counter");
            }
            return true;
        });
        return safeCards;
    }

    public static Card getKilledByTargeting(final SpellAbility sa, Iterable<Card> validCards) {
        CardCollection killables = CardLists.filter(validCards, c -> c.getController() != sa.getActivatingPlayer() && c.getSVar("Targeting").equals("Dies"));
        return ComputerUtilCard.getBestCreatureAI(killables);
    }

    public static int predictDamageFromSpell(SpellAbility ab, final Player targetPlayer) {
        int damage = -1; // returns -1 if the spell does not deal damage
        final Card card = ab.getHostCard();

        while (ab != null && targetPlayer.canLoseLife()) {
            if (ab.getApi() == ApiType.DealDamage) {
                if (damage == -1) { damage = 0; } // found a damage-dealing spell
                if (!ab.hasParam("NumDmg")) {
                    continue;
                }
                damage += ComputerUtilCombat.predictDamageTo(targetPlayer,
                        AbilityUtils.calculateAmount(card, ab.getParam("NumDmg"), ab), card, false);
            } else if (ab.getApi() == ApiType.LoseLife) {
                if (damage == -1) { damage = 0; } // found a damage-dealing spell
                damage += AbilityUtils.calculateAmount(card, ab.getParam("LifeAmount"), ab);
            }
            ab = ab.getSubAbility();
        }

        return damage;
    }

    public static int getDamageForPlaying(final Player player, final SpellAbility sa) {
        // check for bad spell cast or ability activation triggers (e.g. Burning-Tree Shaman)
        int damage = 0;
        final Game game = player.getGame();
        final Card card = sa.getHostCard();
        final FCollection<Trigger> theTriggers = new FCollection<>();
        final TriggerType mode = sa.isActivatedAbility() ? TriggerType.AbilityCast : TriggerType.SpellCast;

        for (Card c : game.getCardsIn(ZoneType.Battlefield)) {
            theTriggers.addAll(c.getTriggers());
        }
        for (Trigger trigger : theTriggers) {
            final Card source = trigger.getHostCard();

            if (trigger.getMode() != mode) {
                continue;
            }
            if (mode == TriggerType.AbilityCast && !trigger.matchesValidParam("ValidSA", sa)) {
                continue;
            }
            if (!trigger.zonesCheck(game.getZoneOf(source))) {
                continue;
            }
            if (!trigger.requirementsCheck(game)) {
                continue;
            }

            if (!trigger.matchesValidParam("ValidCard", card)) {
                continue;
            }
            if (!trigger.matchesValidParam("ValidActivatingPlayer", player)) {
                continue;
            }

            // fall back for OverridingAbility
            SpellAbility trigSa = trigger.ensureAbility();
            if (trigSa == null) {
                continue;
            }
            if (trigSa.getApi() == ApiType.DealDamage) {
                if (!"TriggeredActivator".equals(trigSa.getParam("Defined"))) {
                    continue;
                }
                if (!trigSa.hasParam("NumDmg")) {
                    continue;
                }
                damage += ComputerUtilCombat.predictDamageTo(player,
                        AbilityUtils.calculateAmount(source, trigSa.getParam("NumDmg"), trigSa), source, false);
            } else if (trigSa.getApi() == ApiType.LoseLife) {
                if (!"TriggeredActivator".equals(trigSa.getParam("Defined"))) {
                    continue;
                }
                damage += AbilityUtils.calculateAmount(source, trigSa.getParam("LifeAmount"), trigSa);
            }
        }

        // TODO remember most painful card for priority removal

        return damage;
    }

    public static int getDamageFromETB(final Player player, final Card permanent) {
        int damage = 0;
        final Game game = player.getGame();
        final FCollection<Trigger> theTriggers = new FCollection<>();

        for (Card card : game.getCardsIn(ZoneType.Battlefield)) {
            theTriggers.addAll(card.getTriggers());
        }
        for (Trigger trigger : theTriggers) {
            final Card source = trigger.getHostCard();

            if (trigger.getMode() != TriggerType.ChangesZone) {
                continue;
            }
            if (!"Battlefield".equals(trigger.getParam("Destination"))) {
                continue;
            }
            if (!trigger.zonesCheck(game.getZoneOf(source))) {
                continue;
            }
            if (!trigger.requirementsCheck(game)) {
                continue;
            }
            if (trigger.hasParam("CheckOnTriggeredCard")
                    && AbilityUtils.getDefinedCards(permanent, source.getSVar(trigger.getParam("CheckOnTriggeredCard").split(" ")[0]), null).isEmpty()) {
                continue;
            }
            if (!trigger.matchesValidParam("ValidCard", permanent)) {
                continue;
            }
            // fall back for OverridingAbility
            SpellAbility trigSa = trigger.ensureAbility();
            if (trigSa == null) {
                continue;
            }
            if (trigSa.getApi() == ApiType.DealDamage) {
                if (!"TriggeredCardController".equals(trigSa.getParam("Defined"))) {
                    continue;
                }
                if (!trigSa.hasParam("NumDmg")) {
                    continue;
                }
                damage += ComputerUtilCombat.predictDamageTo(player,
                        AbilityUtils.calculateAmount(source, trigSa.getParam("NumDmg"), trigSa), source, false);
            } else if (trigSa.getApi() == ApiType.LoseLife) {
                if (!"TriggeredCardController".equals(trigSa.getParam("Defined"))) {
                    continue;
                }
                damage += AbilityUtils.calculateAmount(source, trigSa.getParam("LifeAmount"), trigSa);
            }
        }
        return damage;
    }

    public static CounterAiCategory getCounterCategory(CounterType type, Card c) {
        if (c.hasSVar("AICounterOverride" + type.toString())) {
            return CounterAiCategory.valueOf(c.getSVar("AICounterOverride" + type.toString()));
        }
        // keyword counters
        if (type.isKeywordCounter() && c.hasKeyword(type.toString())) {
            return CounterAiCategory.Neutral;
        }
        if (type.is(CounterEnumType.TIME) && !c.isInPlay()) {
            return CounterAiCategory.Negative;
        }
        if (type == CounterType.getType("BLAZE") && c.isLand()) {
            return CounterAiCategory.Negative;
        }
        // Quest counter on a card without MaxQuestEffect are useless
        // this checks for over max quest to mark them negative
        if (type == CounterType.getType("QUEST") && c.hasSVar("MaxQuestEffect")) {
            if (c.getCounters(type) > Integer.parseInt(c.getSVar("MaxQuestEffect"))) {
                return CounterAiCategory.Negative;
            }
        }
        return type.getAiCategory();
    }

    public static boolean isNegativeCounter(CounterType type, Card c) {
        return getCounterCategory(type, c) == CounterAiCategory.Negative;
    }

    // this countertypes has no effect
    public static boolean isUselessCounter(CounterType type, Card c) {
        return getCounterCategory(type, c) == CounterAiCategory.Neutral;
    }

    public static int evaluateBoardPosition(final Player ai, final Player opponent) {
        return AiCache.getCached("evaluateBoardPosition",
                () -> evaluateBoardPositionChanged(ai, opponent),
                List.of(AiCache::identity, AiCache::identity), ai, opponent);
    }
    private static int evaluateBoardPositionChanged(final Player ai, final Player opponent) {
        int rating = 0;

        rating += opponent.getCardsIn(ZoneType.Hand).size() * 15;
        rating += opponent.getLandsInPlay().size() * 8;

        if (opponent.getCardsIn(ZoneType.Library).size() < 3) {
            rating /= 5;
        }

        for (final Card c : opponent.getCardsIn(ZoneType.Battlefield)) {
            if (c.isCreature()) {
                rating += ComputerUtilCard.evaluateCreature(c) / 2;
            } else if (c.isPlaneswalker()) {
                rating += 50 + c.getCMC() * 20 + c.getCounters(CounterEnumType.LOYALTY) * 10;
            } else if (!c.isLand()) {
                rating += 25 + c.getCMC() * 15;
            }
        }

        if (ai == null) {
            // non combat check takes life into account here
            rating += opponent.getLife() * 3;
        } else {
            // TODO: Consider whether the opponent is likely to attack a bigger threat instead.
            // This is hard to predict for human players and multiplayer politics.
            int remainingLife = predictNextCombatsRemainingLife(ai, true, true, 0 , null, List.of(opponent));
            if (remainingLife < ai.getLife()) {
                int lifeLoss = Math.abs(ai.getLife() - Math.max(-20, remainingLife));
                rating += lifeLoss * lifeLoss;
            }
        }

        return rating;
    }

    public static boolean hasReasonToPlayCardThisTurn(final Player ai, final Card c) {
        if (!(ai.getController() instanceof PlayerControllerAi)) {
            System.err.println("Unexpected behavior: ComputerUtil::getReasonToPlayCard called with the non-AI player as a parameter.");
            return false;
        }

        for (SpellAbility sa : c.getAllPossibleAbilities(ai, true)) {
            if (sa.getApi() == ApiType.Counter) {
                // return true for counterspells so that the AI can take into account that it may need to cast it later in the opponent's turn
                return true;
            }
            AiPlayDecision decision = ((PlayerControllerAi)ai.getController()).getAi().canPlaySa(sa);
            if (decision == AiPlayDecision.WillPlay || decision == AiPlayDecision.WaitForMain2) {
                return true;
            }
        }

        return false;
    }

    public static boolean lifegainPositive(final Player player, final Card source) {
        if (!player.canGainLife()) {
            return false;
        }

        // Run any applicable replacement effects.
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(player);
        repParams.put(AbilityKey.LifeGained, 1);
        repParams.put(AbilityKey.Source, source);

        List<ReplacementEffect> list = player.getGame().getReplacementHandler().getReplacementList(
                ReplacementType.GainLife,
                repParams,
                ReplacementLayer.Other);

        if (list.stream().anyMatch(CardTraitPredicates.hasParam("AILogic", "NoLife"))) {
            return false;
        } else if (list.stream().anyMatch(CardTraitPredicates.hasParam("AILogic", "LoseLife"))) {
            return false;
        } else if (list.stream().anyMatch(CardTraitPredicates.hasParam("AILogic", "LichDraw"))) {
            return false;
        }
        return true;
    }

    public static boolean lifegainNegative(final Player player, final Card source) {
        return lifegainNegative(player, source, 1);
    }
    public static boolean lifegainNegative(final Player player, final Card source, final int n) {
        if (!player.canGainLife()) {
            return false;
        }

        // Run any applicable replacement effects.
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(player);
        repParams.put(AbilityKey.LifeGained, n);
        repParams.put(AbilityKey.Source, source);

        List<ReplacementEffect> list = player.getGame().getReplacementHandler().getReplacementList(
            ReplacementType.GainLife,
            repParams,
            ReplacementLayer.Other
        );

        if (list.stream().anyMatch(CardTraitPredicates.hasParam("AILogic", "NoLife"))) {
            // no life gain is not negative
            return false;
        } else if (list.stream().anyMatch(CardTraitPredicates.hasParam("AILogic", "LoseLife"))) {
            // lose life is only negative is the player can lose life
            return player.canLoseLife();
        } else if (list.stream().anyMatch(CardTraitPredicates.hasParam("AILogic", "LichDraw"))) {
            // if it would draw more cards than player has, then its negative
            return player.getCardsIn(ZoneType.Library).size() <= n;
        }

        return false;
    }

    public static boolean targetPlayableSpellCard(final Player ai, Iterable<Card> options, final SpellAbility sa, final boolean withoutPayingManaCost, boolean mandatory) {
        // determine and target a card with a SA that the AI can afford and will play
        AiController aic = ((PlayerControllerAi) ai.getController()).getAi();
        sa.resetTargets();

        CardCollection targets = new CardCollection();
        for (Card c : options) {
            if (withoutPayingManaCost && c.getManaCost() != null && c.getManaCost().countX() > 0) {
                // The AI will otherwise cheat with the mana payment, announcing X > 0 for spells like Heat Ray when replaying them
                // without paying their mana cost.
                continue;
            }
            for (SpellAbility ab : c.getSpellAbilities()) {
                if (ab.getApi() == null) {
                    // only API-based SAs are supported, other things may lead to a NPE (e.g. Ancestral Vision Suspend SA)
                    continue;
                } else if (ab.getApi() == ApiType.Mana && "ManaRitual".equals(ab.getParam("AILogic"))) {
                    // TODO Mana Ritual cards are too complex for the AI to consider casting through a spell effect and will
                    // lead to a stack overflow. Consider improving.
                    continue;
                }
                SpellAbility abTest = withoutPayingManaCost ? ab.copyWithNoManaCost() : ab.copy();
                // at this point, we're assuming that card will be castable from whichever zone it's in by the AI player.
                abTest.setActivatingPlayer(ai);
                abTest.getRestrictions().setZone(c.getZone().getZoneType());
                if (AiPlayDecision.WillPlay == aic.canPlaySa(abTest) && ComputerUtilCost.canPayCost(abTest, ai, false)) {
                    targets.add(c);
                }
            }
        }

        if (targets.isEmpty()) {
            if (mandatory && !Iterables.isEmpty(options)) {
                targets.addAll(options);
            } else {
                return false;
            }
        }

        sa.getTargets().add(ComputerUtilCard.getBestAI(targets));
        return true;
    }

    public static int countUsefulCreatures(Player p) {
        int count = 0;

        for (Card c : p.getCreaturesInPlay()) {
            if (!ComputerUtilCard.isUselessCreature(p, c)) {
                count++;
            }
        }

        return count;
    }

    public static boolean isPlayingReanimator(final Player ai) {
        // TODO: either add SVars to other reanimator cards, or improve the prediction so that it avoids using a SVar
        // at all but detects this effect from SA parameters (preferred, but difficult)
        CardCollectionView inHand = ai.getCardsIn(ZoneType.Hand);
        CardCollectionView inDeck = ai.getCardsIn(ZoneType.Library);

        Predicate<Card> markedAsReanimator = card -> "true".equalsIgnoreCase(card.getSVar("IsReanimatorCard"));

        int numInHand = CardLists.count(inHand, markedAsReanimator);
        int numInDeck = CardLists.count(inDeck, markedAsReanimator);

        return numInHand > 0 || numInDeck >= 3;
    }

    // this function should be called by most API to give scripters the option of helping AI
    public static CardCollection filterAITgts(SpellAbility sa, Player ai, CardCollection targetables, boolean alwaysStrict) {
        // TODO support players
        final Card source = sa.getHostCard();
        if (source == null || !sa.hasParam("AITgts")) {
            return targetables;
        }

        // TODO randomize the order, just so human can't predict in advance which of two equal cards AI might pick

        CardCollection filtered;
        String aiTgts = sa.getParam("AITgts");
        if (aiTgts.startsWith("BetterThan")) {
            int value = 0;
            if (aiTgts.endsWith("Source")) {
                value = ComputerUtilCard.evaluateCreature(source);
                if (source.isEnchanted()) {
                    for (Card enc : source.getEnchantedBy()) {
                        if (enc.getController().equals(ai)) {
                            value += 100; // is 100 per AI's own aura enough?
                        }
                    }
                }
            } else if (aiTgts.contains("EvalRating.")) {
                value = AbilityUtils.calculateAmount(source, aiTgts.substring(aiTgts.indexOf(".") + 1), sa);
            } else {
                System.err.println("Warning: Unspecified AI target evaluation rating for SA " + sa);
                value = ComputerUtilCard.evaluateCreature(source);
            }
            final int totalValue = value;
            filtered = CardLists.filter(targetables, c -> ComputerUtilCard.evaluateCreature(c) > totalValue + 30);
        } else {
            filtered = CardLists.getValidCards(targetables, aiTgts, sa.getActivatingPlayer(), source, sa);
        }

        if (sa.hasParam("AITgtsStrict") || alwaysStrict) {
            return filtered;
        }
        if (!filtered.isEmpty()) {
            // try to fill up with other regular targets to increase chance of playing
            for (Card tgt : targetables) {
                if (filtered.size() >= sa.getMinTargets()) {
                    break;
                }
                if (filtered.contains(tgt)) {
                    continue;
                }
                filtered.add(tgt);
            }
            return filtered;
        }
        return targetables;
    }

    // Check if removing these cards would take away an attacker from a next combat with opp that the AI doesn't survive
    public static boolean stopsLethalAttack(Player ai, Player opp, Iterable<Card> removed) {
        boolean containsAttacker = false;
        for (Card c : removed) {
            if (c.isCreature() && c.getController().equals(opp) && ComputerUtilCombat.canAttackNextTurn(c, ai)) {
                containsAttacker = true;
                break;
            }
        }
        return containsAttacker
                && predictNextCombatsRemainingLife(ai, true, false, 0, null, List.of(opp)) == Integer.MIN_VALUE;
    }

    // Check if AI life is in danger/serious danger based on next expected combat
    // assuming a loss of "payment" life
    // call this to determine if it's safe to use a life payment spell
    // or trigger "emergency" strategies such as holding mana for Spike Weaver or Counterspell.
    public static boolean aiLifeInDanger(Player ai, boolean serious, int payment) {
        return Integer.MIN_VALUE == AiCache.getCached("aiLifeInDanger", () -> predictNextCombatsRemainingLife(ai, serious, false, payment, null),
                List.of(AiCache::identity, Objects::equals, Objects::equals), ai, serious, payment);
    }
    /**
     * The combat the opponent could attack with at the next opportunity and how the AI would block it, or null when
     * the opponent has nothing that can attack.
     */
    private static Combat predictNextCombat(Player ai, Player opp, final CardCollection excludedBlockers) {
        Combat combat = new Combat(opp);
        boolean containsAttacker = false;
        boolean thisCombat = ai.getGame().getPhaseHandler().isPlayerTurn(opp) && ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.COMBAT_BEGIN);

        // TODO !thisCombat should include cards that will phase in
        for (Card att : opp.getCreaturesInPlay()) {
            // TODO should be limited based on how much getAttackCost the opp can pay
            if ((thisCombat && CombatUtil.canAttack(att, ai)) || (!thisCombat && ComputerUtilCombat.canAttackNextTurn(att, ai))) {
                // TODO need to copy the card
                // att = ComputerUtilCombat.applyPotentialAttackCloneTriggers(att);
                combat.addAttacker(att, ai);
                containsAttacker = true;
            }
        }
        if (!containsAttacker) {
            return null;
        }
        // TODO if it's next turn ignore mustBlockCards
        AiBlockController block = new AiBlockController(ai, false);
        // TODO for performance skip ahead to safer blocking approach (though probably only when not in checkDiff mode as that could lead to inflated prediction)
        block.assignBlockersForCombat(combat, excludedBlockers);
        return combat;
    }

    /**
     * How threatened the AI's life is by the opponents' next attacks, both questions answered from one blocking
     * prediction (asking them one after the other builds and blocks the same combat twice):
     * 2 = in serious danger (would lose), 1 = in danger, 0 = neither.
     */
    public static int predictNextCombatsDanger(Player ai, final List<Player> opps) {
        if (ai.cantLose()) {
            return 0;
        }
        int level = 0;
        for (Player opp : opps) {
            final Combat combat = predictNextCombat(ai, opp, null);
            if (combat == null) {
                continue;
            }
            if (ComputerUtilCombat.lifeInSeriousDanger(ai, combat, 0)) {
                return 2;
            }
            if (level == 0 && ComputerUtilCombat.lifeInDanger(ai, combat, 0)) {
                level = 1;
            }
        }
        return level;
    }

    public static int predictNextCombatsRemainingLife(Player ai, boolean serious, boolean checkDiff, int payment, final CardCollection excludedBlockers) {
        return predictNextCombatsRemainingLife(ai, serious, checkDiff, payment, excludedBlockers, ai.getOpponents());
    }
    public static int predictNextCombatsRemainingLife(Player ai, boolean serious, boolean checkDiff, int payment, final CardCollection excludedBlockers, final List<Player> opps) {
        // life won't change
        int remainingLife = Integer.MAX_VALUE;

        // performance shortcut
        // TODO if checking upcoming turn it should be a permanent effect
        if (ai.cantLose()) {
            return remainingLife;
        }

        // TODO should also consider them as teams (with increased likelihood to be attacked by multiple if ai is biggest threat)
        // TODO worth it to sort by creature amount for chance to terminate earlier?
        for (Player opp: opps) {
            final Combat combat = predictNextCombat(ai, opp, excludedBlockers);
            if (combat == null) {
                continue;
            }

            if (serious && ComputerUtilCombat.lifeInSeriousDanger(ai, combat, payment)) {
                return Integer.MIN_VALUE;
            }
            if (!serious && ComputerUtilCombat.lifeInDanger(ai, combat, payment)) {
                return Integer.MIN_VALUE;
            }

            if (checkDiff && !ai.cantLoseForZeroOrLessLife()) {
                // find out the worst possible outcome
                remainingLife = Math.min(ComputerUtilCombat.lifeThatWouldRemain(ai, combat), remainingLife);
            }
        }
        return remainingLife;
    }

    public static boolean isETBprevented(Card c) {
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(c);
        // don't need to bother with real LKI since this is a passive check and the card isn't going anywhere
        repParams.put(AbilityKey.CardLKI, c);
        repParams.put(AbilityKey.Origin, c.getLastKnownZone().getZoneType());
        repParams.put(AbilityKey.Destination, ZoneType.Battlefield);
        // add Params for AddCounter Replacements
        GameEntityCounterTable table = new GameEntityCounterTable();
        repParams.put(AbilityKey.EffectOnly, true);
        repParams.put(AbilityKey.CounterTable, table);
        repParams.put(AbilityKey.CounterMap, table.column(c));
        return c.getGame().getReplacementHandler().cantHappenCheck(ReplacementType.Moved, repParams);
    }

    // The prediction below can check whether a cost is payable (a regeneration or transform ability, a pump), and
    // paying it can pick a permanent to sacrifice for mana, which asks this question again (#13121). The outermost
    // question gets its full answer; a question asked from inside it assumes the card is not threatened.
    private static final ThreadLocal<Boolean> CHECKING_THREATENED_SACRIFICE = new ThreadLocal<>();

    public static boolean shouldSacrificeThreatenedCard(Player ai, Card c, SpellAbility sa) {
        if (!ai.getController().isAI()) {
            return false; // only makes sense for actual AI decisions
        } else if (sa != null && sa.getApi() == ApiType.Regenerate && sa.getHostCard().equals(c)) {
            return false; // no use in sacrificing a card in an attempt to regenerate it
        } else if (Boolean.TRUE.equals(CHECKING_THREATENED_SACRIFICE.get())) {
            return false; // already inside this check: stop the loop
        }
        CHECKING_THREATENED_SACRIFICE.set(Boolean.TRUE);
        try {
            Combat combat = ai.getGame().getCombat();
            boolean isThreatened = (c.isCreature() && ComputerUtil.predictCreatureWillDieThisTurn(ai, c, sa, false)
                    && !ComputerUtilCombat.willOpposingCreatureDieInCombat(ai, c, combat) && !ComputerUtilCombat.isDangerousToSacInCombat(ai, c, combat))
                    || (!c.isCreature() && ComputerUtil.predictThreatenedObjects(ai, sa).contains(c));
            return isThreatened;
        } finally {
            CHECKING_THREATENED_SACRIFICE.remove();
        }
    }

    // some AI checks can lead to loops depending on the boardstate
    public static <T> T protectRecursion(SpellAbility sa, Supplier<T> loopableMethod, T fallback) {
        boolean unskip = false;
        if (sa != null) {
            if (sa.isSkip()) {
                return fallback;
            } else {
                sa.setSkip(true);
                unskip = true;
            }
        }
        try {
            return loopableMethod.get();
        } finally {
            // also on an exception, or the ability would stay skipped for the rest of the game
            if (unskip) {
                sa.setSkip(false);
            }
        }
    }

    /**
     * What a pact (Pact of Negation, Slaughter Pact...) asks for at the beginning of its controller's next upkeep, or
     * null for any other spell: the spell has a delayed "pay this or lose the game" clause, written as an SVar that
     * loses the game for its owner unless they pay.
     */
    public static String pactCost(final SpellAbility sa) {
        if (sa == null || !sa.isSpell() || sa.getHostCard() == null) {
            return null;
        }
        for (final String svar : sa.getHostCard().getSVars().values()) {
            if (svar.startsWith("DB$ LosesGame") && svar.contains("UnlessPayer$ You")) {
                final int at = svar.indexOf("UnlessCost$ ");
                if (at < 0) {
                    continue;
                }
                String cost = svar.substring(at + "UnlessCost$ ".length());
                final int end = cost.indexOf(" |");
                return (end >= 0 ? cost.substring(0, end) : cost).trim();
            }
        }
        return null;
    }

    /**
     * A pact that the AI could not pay for at its next upkeep (it loses the game then): the mana sources it has (they
     * untap before the upkeep, a land played later is too late) cannot make the cost, together with the pacts it has
     * already cast this turn. Checks the total and each colour, which "five lands" (NumLands GE5) does not: five Mountains
     * cannot pay {3}{U}{U}.
     */
    public static boolean cannotPayPact(final Player ai, final SpellAbility sa) {
        final String cost = pactCost(sa);
        if (cost == null) {
            return false;
        }
        final List<String> owed = new ArrayList<>();
        owed.add(cost);
        for (final SpellAbility cast : ai.getGame().getStack().getSpellsCastThisTurn()) {
            if (cast != sa && ai.equals(cast.getActivatingPlayer()) && pactCost(cast) != null) {
                owed.add(pactCost(cast));
            }
        }
        int total = 0;
        final Map<String, Integer> colors = new HashMap<>();
        for (final String c : owed) {
            for (final String symbol : c.split(" ")) {
                if (symbol.matches("\\d+")) {
                    total += Integer.parseInt(symbol);
                } else if (!symbol.isEmpty()) {
                    total++;
                    colors.merge(symbol, 1, Integer::sum);
                }
            }
        }
        if (ComputerUtilMana.getAvailableManaEstimate(ai, false) < total) {
            return true;
        }
        for (final Map.Entry<String, Integer> need : colors.entrySet()) {
            int sources = 0;
            for (final Card src : ai.getCardsIn(ZoneType.Battlefield)) {
                for (final SpellAbility ma : src.getManaAbilities()) {
                    if (ma.canProduce(need.getKey())) {
                        sources++;
                        break;
                    }
                }
            }
            if (sources < need.getValue()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Sacrificing this noncreature token would cost the AI: an opposing permanent punishes it (Bloodroot Apothecary: the
     * player who sacrifices a noncreature token gets two poison counters, and a Treasure or a Clue is such a token).
     */
    public static boolean sacrificePunished(final Player ai, final Card card) {
        if (card == null || !card.isToken() || card.isCreature()) {
            return false;
        }
        for (final Card c : ai.getOpponents().getCardsIn(ZoneType.Battlefield)) {
            for (final forge.game.trigger.Trigger t : c.getTriggers()) {
                if (t.getMode() != forge.game.trigger.TriggerType.Sacrificed || !t.hasParam("ValidCard")
                        || !t.getParam("ValidCard").contains("token") || !t.getParam("ValidCard").toLowerCase().contains("noncreature")) {
                    continue;
                }
                final String valid = t.getParamOrDefault("ValidPlayer", "");
                if (valid.contains("Opponent") || valid.contains("Player")) {
                    return true;
                }
            }
        }
        return false;
    }
}
