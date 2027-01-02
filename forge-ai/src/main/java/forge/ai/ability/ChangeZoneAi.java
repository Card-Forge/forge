package forge.ai.ability;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multiset;
import com.google.common.collect.Sets;

import forge.ai.*;
import forge.ai.simulation.AlurenPlan;
import forge.ai.simulation.GoblinPlan;
import forge.card.CardType;
import forge.card.MagicColor;
import forge.card.mana.ManaCostShard;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.*;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordInterface;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.player.PlayerPredicates;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetRestrictions;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityCantBeCast;
import forge.game.staticability.StaticAbilityDisableTriggers;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityMustTarget;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.MyRandom;
import forge.util.collect.FCollectionView;

import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.Map.Entry;
import java.util.stream.Collectors;

public class ChangeZoneAi extends SpellAbilityAi {
    /*
     * This class looks horribly convoluted with hidden/known + CanPlay/Drawback/Trigger
     * and static functions like chooseCardToHiddenOriginChangeZone(). It might be a good
     * idea to re-factor ChangeZoneAi into more specific effects since it is really doing
     * too much: blink/bounce/exile/tutor/Raise Dead/Surgical Extraction/......
     */

    protected boolean willPayCosts(Player payer, SpellAbility sa, Cost cost, Card source) {
        if (sa.isHidden()) {
            if (!ComputerUtilCost.checkSacrificeCost(payer, cost, source, sa)
                    && !"Battlefield".equals(sa.getParam("Destination")) && !source.isLand()) {
                return false;
            }

            if (!ComputerUtilCost.checkLifeCost(payer, cost, source, 4, sa)) {
                return false;
            }

            if (!ComputerUtilCost.checkDiscardCost(payer, cost, source, sa)) {
                for (final CostPart part : cost.getCostParts()) {
                    if (part instanceof CostDiscard) {
                        CostDiscard cd = (CostDiscard) part;
                        // this is mainly for typecycling
                        if (!cd.payCostFromSource() || !ComputerUtil.isWorseThanDraw(payer, source)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        }

        if (sa.isCraft() && !ComputerUtilCost.checkExileFromGraveCost(cost, payer, sa)) {
            return false;
        }

        return super.willPayCosts(payer, sa, cost, source);
    }

    @Override
    protected boolean checkAiLogic(final Player ai, final SpellAbility sa, final String aiLogic) {
        if (sa.getHostCard() != null && sa.getHostCard().hasSVar("AIPreferenceOverride")) {
            // currently used by SacAndUpgrade logic, might need simplification
            sa.getHostCard().removeSVar("AIPreferenceOverride");
        }

        if (aiLogic.equals("SurpriseBlock")) {
            if (ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
                return false;
            }
        } else if (aiLogic.equals("PriorityOptionalCost")) {
            boolean highPriority = false;
            // if we have more than one of these in hand, might not be worth waiting for optional cost payment on the additional copy
            highPriority |= CardLists.count(ai.getCardsIn(ZoneType.Hand), CardPredicates.nameEquals(sa.getHostCard().getName())) > 1;
            // if we are in danger in combat, no need to wait to pay the optional cost
            highPriority |= ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)
                    && ai.getGame().getCombat() != null && ComputerUtilCombat.lifeInDanger(ai, ai.getGame().getCombat());

            if (!highPriority) {
                if (Iterables.isEmpty(sa.getOptionalCosts())) {
                    return false;
                }
            }
        } else if (aiLogic.equals("NoSameCreatureType")) {
            final List<ZoneType> origin = Lists.newArrayList();
            if (sa.hasParam("Origin")) {
                origin.addAll(ZoneType.listValueOf(sa.getParam("Origin")));
            } else if (sa.hasParam("TgtZone")) {
                origin.addAll(ZoneType.listValueOf(sa.getParam("TgtZone")));
            }
            CardCollection list = CardLists.getValidCards(ai.getGame().getCardsIn(origin),
                    sa.getTargetRestrictions().getValidTgts(), ai, sa.getHostCard(), sa);

            final List<String> creatureTypes = Lists.newArrayList();
            for (Card c : list) {
                creatureTypes.addAll(c.getType().getCreatureTypes());
            }

            for (String type : creatureTypes) {
                int freq = Collections.frequency(creatureTypes, type);
                if (freq > 1) {
                    return false;
                }
            }

            return true;
        } else if (aiLogic.equals("Pongify")) {
            return SpecialAiLogic.doPongifyLogic(ai, sa);
        }

        return super.checkAiLogic(ai, sa, aiLogic);
    }

    @Override
    protected AiAbilityDecision checkApiLogic(Player aiPlayer, SpellAbility sa) {
        AiCardMemory.clearMemorySet(aiPlayer, AiCardMemory.MemorySet.PLANNED_FETCHES);
        String aiLogic = sa.getParam("AILogic");
        if (aiLogic != null) {
            if (aiLogic.equals("Always")) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            } else if (aiLogic.startsWith("SacAndUpgrade")) { // Birthing Pod, Natural Order, etc.
                return doSacAndUpgradeLogic(aiPlayer, sa);
            } else if (aiLogic.startsWith("SacAndRetFromGrave")) { // Recurring Nightmare, etc.
                return doSacAndReturnFromGraveLogic(aiPlayer, sa);
            } else if (aiLogic.equals("Necropotence")) {
                return SpecialCardAi.Necropotence.consider(aiPlayer, sa);
            } else if (aiLogic.equals("ReanimateAll")) {
                return SpecialCardAi.LivingDeath.consider(aiPlayer, sa);
            } else if (aiLogic.equals("TheScarabGod")) {
                return SpecialCardAi.TheScarabGod.consider(aiPlayer, sa);
            } else if (aiLogic.equals("SorinVengefulBloodlord")) {
                return SpecialCardAi.SorinVengefulBloodlord.consider(aiPlayer, sa);
            } else if (aiLogic.equals("Intuition")) {
                // This logic only plans the cards to fetch, the decision to play is made
                // separately in hiddenOriginCanPlayAI later.
                for (final Card c : SpecialCardAi.Intuition.considerMultiple(aiPlayer, sa)) {
                    AiCardMemory.rememberCard(aiPlayer, c, AiCardMemory.MemorySet.PLANNED_FETCHES);
                }
            } else if (aiLogic.equals("MazesEnd")) {
                return SpecialCardAi.MazesEnd.consider(aiPlayer, sa);
            } else if (aiLogic.equals("Pongify")) {
                if (sa.isTargetNumberValid()) {
                    // Pre-targeted in checkAiLogic
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                } else {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            } else if (aiLogic.equals("ReturnCastable")) {
                return !sa.getHostCard().getExiledCards().isEmpty()
                        && !ComputerUtilAbility.shouldWaitForUginLabyrinthReturn(aiPlayer, sa)
                        ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                        : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }
        if (sa.isHidden()) {
            return hiddenOriginCanPlayAI(aiPlayer, sa);
        }
        return knownOriginCanPlayAI(aiPlayer, sa);
    }

    /**
     * <p>
     * changeZonePlayDrawbackAI.
     * </p>
     *
     * @param sa a {@link SpellAbility} object.
     * @return a boolean.
     */
    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        if (sa.isHidden()) {
            return hiddenOriginPlayDrawbackAI(aiPlayer, sa);
        }
        return knownOriginPlayDrawbackAI(aiPlayer, sa);
    }

    /**
     * <p>
     * changeZoneTriggerAINoCost.
     * </p>
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param mandatory
     *            a boolean.
     *
     * @return a boolean.
     */
    @Override
    protected AiAbilityDecision doTriggerNoCost(Player aiPlayer, SpellAbility sa, boolean mandatory) {
        String aiLogic = sa.getParamOrDefault("AILogic", "");

        if (sa.isReplacementAbility() && "Command".equals(sa.getParam("Destination")) && "ReplacedCard".equals(sa.getParam("Defined"))) {
            // Process the commander replacement effect ("return to Command zone instead")
            return doReturnCommanderLogic(sa, aiPlayer);
        }

        if ("Always".equals(aiLogic)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        } else if ("IfNotBuffed".equals(aiLogic)) {
            if (ComputerUtilCard.isUselessCreature(aiPlayer, sa.getHostCard())) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            int delta = 0;
            for (Card enc : sa.getHostCard().getEnchantedBy()) {
                if (enc.getController().isOpponentOf(aiPlayer)) {
                    delta--;
                } else {
                    delta++;
                }
            }
            if (delta <= 0) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } else if ("SaviorOfOllenbock".equals(aiLogic)) {
            if (SpecialCardAi.SaviorOfOllenbock.consider(aiPlayer, sa)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (sa.isHidden() && "Library".equals(sa.getParam("Destination")) && sa.hasParam("ChangeType")
                && GoblinPlan.fetch(aiPlayer, sa, aiPlayer.getCardsIn(ZoneType.Library)) != null) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay); // Boggart Harbinger for Conspicuous Snoop
        }
        if (sa.isHidden()) {
            return hiddenTriggerAI(aiPlayer, sa, mandatory);
        }
        return knownOriginTriggerAI(aiPlayer, sa, mandatory);
    }

    // *************************************************************************************
    // ************ Hidden Origin (Library/Hand/Sideboard/Non-targetd other)
    // ***************
    // ******* Hidden origin cards are chosen on the resolution of the spell
    // ***************
    // ******* It is possible for these to have Destination of Battlefield
    // *****************
    // ****** Example: Cavern Harpy where you don't choose the card until
    // resolution *******
    // *************************************************************************************

    /**
     * <p>
     * changeHiddenOriginCanPlayAI.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a boolean.
     */
    private static AiAbilityDecision hiddenOriginCanPlayAI(final Player ai, final SpellAbility sa) {
        // Fetching should occur fairly often as it helps cast more spells, and have access to more mana
        final Card source = sa.getHostCard();
        final String sourceName = ComputerUtilAbility.getAbilitySourceName(sa);
        final String aiLogic = sa.getParamOrDefault("AILogic", "");
        List<ZoneType> origin = null;
        boolean activateForCost = ComputerUtil.activateForCost(sa, ai);

        if (sa.hasParam("Origin")) {
            origin = ZoneType.listValueOf(sa.getParam("Origin"));
        }
        final String destination = sa.getParam("Destination");

        if (sa.isNinjutsu()) {
            if (!source.ignoreLegendRule() && ai.isCardInPlay(source.getName())) {
                return new AiAbilityDecision(0, AiPlayDecision.WouldDestroyLegend);
            }
            if (ai.getGame().getPhaseHandler().getPhase().isAfter(PhaseType.COMBAT_DAMAGE)) {
                return new AiAbilityDecision(0, AiPlayDecision.WaitForCombat);
            }

            if (ai.getGame().getCombat() == null) {
                return new AiAbilityDecision(0, AiPlayDecision.WaitForCombat);
            }
            List<Card> attackers = ai.getGame().getCombat().getUnblockedAttackers();
            boolean lowerCMC = false;
            for (Card attacker : attackers) {
                if (attacker.getCMC() < source.getCMC()) {
                    lowerCMC = true;
                    break;
                }
            }
            if (!lowerCMC) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        Iterable<Player> pDefined;
        final TargetRestrictions tgt = sa.getTargetRestrictions();
        if (tgt != null && tgt.canTgtPlayer()) {
            sa.resetTargets();
            final Player opponent = AiAttackController.choosePreferredDefenderPlayer(ai);
            boolean isCurse = sa.isCurse();
            if (isCurse && sa.canTarget(opponent)) {
                sa.getTargets().add(opponent);
            } else if (!isCurse && sa.canTarget(ai)) {
                sa.getTargets().add(ai);
            }
            if (!sa.isTargetNumberValid()) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            pDefined = sa.getTargets().getTargetPlayers();
        } else if (sa.hasParam("DefinedPlayer")) {
            pDefined = AbilityUtils.getDefinedPlayers(source, sa.getParam("DefinedPlayer"), sa);
        } else {
            pDefined = AbilityUtils.getDefinedPlayers(source, sa.getParam("Defined"), sa);
        }

        String type = sa.getParam("ChangeType");
        if (type != null && type.contains("X")) {
            ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
        }

        for (final Player p : pDefined) {
            CardCollectionView list = p.getCardsIn(origin);

            // remove cards that won't be seen if library can't be searched
            if (origin.contains(ZoneType.Library)) {
                CardCollectionView searchable = ai.getSearchableLibrary(sa, p);
                list = CardLists.filter(list, c -> !c.isInZone(ZoneType.Library) || (searchable != null && searchable.contains(c)));
            }

            if (type != null && p == ai) {
                // AI only "knows" about his information
                list = CardLists.getValidCards(list, type, source.getController(), source, sa);
                list = CardLists.filter(list, c -> {
                    if (c.getType().isLegendary()) {
                        return !ai.isCardInPlay(c.getName());
                    }
                    return true;
                });
            }
            // TODO: prevent ai searching its own library when Ob Nixilis, Unshackled is in play
            else if (origin != null && origin.size() == 1 && origin.get(0).isKnown()) {
                // FIXME: make this properly interact with several origin zones
                list = CardLists.getValidCards(list, type, source.getController(), source, sa);
            }

            if (!activateForCost &&
                    (p == ai || !canIgnoreEmptyDefinedPlayers(ai, sa, origin, destination, pDefined)) &&
                    (list.isEmpty() || ("Battlefield".equals(destination) && Iterables.any(list, card -> ComputerUtil.isETBprevented(card))))) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }

            if ("Atarka's Command".equals(sourceName)
                    && (list.size() < 2 || ai.getLandsPlayedThisTurn() < 1)) {
                // be strict on playing lands off charms
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }

            String num = sa.getParamOrDefault("ChangeNum", "1");
            if (num.contains("X")) {
                if (sa.getSVar("X").equals("Count$xPaid")) {
                    int xPay = ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
                    if (xPay == 0) {
                        return new AiAbilityDecision(0, AiPlayDecision.CantAffordX);
                    }
                    xPay = Math.min(xPay, list.size());
                    sa.setXManaCostPaid(xPay);
                } else {
                    int xValue = AbilityUtils.calculateAmount(source, "X", sa);
                    if (xValue == 0) {
                        // nothing will change zone
                        return new AiAbilityDecision(0, AiPlayDecision.CantAffordX);
                    }
                }
            }

            if (sourceName.equals("Temur Sabertooth")) {
                // activated bounce + pump
                boolean pumpDecision = ComputerUtilCard.shouldPumpCard(ai, sa.getSubAbility(), source, 0, 0, Arrays.asList("Indestructible"));
                AiAbilityDecision saveDecision = ComputerUtilCard.canPumpAgainstRemoval(ai, sa.getSubAbility());
                if (pumpDecision || saveDecision.willingToPlay()) {
                    for (Card c : list) {
                        if (ComputerUtilCard.evaluateCreature(c) < ComputerUtilCard.evaluateCreature(source)) {
                            return new AiAbilityDecision(100, AiPlayDecision.ResponseToStackResolve);
                        }
                    }
                }
                if (canBouncePermanent(ai, sa, list) != null) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (ComputerUtil.playImmediately(ai, sa)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        // don't use fetching to top of library/graveyard before main2
        // (a tutor that only reveals the cards and hands them on with a follow-up, Gifts Ungiven, is a tutor to hand)
        final boolean revealsForPile = sa.hasParam("RememberChanged") && sa.getSubAbility() != null;
        if (ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)
                && !sa.hasParam("ActivationPhases") && !revealsForPile) {
            if (!destination.equals("Battlefield") && !destination.equals("Hand")) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            // Only tutor something in main1 if hand is almost empty
            if (ai.getCardsIn(ZoneType.Hand).size() > 1 && destination.equals("Hand")
                    && !aiLogic.equals("AnyMainPhase")) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (ComputerUtil.waitForBlocking(sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.WaitForCombat);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    private static boolean canIgnoreEmptyDefinedPlayers(final Player ai, final SpellAbility sa,
            final List<ZoneType> origin, final String destination, final Iterable<Player> pDefined) {
        return !sa.usesTargeting() && !sa.isCurse() && Iterables.contains(pDefined, ai)
                && ("Hand".equals(destination) || "Battlefield".equals(destination))
                && origin != null && origin.size() == 1
                && (origin.get(0) == ZoneType.Library || origin.get(0) == ZoneType.Graveyard);
    }

    /**
     * <p>
     * changeHiddenOriginPlayDrawbackAI.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a boolean.
     */
    private static AiAbilityDecision hiddenOriginPlayDrawbackAI(final Player aiPlayer, final SpellAbility sa) {
        // if putting cards from hand to library and parent is drawing cards
        // make sure this will actually do something:
        final TargetRestrictions tgt = sa.getTargetRestrictions();
        if (tgt != null && tgt.canTgtPlayer() && !sa.getTargets().isTargetingAnyPlayer()) { // a player already chosen (the naming spells) stays
            final Player opp = AiAttackController.choosePreferredDefenderPlayer(aiPlayer);
            boolean isCurse = sa.isCurse();
            if (isCurse && sa.canTarget(opp)) {
                sa.getTargets().add(opp);
            } else if (!isCurse && sa.canTarget(aiPlayer)) {
                sa.getTargets().add(aiPlayer);
            } else if ("Targeted".equals(sa.getParam("Chooser")) && sa.canTarget(opp)) {
                sa.getTargets().add(opp); // the targeted opponent only chooses (Gifts Ungiven's piles): the cards are still the AI's
            } else {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * <p>
     * changeHiddenTriggerAI.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param mandatory
     *            a boolean.
     * @return a boolean.
     */
    private static AiAbilityDecision hiddenTriggerAI(final Player ai, final SpellAbility sa, final boolean mandatory) {
        List<ZoneType> origin = new ArrayList<>();
        if (sa.hasParam("Origin")) {
            origin = ZoneType.listValueOf(sa.getParam("Origin"));
        }

        // this works for hidden because the mana is paid first.
        final String type = sa.getParam("ChangeType");
        final boolean uginLabyrinthImprint = "UginLabyrinthImprint".equals(sa.getParam("AILogic"));
        if (!mandatory && type != null && type.contains("X")) {
            ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
        }

        Iterable<Player> pDefined;
        final TargetRestrictions tgt = sa.getTargetRestrictions();
        if (tgt != null && tgt.canTgtPlayer()) {
            final Player opp = AiAttackController.choosePreferredDefenderPlayer(ai);
            if (sa.isCurse()) {
                if (sa.canTarget(opp)) {
                    sa.getTargets().add(opp);
                } else if (mandatory && sa.canTarget(ai)) {
                    sa.getTargets().add(ai);
                }
            } else {
                if (sa.canTarget(ai)) {
                    sa.getTargets().add(ai);
                } else if (mandatory && sa.canTarget(opp)) {
                    sa.getTargets().add(opp);
                }
            }

            pDefined = sa.getTargets().getTargetPlayers();

            if (Iterables.isEmpty(pDefined)) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }

            if (mandatory) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        } else {
            if (mandatory) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            pDefined = AbilityUtils.getDefinedPlayers(sa.getHostCard(), sa.getParam("Defined"), sa);
        }

        for (final Player p : pDefined) {
            CardCollectionView list = p.getCardsIn(origin);

            // Computer should "know" his deck
            if (p == ai) {
                list = AbilityUtils.filterListByType(list, sa.getParam("ChangeType"), sa);
                if (uginLabyrinthImprint) {
                    list = CardLists.filter(list, card -> !ComputerUtilAbility.canCastCardNow(ai, card));
                }
            }

            if (list.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.MissingNeededCards);
            }
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    // *********** Utility functions for Hidden ********************
    /**
     * <p>
     * basicManaFixing.
     * </p>
     * @param ai
     *
     * @param list
     *            a List<Card> object.
     * @return a {@link forge.game.card.Card} object.
     */
    private static Card basicManaFixing(final Player ai, List<Card> list) { // Search for a Basic Land
        // with a Domain card around, the lands that add basic land types and make the colours the hand needs come first (#13125)
        list = DomainLands.bestFetch(ai, list);
        final CardCollectionView combined = CardCollection.combine(ai.getCardsIn(ZoneType.Battlefield), ai.getCardsIn(ZoneType.Hand));
        final List<String> basics = new ArrayList<>();

        // what types can I go get?
        for (final String name : MagicColor.Constant.BASIC_LANDS) {
            if (!CardLists.getType(list, name).isEmpty()) {
                basics.add(name);
            }
        }

        // check if any SA we wanted to pay for had missing shards
        Set<ManaCostBeingPaid> unpaid = AiCardMemory.getMemorySet(ai, AiCardMemory.MemorySetMana.UNPAID_COSTS);
        Map<String, Integer> basicTypes = Maps.newHashMap();
        if (unpaid != null) {
            for (ManaCostBeingPaid cost : unpaid) {
                for (ManaCostShard shard : cost.getUnpaidShards()) {
                    for (MagicColor.Color col : shard.getColor()) {
                        if (col == MagicColor.Color.COLORLESS) {
                            continue;
                        }
                        basicTypes.merge(col.getBasicLandType(), 1, Integer::sum);
                    }
                }
            }
        }

        // Which basic land is least available from hand and play, that I still
        // have in my deck
        int minSize = Integer.MAX_VALUE;
        String minType = null;

        for (String b : basics) {
            // average between well rounded mana base and shards that were missing
            int num = CardLists.getType(combined, b).size();
            if (!basicTypes.isEmpty()) {
                num /= basicTypes.getOrDefault(b, 0) + 1;
            }
            if (num < minSize) {
                minType = b;
                minSize = num;
            }
        }

        if (minType != null) {
            list = CardLists.getType(list, minType);
        }

        // pick dual lands if available
        if (list.stream().anyMatch(CardPredicates.NONBASIC_LANDS)) {
            list = CardLists.filter(list, CardPredicates.NONBASIC_LANDS);
        }

        return list.get(0);
    }

    /**
     * <p>
     * areAllBasics.
     * </p>
     *
     * @param types
     *            a {@link java.lang.String} object.
     * @return a boolean.
     */
    private static boolean areAllBasics(final String types) {
        for (String ct : types.split(",")) {
            if (!MagicColor.Constant.BASIC_LANDS.contains(ct)) {
                return false;
            }
        }
        return true;
    }

    /** The best card of the list that the AI can cast with the mana of its next turn, a land when it has none in hand. */
    private static Card nearTermPileCard(final Player ai, final CardCollection list) {
        int mana = ComputerUtilMana.getAvailableManaEstimate(ai, false);
        final boolean landInHand = ai.getCardsIn(ZoneType.Hand).anyMatch(CardPredicates.LANDS);
        if (landInHand) {
            mana++;
        }
        final int nearTermMana = mana + 1;
        final CardCollection cheap = CardLists.filter(list, c -> c.getCMC() <= nearTermMana && (!c.isLand() || !landInHand));
        return cheap.isEmpty() ? null : ComputerUtilCard.getBestAI(cheap);
    }

    /**
     * Some logic for picking a creature card from a list.
     * @param list
     * @return Card
     */
    private static Card chooseCreature(final Player ai, CardCollection list) {
        if (ComputerUtil.aiLifeInDanger(ai, false, 0)) {
            // need something AI can cast now
            ComputerUtilCard.sortByEvaluateCreature(list);
            for (Card c : list) {
                if (ComputerUtilMana.hasEnoughManaSourcesToCast(c.getFirstSpellAbility(), ai))
                   return c;
            }
            return null;
        }

        {
            // a creature the AI can cast with its next land is worth more than a bigger one it cannot (Eladamri's Call
            // with four lands in play fetches the 4-drop, not Avacyn); with mana for everything the best one still wins
            int manaSources = ComputerUtilMana.getAvailableManaEstimate(ai, false);
            if (CardLists.count(ai.getCardsIn(ZoneType.Hand), CardPredicates.LANDS_PRODUCING_MANA) > 0) {
                manaSources++;
            }
            final int nearTermMana = manaSources + 1;
            CardCollection nearTerm = CardLists.filter(list, c -> c.getCMC() <= nearTermMana);
            if (!nearTerm.isEmpty()) {
                return ComputerUtilCard.getBestCreatureAI(nearTerm);
            }
        }

        // not urgent, get the largest creature possible
        // TODO checkETBEffects
        return ComputerUtilCard.getBestCreatureAI(list);
    }

    // *************************************************************************************
    // **************** Known Origin (Battlefield/Graveyard/Exile) *************************
    // ******* Known origin cards are chosen during casting of the spell (target) **********
    // *************************************************************************************

    /**
     * <p>
     * changeKnownOriginCanPlayAI.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a boolean.
     */
    /** The target comes back with -1/-1 counters that take all its toughness (Persist on a 1/1). */
    private static boolean diesToItsOwnMinusCounters(final SpellAbility sa) {
        if (!"M1M1".equals(sa.getParam("WithCountersType"))) {
            return false;
        }
        final int amount = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("WithCountersAmount", "1"), sa);
        for (final Card c : sa.getTargets().getTargetCards()) {
            if (c.getNetToughness() - amount <= 0 && !c.hasKeyword(Keyword.PERSIST) && !c.hasKeyword(Keyword.UNDYING)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A spell that returns a creature card with -1/-1 counters (Persist) when every creature card it could return dies to
     * them: there is nothing worth the spell, however the rollouts like the enter-the-battlefield trigger (#4122).
     */
    public static boolean onlyReturnsCreaturesThatDie(final Player ai, final SpellAbility sa) {
        if (sa == null || sa.getApi() != ApiType.ChangeZone || !"M1M1".equals(sa.getParam("WithCountersType"))
                || !"Battlefield".equals(sa.getParam("Destination")) || !sa.usesTargeting()) {
            return false;
        }
        final int amount = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("WithCountersAmount", "1"), sa);
        boolean any = false;
        for (final Card c : ai.getGame().getCardsIn(ZoneType.Graveyard)) {
            if (!sa.canTarget(c)) {
                continue;
            }
            any = true;
            if (c.getNetToughness() - amount > 0 || c.hasKeyword(Keyword.PERSIST) || c.hasKeyword(Keyword.UNDYING)) {
                return false;
            }
        }
        return any;
    }

    /** A creature that could block one of the attackers being declared at its defender, exiled until the end step. */
    private static boolean takesABlockerOutOfTheWay(final Player ai, final Card c, final PredictedAttack prediction) {
        if (prediction != null) {
            // as below, only the creatures of the player that is attacked block (and a teammate under shared team turns)
            return c.isCreature() && c.getController().sharesTeamWith(prediction.defendingPlayer())
                    && prediction.attackers().stream().anyMatch(attacker -> CombatUtil.canBlock(attacker, c));
        }
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final Combat combat = ph.getCombat();
        if (!c.isCreature() || combat == null || !ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS, ai)) {
            return false;
        }
        for (final Card attacker : combat.getAttackers()) {
            // in multiplayer only the creatures of the player that is attacked block (planeswalker and battle defenders
            // are found through their controller), and under shared team turns (Two-Headed Giant, CR 805.10d) the teammates
            final GameEntity defender = combat.getDefenderByAttacker(attacker);
            final Player defendingPlayer = combat.getDefenderPlayerByAttacker(attacker);
            if (defender != null && c.getController().sharesTeamWith(defendingPlayer) && CombatUtil.canBlock(attacker, c)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether every spell this returns to hand is the card of an opponent who can cast it again right away: the card goes back
     * to its owner's hand, whoever cast it, and from there is paid with the mana (colors and cost changes included) that is
     * still untapped now. Reprieve on a Noble Hierarch with plenty of Forests open only costs the player a little mana; against
     * Counterspell with two Forests it counters.
     */
    private static boolean targetsSpellItsOwnerCanRecast(final SpellAbility sa) {
        final Player ai = sa.getActivatingPlayer();
        final List<SpellAbility> spells = new ArrayList<>();
        for (final SpellAbility spell : sa.getTargets().getTargetSpells()) {
            spells.add(spell);
        }
        for (final Card card : sa.getTargets().getTargetCards()) {
            final SpellAbility spell = ai.getGame().getStack().getSpellMatchingHost(card);
            if (spell != null) {
                spells.add(spell);
            }
        }
        if (spells.isEmpty()) {
            return false;
        }
        for (final SpellAbility spell : spells) {
            final Card card = spell.getHostCard();
            if (card == null || spell.isCopied()) {
                return false; // a copy is gone for good when it is returned
            }
            final Player owner = card.getOwner(); // not necessarily the one who cast it (cast from exile with Gonti)
            if (!owner.isOpponentOf(ai) || !canCastAgain(card, owner)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the owner could cast the card once it is back in hand. Judged on a copy placed there, as GameActionUtil does for
     * an alternate host: the owner controls it, and what applies to cards in that hand applies to it (Omniscience). The spell on
     * the stack is left as it is.
     */
    private static boolean canCastAgain(final Card card, final Player owner) {
        final Game game = owner.getGame();
        game.getTracker().freeze(); // this check should not update the view
        try {
            final Card returned = CardCopyService.getLKICopy(card);
            returned.setController(owner, 0);
            returned.setLastKnownZone(owner.getZone(ZoneType.Hand));
            // "can't cast spells from anywhere other than their hands" must not see where it was cast from this time
            returned.setCastFrom(owner.getZone(ZoneType.Hand));
            returned.setCastSA(null);
            returned.clearStaticChangedCardKeywords(false);
            game.getAction().checkStaticAbilities(false, Sets.newHashSet(returned), new CardCollection(returned));
            return hasCastableSpell(returned, owner);
        } finally {
            game.getAction().checkStaticAbilities(false);
            game.getTracker().clearDelayed();
            game.getTracker().unfreeze();
        }
    }

    /**
     * Whether any way of casting the card in hand is available: its spells, their alternative costs (Force of Will by exiling a
     * blue card) and permissions to cast them. Card#getAllPossibleAbilities does not fit here, as the timing to check is the one
     * after the card has come back.
     */
    private static boolean hasCastableSpell(final Card card, final Player caster) {
        for (final SpellAbility spell : card.getSpellAbilities()) {
            final ZoneType zone = spell.getRestrictions().getZone();
            if (!spell.isSpell() || (zone != null && zone != ZoneType.Hand)) {
                continue;
            }
            spell.setActivatingPlayer(caster);
            spell.resetTargets(); // those of the spell on the stack say nothing about what casting it again costs
            final List<SpellAbility> options = Lists.newArrayList(spell);
            // this also checks the conditions of the alternative cost (the Swamp of Snuff Out)
            options.addAll(GameActionUtil.getAlternativeCosts(spell, caster, false));
            for (final SpellAbility option : options) {
                for (final SpellAbility recast : withAdditionalCostChoices(option)) {
                    recast.setActivatingPlayer(caster);
                    if (recast.isSpell() && canCastWith(recast, card, caster)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * One ability per choice of an "as an additional cost, X or Y" spell, otherwise the ability itself.
     * GameActionUtil#getAdditionalCostSpell drops every choice here, because the card is not in a zone it can be cast from.
     */
    private static List<SpellAbility> withAdditionalCostChoices(final SpellAbility sa) {
        final List<SpellAbility> choices = new ArrayList<>();
        for (final KeywordInterface inst : sa.getHostCard().getKeywords()) {
            final String keyword = inst.getOriginal();
            if (keyword.startsWith("AlternateAdditionalCost")) {
                for (final String cost : keyword.split(":", 2)[1].split(":")) {
                    final SpellAbility copy = sa.copy();
                    copy.getPayCosts().add(new Cost(cost, false));
                    choices.add(copy);
                }
            }
        }
        return choices.isEmpty() ? List.of(sa) : choices;
    }

    /**
     * The whole of casting the returned card with this ability: its timing (once the stack is empty again, which is when it
     * comes back), who may activate it, its own restrictions, effects that prohibit casting it (Abeyance, Rule of Law), and the
     * full cost (the sacrifice of Culling the Weak, not just its mana).
     */
    private static boolean canCastWith(final SpellAbility recast, final Card card, final Player caster) {
        final PhaseHandler ph = caster.getGame().getPhaseHandler();
        final boolean sorceryTiming = ph.isPlayerTurn(caster) && ph.getPhase().isMain();
        if (!sorceryTiming && !recast.withFlash(card, caster)) {
            return false;
        }
        // a spell without a mana cost cannot be cast for it (Ancestral Vision)
        final Cost cost = recast.getPayCosts();
        if (cost.hasManaCost() && cost.getCostMana().getMana().isNoCost()) {
            return false;
        }
        return recast.getRestrictions().checkActivatorRestrictions(card, recast)
                && recast.getRestrictions().checkTimingRestrictions(card, recast)
                && recast.getRestrictions().checkOtherRestrictions(card, recast, caster)
                && isAllowedOnceReturned(recast, card, caster, sorceryTiming)
                && ComputerUtilCost.canPayCost(recast, caster, false);
    }

    /**
     * SpellAbility#checkRestrictions, except for "only any time they could cast a sorcery" (Teferi): that is judged with the
     * stack as it is now, never empty here, so at sorcery timing it does not stand in the way of casting the card again.
     */
    private static boolean isAllowedOnceReturned(final SpellAbility recast, final Card card, final Player caster,
            final boolean sorceryTiming) {
        if (recast.checkRestrictions(card, caster)) {
            return true;
        }
        if (!sorceryTiming) {
            return false;
        }
        final CardCollection sources = new CardCollection(caster.getGame().getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES));
        sources.add(card);
        for (final Card source : sources) {
            for (final StaticAbility st : source.getStaticAbilities()) {
                if (!st.hasParam("OnlySorcerySpeed") && st.checkConditions(StaticAbilityMode.CantBeCast)
                        && StaticAbilityCantBeCast.applyCantBeCastAbility(st, recast, card, caster)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static AiAbilityDecision knownOriginCanPlayAI(final Player ai, final SpellAbility sa) {
        // Retrieve either this card, or target Cards in Graveyard

        final List<ZoneType> origin = Lists.newArrayList();
        if (sa.hasParam("Origin")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("Origin")));
        } else if (sa.hasParam("TgtZone")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("TgtZone")));
        }

        final ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));

        if (sa.usesTargeting()) {
            if (!isPreferredTarget(ai, sa, false, false)) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            if (origin.contains(ZoneType.Stack) && destination == ZoneType.Hand && targetsSpellItsOwnerCanRecast(sa)) {
                // Reprieve on a Noble Hierarch with plenty of lands open only costs the player a little mana (#13103)
                sa.resetTargets();
                return new AiAbilityDecision(0, AiPlayDecision.WouldBeRecast);
            }
            if (ComputerUtilAbility.hasUnpromisedGiftReturn(sa)) {
                for (final Card target : sa.getTargets().getTargetCards()) {
                    if (target.getOwner() != null && target.getOwner().isOpponentOf(ai)) {
                        // Do not spend mana on the mode that gives the opponent's creature back larger.
                        sa.resetTargets();
                        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                    }
                }
            }
            if (destination == ZoneType.Battlefield && diesToItsOwnMinusCounters(sa)) {
                // Persist on a 1/1: it comes back with a -1/-1 counter and is gone again (#4122)
                sa.resetTargets();
                return new AiAbilityDecision(0, AiPlayDecision.WouldBecomeZeroToughnessCreature);
            }
        } else {
            // non-targeted retrieval
            final List<Card> retrieval = sa.knownDetermineDefined(sa.getParam("Defined"));

            if (retrieval == null || retrieval.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }

            // return this card from graveyard: cards like Hammer of Bogardan
            // in general this is cool, but we should add some type of restrictions

            // return this card from battlefield: cards like Blinking Spirit
            // in general this should only be used to protect from Imminent Harm
            // (dying or losing control of)
            if (origin.contains(ZoneType.Battlefield)) {
                if (ai.getGame().getStack().isEmpty()) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }

                final AbilitySub abSub = sa.getSubAbility();
                ApiType subApi = null;
                if (abSub != null) {
                    subApi = abSub.getApi();
                }

                // only use blink or bounce effects
                if (!(destination.equals(ZoneType.Exile)
                        && (subApi == ApiType.DelayedTrigger || subApi == ApiType.ChangeZone || "DelayedBlink".equals(sa.getParam("AILogic"))))
                        && !destination.equals(ZoneType.Hand)) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }

                final List<GameObject> objects = ComputerUtil.predictThreatenedObjects(ai, sa);
                boolean contains = false;
                for (final Card c : retrieval) {
                    if (objects.contains(c)) {
                        contains = true;
                        break;
                    }
                }
                if (!contains) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            }

            if (destination == ZoneType.Battlefield) {
                if (ComputerUtil.isETBprevented(retrieval.get(0))) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }

                for (final Card c : retrieval) {
                    if (ComputerUtilCard.wouldDieToStaticPT(c)) {
                        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                    }
                }
                // predict Legendary cards already present
                boolean nothingWillReturn = true;
                for (final Card c : retrieval) {
                    final boolean isCraftSa = sa.isCraft() && sa.getHostCard().equals(c);
                    if (isCraftSa || (!(!c.ignoreLegendRule() && ai.isCardInPlay(c.getName())))) {
                        nothingWillReturn = false;
                        break;
                    }
                }
                if (nothingWillReturn) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            }
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /*
     * (non-Javadoc)
     *
     * @see
     * forge.ai.SpellAbilityAi#checkPhaseRestrictions(forge.game.player.Player,
     * forge.game.spellability.SpellAbility, forge.game.phase.PhaseHandler)
     */
    @Override
    protected boolean checkPhaseRestrictions(Player ai, SpellAbility sa, PhaseHandler ph) {
        String aiLogic = sa.getParamOrDefault("AILogic", "");

        if (aiLogic.equals("SurvivalOfTheFittest")) {
            return ph.isPlayerNextTurn(ai) && ph.is(PhaseType.END_OF_TURN);
        } else if (aiLogic.equals("Main1") && ph.is(PhaseType.MAIN1, ai)) {
            return true;
        } else if (aiLogic.equals("BeforeCombat")) {
            return !ai.getGame().getPhaseHandler().getPhase().isAfter(PhaseType.COMBAT_BEGIN);
        }

        if (sa.isHidden()) {
            return true;
        }

        final List<ZoneType> origin = Lists.newArrayList();
        if (sa.hasParam("Origin")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("Origin")));
        } else if (sa.hasParam("TgtZone")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("TgtZone")));
        }

        final ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));

        // don't return something to your hand if your hand is full of good stuff
        if (destination.equals(ZoneType.Hand) && origin.contains(ZoneType.Graveyard)) {
            final int handSize = ai.getCardsIn(ZoneType.Hand).size();
            if (ph.getPhase().isBefore(PhaseType.MAIN1)) {
                return false;
            }
            if (ph.getPhase().isBefore(PhaseType.MAIN2) && handSize > 1) {
                return false;
            }
            if (ph.isPlayerTurn(ai) && handSize >= ai.getMaxHandSize()) {
                return false;
            }
        }

        //don't unearth after attacking is possible
        if (sa.isKeyword(Keyword.UNEARTH) && ph.getPhase().isAfter(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return false;
        }

        if (destination.equals(ZoneType.Library) && origin.contains(ZoneType.Graveyard)) {
            if (ph.getPhase().isBefore(PhaseType.MAIN2)) {
                return false;
            }
            if (ComputerUtil.waitForBlocking(sa)) {
                return false;
            }
        }

        return super.checkPhaseRestrictions(ai, sa, ph);
    }

    /**
     * <p>
     * changeKnownOriginPlayDrawbackAI.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @return a boolean.
     */
    private static AiAbilityDecision knownOriginPlayDrawbackAI(final Player aiPlayer, final SpellAbility sa) {
        if ("MimicVat".equals(sa.getParam("AILogic"))) {
            if (SpecialCardAi.MimicVat.considerExile(aiPlayer, sa)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (!sa.usesTargeting()) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        if (!isPreferredTarget(aiPlayer, sa, false, true)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        // if we are here, we have a target
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    private static boolean hasEnabledEtbTrigger(final Player ai, final Card card) {
        if (!card.hasETBTrigger(false)) {
            return false;
        }
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(card);
        runParams.put(AbilityKey.Destination, ZoneType.Battlefield.name());
        for (final Trigger trigger : card.getTriggers()) {
            if (trigger.getMode() != TriggerType.ChangesZone
                    || !ZoneType.Battlefield.toString().equals(trigger.getParam("Destination"))) {
                continue;
            }
            if (!StaticAbilityDisableTriggers.disabled(ai.getGame(), trigger, runParams)) {
                return true;
            }
        }
        return false;
    }

    /**
     * <p>
     * changeKnownPreferredTarget.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param mandatory
     *            a boolean.
     * @return a boolean.
     */
    private static boolean isPreferredTarget(final Player ai, final SpellAbility sa, final boolean mandatory, boolean immediately) {
        return isPreferredTarget(ai, sa, mandatory, immediately, null);
    }

    /** An attack that is only being considered: these creatures attacking this player, or its planeswalkers and battles. */
    private record PredictedAttack(CardCollectionView attackers, Player defendingPlayer) {
    }

    /**
     * What the AI would target with an attack trigger if these creatures attacked, chosen by the same code that chooses when the
     * trigger is put on the stack, including its preference for its own permanents or a non-creature. Works on a copy of the
     * ability. Empty when the choice cannot be known beforehand.
     */
    public static CardCollection predictAttackTriggerTargets(final Player ai, final SpellAbility sa,
            final CardCollectionView attackers, final Player defendingPlayer) {
        // these are targeted by other code, or by someone else
        if (sa.isHidden() || sa.hasParam("AILogic") || sa.hasParam("TargetingPlayer") || sa.hasParam("TargetsAtRandom")
                || "X".equals(sa.getTargetRestrictions().getMinTargets())) {
            return new CardCollection();
        }
        final SpellAbility copy = sa.copy(ai);
        copy.setTrigger(sa.getRootAbility().getTrigger());
        if (!isPreferredTarget(ai, copy, false, true, new PredictedAttack(attackers, defendingPlayer))) {
            return new CardCollection();
        }
        return new CardCollection(copy.getTargets().getTargetCards());
    }

    /** @param prediction null for a real choice; otherwise only a prediction, which must leave no trace in the AI's memory */
    private static boolean isPreferredTarget(final Player ai, final SpellAbility sa, final boolean mandatory, boolean immediately,
            final PredictedAttack prediction) {
        final Card source = sa.getHostCard();
        final List<ZoneType> origin = Lists.newArrayList();
        if (sa.hasParam("Origin")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("Origin")));
        } else if (sa.hasParam("TgtZone")) {
            origin.addAll(ZoneType.listValueOf(sa.getParam("TgtZone")));
        }

        if (origin.contains(ZoneType.Stack) && doExileSpellLogic(ai, sa, mandatory)) {
            return true;
        }

        final ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));
        final Game game = ai.getGame();

        final AbilitySub abSub = sa.getSubAbility();
        ApiType subApi = null;
        String subAffected = "";
        if (abSub != null) {
            subApi = abSub.getApi();
            if (abSub.hasParam("Defined")) {
                subAffected = abSub.getParam("Defined");
            }
        }

        sa.resetTargets();
        // X controls the minimum targets
        if ("X".equals(sa.getTargetRestrictions().getMinTargets()) && sa.getSVar("X").equals("Count$xPaid")) {
            ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
        }
        CardCollection list = CardLists.getTargetableCards(game.getCardsIn(origin), sa);
        targetSpellsOnStack(list, sa);

        list = ComputerUtil.filterAITgts(sa, ai, list, true);

        if (source.isInZone(ZoneType.Hand)) {
            list = CardLists.filter(list, CardPredicates.nameNotEquals(source.getName())); // Don't get the same card back.
        }
        if (sa.isSpell()) {
            list.remove(source); // spells can't target their own source, because it's actually in the stack zone
        }

        if (sa.hasParam("AttachedTo")) {
            list = CardLists.filter(list, c -> {
                for (Card card : game.getCardsIn(ZoneType.Battlefield)) {
                    if (card.isValid(sa.getParam("AttachedTo"), ai, c, sa)) {
                        return true;
                    }
                }
                return false;
            });
        }
        if (sa.hasParam("AttachAfter")) {
            list = CardLists.filter(list, c -> {
                for (Card card : game.getCardsIn(ZoneType.Battlefield)) {
                    if (card.isValid(sa.getParam("AttachAfter"), ai, c, sa)) {
                        return true;
                    }
                }
                return false;
            });
        }

        if (list.size() < sa.getMinTargets()) {
            return false;
        }

        immediately = immediately || ComputerUtil.playImmediately(ai, sa);

        if (list.isEmpty() && immediately && sa.getMaxTargets() == 0) {
            return true;
        }

        // Narrow down the list:
        if (origin.contains(ZoneType.Battlefield)) {
            if ("Polymorph".equals(sa.getParam("AILogic"))) {
                list = CardLists.getTargetableCards(ai.getCardsIn(ZoneType.Battlefield), sa);
                if (list.isEmpty()) {
                    return false;
                }
                Card worst = ComputerUtilCard.getWorstAI(list);
                if (worst.isCreature() && ComputerUtilCard.evaluateCreature(worst) >= 200) {
                    return false;
                }
                if (!worst.isCreature() && worst.getCMC() > 1) {
                    return false;
                }
                sa.getTargets().add(worst);
                return true;
            }

            // "exile any number of creatures, return them later" (Morningtide's Light): an opposing token never comes
            // back, so for the tokens this is mass removal, good at any time
            if (destination == ZoneType.Exile && subApi == ApiType.DelayedTrigger && sa.getMaxTargets() > 1
                    && !sa.hasParam("AITgtOwnCards") && (mandatory || game.getStack().isEmpty())
                    && targetOpposingTokens(ai, sa, list, mandatory)) {
                return true;
            }

            // Combat bouncing
            if (sa.getMinTargets() <= 1) {
                if (game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
                    Combat currCombat = game.getCombat();
                    CardCollection attackers = currCombat.getAttackers();
                    ComputerUtilCard.sortByEvaluateCreature(attackers);
                    for (Card attacker : attackers) {
                        CardCollection blockers = currCombat.getBlockers(attacker);
                        // Save my attacker by bouncing a blocker
                        if (attacker.getController().equals(ai) && attacker.getShieldCount() == 0
                                && ComputerUtilCombat.attackerWouldBeDestroyed(ai, attacker, currCombat)
                                && !currCombat.getBlockers(attacker).isEmpty()) {
                            ComputerUtilCard.sortByEvaluateCreature(blockers);
                            Combat combat = new Combat(ai);
                            combat.addAttacker(attacker, ai.getWeakestOpponent());
                            for (Card blocker : blockers) {
                                combat.addBlocker(attacker, blocker);
                            }
                            for (Card blocker : blockers) {
                                combat.removeFromCombat(blocker);
                                if (!ComputerUtilCombat.attackerWouldBeDestroyed(ai, attacker, combat) && sa.canTarget(blocker)) {
                                    sa.getTargets().add(blocker);
                                    return true;
                                } else {
                                    combat.addBlocker(attacker, blocker);
                                }
                            }
                        }
                        // Save my blocker by bouncing the attacker (cannot handle blocking multiple attackers)
                        if (attacker.getController().isOpponentOf(ai) && !blockers.isEmpty()) {
                            for (Card blocker : blockers) {
                                if (ComputerUtilCombat.blockerWouldBeDestroyed(ai, blocker, currCombat) && sa.canTarget(attacker)) {
                                    sa.getTargets().add(attacker);
                                    return true;
                                }
                            }
                        }
                    }
                }
            }

            // if it's blink or bounce, try to save my about to die stuff
            final boolean blink = (destination.equals(ZoneType.Exile) && (subApi == ApiType.DelayedTrigger
                    || "DelayedBlink".equals(sa.getParam("AILogic")) || (subApi == ApiType.ChangeZone && subAffected.equals("Remembered"))));
            if ((destination.equals(ZoneType.Hand) || blink) && sa.getMinTargets() <= 1) {
                // save my about to die stuff
                Card tobounce = canBouncePermanent(ai, sa, list);
                if (tobounce != null) {
                    if ("BounceOnce".equals(sa.getParam("AILogic")) && isBouncedThisTurn(ai, tobounce)) {
                        return false;
                    }

                    sa.getTargets().add(tobounce);

                    boolean saheeliFelidarCombo = ComputerUtilAbility.getAbilitySourceName(sa).equals("Felidar Guardian")
                            && tobounce.getName().equals("Saheeli Rai")
                            && CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals("Felidar Guardian")).size() <
                            CardLists.filter(ai.getOpponents().getCardsIn(ZoneType.Battlefield), CardPredicates.CREATURES).size() + ai.getOpponentsGreatestLifeTotal() + 10;

                    // remember that the card was bounced already unless it's a special combo case
                    if (!saheeliFelidarCombo && prediction == null) {
                        rememberBouncedThisTurn(ai, tobounce);
                    }

                    return true;
                }
                // blink logic: get my own permanents back or blink permanents with ETB effects
                if (blink) {
                    CardCollection blinkTargets = CardLists.filter(list, c -> !c.isToken() && c.getOwner().equals(ai) && (c.getController().isOpponentOf(ai) || hasEnabledEtbTrigger(ai, c)));
                    if (!blinkTargets.isEmpty()) {
                        CardCollection opponentBlinkTargets = CardLists.filterControlledBy(blinkTargets, ai.getOpponents());
                        // prefer post-combat unless targeting opponent's stuff or part of another ability
                        if (immediately || sa.getParent() != null || sa.isTrigger() || !opponentBlinkTargets.isEmpty() || !game.getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)) {
                            while (!blinkTargets.isEmpty() && sa.canAddMoreTarget()) {
                                Card choice;
                                // first prefer targeting opponents stuff
                                if (opponentBlinkTargets.isEmpty()) {
                                    choice = ComputerUtilCard.getBestAI(blinkTargets);
                                } else {
                                    choice = ComputerUtilCard.getBestAI(opponentBlinkTargets);
                                    opponentBlinkTargets.remove(choice);
                                }
                                sa.getTargets().add(choice);
                                blinkTargets.remove(choice);
                            }
                            return true;
                        }
                    }
                }
                // bounce opponent's stuff
                list = CardLists.filterControlledBy(list, ai.getOpponents());
                if (!CardLists.getNotType(list, "Land").isEmpty()) {
                    // When bouncing opponents stuff other than lands, don't bounce cards with CMC 0
                    list = CardLists.filter(list, c -> {
                        for (Card aura : c.getEnchantedBy()) {
                            return aura.getController().isOpponentOf(ai);
                        }
                        if (blink) {
                            // a token never comes back; any other creature that could block comes back at the end step, which is
                            // all of the attack it has to be out of the way for (Phelia, #13090)
                            return c.isToken() || takesABlockerOutOfTheWay(ai, c, prediction);
                        }
                        return c.isToken() || c.getCMC() > 0;
                    });
                }
            }

        } else if (origin.contains(ZoneType.Graveyard)) {
            if (destination.equals(ZoneType.Battlefield)) {
                // don't return creatures that would die right away to static effects
                // (e.g. Karmic Guide returning itself under Elesh Norn, Grand Cenobite would loop)
                // TODO If AI thinks it's about to lose it could try to force a Draw this way
                list = CardLists.filter(list, c -> !ComputerUtilCard.wouldDieToStaticPT(c));
            }
            if (destination.equals(ZoneType.Exile) || destination.equals(ZoneType.Library)) {
                // Don't use these abilities before main 2 if possible
                if (!immediately && game.getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)
                        && !sa.hasParam("ActivationPhases") && !ComputerUtil.castSpellInMain1(ai, sa)) {
                    return false;
                }
                if (!immediately && (!game.getPhaseHandler().isPlayerNextTurn(ai)
                            || game.getPhaseHandler().getPhase().isBefore(PhaseType.END_OF_TURN))
                        && !sa.hasParam("PlayerTurn") && !isSorcerySpeed(sa, ai)
                        && !ComputerUtil.activateForCost(sa, ai)) {
                    return false;
                }
            } else if (destination.equals(ZoneType.Hand)) {
                // only retrieve cards from computer graveyard
                list = CardLists.filterControlledBy(list, ai);
            } else if (sa.hasParam("AttachedTo")) {
                list = CardLists.filter(list, c -> {
                    // only use good auras
                    return !c.isAura() || "Pump".equals(c.getSVar("AttachAILogic"));
                });
            }
        }

        // blink human targets only during combat
        if (origin.contains(ZoneType.Battlefield)
                && destination.equals(ZoneType.Exile)
                && (subApi == ApiType.DelayedTrigger || (subApi == ApiType.ChangeZone  && subAffected.equals("Remembered")))
                && !(game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS) || sa.isAbility())) {
            return false;
        }

        // Exile and bounce opponents stuff
        if (destination.equals(ZoneType.Exile) || origin.contains(ZoneType.Battlefield)) {
            // don't rush bouncing stuff when not going to attack
            if (!immediately && game.getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)
                    && game.getPhaseHandler().isPlayerTurn(ai)
                    && ai.getCreaturesInPlay().isEmpty()) {
                return false;
            }

            if (!sa.hasParam("AITgtOwnCards")) {
                list = CardLists.filterControlledBy(list, ai.getOpponents());
                list = CardLists.filter(list, c -> {
                    for (Card aura : c.getEnchantedBy()) {
                        if (c.getOwner().isOpponentOf(ai) && aura.getController().equals(ai)) {
                            return false;
                        }
                    }
                    return true;
                });
                if (origin.contains(ZoneType.Battlefield)) {
                    list = ComputerUtil.filterCreaturesThatWillDieThisTurn(ai, list);
                }
                if (origin.contains(ZoneType.Battlefield) && destination.equals(ZoneType.Hand)) {
                    // a bounce is tempo: not for the creature that gives them a second trigger, or comes back with flash
                    // (a bounce that is forced takes the best of what is left, whatever it is)
                    final CardCollection worth = CardLists.filter(list, c -> BounceValue.worthBouncing(ai, c));
                    if (!mandatory || !worth.isEmpty()) {
                        list = worth;
                    }
                }
            }

            // See if maybe there's a special priority applicable for this, in case the opponent
            // has dangerous unblockables in play
            if (!sa.isTrigger() && origin.contains(ZoneType.Battlefield)) {
                list = ComputerUtilCard.withoutHarmlessCreatures(ai, list); // exile or bounce of a creature that cannot do anything is a waste
            }
            if (CardLists.getNotType(list, "Creature").isEmpty()) {
                list = ComputerUtilCard.prioritizeCreaturesWorthRemovingNow(ai, list, false);
            }
        }

        // Only care about combatants during combat
        if (game.getPhaseHandler().inCombat() && origin.contains(ZoneType.Battlefield)) {
            CardCollection newList = CardLists.getValidCards(list, "Card.attacking,Card.blocking", null, null, null);
            if (!newList.isEmpty() || !sa.isTrigger()) {
                list = newList;
            }
        }

        boolean doWithoutTarget = sa.isPwAbility() && sa.usesTargeting()
                && sa.getMinTargets() == 0
                && sa.getPayCosts().hasSpecificCostType(CostPutCounter.class);

        if (list.isEmpty() && !doWithoutTarget) {
            return false;
        }

        // Check if the opponent can save a creature from bounce/blink/whatever by paying
        // the Unless cost (for example, Erratic Portal)
        list.removeAll(getSafeTargetsIfUnlessCostPaid(ai, sa, list));

        // X was sized against every legal target, but the list has since been narrowed to the ones
        // the AI actually wants - usually just the opponents' permanents. Bring X down to match
        // before the check below, otherwise controlling a single targetable permanent of its own is
        // enough to make the AI refuse a spell it would happily cast for less.
        if (!mandatory && "X".equals(sa.getTargetRestrictions().getMinTargets())
                && "Count$xPaid".equals(sa.getSVar("X"))
                && sa.getXManaCostPaid() != null && sa.getXManaCostPaid() > list.size()) {
            sa.setXManaCostPaid(list.size());
        }

        if (!mandatory && list.size() < sa.getMinTargets()) {
            return false;
        }

        while (sa.canAddMoreTarget()) {
            Card choice = null;

            if (!list.isEmpty()) {
                if (destination.equals(ZoneType.Battlefield) || origin.contains(ZoneType.Battlefield)) {
                    CardCollection originalList = new CardCollection(list);
                    boolean mustTargetFiltered = StaticAbilityMustTarget.filterMustTargetCards(ai, list, sa);

                    choice = origin.contains(ZoneType.Battlefield)
                            ? ComputerUtilCard.getBestRemovalTargetAI(ai, list)
                            : ComputerUtilCard.getMostExpensivePermanentAI(list);
                    if (choice.isCreature() && origin.contains(ZoneType.Graveyard)) {
                        // Karmic Guide can chain another creature
                        for (Card c : list) {
                            if ("Karmic Guide".equals(c.getName())) {
                                choice = c;
                                break;
                            }
                        }
                    }

                    //option to hold removal instead only applies for single targeted removal
                    if (!immediately && sa.getMaxTargets() == 1
                            && !ComputerUtilCard.useRemovalNow(sa, choice, 0, destination)) {
                        return false;
                    }

                    // Restore original list for next loop if filtered by MustTarget requirement
                    if (mustTargetFiltered) {
                        list = originalList;
                    }
                } else if (destination.equals(ZoneType.Hand) || destination.equals(ZoneType.Library)) {
                    List<Card> nonLands = CardLists.getNotType(list, "Land");
                    // Prefer to pull a creature, generally more useful for AI.
                    choice = chooseCreature(ai, CardLists.filter(nonLands, CardPredicates.CREATURES));
                    if (choice == null) { // Could not find a creature.
                        if (ai.getLife() <= 5) { // Desperate?
                            // Get something AI can cast soon.
                            CardLists.sortByCmcDesc(nonLands);
                            for (Card potentialCard : nonLands) {
                               if (ComputerUtilMana.hasEnoughManaSourcesToCast(potentialCard.getFirstSpellAbility(), ai)) {
                                   choice = potentialCard;
                                   break;
                               }
                            }
                        } else {
                            // Get the best card in there.
                            choice = ComputerUtilCard.getBestAI(nonLands);
                        }
                    }
                    if (choice == null) {
                        // No creatures or spells?
                        CardLists.shuffle(list);
                        choice = list.get(0);
                    }
                } else {
                    choice = ComputerUtilCard.getBestAI(list);
                }
            }
            if (choice == null) { // can't find anything left
                if (sa.getTargets().isEmpty() || !sa.isTargetNumberValid()) {
                    if (!mandatory) {
                        sa.resetTargets();
                    }
                    if (!doWithoutTarget) {
                        return false;
                    }
                } else if (!sa.isTrigger() && !ComputerUtil.shouldCastLessThanMax(ai, source)) {
                    boolean aiTgtsOK = false;
                    if (sa.hasParam("AIMinTgts")) {
                        int minTgts = Integer.parseInt(sa.getParam("AIMinTgts"));
                        if (sa.getTargets().size() >= minTgts) {
                            aiTgtsOK = true;
                        }
                    }
                    if (!aiTgtsOK) {
                        return false;
                    }
                }
                break;
            }

            list.remove(choice);
            final GameObject target = spellOrCard(choice);
            if (sa.canTarget(target)) {
                sa.getTargets().add(target);
            }
        }

        return true;
    }

    /**
     * On the stack the target is the spell, as for a human, not its card: a creature card there is not a "Spell" by itself.
     * The list keeps the cards whose spell can be targeted, and {@link #spellOrCard} gives the target for the one chosen.
     */
    private static void targetSpellsOnStack(final CardCollection list, final SpellAbility sa) {
        if (!sa.getTargetRestrictions().getZone().contains(ZoneType.Stack)) {
            return;
        }
        list.removeIf(c -> c.isInZone(ZoneType.Stack));
        for (final Card c : sa.getActivatingPlayer().getGame().getCardsIn(ZoneType.Stack)) {
            final GameObject target = spellOrCard(c);
            if (target != c && sa.canTarget(target)) {
                list.add(c);
            }
        }
    }

    private static GameObject spellOrCard(final Card c) {
        final SpellAbility spell = c.isInZone(ZoneType.Stack) ? c.getGame().getStack().getSpellMatchingHost(c) : null;
        return spell == null ? c : spell;
    }

    /**
     * Targets the opposing tokens, best first, for an exile that only gives back cards. Unless the choice is forced, the
     * tokens have to be worth a card: one big one, or several with some power between them.
     */
    private static boolean targetOpposingTokens(final Player ai, final SpellAbility sa, final CardCollectionView list,
            final boolean mandatory) {
        final CardCollection tokens = CardLists.filter(list, c -> c.isToken() && c.getController().isOpponentOf(ai));
        if (tokens.isEmpty()) {
            return false;
        }
        final int power = tokens.stream().mapToInt(c -> Math.max(0, c.getNetPower())).sum();
        if (!mandatory && (power < 4 || tokens.size() < sa.getMinTargets())) {
            return false;
        }
        ComputerUtilCard.sortByEvaluateCreature(tokens);
        for (final Card token : tokens) {
            if (!sa.canAddMoreTarget()) {
                break;
            }
            if (sa.canTarget(token)) {
                sa.getTargets().add(token);
            }
        }
        if (sa.getTargets().isEmpty() || !sa.isTargetNumberValid()) {
            sa.resetTargets();
            return false;
        }
        return true;
    }

    /**
     * Mardu Siegebreaker: exiles one of the AI's own creatures, and each attack makes a tapped and attacking copy of it
     * that is sacrificed at the end step. Best is a creature with an enter-the-battlefield trigger (every copy has it),
     * then one with a beneficial dies trigger (every copy pays it off when sacrificed). Otherwise a creature that does
     * nothing but fight, possibly with static abilities that only concern itself (the copies keep those): one with other
     * abilities is worth more where it is.
     * No target is fine, the trigger says "up to one".
     */
    private static AiAbilityDecision doExileToCopyLogic(final Player ai, final SpellAbility sa) {
        sa.resetTargets();
        // a token would be gone for good, a stolen creature would return to its owner, and counters and auras are lost
        final CardCollection own = CardLists.filter(CardUtil.getValidCardsToTarget(sa), c -> !c.isToken()
                && ai.equals(c.getOwner()) && !c.isCommander() && !hasValuableCounters(c)
                && c.getEnchantedBy().isEmpty());
        // an enter trigger is run by every copy: first the ones that give something, then the ones that do no harm
        // (Leveler exiles the whole library of its controller with each of them)
        CardCollection choices = CardLists.filter(own, c -> hasBeneficialEtb(ai, c));
        if (choices.isEmpty()) {
            choices = CardLists.filter(own, c -> hasEnabledEtbTrigger(ai, c) && !hasHarmfulEtb(ai, c));
        }
        // a creature with an enter trigger that does harm is not a candidate for the later choices either, as
        // onlyCopyableTriggers() lets only dies triggers through
        if (choices.isEmpty()) {
            choices = CardLists.filter(own, c -> c.getNetPower() > 0 && hasBeneficialDiesTrigger(c)
                    && onlyCopyableTriggers(c) && onlySelfStaticAbilities(c) && !hasActivatedAbility(c));
        }
        if (choices.isEmpty()) {
            choices = CardLists.filter(own, c -> c.getNetPower() > 0 && onlyCopyableTriggers(c)
                    && onlySelfStaticAbilities(c) && !hasActivatedAbility(c));
        }
        if (!choices.isEmpty()) {
            sa.getTargets().add(ComputerUtilCard.getBestCreatureAI(choices));
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /** The enter-the-battlefield triggers of the card that are not turned off (see {@link #hasEnabledEtbTrigger}). */
    private static List<Trigger> enabledEtbTriggers(final Player ai, final Card card) {
        final List<Trigger> out = new ArrayList<>();
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(card);
        runParams.put(AbilityKey.Destination, ZoneType.Battlefield.name());
        for (final Trigger trigger : card.getTriggers()) {
            if (trigger.getMode() == TriggerType.ChangesZone
                    && ZoneType.Battlefield.toString().equals(trigger.getParam("Destination"))
                    && !StaticAbilityDisableTriggers.disabled(ai.getGame(), trigger, runParams)) {
                out.add(trigger);
            }
        }
        return out;
    }

    /** The card has enter triggers, and every one of the enabled ones only gives its controller something ({@link #isSafeBeneficialEffect}). */
    private static boolean hasBeneficialEtb(final Player ai, final Card card) {
        final List<Trigger> triggers = enabledEtbTriggers(ai, card);
        if (triggers.isEmpty()) {
            return false;
        }
        for (final Trigger t : triggers) {
            if (!isSafeBeneficialEffect(t.ensureAbility())) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasHarmfulEtb(final Player ai, final Card card) {
        for (final Trigger t : enabledEtbTriggers(ai, card)) {
            if (isHarmfulToController(t.ensureAbility())) {
                return true;
            }
        }
        return false;
    }

    /**
     * An effect, with all of its sub abilities, that is known to hurt the controller of the creature: it empties its
     * library (Leveler), makes it lose life, take damage, discard, or sacrifice, destroys or exiles its own permanents.
     * Effects that are not understood here are not called harmful, as an enter trigger is what the choice looks for.
     */
    private static boolean isHarmfulToController(final SpellAbility effect) {
        for (SpellAbility e = effect; e != null; e = e.getSubAbility()) {
            final ApiType api = e.getApi();
            if (api == null) {
                continue;
            }
            final String defined = e.getParamOrDefault("Defined", "You");
            // no targets chosen and the player is the controller, or every player
            final boolean hitsYou = !e.usesTargeting() && (defined.startsWith("You") || defined.equals("Player")
                    || defined.startsWith("Player.You"));
            switch (api) {
                case LoseLife: case DealDamage: case Discard: case Mill: case Sacrifice: case SacrificeAll:
                case Destroy: case DestroyAll:
                case SkipTurn: case SkipPhase: // Eater of Days: every copy skips two more turns
                case LosesGame: // Phage the Untouchable: a copy that was not cast from the hand makes its controller lose
                    if (hitsYou || "Self".equals(defined) || "Self".equals(e.getParam("SacValid"))
                            || "Card.Self".equals(e.getParam("SacValid"))) {
                        return true;
                    }
                    break;
                case ChangeZoneAll: {
                    final String origin = e.getParamOrDefault("Origin", "");
                    final String destination = e.getParamOrDefault("Destination", "");
                    final String type = e.getParamOrDefault("ChangeType", "");
                    final boolean lost = "Exile".equals(destination) || "Graveyard".equals(destination);
                    final boolean ownCards = type.contains("YouOwn") || type.contains("YouCtrl") || !type.contains("Opp");
                    if (lost && ownCards && (origin.contains("Library") || origin.contains("Battlefield")
                            || origin.contains("Hand"))) {
                        return true;
                    }
                    break;
                }
                default:
                    break;
            }
        }
        return false;
    }

    /**
     * Counters that are lost when the card is exiled and are worth something: +1/+1 and keyword counters (unless the
     * card has the keyword anyway) and anything else the counter categories rate as positive. Negative counters and
     * counters that do nothing are not missed, and the exile even gets rid of the former.
     */
    private static boolean hasValuableCounters(final Card c) {
        for (final Multiset.Entry<CounterType> e : c.getCounters().entrySet()) {
            if (e.getCount() > 0 && (e.getElement().is(CounterEnumType.P1P1)
                    || ComputerUtil.getCounterCategory(e.getElement(), c) == CounterAiCategory.Positive)) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasActivatedAbility(final Card c) {
        return c.getSpellAbilities().stream().anyMatch(SpellAbility::isActivatedAbility);
    }

    /** "When this creature dies" (or is put into a graveyard from the battlefield). */
    private static boolean isDiesTrigger(final Trigger t) {
        return t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Origin"))
                && "Graveyard".equals(t.getParam("Destination")) && t.getParamOrDefault("ValidCard", "").contains("Self");
    }

    /** A dies trigger whose whole effect gives its controller something and costs nothing, which every sacrificed copy triggers. */
    private static boolean hasBeneficialDiesTrigger(final Card c) {
        for (final Trigger t : c.getTriggers()) {
            if (isDiesTrigger(t) && isSafeBeneficialEffect(t.ensureAbility())) {
                return true;
            }
        }
        return false;
    }

    /**
     * An effect, with all of its sub abilities, that only does good for the controller of the creature: it is judged by
     * who gets it and not by the kind of effect (Caustic Hound makes each player lose life, Blistergrub only the
     * opponents). At least one part has to give something, and no part may be anything that is not understood here.
     */
    private static boolean isSafeBeneficialEffect(final SpellAbility effect) {
        boolean gives = false;
        for (SpellAbility e = effect; e != null; e = e.getSubAbility()) {
            if (e.getApi() == ApiType.Cleanup) {
                continue;
            }
            if (!isBeneficialToController(e)) {
                return false;
            }
            gives = true;
        }
        return gives;
    }

    private static boolean isBeneficialToController(final SpellAbility e) {
        final ApiType api = e.getApi();
        final String defined = e.getParamOrDefault("Defined", "You");
        if (api == ApiType.Draw || api == ApiType.GainLife || api == ApiType.Scry || api == ApiType.Surveil) {
            return !e.usesTargeting() && "You".equals(defined);
        }
        if (api == ApiType.Token) {
            return "You".equals(e.getParamOrDefault("TokenOwner", "You"));
        }
        if (api == ApiType.LoseLife || api == ApiType.DealDamage) {
            if (e.usesTargeting()) {
                // the AI aims damage well, but life loss is only trusted when the targets are restricted to opponents
                return api == ApiType.DealDamage || e.getParamOrDefault("ValidTgts", "").contains("Opponent");
            }
            return defined.startsWith("Player.Opponent") || defined.startsWith("Opponent");
        }
        return false; // counters, sacrifices, discards, anything else: not known to be good for the controller
    }

    /**
     * Triggers that do something for a copy that enters attacking and is sacrificed at the end step: only dies
     * triggers whose effect is good for the controller (a harmful one, like Caustic Hound's, would be set off by every
     * copy). Enter triggers are handled before. Upkeep, attack or "whenever you cast" triggers only work for the
     * original that stays.
     */
    private static boolean onlyCopyableTriggers(final Card c) {
        for (final Trigger t : c.getTriggers()) {
            if (!isDiesTrigger(t) || !isSafeBeneficialEffect(t.ensureAbility())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Static abilities that only concern the creature itself (they are copied), and not a lord effect lost while exiled.
     * Characteristic-defining ones (Devoid) and the statics behind keywords (Defender, "ValidCard$ Card.Self") have no
     * "Affected" and count as self.
     */
    private static boolean onlySelfStaticAbilities(final Card c) {
        for (final StaticAbility st : c.getStaticAbilities()) {
            if (st.hasParam("CharacteristicDefining")) {
                continue;
            }
            final String affected = st.getParamOrDefault("Affected", st.getParamOrDefault("ValidCard", ""));
            if (!affected.isEmpty() && !affected.startsWith("Card.Self") && !affected.startsWith("Creature.Self")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks if a permanent threatened by a stack ability or in combat can
     * be saved by bouncing.
     * @param ai controlling player
     * @param sa ChangeZone ability
     * @param list possible targets
     * @return target to bounce, null if no good targets
     */
    private static Card canBouncePermanent(final Player ai, SpellAbility sa, CardCollectionView list) {
        Game game = ai.getGame();
        // filter out untargetables
        CardCollectionView aiPermanents = CardLists.filterControlledBy(list, ai);
        CardCollection aiPlaneswalkers = CardLists.filter(aiPermanents, CardPredicates.PLANESWALKERS);

        // Felidar Guardian + Saheeli Rai combo support
        if (sa.getHostCard().getName().equals("Felidar Guardian")) {
            CardCollectionView saheeli = ai.getCardsIn(ZoneType.Battlefield, "Saheeli Rai");
            if (!saheeli.isEmpty()) {
                return saheeli.get(0);
            }
        }

        // Don't blink cards that will die.
        aiPermanents = ComputerUtil.getSafeTargets(ai, sa, aiPermanents);
        if (!game.getStack().isEmpty()) {
            final List<GameObject> objects = ComputerUtil.predictThreatenedObjects(ai, sa);
            final List<Card> threatenedTargets = Lists.newArrayList(aiPermanents);
            threatenedTargets.retainAll(objects);

            if (!threatenedTargets.isEmpty()) {
                // Choose "best" of the remaining to save
                return ComputerUtilCard.getBestAI(threatenedTargets);
            }
        }
        // Save combatants
        else if (game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
            Combat combat = game.getCombat();
            final CardCollection combatants = CardLists.filter(aiPermanents,
                    CardPredicates.CREATURES);
            ComputerUtilCard.sortByEvaluateCreature(combatants);

            for (final Card c : combatants) {
                if (c.getShieldCount() == 0
                        && ComputerUtilCombat.combatantWouldBeDestroyed(ai, c,
                                combat) && c.getOwner() == ai && !c.isToken()) {
                    return c;
                }
            }
        }
        // Reload planeswalkers
        else if (!aiPlaneswalkers.isEmpty() && (sa.getHostCard().isSorcery() || !game.getPhaseHandler().isPlayerTurn(ai))) {
            int maxLoyaltyToConsider = AiProfileUtil.getIntProperty(ai, AiProps.BLINK_RELOAD_PLANESWALKER_MAX_LOYALTY);
            int loyaltyDiff = AiProfileUtil.getIntProperty(ai, AiProps.BLINK_RELOAD_PLANESWALKER_LOYALTY_DIFF);
            int chance = AiProfileUtil.getIntProperty(ai, AiProps.BLINK_RELOAD_PLANESWALKER_CHANCE);
            if (MyRandom.percentTrue(chance)) {
                aiPlaneswalkers.sort(CardPredicates.compareByCounterType(CounterEnumType.LOYALTY));
                for (Card pw : aiPlaneswalkers) {
                    int curLoyalty = pw.getCounters(CounterEnumType.LOYALTY);
                    int freshLoyalty = Integer.parseInt(pw.getCurrentState().getBaseLoyalty());
                    if (freshLoyalty - curLoyalty >= loyaltyDiff && curLoyalty <= maxLoyaltyToConsider) {
                        return pw;
                    }
                }
            }
        }
        // Reload Undying and Persist, get rid of -1/-1 counters, get rid of enemy auras if able
        Card bestChoice = null;
        int bestEval = 0;
        for (Card c : aiPermanents) {
            if (c.isCreature()) {
                boolean hasValuableAttachments = false;
                boolean hasOppAttachments = false;
                int numNegativeCounters = 0;
                int numTotalCounters = 0;
                for (Card attached : c.getAttachedCards()) {
                    if (attached.isAura()) {
                        if (attached.getController() == c.getController()) {
                            hasValuableAttachments = true;
                        } else if (attached.getController().isOpponentOf(c.getController())) {
                            hasOppAttachments = true;
                        }
                    }
                }
                for (Multiset.Entry<CounterType> e : c.getCounters().entrySet()) {
                    if (ComputerUtil.isNegativeCounter(e.getElement(), c)) {
                        numNegativeCounters += e.getCount();
                    }
                    numTotalCounters += e.getCount();
                }
                if (hasValuableAttachments || (ComputerUtilCard.isUselessCreature(ai, c) && !hasOppAttachments)) {
                    continue;
                }

                Card considered = null;
                if ((c.hasKeyword(Keyword.PERSIST) || c.hasKeyword(Keyword.UNDYING))
                        && !ComputerUtilCard.hasActiveUndyingOrPersist(c)) {
                    considered = c;
                } else if (hasOppAttachments || (numTotalCounters > 0 && numNegativeCounters > numTotalCounters / 2)) {
                    considered = c;
                }

                if (considered != null) {
                    int eval = ComputerUtilCard.evaluateCreature(c);
                    if (eval > bestEval) {
                        bestEval = eval;
                        bestChoice = considered;
                    }
                }
            }
        }

        return bestChoice;
    }

    private static boolean isUnpreferredTarget(final Player ai, final SpellAbility sa, final boolean mandatory) {
        if (!mandatory) {
            if (!"Always".equals(sa.getParam("AILogic"))) {
                return false;
            }
        }

        final Card source = sa.getHostCard();
        final ZoneType destination = ZoneType.smartValueOf(sa.getParam("Destination"));
        final TargetRestrictions tgt = sa.getTargetRestrictions();

        CardCollection list = CardUtil.getValidCardsToTarget(sa);
        targetSpellsOnStack(list, sa);

        if (list.isEmpty()) {
            return false;
        }

        while (!sa.isMinTargetChosen()) {
            Card choice = null;

            // Filter out cards TargetsForEachPlayer
            list = CardLists.canSubsequentlyTarget(list, sa);

            if (!list.isEmpty()) {
                if (tgt.getZone().contains(ZoneType.Battlefield)) {
                    choice = ComputerUtilCard.getBestRemovalTargetAI(ai, list);
                } else if (destination.equals(ZoneType.Battlefield)) {
                    choice = ComputerUtilCard.getMostExpensivePermanentAI(list);
                    if (choice.isCreature()) {
                        // if a creature is most expensive take the best
                        choice = ComputerUtilCard.getBestCreatureAI(list);
                    }
                } else if (destination.equals(ZoneType.Hand) || destination.equals(ZoneType.Library)) {
                    List<Card> nonLands = CardLists.getNotType(list, "Land");
                    // Prefer to pull a creature, generally more useful for AI.
                    choice = chooseCreature(ai, CardLists.filter(nonLands, CardPredicates.CREATURES));
                    if (choice == null) { // Could not find a creature.
                        if (ai.getLife() <= 5) { // Desperate?
                            // Get something AI can cast soon.
                            CardLists.sortByCmcDesc(nonLands);
                            for (Card potentialCard : nonLands) {
                               if (ComputerUtilMana.hasEnoughManaSourcesToCast(potentialCard.getFirstSpellAbility(), ai)) {
                                   choice = potentialCard;
                                   break;
                               }
                            }
                        } else {
                            // Get the best card in there.
                            choice = ComputerUtilCard.getBestAI(nonLands);
                        }
                    }
                    if (choice == null) {
                        // No creatures or spells?
                        CardLists.shuffle(list);
                        choice = list.get(0);
                    }
                } else {
                    choice = ComputerUtilCard.getBestAI(list);
                }
            }
            if (choice == null) { // can't find anything left
                if (sa.getTargets().isEmpty() || sa.getTargets().size() < sa.getMinTargets()) {
                    sa.resetTargets();
                    return false;
                } 
                if (!ComputerUtil.shouldCastLessThanMax(ai, source)) {
                    return false;
                }
                break;
            }

            list.remove(choice);
            sa.getTargets().add(spellOrCard(choice));
        }

        return true;
    }

    /**
     * <p>
     * changeKnownOriginTriggerAI.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param mandatory
     *            a boolean.
     * @return a boolean.
     */
    private static AiAbilityDecision knownOriginTriggerAI(final Player ai, final SpellAbility sa, final boolean mandatory) {
        final String logic = sa.getParamOrDefault("AILogic", "");

        if ("DeathgorgeScavenger".equals(logic)) {
            if (SpecialCardAi.DeathgorgeScavenger.consider(ai, sa)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } else if ("ExtraplanarLens".equals(logic)) {
            if (SpecialCardAi.ExtraplanarLens.consider(ai, sa)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } else if ("ExileCombatThreat".equals(logic)) {
            return doExileCombatThreatLogic(ai, sa);
        } else if ("ExileToCopy".equals(logic)) {
            return doExileToCopyLogic(ai, sa);
        }

        if (!sa.usesTargeting()) {
            // Just in case of Defined cases
            if (!mandatory && sa.hasParam("AttachedTo")) {
                final List<Card> list = AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("AttachedTo"), sa);
                if (!list.isEmpty()) {
                    final Card attachedTo = list.get(0);
                    // This code is for the Dragon auras
                    if (attachedTo.getController().isOpponentOf(ai)) {
                        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                    }
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
        } else if (isPreferredTarget(ai, sa, mandatory, true)) {
            // do nothing
        } else {
            if (isUnpreferredTarget(ai, sa, mandatory)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            // If the AI is not the controller of the attachedTo card, then it is not a valid target.
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * The card to take out of the hand of another player (Thought-Knot Seer): the first key card of THEIR deck list that is
     * in the revealed cards, following the order of the list and skipping those already in play. The {@code player} that the
     * chooser methods get is always the AI that decides, so its own list says nothing about the hand it looks at.
     *
     * @return null when the cards are the AI's own, the deck has no key card or none of them is among the cards
     */
    private static Card firstKeyCardOfHandOwner(final CardCollection fetchList, final Player decider) {
        if (fetchList.isEmpty()) {
            return null;
        }
        final Player owner = fetchList.getFirst().getOwner();
        if (owner == null || owner.equals(decider) || owner.getRegisteredPlayer() == null
                || owner.getRegisteredPlayer().getDeck() == null) {
            return null;
        }
        final CardCollectionView inPlay = owner.getCardsIn(ZoneType.Battlefield);
        for (final String keyName : owner.getRegisteredPlayer().getDeck().getKeyCards()) {
            if (inPlay.anyMatch(CardPredicates.nameEquals(keyName))) {
                continue; // already in play: the next one on the list
            }
            final CardCollection inHand = CardLists.filter(fetchList, CardPredicates.nameEquals(keyName));
            if (!inHand.isEmpty()) {
                return inHand.getFirst();
            }
        }
        return null;
    }

    public static Card chooseCardToHiddenOriginChangeZone(ZoneType destination, List<ZoneType> origin, SpellAbility sa, CardCollection fetchList, Player player, final Player decider) {
        if (fetchList.isEmpty()) {
            return null;
        }
        if (destination == null) {
            return fetchList.isEmpty() ? null : ComputerUtilCard.getBestAI(fetchList);
        }
        final Card goblin = GoblinPlan.fetch(decider, sa, fetchList);
        if (goblin != null) {
            return goblin; // Boggart Harbinger for Conspicuous Snoop: Kiki-Jiki, then Sling-Gang Lieutenant
        }
        // an opponent choosing between cards revealed from outside the game (Extrapolate the Impossible, Wish-like
        // effects with a chooser) hands over the worse one
        if (player.isOpponentOf(decider) && ZoneType.Hand.equals(destination) && origin.contains(ZoneType.Sideboard)) {
            return ComputerUtilCard.getWorstAI(fetchList);
        }
        List<String> keyCards = player.getRegisteredPlayer().getDeck().getKeyCards();
        String position = sa.getParamOrDefault("LibraryPosition", null);
        // Focus on the keycards I don't already have access to
        if (destination.equals(ZoneType.Battlefield) || destination.equals(ZoneType.Hand) ||
                (destination.equals(ZoneType.Library) && "0".equals(position))) {
            for (Card c : player.getCardsIn(ZoneType.Hand, ZoneType.Battlefield)) {
                keyCards.remove(c.getName());
            }
        }

        // Can we extract this up to SPellAbilityAi for everything to have access to?
        Card keycardFound = null;
        for (String keyName : keyCards) {
            CardCollection withKeyCard = CardLists.filter(fetchList, CardPredicates.nameEquals(keyName));
            if (withKeyCard.isEmpty()) {
                continue;
            }
            keycardFound = withKeyCard.getFirst();
            break;
        }

        if (keycardFound == null && player == decider && player.getController() instanceof PlayerControllerAi
                && (ZoneType.Hand.equals(destination) || ZoneType.Library.equals(destination) && "0".equals(position))) {
            // no key card named by the deck file: the deck plan (combo, commander, ramp) knows what is missing,
            // for the card taken into the hand and for the one put on top of the library (Vampiric Tutor)
            keycardFound = ((PlayerControllerAi) player.getController()).getAi().deckPlan(player)
                    .tutorPick(player, fetchList);
        }

        if (sa.hasParam("AILogic")) {
            String logic = sa.getParamOrDefault("AILogic", "");
            if ("NeverBounceItself".equals(logic)) {
                Card source = sa.getHostCard();
                // Cavern Harpy in the Aluren deck: the creature the running loop casts again, or the Harpy itself
                final Card loopChoice = "Cavern Harpy".equals(source.getName()) && decider == player
                        ? AlurenPlan.harpyBounce(decider, fetchList) : null;
                if (loopChoice != null) {
                    return loopChoice;
                }
                if (fetchList.contains(source) && (fetchList.size() > 1 || !sa.getRootAbility().isMandatory())) {
                    // For cards that should never be bounced back to hand with their own [e.g. triggered] abilities, such as guild lands.
                    fetchList.remove(source);
                }
            } else if ("WorstCard".equals(logic)) {
                return ComputerUtilCard.getWorstAI(fetchList);
            } else if ("BestCard".equals(logic)) {
                if (keycardFound != null) return keycardFound;

                return ComputerUtilCard.getBestAI(fetchList); // generally also means the most expensive one or close to it
            } else if ("Mairsil".equals(logic)) {
                return SpecialCardAi.MairsilThePretender.considerCardFromList(fetchList, sa);
            } else if ("SurvivalOfTheFittest".equals(logic)) {
                return SpecialCardAi.SurvivalOfTheFittest.considerCardToGet(decider, sa);
            } else if ("MazesEnd".equals(logic)) {
                return SpecialCardAi.MazesEnd.considerCardToGet(decider, sa);
            } else if ("Intuition".equals(logic)) {
                final Set<Card> planned = AiCardMemory.getMemorySet(decider, AiCardMemory.MemorySet.PLANNED_FETCHES);
                if (planned != null && !planned.isEmpty()) {
                    final Card choice = planned.iterator().next();
                    AiCardMemory.forgetCard(decider, choice, AiCardMemory.MemorySet.PLANNED_FETCHES);
                    return choice;
                }
            } else if ("UginLabyrinthImprint".equals(logic)) {
                // Keep cards the AI can already cast; imprint the least useful remaining option.
                final CardCollection uncastable = CardLists.filter(fetchList, card -> !ComputerUtilAbility.canCastCardNow(decider, card));
                return uncastable.isEmpty() ? null : ComputerUtilCard.getWorstAI(uncastable);
            } else if ("ThoughtKnotSeer".equals(logic)) {
                // The key cards of the deck whose hand it is, in the order of its list (#13037); without one of them in the
                // hand, the highest-mana-value nonland card. The key cards of the AI's own deck say nothing about their hand.
                final Card theirKeyCard = firstKeyCardOfHandOwner(fetchList, decider);
                if (theirKeyCard != null) {
                    return theirKeyCard;
                }
                return ComputerUtilCard.getMostExpensivePermanentAI(fetchList);
            } else if (logic.startsWith("ExilePreference")) {
                return doExilePreferenceLogic(decider, sa, fetchList);
            } else if (logic.equals("BounceOwnTrigger")) {
                return doBounceOwnTriggerLogic(decider, sa, fetchList);
            } else if (logic.equals("ConsiderRamp")) {
                Card c = considerRamp(decider, sa, fetchList, keycardFound);

                if (c != null) {
                    return c;
                }
            }
        }
        if (fetchList.isEmpty()) {
            return null;
        }
        String type = sa.getParamOrDefault("ChangeType", "");

        Card c = null;
        final Player activator = sa.getActivatingPlayer();

        CardLists.shuffle(fetchList);
        // Save a card as a default, in case we can't find anything suitable
        Card first = fetchList.get(0);

        if (ZoneType.Battlefield.equals(destination)) {
            fetchList = CardLists.filter(fetchList, c1 -> !c1.getType().isLegendary() || !decider.isCardInPlay(c1.getName()));
            if (!sa.hasParam("FaceDown")) {
                // an Aura with nothing to enchant would stay where it is
                final Game game = decider.getGame();
                fetchList = CardLists.filter(fetchList, c1 -> !c1.isAura()
                        || game.getPlayers().stream().anyMatch(PlayerPredicates.canBeAttached(c1, null))
                        || game.getCardsIn(ZoneType.Battlefield).anyMatch(CardPredicates.canBeAttached(c1, null))
                        || game.getCardsIn(ZoneType.Graveyard).anyMatch(CardPredicates.canBeAttached(c1, null)));
            }
            if (player.isOpponentOf(decider) && sa.hasParam("GainControl") && activator.equals(decider)) {
                fetchList = CardLists.filter(fetchList, c1 -> !ComputerUtilCard.isCardRemAIDeck(c1) && !ComputerUtilCard.isCardRemRandomDeck(c1));
            }
        }
        if (ZoneType.Exile.equals(destination) || origin.contains(ZoneType.Battlefield)
                || (ZoneType.Library.equals(destination) && origin.contains(ZoneType.Hand))) {
            // Exiling or bouncing
            if (player.isOpponentOf(decider)) {
                c = ComputerUtilCard.getBestAI(fetchList);
            } else {
                if (!sa.hasParam("Mandatory") && origin.contains(ZoneType.Battlefield) && sa.hasParam("ChangeNum")) {
                    // exclude tokens, they won't come back, and enchanted stuff, since auras will go away
                    fetchList = prefilterOwnListForBounceAnyNum(fetchList, decider);
                    if (fetchList.isEmpty()) {
                        return null;
                    }
                }

                c = ComputerUtilCard.getWorstAI(fetchList);
                if (ComputerUtilAbility.getAbilitySourceName(sa).equals("Temur Sabertooth")) {
                    Card tobounce = canBouncePermanent(player, sa, fetchList);
                    if (tobounce != null) {
                        c = tobounce;
                        rememberBouncedThisTurn(player, c);
                    }
                }
            }
        } else if (origin.contains(ZoneType.Library) && (type.contains("Basic") || areAllBasics(type))) {
            if (keycardFound != null) return keycardFound;

            c = basicManaFixing(decider, fetchList);
        } else if (ZoneType.Hand.equals(destination) && CardLists.getNotType(fetchList, "Creature").isEmpty()) {
            if (keycardFound != null) return keycardFound;

            c = chooseCreature(decider, fetchList);
        } else if (ZoneType.Battlefield.equals(destination) || ZoneType.Graveyard.equals(destination)) {
            if (!activator.equals(decider) && sa.hasParam("GainControl")) {
                c = ComputerUtilCard.getWorstAI(fetchList);
            } else {
                if (keycardFound != null) return keycardFound;

                c = ComputerUtilCard.getBestAI(fetchList);
            }
        } else {
            // Don't fetch another tutor with the same name
            CardCollection sameNamed = CardLists.filter(fetchList, CardPredicates.nameNotEquals(ComputerUtilAbility.getAbilitySourceName(sa)));
            if (origin.contains(ZoneType.Library) && !sameNamed.isEmpty()) {
                fetchList = sameNamed;
            }

            // Tutor for the first key card in the list, since the list should be in priority order
            if (keycardFound != null) return keycardFound;

            // Does AI need a land?
            // The logic here seems wrong if the decider isn't the same as the player
            CardCollectionView hand = decider.getCardsIn(ZoneType.Hand);
            if (c == null && origin.contains(ZoneType.Library) && sa.hasParam("RememberChanged") && sa.getSubAbility() != null) {
                // a pile for the opponent to split (Gifts Ungiven): the opponent leaves the worst two, so the first card
                // taken is one the AI can use at once, whatever the others are
                c = nearTermPileCard(decider, fetchList);
            }
            if (c == null && !hand.anyMatch(CardPredicates.LANDS) && CardLists.count(decider.getCardsIn(ZoneType.Battlefield), CardPredicates.LANDS) < 4 &&
                    !hand.anyMatch(crd -> ComputerUtilMana.hasEnoughManaSourcesToCast(crd.getFirstSpellAbility(), decider))) {
                c = basicManaFixing(decider, fetchList);
            }
            if (c == null) {
                if (fetchList.allMatch(CardPredicates.LANDS)) {
                    // we're only choosing from lands, so get the best land (of those that add basic land types, for Domain)
                    c = ComputerUtilCard.getBestLandAI(DomainLands.bestFetch(decider, fetchList));
                } else {
                    fetchList = CardLists.getNotType(fetchList, "Land");
                    // Prefer to pull a creature, generally more useful for AI.
                    c = chooseCreature(decider, CardLists.filter(fetchList, CardPredicates.CREATURES));
                }
            }
            if (c == null) { // Could not find a creature.
                if (decider.getLife() <= 5) { // Desperate?
                    // Get something AI can cast soon.
                    CardLists.sortByCmcDesc(fetchList);
                    for (Card potentialCard : fetchList) {
                       if (ComputerUtilMana.hasEnoughManaSourcesToCast(potentialCard.getFirstSpellAbility(), decider)) {
                           c = potentialCard;
                           break;
                       }
                    }
                } else {
                    // Get the best card in there.
                    c = ComputerUtilCard.getBestAI(fetchList);
                }
            }
        }
        if (c == null) {
            c = first;
        }
        return c;
    }

    private static CardCollection prefilterOwnListForBounceAnyNum(CardCollection fetchList, Player decider) {
        fetchList = CardLists.filter(fetchList, card -> {
            if (card.isToken()) {
                return false;
            }
            if (card.isCreature() && ComputerUtilCard.isUselessCreature(decider, card)) {
                return true;
            }
            if (card.isEquipped()) {
                return false;
            }
            if (card.isEnchanted()) {
                for (Card enc : card.getEnchantedBy()) {
                    if (enc.getOwner().isOpponentOf(decider)) {
                        return true;
                    }
                }
                return false;
            }
            if (card.hasCounters()) {
                if (card.isPlaneswalker()) {
                    int maxLoyaltyToConsider = AiProfileUtil.getIntProperty(decider, AiProps.BLINK_RELOAD_PLANESWALKER_MAX_LOYALTY);
                    int loyaltyDiff = AiProfileUtil.getIntProperty(decider, AiProps.BLINK_RELOAD_PLANESWALKER_LOYALTY_DIFF);
                    int chance = AiProfileUtil.getIntProperty(decider, AiProps.BLINK_RELOAD_PLANESWALKER_CHANCE);
                    if (MyRandom.percentTrue(chance)) {
                        int curLoyalty = card.getCounters(CounterEnumType.LOYALTY);
                        int freshLoyalty = Integer.parseInt(card.getCurrentState().getBaseLoyalty());
                        if (freshLoyalty - curLoyalty >= loyaltyDiff && curLoyalty <= maxLoyaltyToConsider) {
                            return true;
                        }
                    }
                } else if (card.isCreature() && card.getCounters(CounterEnumType.M1M1) > 0) {
                    return true;
                }
                return false; // TODO: improve for other counters
            } else if (card.isAura()) {
                return false;
            }
            return true;
        });

        return fetchList;
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityAi#confirmAction(forge.game.player.Player, forge.card.spellability.SpellAbility, forge.game.player.PlayerActionConfirmMode, java.lang.String)
     */
    @Override
    public boolean confirmAction(Player player, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        // AI was never asked
        return true;
    }

    @Override
    public Card chooseSingleCard(Player ai, SpellAbility sa, Iterable<Card> options, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        // Called when looking for creature to attach aura or equipment

        if (params.containsKey("Attach")) {
            return AttachAi.attachGeneralAI(ai, sa, (List<Card>)options, !isOptional, (Card) params.get("Attach"), sa.getParam("AILogic"));
        }

        return super.chooseSingleCard(ai, sa, options, isOptional, targetedPlayer, params);
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityAi#chooseSinglePlayer(forge.game.player.Player, forge.card.spellability.SpellAbility, java.util.List)
     */
    @Override
    public Player chooseSinglePlayer(Player ai, SpellAbility sa, Iterable<Player> options, Map<String, Object> params) {
        // Called when attaching Aura to player or adding creature to combat
        if (params != null && params.containsKey("Attacker")) {
            return (Player) ComputerUtilCombat.addAttackerToCombat(sa, (Card) params.get("Attacker"), options);
        }
        return AttachAi.attachToPlayerAIPreferences(ai, sa, true, (List<Player>)options);
    }

    @Override
    protected GameEntity chooseSingleAttackableEntity(Player ai, SpellAbility sa, Iterable<GameEntity> options, Map<String, Object> params) {
        if (params != null && params.containsKey("Attacker")) {
            return ComputerUtilCombat.addAttackerToCombat(sa, (Card) params.get("Attacker"), options);
        }
        // should not be reached
        return super.chooseSingleAttackableEntity(ai, sa, options, params);
    }

    private AiAbilityDecision doSacAndReturnFromGraveLogic(final Player ai, final SpellAbility sa) {
        Card source = sa.getHostCard();
        String definedSac = StringUtils.split(source.getSVar("AIPreference"), "$")[1];

        CardCollection listToSac = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), definedSac, ai, source, sa);
        listToSac.sort(CardLists.CmcComparator);

        CardCollection listToRet = CardLists.filter(ai.getCardsIn(ZoneType.Graveyard), CardPredicates.CREATURES);
        listToRet.sort(CardLists.CmcComparatorInv);

        if (!listToSac.isEmpty() && !listToRet.isEmpty()) {
            Card worstSac = listToSac.getFirst();
            Card bestRet = listToRet.getFirst();

            if (bestRet.getCMC() > worstSac.getCMC()
                    && ComputerUtilCard.evaluateCreature(bestRet) > ComputerUtilCard.evaluateCreature(worstSac)) {
                sa.resetTargets();
                sa.getTargets().add(bestRet);
                source.setSVar("AIPreferenceOverride", "Creature.cmcEQ" + worstSac.getCMC());
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }

        return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
    }

    private AiAbilityDecision doSacAndUpgradeLogic(final Player ai, final SpellAbility sa) {
        if (!ai.getGame().getPhaseHandler().is(PhaseType.MAIN2)) {
            // Should be given a chance to cast other spells as well as to use a previously upgraded creature
            return new AiAbilityDecision(0, AiPlayDecision.WaitForMain2);
        }

        return planSacAndUpgrade(ai, sa) ? new AiAbilityDecision(100, AiPlayDecision.WillPlay)
                : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /**
     * Looks for something to sacrifice that has an upgrade in the library, and if there is one, makes the payment of the
     * sacrifice cost choose among permanents of that mana value.
     *
     * @return false if nothing the AI can sacrifice leads to a card in its library
     */
    public static boolean planSacAndUpgrade(final Player ai, final SpellAbility sa) {
        Card source = sa.getHostCard();
        String logic = sa.getParam("AILogic");
        boolean sacWorst = logic.contains("SacWorst");

        String definedSac = StringUtils.split(source.getSVar("AIPreference"), "$")[1];
        String definedGoal = sa.getParamOrDefault("ChangeType", sa.getParam("Type")); // Spawning Pod seeks a Type$
        if (definedGoal == null) {
            return false;
        }
        boolean anyCMC = !definedGoal.contains(".cmc");

        CardCollection listToSac = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), definedSac, ai, source, sa);
        // only what the cost really accepts: "another artifact" is never Repurposing Bay itself
        if (sa.getPayCosts() != null) {
            for (final CostPart part : sa.getPayCosts().getCostParts()) {
                if (part instanceof CostSacrifice && !part.payCostFromSource()) {
                    listToSac = CardLists.getValidCards(listToSac, part.getType().split(";"), ai, source, sa);
                }
            }
        }
        listToSac.sort(!sacWorst ? CardLists.CmcComparatorInv : CardLists.CmcComparator);

        for (Card sacCandidate : listToSac) {
            int sacCMC = sacCandidate.getCMC();

            int goalCMC = source.hasSVar("X") ? AbilityUtils.calculateAmount(source, source.getSVar("X").replace("Sacrificed$CardManaCost", "Number$" + sacCMC), sa) : sacCMC + 1;
            String curGoal = definedGoal;

            if (!anyCMC) {
                // TODO: improve the detection of X in the "cmc**X" part to avoid clashing with other letters in the definition
                curGoal = definedGoal.replace("X", String.format("%d", goalCMC));
            }

            CardCollection listGoal = CardLists.getValidCards(ai.getCardsIn(ZoneType.Library), curGoal, ai, source, sa);

            if (!anyCMC) {
                listGoal = CardLists.getValidCards(listGoal, curGoal, source.getController(), source, sa);
            } else {
                listGoal = CardLists.getValidCards(listGoal, curGoal + (curGoal.contains(".") ? "+" : ".") + "cmcGE" + goalCMC, source.getController(), source, sa);
            }

            listGoal = CardLists.filter(listGoal, c -> {
                if (c.getType().isLegendary()) {
                    return !ai.isCardInPlay(c.getName());
                }
                return true;
            });

            if (!listGoal.isEmpty()) {
                // make sure we're upgrading sacCMC->goalCMC
                source.setSVar("AIPreferenceOverride", definedSac + (definedSac.contains(".") ? "+" : ".") + "cmcEQ" + sacCMC);
                return true;
            }
        }

        return false;
    }

    public AiAbilityDecision doReturnCommanderLogic(SpellAbility sa, Player ai) {
        @SuppressWarnings("unchecked")
        Map<AbilityKey, Object> originalParams = (Map<AbilityKey, Object>)sa.getReplacingObject(AbilityKey.OriginalParams);
        SpellAbility causeSa = (SpellAbility)originalParams.get(AbilityKey.Cause);
        ZoneType destination = (ZoneType)originalParams.get(AbilityKey.Destination);

        if (destination == ZoneType.Hand) {
            // don't replace since its easier to cast it again
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (originalParams.get(AbilityKey.Affected) instanceof Card c &&
                c.getName().equals("Squee, the Immortal") && (destination == ZoneType.Graveyard || destination == ZoneType.Exile)) {
            // easier to recast it
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // Airbend lets its owner cast the exiled commander for {2}, which beats paying commander tax.
        if (destination == ZoneType.Exile && causeSa != null && causeSa.getApi() == ApiType.Airbend) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // Blink, including a delayed trigger that puts the exiled commander back on the battlefield.
        // The return may be the cause itself (the delayed trigger's execute ability) or a sub-ability
        // of the effect that exiled it. Origin can list more than Exile (Norin uses Exile,Command)
        // and the return can be ChangeZoneAll (Portcullis).
        if (blinksCommanderBack(causeSa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        SpellAbility causeSub = causeSa == null ? null : causeSa.getSubAbility();
        // A delayed trigger whose execute is not a battlefield return is not a blink, so it must not
        // take the self-replacement shortcut below.
        if (causeSub != null && causeSub.getApi() != ApiType.DelayedTrigger
                && sa.getReplacingObject(AbilityKey.Card).equals(causeSa.getHostCard()) && causeSa.getActivatingPlayer().equals(ai)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // Normally we want the commander back in Command zone to recast it later
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * Whether the AI should leave its commander in exile or its graveyard rather than put it into the
     * command zone (CR 903.9a), because it gets the card back without paying commander tax: a pending
     * delayed trigger returns it to the battlefield (Norin the Wary, Portcullis), or its owner may cast
     * it from exile (Airbend).
     */
    public static boolean keepsCommanderOutOfCommandZone(Player ai, Card commander) {
        if (commander.getZone() == null) {
            return false;
        }
        ZoneType zone = commander.getZone().getZoneType();
        if (zone == ZoneType.Exile && !commander.mayPlay(ai).isEmpty()) {
            return true;
        }
        for (Trigger delayed : ai.getGame().getTriggerHandler().getDelayedTriggers()) {
            if (delayed.getTriggerRemembered().contains(commander)) {
                SpellAbility exec = delayed.getOverridingAbility();
                if (isBattlefieldReturn(exec, zone) || (exec != null && isBattlefieldReturn(exec.getSubAbility(), zone))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True when {@code cause} exiles a card only to put it back onto the battlefield. */
    private static boolean blinksCommanderBack(SpellAbility cause) {
        if (cause == null) {
            return false;
        }
        if (isBattlefieldReturn(cause, ZoneType.Exile) || isDelayedBattlefieldReturn(cause)) {
            return true;
        }
        SpellAbility sub = cause.getSubAbility();
        return isBattlefieldReturn(sub, ZoneType.Exile) || isDelayedBattlefieldReturn(sub);
    }

    /** A DelayedTrigger whose execute ability (or that ability's sub-ability) returns from exile. */
    private static boolean isDelayedBattlefieldReturn(SpellAbility sa) {
        if (sa == null || sa.getApi() != ApiType.DelayedTrigger) {
            return false;
        }
        SpellAbility exec = sa.getAdditionalAbility("Execute");
        if (isBattlefieldReturn(exec, ZoneType.Exile)) {
            return true;
        }
        return exec != null && isBattlefieldReturn(exec.getSubAbility(), ZoneType.Exile);
    }

    /** ChangeZone or ChangeZoneAll onto the battlefield whose origin includes {@code from} (Norin lists Exile,Command). */
    private static boolean isBattlefieldReturn(SpellAbility sa, ZoneType from) {
        if (sa == null) {
            return false;
        }
        ApiType api = sa.getApi();
        if (api != ApiType.ChangeZone && api != ApiType.ChangeZoneAll) {
            return false;
        }
        if (!"Battlefield".equals(sa.getParam("Destination"))) {
            return false;
        }
        String origin = sa.getParam("Origin");
        return origin != null && ZoneType.listValueOf(origin).contains(from);
    }

    public static AiAbilityDecision doExileCombatThreatLogic(final Player aiPlayer, final SpellAbility sa) {
        final Combat combat = aiPlayer.getGame().getCombat();

        if (combat == null) {
            return new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
        }

        Card choice = null;
        int highestEval = -1;
        if (combat.getAttackingPlayer().isOpponentOf(aiPlayer)) {
            for (Card attacker : combat.getAttackers()) {
                if (sa.canTarget(attacker)) {
                    int eval = ComputerUtilCard.evaluateCreature(attacker);
                    if (combat.isUnblocked(attacker)) {
                        eval += 100; // TODO: make this smarter
                    }
                    if (eval > highestEval) {
                        highestEval = eval;
                        choice = attacker;
                    }
                }
            }
        } else {
            // either the current AI player or one of its teammates is attacking, the opponent(s) are blocking
            for (Card blocker : combat.getAllBlockers()) {
                if (sa.canTarget(blocker)) {
                    if (blocker.getController().isOpponentOf(aiPlayer)) { // TODO: unnecessary sanity check?
                        int eval = ComputerUtilCard.evaluateCreature(blocker);
                        if (eval > highestEval) {
                            highestEval = eval;
                            choice = blocker;
                        }
                    }
                }
            }
        }

        if (choice != null) {
            sa.getTargets().add(choice);
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
    }

    public static Card doExilePreferenceLogic(final Player aiPlayer, final SpellAbility sa, CardCollection fetchList) {
        // Filter by preference. If nothing is preferred, choose the best/worst/random target for the opponent
        // or for the AI depending on the settings. This logic must choose at least something if at all possible,
        // since it's called from chooseSingleCard.
        if (fetchList.isEmpty()) {
            return null; // there was nothing to choose at all
        }

        final Card host = sa.getHostCard();
        final String logic = sa.getParamOrDefault("AILogic", "");
        final String valid = logic.split(":")[1];
        final boolean isCurse = logic.contains("Curse");
        final boolean isOwnOnly = logic.contains("OwnOnly");
        final boolean isWorstChoice = logic.contains("Worst");
        final boolean isRandomChoice = logic.contains("Random");

        if (logic.endsWith("HighestCMC")) {
            return ComputerUtilCard.getMostExpensivePermanentAI(fetchList);
        } else if (logic.contains("MostProminent")) {
            CardCollection scanList = new CardCollection();
            if (logic.endsWith("OwnType")) {
                scanList.addAll(aiPlayer.getCardsIn(ZoneType.Library));
                scanList.addAll(aiPlayer.getCardsIn(ZoneType.Hand));
            } else if (logic.endsWith("OppType")) {
                // this assumes that the deck list is known to the AI before the match starts,
                // so it's possible to figure out what remains in library/hand if you know what's
                // in graveyard, exile, etc.
                scanList.addAll(aiPlayer.getOpponents().getCardsIn(ZoneType.Library));
                scanList.addAll(aiPlayer.getOpponents().getCardsIn(ZoneType.Hand));
            }

            if (logic.contains("NonLand")) {
                scanList = CardLists.filter(scanList, CardPredicates.NON_LANDS);
            }

            if (logic.contains("NonExiled")) {
                CardCollection exiledBy = new CardCollection();
                for (Card exiled : aiPlayer.getGame().getCardsIn(ZoneType.Exile)) {
                    if (exiled.getExiledWith() != null && exiled.getExiledWith().getName().equals(host.getName())) {
                        exiledBy.add(exiled);
                    }
                }
                scanList = CardLists.filter(scanList, card -> {
                    if (exiledBy.isEmpty()) {
                        return true;
                    }
                    for (Card c : exiledBy) {
                        return !c.getType().sharesCardTypeWith(card.getType());
                    }
                    return true;
                });
            }

            Set<CardType.CoreType> presentTypes = aiPlayer.getGame().getCardsIn(ZoneType.Graveyard).stream().flatMap(inGrave -> inGrave.getType().getCoreTypes().stream()).collect(Collectors.toSet());
            final CardType.CoreType determinedMaxType = scanList.stream().flatMap(c -> c.getType().getCoreTypes().stream()).filter(presentTypes::contains)
                    .collect(Collectors.groupingBy(ct -> ct, Collectors.counting()))
                    .entrySet().stream().max(Entry.comparingByValue()).orElse(Map.entry(CardType.CoreType.Land, 0l)).getKey();
            CardCollection preferredList = CardLists.filter(fetchList, card -> card.getType().hasType(determinedMaxType));
            CardCollection preferredOppList = CardLists.filter(preferredList, CardPredicates.isControlledByAnyOf(aiPlayer.getOpponents()));

            if (!preferredOppList.isEmpty()) {
                return Aggregates.random(preferredOppList);
            }
            if (!preferredList.isEmpty()) {
                return Aggregates.random(preferredList);
            }

            return Aggregates.random(fetchList);
        }

        CardCollection preferredList = CardLists.filter(fetchList, card -> {
            boolean playerPref = true;
            if (isCurse) {
                playerPref = card.getController().isOpponentOf(aiPlayer);
            } else if (isOwnOnly) {
                playerPref = card.getController().equals(aiPlayer) || !card.getController().isOpponentOf(aiPlayer);
            }

            if (!playerPref) {
                return false;
            }

            return card.isValid(valid, aiPlayer, host, sa); // for things like ExilePreference:Land.Basic
        });

        if (!preferredList.isEmpty()) {
            if (isRandomChoice) {
                return Aggregates.random(preferredList);
            }
            return isWorstChoice ? ComputerUtilCard.getWorstAI(preferredList) : ComputerUtilCard.getBestAI(preferredList);
        } else {
            if (isRandomChoice) {
                return Aggregates.random(preferredList);
            }
            return isWorstChoice ? ComputerUtilCard.getWorstAI(fetchList) : ComputerUtilCard.getBestAI(fetchList);
        }
    }

    private static boolean doExileSpellLogic(final Player ai, final SpellAbility sa, final boolean mandatory) {
        List<ApiType> dangerousApi = null;
        CardCollection spells = new CardCollection(ai.getGame().getStackZone().getCards());
        Collections.reverse(spells);
        if (!mandatory && !spells.isEmpty()) {
            spells = spells.subList(0, 1);
            spells = ComputerUtil.filterAITgts(sa, ai, spells, true);
            dangerousApi = Arrays.asList(ApiType.DealDamage, ApiType.DamageAll, ApiType.Destroy, ApiType.DestroyAll, ApiType.Sacrifice, ApiType.SacrificeAll);
        }

        for (Card c : spells) {
            SpellAbility topSA = ai.getGame().getStack().getSpellMatchingHost(c);
            if (topSA != null && (dangerousApi == null ||
                    (dangerousApi.contains(topSA.getApi()) && topSA.getActivatingPlayer().isOpponentOf(ai)))
                    && sa.canTarget(topSA)) {
                sa.resetTargets();
                sa.getTargets().add(topSA);
                return sa.isTargetNumberValid();
            }
        }
        return false;
    }

    private static CardCollection getSafeTargetsIfUnlessCostPaid(Player ai, SpellAbility sa, Iterable<Card> potentialTgts) {
        // Determines if the controller of each potential target can negate the ChangeZone effect
        // by paying the Unless cost. Returns the list of targets that can be saved that way.
        final Card source = sa.getHostCard();
        final CardCollection canBeSaved = new CardCollection();

        for (Card potentialTgt : potentialTgts) {
            String unlessCost = sa.hasParam("UnlessCost") ? sa.getParam("UnlessCost").trim() : null;

            if (unlessCost != null && !unlessCost.endsWith(">")) {
                Player opp = potentialTgt.getController();
                int usableManaSources = ComputerUtilMana.getAvailableManaEstimate(opp);

                int toPay;
                if (unlessCost.equals("X") && sa.getSVar(unlessCost).equals("Count$xPaid")) {
                    toPay = ComputerUtilCost.setMaxXValue(sa, ai, true);
                } else {
                    toPay = AbilityUtils.calculateAmount(source, unlessCost, sa);
                }

                if (toPay == 0 || toPay <= usableManaSources) {
                    canBeSaved.add(potentialTgt);
                }
            }
        }

        return canBeSaved;
    }

    private static void rememberBouncedThisTurn(Player ai, Card c) {
        AiCardMemory.rememberCard(ai, c, AiCardMemory.MemorySet.BOUNCED_THIS_TURN);
    }

    private static boolean isBouncedThisTurn(Player ai, Card c) {
        return AiCardMemory.isRememberedCard(ai, c, AiCardMemory.MemorySet.BOUNCED_THIS_TURN);
    }

    private static Card doBounceOwnTriggerLogic(Player ai, SpellAbility sa, CardCollection choices) {
        CardCollection unprefChoices = CardLists.filter(choices, c -> !c.isToken() && c.getOwner().equals(ai));
        // TODO check for threatened cards
        CardCollection prefChoices = CardLists.filter(unprefChoices, c -> c.hasETBTrigger(false));
        if (!prefChoices.isEmpty()) {
            return ComputerUtilCard.getBestAI(prefChoices);
        }
        if (!unprefChoices.isEmpty() && sa.getSubAbility() != null) {
            // some extra benefit like First Responder
            return ComputerUtilCard.getWorstAI(unprefChoices);
        }
        return null;
    }

    private static Card considerRamp(Player ai, SpellAbility sa, CardCollection choices, Card keycardFound) {
        // For cards that might fetch a land or other things, but really might need the land right now.
        // Do a rough check of available mana sources (lands on battlefield, other mana producers on battlefield,
        // and lands in hand) to decide whether to prioritize fetching a land.

        // Count non-land permanents on the battlefield that produce mana (e.g. mana rocks, dorks)
        int manaProducers = 0;
        for (Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (!c.getManaAbilities().isEmpty()) {
                manaProducers++;
            }
        }

        // Count lands in hand (they represent future mana sources we expect to play)
        int landsInHand = CardLists.filter(ai.getCardsIn(ZoneType.Hand), CardPredicates.LANDS).size();

        int totalManaSources = manaProducers + landsInHand;

        // Base threshold: below this many total mana sources we should prioritize getting a land
        int threshold = 4;

        // If we have a keycard target, also make sure we'll eventually have enough mana to cast it.
        // If the keycard's CMC is further than one land drop away from our current sources, keep ramping.
        if (keycardFound != null && keycardFound.getCMC() > totalManaSources + 1) {
            threshold = Math.max(threshold, keycardFound.getCMC() - 1);
        }

        // If we are below the threshold, look for a land in the available choices and prefer it
        if (totalManaSources < threshold) {
            Card manaFixing = basicManaFixing(ai, choices);
            if (manaFixing != null) {
                return manaFixing;
            }
        }

        // We have enough mana sources — let the caller use keycardFound (may be null, triggering fallthrough)
        return keycardFound;
    }

    @Override
    public boolean willPayUnlessCost(Player payer, SpellAbility sa, Cost cost, boolean alreadyPaid, FCollectionView<Player> payers) {
        final Card host = sa.getHostCard();

        int lifeLoss = 0;
        if (cost.hasSpecificCostType(CostDamage.class)) {
            if (!payer.canLoseLife()) {
                return true;
            }
            CostDamage damageCost = cost.getCostPartByType(CostDamage.class);
            lifeLoss = ComputerUtilCombat.predictDamageTo(payer, damageCost.getAbilityAmount(sa), host, false);
            if (lifeLoss == 0) {
                return true;
            }
        } else if (cost.hasSpecificCostType(CostPayLife.class)) {
            CostPayLife lifeCost = cost.getCostPartByType(CostPayLife.class);
            lifeLoss = lifeCost.getAbilityAmount(sa);
        }

        for (Card c : AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa)) {
            if (c.isToken()) {
                return false;
            }
            if (!c.isCreature() || c.getBasePower() < lifeLoss || payer.getLife() < lifeLoss * 2) { // costs use either pay 3 life or deal 3 damage
                return false;
            }
        }

        return super.willPayUnlessCost(payer, sa, cost, alreadyPaid, payers);
    }
}
