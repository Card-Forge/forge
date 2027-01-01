package forge.ai;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import forge.card.MagicColor;
import forge.game.GameObject;
import forge.game.ability.ApiType;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;

import com.google.common.collect.Lists;
import com.google.common.collect.Sets;

import forge.ai.AiCardMemory.MemorySet;
import forge.ai.ability.AnimateAi;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityUtils;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.*;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.Spell;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetChoices;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.IterableUtil;
import forge.util.TextUtil;

public class ComputerUtilCost {

    /**
     * A cost that exiles other cards from the hand (Soul Spike, Force of Will, evoke) is not paid with a card that can be cast
     * right now: Soul Spike exiled Fatal Push, which killed the same mana dork for one mana. A card that is not castable in
     * the current game state (the only Swamp is tapped, wrong timing) is a fair price, which keeps the emergency plays.
     */
    public static boolean checkExileFromHandCost(final Player ai, final Cost cost, final Card source, final SpellAbility sa) {
        if (cost == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (!(part instanceof CostExile) || part.payCostFromSource()) {
                continue;
            }
            final CostExile exile = (CostExile) part;
            if (exile.zoneRestriction != 1 || !exile.getFrom().contains(ZoneType.Hand)) {
                continue;
            }
            final CardCollection chosen = ComputerUtil.chooseExileFrom(ai, exile, source, part.getAbilityAmount(sa), sa, false);
            if (chosen == null) {
                continue; // not payable at all: the cost check of the play says so
            }
            for (final Card c : chosen) {
                if (canBeCastNow(ai, c, source)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Whether any way of casting the card is usable right now: its spells and their alternative costs (Snuff Out for 4 life
     * with a Swamp, evoke), each with its conditions and additional costs.
     *
     * @param source the spell that wants to exile the card; it will be on the stack, so it cannot pay for that other card
     */
    private static boolean canBeCastNow(final Player ai, final Card c, final Card source) {
        for (final SpellAbility option : c.getAllPossibleAbilities(ai, true)) {
            if (!option.isSpell()) {
                continue;
            }
            for (final SpellAbility ab : GameActionUtil.getAdditionalCostSpell(option)) {
                ab.setActivatingPlayer(ai);
                // castable now: the timing and restrictions, the whole cost (additional costs, not just the mana) and, for a
                // spell that must target, something its own AI would aim it at in the current game state
                if (ab.canPlay() && canPayCost(ab, ai, false) && canPayFromHandWithout(ai, ab, source)
                        && aiWouldCastNow(ab, ai)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether the parts of the cost that take other cards from the hand can be paid without {@code excluded}. Otherwise two
     * evoke creatures would each count as castable by exiling the other, and neither could ever be evoked.
     */
    private static boolean canPayFromHandWithout(final Player ai, final SpellAbility ab, final Card excluded) {
        for (final CostPart part : ab.getPayCosts().getCostParts()) {
            if (part.payCostFromSource()) {
                continue;
            }
            final boolean exilesFromHand = part instanceof CostExile && ((CostExile) part).zoneRestriction == 1
                    && ((CostExile) part).getFrom().contains(ZoneType.Hand);
            if (!exilesFromHand && !(part instanceof CostDiscard)) {
                continue;
            }
            final String type = part.getType();
            if ("Hand".equals(type) || "Random".equals(type) || type.contains("+with")) {
                continue; // not a plain choice of cards: left to the cost check above
            }
            final CardCollection others = new CardCollection(ai.getCardsIn(ZoneType.Hand));
            others.remove(excluded);
            others.remove(ab.getHostCard());
            if (CardLists.getValidCards(others, type.split(";"), ai, ab.getHostCard(), ab).size() < part.getAbilityAmount(ab)) {
                return false;
            }
        }
        return true;
    }

    /** Set while one spell's AI is asked about another: a pitch spell asking about a pitch spell must not ask back forever. */
    private static final ThreadLocal<Boolean> ASKING = new ThreadLocal<>();

    /**
     * A spell that has to target is only worth keeping when its own AI would cast it now: there is a legal target that is worth
     * it (Fatal Push needs a creature with mana value 2 or less, 4 with revolt). The AI of the spell reads its script, so this
     * does not read any param itself.
     */
    private static boolean aiWouldCastNow(final SpellAbility ab, final Player ai) {
        if (!ab.usesTargeting() || ab.getMinTargets() <= 0) {
            return true;
        }
        if (Boolean.TRUE.equals(ASKING.get())) {
            return false;
        }
        ASKING.set(true);
        try {
            return SpellApiToAi.Converter.get(ab).canPlayWithSubs(ai, ab).willingToPlay();
        } catch (final RuntimeException e) {
            return true; // not known: the card stays protected
        } finally {
            ab.resetTargets();
            ASKING.remove();
        }
    }

    public static boolean checkExileFromGraveCost(final Cost cost, final Player payer, final SpellAbility sa) {
        CardCollection payingCards = new CardCollection();
        int needed = 0;
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostExile) {
                if (part.payCostFromSource()) {
                    continue;
                }
                int amt = part.getAbilityAmount(sa);
                needed += amt;
                CardCollection toAdd = ComputerUtil.chooseExileFrom(payer, (CostExile) part, sa.getHostCard(), amt, sa, true);
                if (toAdd != null) {
                    payingCards.addAll(toAdd);
                }
            }
        }
        if (payingCards.size() < needed) {
            return false;
        }
        return true;
    }

    /**
     * Check add m1 m1 counter cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @return true, if successful
     */
    public static boolean checkAddM1M1CounterCost(final Cost cost, final Card source) {
        if (cost == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostPutCounter addCounter) {
                final CounterType type = addCounter.getCounter();

                if (type.is(CounterEnumType.M1M1)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Check remove counter cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @return true, if successful
     */
    public static boolean checkRemoveCounterCost(final Cost cost, final Card source, final SpellAbility sa) {
        if (cost == null) {
            return true;
        }
        final AiCostDecision decision = new AiCostDecision(sa.getActivatingPlayer(), sa, false);
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostRemoveCounter remCounter) {
                final CounterType type = remCounter.counter;
                if (type == null) {
                    // any kind of counter: AiCostDecision can't choose which to remove
                    return false;
                }
                if (!part.payCostFromSource()) {
                    if (type.is(CounterEnumType.P1P1)) {
                        return false;
                    }
                    continue;
                }

                // even if it can be paid, removing zero counters should not be done.
                if (part.payCostFromSource() && source.getCounters(type) <= 0) {
                    return false;
                }

                // ignore Loyality abilities with Zero as Cost
                if (!type.is(CounterEnumType.LOYALTY)) {
                    PaymentDecision pay = decision.visit(remCounter);
                    if (pay == null || pay.counterTable.totalValues() <= 0) {
                        return false;
                    }
                }

                //don't kill the creature
                if (type.is(CounterEnumType.P1P1) && source.getLethalDamage() <= 1
                        && !source.hasKeyword(Keyword.UNDYING)) {
                    return false;
                }
            } else if (part instanceof CostRemoveAnyCounter remCounter) {
                PaymentDecision pay = decision.visit(remCounter);
                return pay != null;
            }
        }
        return true;
    }

    /**
     * Check discard cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @return true, if successful
     */
    public static boolean checkDiscardCost(final Player ai, final Cost cost, final Card source, SpellAbility sa) {
        if (cost == null) {
            return true;
        }

        CardCollection hand = new CardCollection(ai.getCardsIn(ZoneType.Hand));

        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostDiscard disc) {
                final String type = disc.getType();
                final CardCollection typeList;
                int num;
                if (type.equals("Hand")) {
                    typeList = hand;
                    num = hand.size();
                } else {
                    if (type.equals("CARDNAME")) {
                        if (source.getAbilityText().contains("Bloodrush")) {
                            continue;
                        }
                        if (ai.getGame().getPhaseHandler().is(PhaseType.END_OF_TURN, ai)
                                && !ai.isUnlimitedHandSize() && ai.getCardsIn(ZoneType.Hand).size() > ai.getMaxHandSize()) {
                            // Better do something than just discard stuff
                            return true;
                        }
                        // a card that cannot be cast any time soon is worth more as its own ability (Waker of Waves, seven
                        // mana with three lands); cycling has its own decision
                        if (sa != null && !sa.isCycling() && source.isInZone(ZoneType.Hand) && !source.isLand()
                                && source.getCMC() > ai.getLandsInPlay().size() + 1) {
                            continue;
                        }
                        return false;
                    }
                    typeList = CardLists.getValidCards(hand, type, source.getController(), source, sa);
                    if (typeList.size() > ai.getMaxHandSize()) {
                        continue;
                    }
                    num = AbilityUtils.calculateAmount(source, disc.getAmount(), sa);
                }
                for (int i = 0; i < num; i++) {
                    Card pref = ComputerUtil.getCardPreference(ai, source, "DiscardCost", typeList);
                    if (pref == null) {
                        return false;
                    }
                    if (pref.hasKeyword(Keyword.MADNESS) && ai.getController() instanceof PlayerControllerAi
                            && !((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai).combos.madnessDiscardAllowed(ai, sa)) {
                        return false; // a madness card is only thrown away inside the madness window
                    }
                    typeList.remove(pref);
                    hand.remove(pref);
                }
            }
        }
        return true;
    }

    /**
     * Check life cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @param remainingLife
     *            the remaining life
     * @return true, if successful
     */
    public static boolean checkDamageCost(final Player ai, final Cost cost, final Card source, final int remainingLife, final SpellAbility sa) {
        if (cost == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostDamage pay) {
                int realDamage = ComputerUtilCombat.predictDamageTo(ai, pay.getAbilityAmount(sa), source, false);
                if (ai.getLife() - realDamage < remainingLife
                        && realDamage > 0 && !ai.cantLoseForZeroOrLessLife()
                        && ai.canLoseLife()) {
                    return false;
                }
                if (source.getName().equals("Skullscorch") && ai.getCardsIn(ZoneType.Hand).size() < 2) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Check life cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @param remainingLife
     *            the remaining life
     * @param sourceAbility TODO
     * @return true, if successful
     */
    public static boolean checkLifeCost(final Player ai, final Cost cost, final Card source, int remainingLife, SpellAbility sourceAbility) {
        if (cost == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostPayLife payLife) {
                int amount = payLife.getAbilityAmount(sourceAbility);

                // check if there's override for the remainingLife threshold
                if (sourceAbility != null && ai.isAI() && sourceAbility.hasParam("AILifeThreshold")) {
                    remainingLife = Integer.parseInt(sourceAbility.getParam("AILifeThreshold"));
                }

                if (ai.getLife() - amount < remainingLife && !ai.cantLoseForZeroOrLessLife()) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * The life the AI keeps when an activated ability costs it life: the script's AILifeThreshold, else the default
     * (what {@link #checkLifeCost} is given for a PayLife cost; Phyrexian mana paid with life has to respect it too).
     */
    public static int lifeToKeep(final SpellAbility sa, final int defaultLife) {
        if (sa != null && sa.hasParam("AILifeThreshold")) {
            try {
                return Integer.parseInt(sa.getParam("AILifeThreshold"));
            } catch (final NumberFormatException e) {
                return defaultLife;
            }
        }
        return defaultLife;
    }

    public static boolean checkForManaSacrificeCost(final Player ai, final Cost cost, final SpellAbility sourceAbility, final boolean effect) {
        // TODO cheating via autopay can still happen, need to get the real ai player from controlledBy
        if (cost == null || !ai.isAI()) {
            return true;
        }
        // remembered only once every part is known to be payable
        final CardCollection chosen = new CardCollection();
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostSacrifice) {
                CardCollection list = new CardCollection();
                final CardCollection exclude = new CardCollection(chosen);
                if (AiCardMemory.getMemorySet(ai, MemorySet.PAYS_SAC_COST) != null) {
                    exclude.addAll(AiCardMemory.getMemorySet(ai, MemorySet.PAYS_SAC_COST));
                }
                if (part.payCostFromSource()) {
                    list.add(sourceAbility.getHostCard());
                } else if (part.getType().equals("OriginalHost")) {
                    list.add(sourceAbility.getOriginalHost());
                } else if (part.getAmount().equals("All")) {
                    // Does the AI want to use Sacrifice All?
                    return false;
                } else {
                    int c = part.getAbilityAmount(sourceAbility);
                    final AiController aic = ((PlayerControllerAi)ai.getController()).getAi();
                    CardCollectionView choices = aic.chooseSacrificeType(part.getType(), sourceAbility, effect, c, exclude);
                    if (choices != null) {
                        list.addAll(choices);
                    }
                }
                list.removeAll(exclude);
                if (list.isEmpty()) {
                    return false;
                }
                // multiple sacrifice parts must reserve distinct permanents
                chosen.addAll(list);
            }
        }
        for (final Card choice : chosen) {
            AiCardMemory.rememberCard(ai, choice, MemorySet.PAYS_SAC_COST);
        }
        return true;
    }

    /**
     * Check creature sacrifice cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @return true, if successful
     */
    public static boolean checkCreatureSacrificeCost(final Player ai, final Cost cost, final Card source, final SpellAbility sourceAbility) {
        if (cost == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostSacrifice sac) {
                final int amount = AbilityUtils.calculateAmount(source, sac.getAmount(), sourceAbility);

                if (sac.payCostFromSource() && source.isCreature()) {
                    return false;
                }
                final String type = sac.getType();

                if (type.equals("CARDNAME")) {
                    continue;
                }

                final CardCollection sacList = new CardCollection();
                CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), type.split(";"), source.getController(), source, sourceAbility);

                // don't sacrifice the card we're pumping
                typeList = paymentChoicesWithoutTargets(typeList, sourceAbility, ai);

                int count = 0;
                while (count < amount) {
                    Card prefCard = ComputerUtil.getCardPreference(ai, source, "SacCost", typeList);
                    if (prefCard == null) {
                        return false;
                    }
                    sacList.add(prefCard);
                    typeList.remove(prefCard);
                    count++;
                }
            }
        }
        return true;
    }

    /**
     * Check sacrifice cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @param important
     *            is the gain important enough?
     * @return true, if successful
     */
    public static boolean checkSacrificeCost(final Player ai, final Cost cost, final Card source, final SpellAbility sourceAbility, final boolean important) {
        if (cost == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostSacrifice sac) {
                if (sac.payCostFromSource()) {
                    if (ComputerUtil.sacrificePunished(ai, source)) {
                        return false; // the sacrifice is punished (Bloodroot Apothecary's poison)
                    }
                    // Mistcaller: giving up the source is the point when it answers an opponent's creature entering without being cast
                    if (sourceAbility != null && "NonCastCreature".equals(sourceAbility.getParam("AILogic"))
                            && forge.ai.ability.EffectAi.opponentPutsCreatureOntoBattlefield(ai)) {
                        continue;
                    }
                    if (!important) {
                        return false;
                    }
                    if (!CardLists.filterControlledBy(source.getEnchantedBy(), source.getController()).isEmpty()) {
                        return false;
                    }
                    // Vampire Hexmage: giving up the source is the point when it frees an impending permanent or the like
                    if (sourceAbility != null && forge.ai.ability.CountersRemoveAi.worthwhileOwnTarget(ai, sourceAbility) != null) {
                        continue;
                    }
                    if (source.isCreature()) {
                        // e.g. Sakura-Tribe Elder
                        final Combat combat = ai.getGame().getCombat();
                        final boolean beforeNextTurn = ai.getGame().getPhaseHandler().is(PhaseType.END_OF_TURN) && ai.getGame().getPhaseHandler().isPlayerNextTurn(ai) && ComputerUtilCard.evaluateCreature(source) <= 150;
                        final boolean creatureInDanger = ComputerUtil.predictCreatureWillDieThisTurn(ai, source, sourceAbility, false)
                                && !ComputerUtilCombat.willOpposingCreatureDieInCombat(ai, source, combat);
                        final int lifeThreshold = AiProfileUtil.getIntProperty(ai, AiProps.AI_IN_DANGER_THRESHOLD);
                        final boolean aiInDanger = ai.getLife() <= lifeThreshold && ai.canLoseLife() && !ai.cantLoseForZeroOrLessLife();
                        if (creatureInDanger && (!ComputerUtilCombat.isDangerousToSacInCombat(ai, source, combat)
                                || preventsCombatDamage(sourceAbility))) {
                            return true;
                        } else if (aiInDanger || !beforeNextTurn) {
                            return false;
                        }
                    }
                    continue;
                }

                String type = sac.getType();
                boolean differentNames = false;
                if (type.contains("+WithDifferentNames")) {
                    type = type.replace("+WithDifferentNames", "");
                    differentNames = true;
                }

                CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), type.split(";"), source.getController(), source, sourceAbility);
                if (differentNames) {
                    // drives which cards get sacrificed on a scoring tie, so its order must not depend on Card
                    // identity hashCode (which varies per JVM run)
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

                final int amount = AbilityUtils.calculateAmount(source, sac.getAmount(), sourceAbility);
                // don't sacrifice the card we're pumping
                typeList = paymentChoicesWithoutTargets(typeList, sourceAbility, ai);

                int count = 0;
                while (count < amount) {
                    Card prefCard = ComputerUtil.getCardPreference(ai, source, "SacCost", typeList, sourceAbility);
                    if (prefCard == null) {
                        return false;
                    }
                    typeList.remove(prefCard);
                    count++;
                }
            }
        }
        return true;
    }

    /**
     * Check sacrifice cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @return true, if successful
     */
    public static boolean checkSacrificeCost(final Player ai, final Cost cost, final Card source, final SpellAbility sourceAbility) {
        return checkSacrificeCost(ai, cost, source, sourceAbility, true);
    }

    public static boolean isSacrificeSelfCost(final Cost cost) {
        if (cost == null) {
            return false;
        }
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostSacrifice && part.payCostFromSource()) {
                return true;
            }
        }
        return false;
    }

    /** A Fog prevents all combat damage; a bounded PreventDamage shield may not stop trample. */
    public static boolean preventsCombatDamage(final SpellAbility sa) {
        for (SpellAbility ability = sa; ability != null; ability = ability.getSubAbility()) {
            if (ability.getApi() == ApiType.Fog && ability.metConditions()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Check TapType cost.
     *
     * @param cost
     *            the cost
     * @param source
     *            the source
     * @return true, if successful
     */
    public static boolean checkTapTypeCost(final Player ai, final Cost cost, final Card source, final SpellAbility sa, final Collection<Card> alreadyTapped) {
        if (cost == null) {
            return true;
        }
        // alreadyTapped is only changed once every part is known to be payable
        final CardCollection chosen = new CardCollection();
        boolean usesSource = false;
        for (final CostPart part : cost.getCostParts()) {
            if (part instanceof CostTapType) {
                String type = part.getType();

                // "tap any number of creatures with total power N or more" costs (e.g. Crew, Saddle, Teamwork)
                // have the amount "Any", so check them the same way AiCostDecision pays them
                if (type.contains("+withTotalPowerGE")) {
                    String totalP = type.split("withTotalPowerGE")[1];
                    type = TextUtil.fastReplace(type, TextUtil.concatNoSpace("+withTotalPowerGE", totalP), "");
                    CardCollection exclude = new CardCollection(chosen);
                    /*
                     * Only crew with creatures weaker than vehicle
                     *
                     * Possible improvements:
                     * - block against evasive (flyers, intimidate, etc.)
                     * - break board stall by racing with evasive vehicle
                     */
                    if (sa.isCrew()) {
                        Card vehicle = AnimateAi.becomeAnimated(source, sa);
                        final int vehicleValue = ComputerUtilCard.evaluateCreature(vehicle);
                        exclude.addAll(CardLists.filter(CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), type.split(";"), source.getController(), source, sa),
                                c -> ComputerUtilCard.evaluateCreature(c) >= vehicleValue)); // exclude creatures >= vehicle
                    }
                    if (alreadyTapped != null) {
                        exclude.addAll(alreadyTapped);
                    }
                    if (sa != null) {
                        exclude.addAll(sa.getTappedForConvoke());
                    }
                    CardCollection tapChoices = ComputerUtil.chooseTapTypeAccumulatePower(ai, type, sa, sa.isCrew() || !((CostTapType) part).canTapSource, Integer.parseInt(totalP), exclude);
                    if (tapChoices == null) {
                        return false;
                    }
                    chosen.addAll(tapChoices);
                    continue;
                }

                // check if we have a valid card to tap (e.g. Jaspera Sentinel)
                Integer c = part.convertAmount();
                if (c == null) {
                    c = AbilityUtils.calculateAmount(source, part.getAmount(), sa);
                }
                CardCollection exclude = new CardCollection(chosen);
                if (alreadyTapped != null) {
                    exclude.addAll(alreadyTapped);
                }
                if (sa != null) {
                    exclude.addAll(sa.getTappedForConvoke());
                }
                // trying to produce mana that includes tapping source that will already be tapped
                if (exclude.contains(source) && cost.hasTapCost()) {
                    return false;
                }
                // if we want to pay for an ability with tapping the source can't be chosen
                if (sa.getPayCosts().hasTapCost()) {
                    exclude.add(sa.getHostCard());
                }
                CardCollection tapChoices = ComputerUtil.chooseTapType(ai, type, source, cost.hasTapCost(), c, exclude, sa);
                if (tapChoices == null) {
                    return false;
                }
                chosen.addAll(tapChoices);
                // if manasource gets tapped to produce it also can't help paying another
                usesSource = cost.hasTapCost();
            }
        }
        if (alreadyTapped != null) {
            alreadyTapped.addAll(chosen);
            if (usesSource) {
                alreadyTapped.add(source);
            }
        }
        return true;
    }

    // Rough estimate whether the opponents' creatures could attack the planeswalker for its loyalty next turn,
    // when our untapped creatures block the strongest attackers they can while accounting for menace & trample.
    public static boolean isPlaneswalkerThreatened(final Player ai, final Card pw) {
        return isPlaneswalkerThreatened(ai, pw, pw.getCurrentLoyalty());
    }
    public static boolean isPlaneswalkerThreatened(final Player ai, final Card pw, final int loyalty) {
        List<Card> attackers = CardLists.filter(ai.getOpponents().getCreaturesInPlay(), c -> ComputerUtilCombat.canAttackNextTurn(c, pw));
        attackers.sort(Comparator.comparingInt(c -> -ComputerUtilCombat.damageIfUnblocked(c, pw, null, false)));
        List<Card> blockers = CardLists.filter(ai.getCreaturesInPlay(), Card::isUntapped);

        int damage = 0;
        for (Card attacker : attackers) {
            int attackerDamage = ComputerUtilCombat.damageIfUnblocked(attacker, pw, null, false);
            List<Card> canBlock = CardLists.filter(blockers, b -> CombatUtil.canBlock(attacker, b));
            int needed = Math.max(1, CombatUtil.getMinNumBlockersForAttacker(attacker, ai));
            if (canBlock.size() < needed) {
                damage += attackerDamage;
                continue;
            }
            List<Card> chosen = canBlock.subList(0, needed);
            if (attacker.hasKeyword(Keyword.TRAMPLE)) {
                int absorbed = attacker.hasKeyword(Keyword.DEATHTOUCH) ? needed : Aggregates.sum(chosen, Card::getLethalDamage);
                damage += Math.max(0, attackerDamage - absorbed);
            }
            blockers.removeAll(chosen);
        }
        return damage >= loyalty;
    }

    /**
     * <p>
     * canPayCost.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param payer
     *            a {@link forge.game.player.Player} object.
     * @return a boolean.
     */
    /**
     * Whether the {T} or {Q} of an activated ability can still be paid by its own source: a tapped or summoning-sick
     * Prodigal Sorcerer, Samite Healer or Ley Druid cannot. This is a question about the state of the source alone, so
     * it can be asked before the (heavier) API check: that one answers "can't play" for such an ability, which the
     * rollouts' discovery treats as a play to weigh, and the ability was then used again and again.
     */
    public static boolean canPaySourceStateCost(final SpellAbility sa, final Player payer) {
        final Cost cost = sa == null ? null : sa.getPayCosts();
        if (cost == null || !sa.isActivatedAbility() || sa.isCopied() || sa.getHostCard() == null) {
            return true;
        }
        for (final CostPart part : cost.getCostParts()) {
            if ((part instanceof CostTap || part instanceof CostUntap) && !part.canPay(sa, payer, false)) {
                return false;
            }
        }
        return true;
    }

    public static boolean canPayCost(final SpellAbility sa, final Player payer, final boolean effect) {
        return canPayCost(sa.getPayCosts(), sa, payer, effect);
    }
    public static boolean canPayCost(final Cost cost, final SpellAbility sa, final Player payer, final boolean effect) {
        if (sa.getActivatingPlayer() == null) {
            sa.setActivatingPlayer(payer); // complaints on NPE had came before this line was added.
        }

        // Check for stuff like Nether Void
        int extraManaNeeded = 0;
        if (!effect) {
            boolean cannotBeCountered = !sa.isCounterableBy(null);

            if (sa instanceof Spell) {
                for (Card c : payer.getGame().getCardsIn(ZoneType.Battlefield)) {
                    final String snem = c.getSVar("AI_SpellsNeedExtraMana");
                    if (!StringUtils.isBlank(snem)) {
                        if (cannotBeCountered && c.getName().equals("Nether Void")) {
                            continue;
                        }
                        String[] parts = TextUtil.split(snem, ' ');
                        boolean meetsRestriction = parts.length == 1 || payer.isValid(parts[1], c.getController(), c, sa);
                        if(!meetsRestriction)
                            continue;

                        if (StringUtils.isNumeric(parts[0])) {
                            extraManaNeeded += Integer.parseInt(parts[0]);
                        } else {
                            System.out.println("wrong SpellsNeedExtraMana SVar format on " + c);
                        }
                    }
                }
                for (Card c : payer.getCardsIn(ZoneType.Command)) {
                    if (cannotBeCountered) {
                        continue;
                    }
                    final String snem = c.getSVar("SpellsNeedExtraManaEffect");
                    if (!StringUtils.isBlank(snem)) {
                        if (StringUtils.isNumeric(snem)) {
                            extraManaNeeded += Integer.parseInt(snem);
                        } else {
                            System.out.println("wrong SpellsNeedExtraManaEffect SVar format on " + c);
                        }
                    }
                }
            }

            // Try not to lose Planeswalker if not threatened, ultimates and game winning abilities are worth considering
            if (sa.isPwAbility() && !sa.hasParam("Ultimate") && !ComputerUtilAbility.couldWinGame(payer, sa)) {
                for (final CostPart part : cost.getCostParts()) {
                    if (part instanceof CostRemoveCounter) {
                        if (part.convertAmount() != null && part.convertAmount() == sa.getHostCard().getCurrentLoyalty()) {
                            // refuse to pay unless the opponents could kill it next turn anyway
                            if (!isPlaneswalkerThreatened(payer, sa.getHostCard())) {
                                return false;
                            }
                        }
                    }
                }
            }

            // Account for possible Ward after the spell is fully targeted
            // TODO: ideally, this should be done while targeting, so that a different target can be preferred if the best
            // one is warded and can't be paid for. (currently it will be stuck with the target until it could pay)
            if (!sa.isTrigger() && !cannotBeCountered) {
                Set<GameObject> distinctObjects = Sets.newHashSet();
                for (TargetChoices tc : sa.getAllTargetChoices()) {
                    for (Card tgt : tc.getTargetCards()) {
                        if (!distinctObjects.add(tgt)) {
                            continue;
                        }
                        // TODO some older cards don't use the keyword, so check for trigger instead
                        if (tgt.hasKeyword(Keyword.WARD) && tgt.isInPlay() && tgt.getController().isOpponentOf(sa.getHostCard().getController())) {
                            Cost wardCost = ComputerUtilCard.getTotalWardCost(tgt);
                            // don't use API converter since it might have special part logic not meant for Ward cost
                            SpellAbilityAi topAI = new SpellAbilityAi() {};
                            if (!topAI.willPayCosts(payer, sa, wardCost, sa.getHostCard())) {
                                return false;
                            }
                            if (wardCost.hasManaCost()) {
                                extraManaNeeded += wardCost.getTotalMana().getCMC();
                            }
                        }
                        // the same tax written as a trigger (Unsettled Mariner): counter it unless its controller pays
                        final Cost tax = targetingTax(tgt, sa.getHostCard().getController());
                        if (tax != null) {
                            final SpellAbilityAi topAI = new SpellAbilityAi() {};
                            if (!topAI.willPayCosts(payer, sa, tax, sa.getHostCard())) {
                                return false;
                            }
                            if (tax.hasManaCost()) {
                                extraManaNeeded += tax.getTotalMana().getCMC();
                            }
                        }
                    }
                }
            }

            // Bail early on Casualty in case there are no cards that would make sense to pay with
            if (sa.getHostCard().hasKeyword(Keyword.CASUALTY)) {
                for (final CostPart part : cost.getCostParts()) {
                    if (part instanceof CostSacrifice) {
                        CardCollection valid = CardLists.getValidCards(payer.getCardsIn(ZoneType.Battlefield), part.getType().split(";"),
                                sa.getActivatingPlayer(), sa.getHostCard(), sa);
                        valid = CardLists.filter(valid, CardPredicates.hasSVar("AIDontSacToCasualty").negate());
                        if (valid.isEmpty()) {
                            return false;
                        }
                    }
                }
            }
        }

        // TODO both of these call CostAdjustment.adjust, try to reuse instead
        return ComputerUtilMana.canPayManaCost(cost, sa, payer, extraManaNeeded, effect)
                && CostPayment.canPayAdditionalCosts(cost, sa, effect, payer);
    }

    /**
     * "Whenever it becomes the target of a spell or ability an opponent controls, counter that spell or ability unless its
     * controller pays {N}" on an opposing permanent that does not use the Ward keyword (Unsettled Mariner, #4054).
     */
    private static Cost targetingTax(final Card tgt, final Player attacker) {
        if (!tgt.isInPlay() || !tgt.getController().isOpponentOf(attacker)) {
            return null;
        }
        Cost total = null;
        for (final Card c : tgt.getController().getCardsIn(ZoneType.Battlefield)) {
            for (final forge.game.trigger.Trigger t : c.getTriggers()) {
                if (t.getMode() != forge.game.trigger.TriggerType.BecomesTarget || !t.hasParam("Execute") || !t.hasParam("ValidTarget")) {
                    continue;
                }
                final String exec = c.getSVar(t.getParam("Execute"));
                final java.util.regex.Matcher m = java.util.regex.Pattern.compile("DB\\$ Counter\\b.*UnlessCost\\$ ([^|]+?)\\s*(\\||$)").matcher(exec);
                if (!m.find()) {
                    continue;
                }
                boolean valid = false;
                for (final String v : t.getParam("ValidTarget").split(",")) {
                    if (tgt.isValid(v, c.getController(), c, null)) {
                        valid = true;
                        break;
                    }
                }
                if (!valid) {
                    continue;
                }
                try {
                    final Cost one = new Cost(m.group(1).trim(), false);
                    total = total == null ? one : total.add(one);
                } catch (final RuntimeException e) {
                    // a cost the AI cannot read (X ...): left to the trigger
                }
            }
        }
        return total;
    }

    public static Set<String> getAvailableManaColors(Player ai, Card additionalLand) {
        return getAvailableManaColors(ai, Lists.newArrayList(additionalLand));
    }
    public static Set<String> getAvailableManaColors(Player ai, List<Card> additionalLands) {
        CardCollection cardsToConsider = CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.UNTAPPED);
        Set<String> colorsAvailable = Sets.newHashSet();

        if (additionalLands != null) {
            cardsToConsider.addAll(additionalLands);
        }

        for (Card c : cardsToConsider) {
            colorsAvailable.addAll(c.getProducibleColors());
            if (colorsAvailable.size() == MagicColor.Constant.COLORS_AND_COLORLESS.size()) {
                break; // nothing left for a further source to add
            }
        }

        return colorsAvailable;
    }

    public static boolean isFreeCastAllowedByPermanent(Player player, String altCost) {
        Game game = player.getGame();
        for (Card cardInPlay : game.getCardsIn(ZoneType.Battlefield)) {
            if (cardInPlay.hasSVar("AllowFreeCast")) {
                return altCost == null ? "Always".equals(cardInPlay.getSVar("AllowFreeCast"))
                        : altCost.equals(cardInPlay.getSVar("AllowFreeCast"));
            }
        }
        return false;
    }

    public static int setMaxXValue(SpellAbility sa, Player ai, final boolean effect) {
        final Card source = sa.getHostCard();
        SpellAbility root = sa.getRootAbility();
        final Cost abCost = root.getPayCosts();

        // check that X is really free choice
        if (abCost == null || !abCost.hasXInAnyCostPart() || !sa.getSVar("X").equals("Count$xPaid")) {
            return 0;
        }
        // another mode already decided
        if (root.getApi() == ApiType.Charm && root.getXManaCostPaid() != null) {
            return root.getXManaCostPaid();
        }

        Integer val = null;

        if (root.costHasManaX()) {
            val = ComputerUtilMana.determineLeftoverMana(root, ai, effect);
            // TODO find a way to consider lower value due to Ward
            if (sa.hasParam("AIXMax")) {
                root.setXManaCostPaid(val);
                int calculated = AbilityUtils.calculateAmount(source, sa.getParam("AIXMax"), sa);
                val = Math.min(val, calculated);
            }
        }

        if (sa.usesTargeting()) {
            // if announce is used as min targets, check what the max possible number would be
            if ("X".equals(sa.getTargetRestrictions().getMinTargets())) {
                val = ObjectUtils.min(val, CardUtil.getValidCardsToTarget(sa).size());
            }
        }

        val = ObjectUtils.min(val, abCost.getMaxForNonManaX(root, ai, effect));

        if (val != null && val > 0) {
            // filter cost parts for preferences, don't choose X > than possible preferences
            for (final CostPart part : abCost.getCostParts()) {
                if (part instanceof CostSacrifice) {
                    if (part.payCostFromSource()) {
                        continue;
                    }
                    if (!part.getAmount().equals("X")) {
                        continue;
                    }

                    final CardCollection typeList = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), part.getType().split(";"), source.getController(), source, sa);

                    int count = 0;
                    while (count < val) {
                        Card prefCard = ComputerUtil.getCardPreference(ai, source, "SacCost", typeList);
                        if (prefCard == null) {
                            break;
                        }
                        typeList.remove(prefCard);
                        count++;
                    }
                    val = ObjectUtils.min(val, count);
                }
            }
        }

        int x = ObjectUtils.getIfNull(val, 0);
        root.setXManaCostPaid(x);
        return x;
    }

    public static CardCollection paymentChoicesWithoutTargets(Iterable<Card> choices, SpellAbility source, Player ai) {
        if (source.usesTargeting()) {
            final CardCollectionView targets = source.getTargets().getTargetCards();
            choices = IterableUtil.filter(choices, Predicate.not(CardPredicates.isController(ai).and(targets::contains)));
        }
        return new CardCollection(choices);
    }
}
