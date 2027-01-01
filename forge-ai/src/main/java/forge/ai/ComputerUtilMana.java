package forge.ai;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.ListMultimap;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.google.common.collect.Multimap;
import com.google.common.collect.MultimapBuilder;
import com.google.common.collect.SetMultimap;
import forge.ai.AiCardMemory.MemorySet;
import forge.ai.ability.AnimateAi;
import forge.ai.simulation.ComboCatalog;
import forge.ai.simulation.ComboPlan;
import forge.ai.simulation.VetoLog;
import forge.card.ColorSet;
import forge.card.MagicColor;
import forge.card.mana.ManaAtom;
import forge.card.mana.ManaCost;
import forge.card.mana.ManaCostShard;
import forge.game.CardTraitPredicates;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.ReplaceManaEffect;
import forge.game.card.*;
import forge.game.combat.CombatUtil;
import forge.game.cost.*;
import forge.game.keyword.Keyword;
import forge.game.mana.Mana;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.mana.ManaPool;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerPredicates;
import forge.game.replacement.ReplacementEffect;
import forge.game.replacement.ReplacementLayer;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityManaConvert;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.Zone;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import forge.util.TextUtil;
import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.function.ToIntFunction;
import java.util.stream.Collectors;

public class ComputerUtilMana {
    private final static boolean DEBUG_MANA_PAYMENT = false;

    /**
     * A spell's own mana conversion (Prismatic: "spend mana as though it were mana of any color") belongs to a static
     * ability that only works while the spell is on the stack. The AI asks whether it can pay while the card is still in
     * its hand, so the conversion is applied from the card itself, or the AI never casts it without the right colors.
     */
    private static void applyOwnManaConvert(final ManaPool pool, final Player ai, final SpellAbility sa, final boolean effect) {
        final Card host = sa.getHostCard();
        if (effect || host == null || !sa.isSpell() || host.isInZone(ZoneType.Stack)) {
            return;
        }
        for (final StaticAbility stAb : host.getStaticAbilities()) {
            if (stAb.checkMode(StaticAbilityMode.ManaConvert) && "Stack".equals(stAb.getParam("EffectZone"))
                    && StaticAbilityManaConvert.checkManaConvert(stAb, ai, host, sa)) {
                AbilityUtils.applyManaColorConversion(pool, stAb.getParam("ManaConversion"));
            }
        }
    }

    public static boolean canPayManaCost(ManaCostBeingPaid cost, final SpellAbility sa, final Player ai, final boolean effect) {
        //check copy of cost so it doesn't modify the exist cost being paid
        cost = new ManaCostBeingPaid(cost);
        return payManaCost(cost, sa, ai, true, true, effect) != null;
    }
    public static boolean canPayManaCost(final SpellAbility sa, final Player ai, final int extraMana, final boolean effect) {
        return canPayManaCost(sa.getPayCosts(), sa, ai, extraMana, effect);
    }

    /**
     * Whether the AI may use life instead of a mana shard while paying a cost.
     * Keep the life-payment restrictions here so mana estimation and actual payment use the same rules.
     */
    public static boolean canPayLifeForManaShard(final Player ai, final SpellAbility sa, final int lifeAmount) {
        if (ai == null || sa == null || !ai.canPayLife(lifeAmount, false, sa)
                || (ai.getLife() <= lifeAmount && !ai.cantLoseForZeroOrLessLife())) {
            return false;
        }
        // an activated ability can be used again and again, so, like a PayLife cost (ComputerUtilCost.checkLifeCost),
        // its Phyrexian mana never takes the AI below the life it keeps; no card needs to opt in to this one
        if (ai.isAI() && sa.isActivatedAbility() && !ai.cantLoseForZeroOrLessLife()
                && ai.getLife() - lifeAmount < ComputerUtilCost.lifeToKeep(sa, 4)) {
            return false;
        }
        if (sa.hasParam("AIPhyrexianPayment")) {
            final String policy = sa.getParam("AIPhyrexianPayment");
            if ("Never".equals(policy)) {
                return false;
            }
            if (policy.startsWith("OnFatalDamage.")) {
                final int damage;
                try {
                    damage = Integer.parseInt(policy.substring(14));
                } catch (final NumberFormatException e) {
                    return false;
                }
                if (ai.getOpponents().stream().noneMatch(PlayerPredicates.lifeLessOrEqualTo(damage))) {
                    return false;
                }
            }
        }
        return true;
    }

    public static boolean canPayManaCost(final Cost cost, final SpellAbility sa, final Player ai, final int extraMana, final boolean effect) {
        return payManaCost(cost, sa, ai, true, extraMana, true, effect);
    }

    public static boolean payManaCost(ManaCostBeingPaid cost, final SpellAbility sa, final Player ai, final boolean effect) {
        return payManaCost(cost, sa, ai, false, true, effect) != null;
    }
    public static boolean payManaCost(final Cost cost, final Player ai, final SpellAbility sa, final boolean effect) {
        return payManaCost(cost, sa, ai, false, 0, true, effect);
    }
    private static boolean payManaCost(final Cost cost, final SpellAbility sa, final Player ai, final boolean test, final int extraMana, boolean checkPlayable, final boolean effect) {
        ManaCostBeingPaid manaCost = calculateManaCost(cost, sa, ai, test, extraMana, effect);
        return payManaCost(manaCost, sa, ai, test, checkPlayable, effect) != null;
    }

    /**
     * Return the number of colors used for payment for Converge
     */
    public static int getConvergeCount(final SpellAbility sa, final Player ai) {
        ManaCostBeingPaid cost = calculateManaCost(sa.getPayCosts(), sa, ai, true, 0, false);
        if (payManaCost(cost, sa, ai, true, true, false) != null) {
            return cost.getSunburst();
        }
        // TODO return -1 so API can bail out since it's unpayable
        return 0;
    }

    // Does not check if mana sources can be used right now, just checks for potential chance.
    public static boolean hasEnoughManaSourcesToCast(final SpellAbility sa, final Player ai) {
        if (ai == null || sa == null)
            return false;
        sa.setActivatingPlayer(ai);
        return payManaCost(sa.getPayCosts(), sa, ai, true, 0, false, false);
    }

    public static CardCollection getManaSourcesToPayCost(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai, final boolean effect) {
        final List<SpellAbility> payment = payManaCost(cost, sa, ai, true, true, effect, redundantSources(cost, sa, ai, true, effect), null,
                Collections.emptySet(), Collections.emptySet(), 0);
        if (payment == null) {
            return null;
        }
        return new CardCollection(payment.stream().map(s -> s.getHostCard()));
    }

    // payment plan for a forecast that leaves out sources and permanents already committed to earlier activations
    public static List<SpellAbility> getManaAbilitiesToPayCost(final ManaCostBeingPaid cost, final SpellAbility sa,
            final Player ai, final boolean effect, final Collection<Card> unavailableSources,
            final List<Mana> floatingManaSpent, final Collection<Card> reservedTappedCards,
            final Collection<Card> reservedSacrificedCards, final int reservedLife) {
        return payManaCost(new ManaCostBeingPaid(cost), sa, ai, true, true, effect, unavailableSources,
                floatingManaSpent, reservedTappedCards, reservedSacrificedCards, reservedLife);
    }

    // like above, but the host also uses its own mana ability, e.g. a lone Mishra's Factory animating itself
    public static List<SpellAbility> getManaAbilitiesToPayWithHost(final ManaCostBeingPaid cost, final SpellAbility sa,
            final Player ai, final boolean effect, final Collection<Card> unavailableSources,
            final List<Mana> floatingManaSpent, final Collection<Card> reservedTappedCards,
            final Collection<Card> reservedSacrificedCards, final int reservedLife) {
        final Card host = sa.getHostCard();
        // the host can't be tapped both for the ability's own cost and for mana
        if (unavailableSources.contains(host) || sa.getPayCosts().hasTapCost()) {
            return null;
        }
        final Collection<Card> withoutHost = new CardCollection(unavailableSources);
        withoutHost.add(host);
        for (final SpellAbility manaAbility : getAIPlayableMana(host)) {
            manaAbility.setActivatingPlayer(ai);
            if (getManaToActivate(manaAbility) > 0 || !manaAbility.canPlay() || !manaAbility.checkRestrictions(ai)
                    || !activeManaPart(manaAbility).getManaPart().meetsManaRestrictions(sa)
                    || !canPayTestLifeCost(ai, manaAbility, reservedLife)
                    || !takesOnlyFromHost(manaAbility.getPayCosts())) {
                continue;
            }
            final ManaCostBeingPaid remaining = new ManaCostBeingPaid(cost);
            payMultipleMana(remaining, predictMana(manaAbility, sa, ai, ManaCostShard.GENERIC, ManaCostShard.GENERIC), ai);
            if (remaining.getConvertedManaCost() >= cost.getConvertedManaCost()) {
                continue; // it produces nothing this cost can use
            }
            final List<Mana> candidateFloatingMana = floatingManaSpent == null ? null : new ArrayList<>();
            final List<SpellAbility> payment = remaining.isPaid() ? new ArrayList<>()
                    : getManaAbilitiesToPayCost(remaining, sa, ai, effect, withoutHost, candidateFloatingMana,
                            reservedTappedCards, reservedSacrificedCards, reservedLife + getLifeCost(manaAbility));
            if (payment != null) {
                payment.add(manaAbility);
                if (floatingManaSpent != null && candidateFloatingMana != null) {
                    floatingManaSpent.addAll(candidateFloatingMana);
                }
                return payment;
            }
        }
        return null;
    }

    // the forecast can't reserve other permanents that the host's mana ability would sacrifice or tap
    private static boolean takesOnlyFromHost(final Cost cost) {
        return cost.getCostParts().stream()
                .allMatch(part -> part instanceof CostTap || part instanceof CostPayLife || part.payCostFromSource());
    }

    private static Integer scoreManaProducingCard(final Card card) {
        int score = 0;

        for (SpellAbility ability : card.getSpellAbilities()) {
            ability.setActivatingPlayer(card.getController());
            if (ability.isManaAbility()) {
                score += ability.calculateScoreForManaAbility();
                // TODO check TriggersWhenSpent: decrease score depending on context
            }
            else if (!ability.isTrigger() && ability.isPossible()) {
                // don't bother leaving up non-mana abilities of cards like Ugin's Labyrinth or the cycle-lrw-hideaway-land cards
                // if there's nothing exiled with them anymore
                if (!"ExiledWith".equals(ability.getParam("Defined")) || card.hasExiledCard()) {
                    score += 13; //add 13 for any non-mana activated abilities
                }
            }
        }

        if (card.isCreature()) {
            boolean canAttack = CombatUtil.canAttack(card);
            boolean canBlock = CombatUtil.canBlock(card);
            // treat attacking and blocking as though they're non-mana abilities
            if (canAttack) {
                score += 13;
            }
            if (canBlock) {
                score += 13;
            }
            if (canAttack || canBlock) {
                // the more the creature is worth, the more tapping it costs. Without this a mana creature with a
                // broad mana ability (Noble Hierarch) is kept untapped over a big equipped land creature (Dryad Arbor)
                score += ComputerUtilCard.evaluateCreature(card) / 10;
            }
        }

        return score;
    }

    // mana from the sources that don't need other mana to activate (filter lands do)
    private static int freeMana(final Collection<Card> sources) {
        return sources.stream().map(ComputerUtilMana::getAIPlayableMana)
                .filter(abilities -> abilities.stream().noneMatch(m -> getManaToActivate(m) > 0))
                .mapToInt(abilities -> abilities.stream().mapToInt(ComputerUtilMana::mostManaGenerated).max().orElse(0)).sum();
    }

    private static CardCollection otherCardsInHand(final Player ai, final SpellAbility sa) {
        final CardCollection hand = new CardCollection(ai.getCardsIn(ZoneType.Hand));
        hand.remove(sa.getHostCard());
        return hand;
    }

    /** The colored cards in hand whose mana value fits in the mana left after this payment. */
    private static CardCollection affordableAfterPaying(final CardCollectionView hand, final Player ai,
            final Multimap<ManaCostShard, SpellAbility> sourcesForShards, final ManaCostBeingPaid cost) {
        final Set<Card> sources = sourcesForShards.values().stream().map(SpellAbility::getHostCard).collect(Collectors.toSet());
        final int manaLeft = freeMana(sources) + ai.getManaPool().totalMana() - cost.getConvertedManaCost();
        return CardLists.filter(hand, c -> !c.isLand() && !c.getColor().isColorless() && c.getCMC() <= manaLeft);
    }

    /**
     * How many sources of each color (WUBRG) to keep untapped: as many as an affordable card has pips of it,
     * or, with no affordable card, one for each color in hand.
     */
    private static int[] keepSources(final CardCollectionView hand, final CardCollectionView affordable) {
        final CardCollectionView cards = affordable.isEmpty() ? hand : affordable;
        final int[] keep = affordable.isEmpty() ? new int[MagicColor.WUBRG.length]
                : Arrays.copyOf(AiDeckStatistics.fromCards(affordable).maxPips, MagicColor.WUBRG.length);
        for (final Card c : cards) {
            for (int i = 0; i < keep.length; i++) {
                if (c.getColor().hasAnyColor(MagicColor.WUBRG[i])) {
                    keep[i] = Math.max(keep[i], 1);
                }
            }
        }
        return keep;
    }

    private static void sortManaAbilities(final Multimap<ManaCostShard, SpellAbility> sourcesForShards, final ListMultimap<Integer, SpellAbility> manaAbilityMap, final Player ai, final SpellAbility sa, final ManaCostBeingPaid cost) {
        final Map<Card, Integer> manaCardMap = Maps.newHashMap();
        final List<Card> orderedCards = Lists.newArrayList();

        for (final ManaCostShard shard : sourcesForShards.keySet()) {
            for (SpellAbility ability : sourcesForShards.get(shard)) {
                final Card hostCard = ability.getHostCard();
                if (!manaCardMap.containsKey(hostCard)) {
                    // TODO +1 when reserved
                    manaCardMap.put(hostCard, scoreManaProducingCard(hostCard));
                    orderedCards.add(hostCard);
                }
            }
        }

        // lower value means better choice
        orderedCards.sort(Comparator.comparingInt(manaCardMap::get));

        if (DEBUG_MANA_PAYMENT) {
            System.out.print("Ordered Cards: " + orderedCards.size());
            for (Card card : orderedCards) {
                System.out.print(card.getName() + ", ");
            }
            System.out.println();
        }

        List<Integer> colorsMostCommon;
        if (sourcesForShards.keySet().stream().anyMatch(ManaCostShard::isGeneric)) {
            // early tempo is more important so we only look at hand here
            final CardCollection hand = otherCardsInHand(ai, sa);
            final CardCollection affordable = affordableAfterPaying(hand, ai, sourcesForShards, cost);
            AiDeckStatistics stats = AiDeckStatistics.fromCards(affordable.isEmpty() ? hand : affordable);
            Integer[] orderedColorsIdx = {0, 1, 2, 3, 4};
            // order common colors to the front, increases chance AI can play a second spell after
            colorsMostCommon = Arrays.stream(orderedColorsIdx).sorted(Comparator.comparingInt(o -> stats.maxPips[(int) o]).reversed())
                    .filter(idx -> stats.maxPips[idx] > 0)
                    .map(idx -> (int) MagicColor.WUBRG[idx])
                    .collect(Collectors.toList());
        } else {
            colorsMostCommon = null;
        }

        // Filter abilities need another source to pay for them, so they're the worse pick
        // while ordinary sources can cover the cost on their own. Once they can't, the filters have to be
        // activated first, while there are still sources left to pay for them. A filter land's own colorless
        // mana doesn't count, since tapping the land for it uses up the filter.
        final boolean filtersFirst = freeMana(orderedCards) < cost.getConvertedManaCost();

        for (final ManaCostShard shard : sourcesForShards.keySet()) {
            final List<SpellAbility> newAbilities = new ArrayList<>(sourcesForShards.get(shard));

            if (DEBUG_MANA_PAYMENT) {
                System.out.println("Unsorted Abilities: " + newAbilities);
            }

            newAbilities.sort((ability1, ability2) -> {
                int preOrder = orderedCards.indexOf(ability1.getHostCard()) - orderedCards.indexOf(ability2.getHostCard());
                boolean checkFurther = false;

                // Mana abilities on different cards
                if (preOrder != 0) {
                    // on identical score (most likely basics) try keep access to more colors longer
                    if (shard.isGeneric() && manaCardMap.get(ability1.getHostCard()).equals(manaCardMap.get(ability2.getHostCard()))) {
                        for (Integer col : colorsMostCommon) {
                            boolean fromCommonColorSource1 = manaAbilityMap.get(col).stream().anyMatch(ma -> ma.getHostCard().equals(ability1.getHostCard()));
                            boolean fromCommonColorSource2 = manaAbilityMap.get(col).stream().anyMatch(ma -> ma.getHostCard().equals(ability2.getHostCard()));
                            if (fromCommonColorSource1 && !fromCommonColorSource2) {
                                return 1;
                            }
                            if (!fromCommonColorSource1 && fromCommonColorSource2) {
                                return -1;
                            }
                        }
                        // prefer to spend color
                        checkFurther = shard.isOr2Generic();
                    }
                    if (!checkFurther) {
                        // sources were previously sorted, so add their index to connect those values to some degree
                        // This has been disabled because it makes the AI more likely to sacrifice lands than use creatures for mana
                        // preOrder += abilities.indexOf(ability1) - abilities.indexOf(ability2);
                        return preOrder;
                    }
                } else if (ability1.getPayCosts().isReusuableResource() == ability2.getPayCosts().isReusuableResource()
                        && ability1.getSubAbility() == null && ability2.getSubAbility() == null) {
                    // more mana is only better when it costs the same kind of resource and does nothing else
                    final int moreMana = ability2.amountOfManaGenerated(true) - ability1.amountOfManaGenerated(true);
                    if (moreMana != 0) {
                        return moreMana;
                    }
                }

                String shardMana = shard.toShortString();

                boolean payWithAb1 = shardMana.contains(manaOf(ability1));
                boolean payWithAb2 = shardMana.contains(manaOf(ability2));

                if (payWithAb1 && !payWithAb2) {
                    return -1;
                } else if (payWithAb2 && !payWithAb1) {
                    return 1;
                } else if (checkFurther) {
                    return preOrder;
                }

                return ability1.compareTo(ability2);
            });

            // stable partition: filters to the back (or the front when needed), and color fixers always last
            final List<SpellAbility> filters = new ArrayList<>();
            final List<SpellAbility> fixers = new ArrayList<>();
            newAbilities.removeIf(m -> getManaToActivate(m) > 0 && (onlyFixesColor(m) ? fixers : filters).add(m));
            newAbilities.addAll(filtersFirst ? 0 : newAbilities.size(), filters);
            newAbilities.addAll(fixers);

            if (DEBUG_MANA_PAYMENT) {
                System.out.println("Sorted Abilities: " + newAbilities);
            }

            // Sort the first N abilities so that the preferred shard is selected, e.g. Adamant
            String manaPref = sa.getParamOrDefault("AIManaPref", "");
            if (manaPref.isEmpty() && sa.getHostCard() != null && sa.getHostCard().hasSVar("AIManaPref")) {
                manaPref = sa.getHostCard().getSVar("AIManaPref");
            }
            if (!manaPref.isEmpty()) {
                final String[] prefShardInfo = manaPref.split(":");
                final String preferredShard = prefShardInfo[0];
                final int preferredShardAmount = prefShardInfo.length > 1 ? Integer.parseInt(prefShardInfo[1]) : 3;
                if (!preferredShard.isEmpty()) {
                    final List<SpellAbility> prefAbilities = newAbilities.stream().filter(ab -> manaOf(ab).contains(preferredShard)).limit(preferredShardAmount).collect(Collectors.toList());
                    newAbilities.removeAll(prefAbilities);
                    newAbilities.addAll(0, prefAbilities);
                }
            }

            sourcesForShards.replaceValues(shard, newAbilities);
        }
    }

    // the any-color mana ability of a source like Cavern of Souls, whose mana makes this spell uncounterable
    private static SpellAbility getUncounterableManaAbility(Card source, SpellAbility sa) {
        for (final SpellAbility ab : source.getManaAbilities()) {
            final AbilityManaPart mp = ab.getManaPart();
            if (mp != null && mp.isAnyMana() && mp.cannotCounterPaidWith(sa) && mp.meetsManaRestrictions(sa)) {
                return ab;
            }
        }
        return null;
    }

    public static SpellAbility chooseManaAbility(ManaCostBeingPaid cost, SpellAbility sa, Player ai, ManaCostShard toPay,
            Collection<SpellAbility> maList, boolean checkCosts, List<SpellAbility> paidSoFar) {
        Card saHost = sa.getHostCard();

        // CastTotalManaSpent (AIPreference:ManaFrom$Type or AIManaPref$ Type)
        String manaSourceType = "";
        if (saHost.hasSVar("AIPreference")) {
            String condition = saHost.getSVar("AIPreference");
            if (condition.startsWith("ManaFrom")) {
                manaSourceType = TextUtil.split(condition, '$')[1];
            }
        } else if (sa.hasParam("AIManaPref")) {
            manaSourceType = sa.getParam("AIManaPref");
        }
        if (!"".equals(manaSourceType)) {
            List<SpellAbility> filteredList = Lists.newArrayList(maList);
            switch (manaSourceType) {
                case "Snow":
                    filteredList.sort((ab1, ab2) -> ab1.getHostCard() != null && ab1.getHostCard().isSnow()
                            && ab2.getHostCard() != null && !ab2.getHostCard().isSnow() ? -1 : 1);
                    maList = filteredList;
                    break;
                case "Treasure":
                    // Try to spend only one Treasure if possible
                    boolean treasurePaid = false;
                    for (SpellAbility paid : paidSoFar) {
                        if (paid.getHostCard() != null && paid.getHostCard().getType().hasSubtype("Treasure")) {
                            treasurePaid = true;
                            break;
                        }
                    }
                    if (treasurePaid) {
                        break;
                    }
                    filteredList.sort((ab1, ab2) -> ab1.getHostCard() != null && ab1.getHostCard().getType().hasSubtype("Treasure")
                            && ab2.getHostCard() != null && !ab2.getHostCard().getType().hasSubtype("Treasure") ? -1 : 1);
                    SpellAbility first = filteredList.get(0);
                    if (first.getHostCard() != null && first.getHostCard().getType().hasSubtype("Treasure")) {
                        maList.remove(first);
                        List<SpellAbility> updatedList = Lists.newArrayList();
                        updatedList.add(first);
                        updatedList.addAll(maList);
                        maList = updatedList;
                    }
                    break;
                case "TreasureMax":
                    // Ok to spend as many Treasures as possible
                    filteredList.sort((ab1, ab2) -> ab1.getHostCard() != null && ab1.getHostCard().getType().hasSubtype("Treasure")
                            && ab2.getHostCard() != null && !ab2.getHostCard().getType().hasSubtype("Treasure") ? -1 : 1);
                    maList = filteredList;
                    break;
                case "NotSameCard":
                    String hostName = sa.getHostCard().getName();
                    maList = filteredList.stream()
                            .filter(saPay -> !saPay.getHostCard().getName().equals(hostName))
                            .collect(Collectors.toList());
                    break;
                default:
                    break;
            }
        }

        if (toPay == ManaCostShard.COLORLESS && cost.getUnpaidShards().contains(ManaCostShard.GENERIC)) {
            // sources like Cavern of Souls go last, so another source pays {C} if it can and they pay generic uncounterably
            List<SpellAbility> uncounterableLast = Lists.newArrayList(maList);
            uncounterableLast.sort(Comparator.comparing(ma -> getUncounterableManaAbility(ma.getHostCard(), sa) != null));
            maList = uncounterableLast;
        }

        for (final SpellAbility ma : maList) {
            // this rarely seems like a good idea
            if (ma.getHostCard() == saHost) {
                continue;
            }

            if (ma.getPayCosts().hasTapCost() && AiCardMemory.isRememberedCard(ai, ma.getHostCard(), MemorySet.PAYS_TAP_COST)) {
                continue;
            }

            int amount = ma.hasParam("Amount") ? AbilityUtils.calculateAmount(ma.getHostCard(), ma.getParam("Amount"), ma) : 1;
            if (amount <= 0 && removableCounters(ma) <= 0) {
                // wrong gamestate for variable amount
                continue;
            }

            if (sa.getApi() == ApiType.Animate) {
                // For abilities like Genju of the Cedars, make sure that we're not activating the aura ability by tapping the enchanted card for mana
                if (saHost.isAura() && "Enchanted".equals(sa.getParam("Defined"))
                        && ma.getHostCard() == saHost.getEnchantingCard()
                        && ma.getPayCosts().hasTapCost()) {
                    continue;
                }

                // If a manland was previously animated this turn, do not tap it to animate another manland
                if (saHost.isLand() && ma.getHostCard().isLand()
                        && ai.isAI()
                        && AnimateAi.isAnimatedThisTurn(ai, ma.getHostCard())) {
                    continue;
                }
            } else if (sa.getApi() == ApiType.Pump) {
                if ((saHost.isInstant() || saHost.isSorcery())
                        && ma.getHostCard().isCreature()
                        && ai.isAI()
                        && ma.getPayCosts().hasTapCost()
                        && sa.getTargets().getTargetCards().contains(ma.getHostCard())) {
                    // do not activate pump instants/sorceries targeting creatures by tapping targeted
                    // creatures for mana (for example, Servant of the Conduit)
                    continue;
                }
            } else if (sa.getApi() == ApiType.Attach && sa.isEquip()
                    && ai.isAI()
                    && ma.getPayCosts().hasTapCost()
                    && ma.getHostCard().equals(sa.getTargetCard())
                    && ai.getGame().getPhaseHandler().isPlayerTurn(ai)
                    && ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                    && CombatUtil.canAttack(ma.getHostCard())) {
                // do not equip a creature and then tap it for the mana of that equip (or of another equip):
                // it is tapped and can not attack with the equipment it just got
                continue;
            } else if (sa.getApi() == ApiType.Attach
                    && "AvoidPayingWithAttachTarget".equals(saHost.getSVar("AIPaymentPreference"))) {
                // For cards like Genju of the Cedars, make sure we're not attaching to the same land that will
                // be tapped to pay its own cost if there's another untapped land like that available
                if (ma.getHostCard().equals(sa.getTargetCard())) {
                    if (CardLists.count(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.nameEquals(ma.getHostCard().getName()).and(CardPredicates.UNTAPPED)) > 1) {
                        continue;
                    }
                }
            }

            SpellAbility paymentChoice = ma;

            // Exception: when paying generic mana with a source like Cavern of Souls, prefer its any-color mana
            // to make the spell uncounterable.
            if (toPay == ManaCostShard.GENERIC || toPay == ManaCostShard.X) {
                SpellAbility uncounterable = getUncounterableManaAbility(ma.getHostCard(), sa);
                if (uncounterable != null) {
                    paymentChoice = uncounterable;
                }
            }

            if (!canPayShardWithSpellAbility(toPay, ai, paymentChoice, sa, cost, checkCosts, cost.getXManaCostPaidByColor())) {
                continue;
            }

            // a mana ability that sacrifices something (Phyrexian Tower, Ashnod's Altar) is only worth it for a spell
            // that is worth more than what it costs; this check reserves nothing, so it comes before the next ones
            if (!ManaSacrifice.worthIt(ai, ma, sa)) {
                continue;
            }

            // these come last since they reserve the paying cards
            final Set<Card> sacrificeMemory = AiCardMemory.getMemorySet(ai, MemorySet.PAYS_SAC_COST);
            final CardCollection sacrificesBefore = sacrificeMemory == null ? new CardCollection() : new CardCollection(sacrificeMemory);
            if (!ComputerUtilCost.checkForManaSacrificeCost(ai, ma.getPayCosts(), ma, ma.isTrigger())) {
                continue;
            }
            if (!ComputerUtilCost.checkTapTypeCost(ai, ma.getPayCosts(), ma.getHostCard(), sa, AiCardMemory.getMemorySet(ai, MemorySet.PAYS_TAP_COST))) {
                // nothing gets sacrificed for an ability that can't be activated
                if (sacrificeMemory != null) {
                    sacrificeMemory.retainAll(sacrificesBefore);
                }
                continue;
            }

            return paymentChoice;
        }
        return null;
    }

    public static String predictMana(SpellAbility saPayment, Player ai, ManaCostShard toPay) {
        return predictMana(saPayment, null, ai, toPay, toPay);
    }

    private static String predictMana(SpellAbility saPayment, SpellAbility saPaidFor, Player ai, ManaCostShard toPay, ManaCostShard triggeredShard) {
        StringBuilder manaProduced = new StringBuilder(predictManaReplacement(saPayment, ai, toPay));
        String originalProduced = manaProduced.toString();

        if (originalProduced.isEmpty()) {
            return originalProduced;
        }

        // Run triggers like Nissa
        for (Trigger tr : getTapsForManaTriggers(saPayment, ai, originalProduced)) {
            SpellAbility trSA = tr.ensureAbility();
            // the mana of a trigger that uses the stack comes too late for this payment
            if (trSA == null || !tr.isStatic()) {
                continue;
            }
            if (ApiType.Mana.equals(trSA.getApi())) {
                int pAmount = AbilityUtils.calculateAmount(trSA.getHostCard(), trSA.getParamOrDefault("Amount", "1"), trSA);
                String produced = trSA.getParam("Produced");
                if (trSA.getManaPart().isAnyMana()) {
                    produced = MagicColor.toShortString(chooseColorForShard(triggeredShard, MagicColor.ALL_COLORS));
                } else if (produced.equals("Chosen")) {
                    produced = MagicColor.toShortString(trSA.getHostCard().getChosenColor());
                }
                // e.g. Imperiosaur can't be paid with the mana of an Aura
                if (saPaidFor == null || trSA.getManaPart().meetsManaRestrictions(saPaidFor)
                        && saPaidFor.allowsPayingWithShard(trSA.getHostCard(), MagicColor.fromName(produced.split(" ")[0]))) {
                    manaProduced.append(" ").append(StringUtils.repeat(produced, " ", pAmount));
                }
            } else if (ApiType.ManaReflected.equals(trSA.getApi())) {
                final String colorOrType = trSA.getParamOrDefault("ColorOrType", "Color");
                // currently Color or Type, Type is colors + colorless
                final String reflectProperty = trSA.getParam("ReflectProperty");

                if (reflectProperty.equals("Produced") && !originalProduced.isEmpty()) {
                    // check if a colorless shard can be paid from the trigger
                    if (toPay.equals(ManaCostShard.COLORLESS) && colorOrType.equals("Type") && originalProduced.contains("C")) {
                        manaProduced.append(" " + "C");
                    } else if (originalProduced.length() == 1) {
                        // if length is only one, and it either is equal C == Type
                        if (colorOrType.equals("Type") || !originalProduced.equals("C")) {
                            manaProduced.append(" ").append(originalProduced);
                        }
                    } else {
                        // should it look for other shards too?
                        boolean found = false;
                        for (String s : originalProduced.split(" ")) {
                            if (colorOrType.equals("Type") || !s.equals("C") && toPay.canBePaidWithManaOfColor(MagicColor.fromName(s))) {
                                found = true;
                                manaProduced.append(" ").append(s);
                                break;
                            }
                        }
                        // no good mana found? just add the first generated color
                        if (!found) {
                            for (String s : originalProduced.split(" ")) {
                                if (colorOrType.equals("Type") || !s.equals("C")) {
                                    manaProduced.append(" ").append(s);
                                    break;
                                }
                            }
                        }
                    }
                }
            }
        }
        return manaProduced.toString();
    }

    // no color is chosen yet for combination mana, so "Combo W U" would count as three mana for ManaAmount
    private static String manaForReplacementCheck(String produced, SpellAbility ma) {
        return produced.startsWith("Combo ") ? StringUtils.repeat("C", " ", ma.amountOfManaGenerated(false)) : produced;
    }

    /**
     * The colour that the spells still to be paid for lack the most of, among the offered ones, or 0 when the pool covers
     * them all: an any-colour mana ability (Lion's Eye Diamond, a Lotus Petal) chose the most common colour of the hand,
     * which was the black of Dark Ritual and Infernal Tutor when the Burning Wish in the same hand needed a red, and
     * the white of nothing at all once the Diamond had discarded the hand. Pips of one colour only count (hybrid and
     * phyrexian shards are left out).
     */
    public static byte colorShortfall(final Player ai, final Iterable<Card> spells, final byte offered) {
        final int[] need = new int[MagicColor.WUBRG.length];
        for (final Card c : spells) {
            if (c.isLand() || c.getManaCost() == null) {
                continue;
            }
            for (final ManaCostShard shard : c.getManaCost()) {
                final int mask = shard.getColorMask();
                for (int i = 0; i < MagicColor.WUBRG.length; i++) {
                    if (mask == MagicColor.WUBRG[i]) {
                        need[i]++;
                    }
                }
            }
        }
        byte best = 0;
        int most = 0;
        for (int i = 0; i < MagicColor.WUBRG.length; i++) {
            final byte color = MagicColor.WUBRG[i];
            final int lacks = need[i] - ai.getManaPool().getAmountOfColor(color);
            if ((offered & color) != 0 && lacks > most) {
                most = lacks;
                best = color;
            }
        }
        return best;
    }

    // shared by predictMana and the AI's real choice, so a payment makes the color it was planned with
    public static byte chooseColorForShard(ManaCostShard shard, byte offered) {
        final int colors = offered & shard.getColorMask();
        return (byte) Integer.lowestOneBit(colors != 0 ? colors : offered);
    }

    // an any-color trigger like Fertile Ground pays the next shard when the source's own mana pays this one
    private static ManaCostShard shardForTriggeredMana(ManaCostBeingPaid cost, ManaCostShard toPay, SpellAbility saPayment, Player ai,
            Multimap<ManaCostShard, SpellAbility> sourcesForShards) {
        final ManaCostBeingPaid rest = new ManaCostBeingPaid(cost);
        payMultipleMana(rest, predictManaReplacement(saPayment, ai, toPay), ai);
        return rest.isPaid() || rest.getUnpaidShards(toPay) == cost.getUnpaidShards(toPay) ? toPay : getNextShardToPay(rest, sourcesForShards);
    }

    // triggers like Utopia Sprawl can add a color the source itself can't produce
    private static int triggeredColors(final SpellAbility ma, final Player ai) {
        int mask = 0;
        for (final Trigger tr : getTapsForManaTriggers(ma, ai, manaOf(ma))) {
            final SpellAbility trSA = tr.ensureAbility();
            if (trSA == null || !ApiType.Mana.equals(trSA.getApi())) {
                continue;
            }
            for (final byte color : MagicColor.WUBRG) {
                if (trSA.getManaPart().canProduce(MagicColor.toShortString(color), trSA)) {
                    mask |= color;
                }
            }
        }
        return mask;
    }

    private static List<Trigger> getTapsForManaTriggers(SpellAbility saPayment, Player ai, String produced) {
        final Map<AbilityKey, Object> runParams = AbilityKey.mapFromCard(saPayment.getHostCard());
        runParams.put(AbilityKey.Activator, ai); // assuming AI would only ever gives itself mana
        runParams.put(AbilityKey.AbilityMana, saPayment);
        runParams.put(AbilityKey.Produced, produced);
        return ai.getGame().getTriggerHandler().getActiveTrigger(TriggerType.TapsForMana, runParams);
    }

    private static String predictManaReplacement(SpellAbility saPayment, Player ai, ManaCostShard toPay) {
        Card hostCard = saPayment.getHostCard();
        Game game = hostCard.getGame();
        String manaProduced = toPay.isSnow() && hostCard.isSnow() ? "S" : GameActionUtil.generatedTotalMana(saPayment);

        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(hostCard);
        repParams.put(AbilityKey.Mana, manaForReplacementCheck(manaProduced, saPayment));
        repParams.put(AbilityKey.Activator, ai);
        repParams.put(AbilityKey.AbilityMana, saPayment); // RootAbility

        // TODO Damping Sphere might replace later?

        // add flags to replacementEffects to filter better?
        List<ReplacementEffect> reList = game.getReplacementHandler().getReplacementList(ReplacementType.ProduceMana, repParams, ReplacementLayer.Other);

        List<SpellAbility> replaceMana = Lists.newArrayList();
        List<SpellAbility> replaceType = Lists.newArrayList();
        List<SpellAbility> replaceAmount = Lists.newArrayList(); // currently only multi

        // try to guess the color the mana gets replaced to
        for (ReplacementEffect re : reList) {
            SpellAbility o = re.getOverridingAbility();

            if (o == null || o.getApi() != ApiType.ReplaceMana) {
                continue;
            }

            // this one does replace the amount too
            if (o.hasParam("ReplaceMana")) {
                replaceMana.add(o);
            } else if (o.hasParam("ReplaceType") || o.hasParam("ReplaceColor")) {
                // this one replaces the color/type
                // check if this one can be replaced into wanted mana shard
                replaceType.add(o);
            } else if (o.hasParam("ReplaceAmount")) {
                replaceAmount.add(o);
            }
        }

        // an effect that lets its controller choose a color gets the first one that pays the shard
        byte rs = MagicColor.GREEN;
        for (byte c : MagicColor.WUBRGC) {
            if (toPay.canBePaidWithManaOfColor(c)) {
                rs = c;
                break;
            }
        }
        final String anyColor = MagicColor.toShortString(rs);

        // it is better to apply these ones first
        for (SpellAbility saMana : replaceMana) {
            manaProduced = ReplaceManaEffect.replaceMana(saMana, manaProduced, anyColor);
        }

        // then apply this one
        for (SpellAbility saMana : replaceType) {
            // combination mana with no color chosen yet keeps its marker, and only its colors are rewritten
            final String prefix = manaProduced.startsWith("Combo ") ? "Combo " : "";
            manaProduced = prefix + ReplaceManaEffect.replaceMana(saMana, manaProduced.substring(prefix.length()), anyColor);
        }

        // then multiply if able
        if (!replaceAmount.isEmpty()) {
            int totalAmount = 1;
            for (SpellAbility saMana : replaceAmount) {
                totalAmount *= Integer.parseInt(saMana.getParam("ReplaceAmount"));
            }
            manaProduced = StringUtils.repeat(manaProduced, " ", totalAmount);
        }

        return manaProduced;
    }

    // returns null if unpayable
    private static List<SpellAbility> payManaCost(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai,
            final boolean test, final boolean checkPlayable, final boolean effect) {
        // whether the cost can be paid doesn't depend on the redundant sources
        return payManaCost(cost, sa, ai, test, checkPlayable, effect,
                test ? Collections.emptySet() : redundantSources(cost, sa, ai, checkPlayable, effect), null,
                Collections.emptySet(), Collections.emptySet(), 0);
    }

    /**
     * Sources the payment would tap but doesn't need, like a Forest tapped for {1}{G}
     * together with a Forest enchanted by Wild Growth.
     * Only looked for in a payment that does nothing but tap sources for mana.
     */
    private static Collection<Card> redundantSources(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai,
            final boolean checkPlayable, final boolean effect) {
        final Card host = sa.getHostCard();
        // trials reset a half-paid filter cost or an offering or emerge choice
        if (cost.isPaid() || sa.isManaAbility() || sa.isOffering() || sa.isEmerge()
                // with fewer sources these would be paid with life
                || cost.containsPhyrexianMana() || ai.hasKeyword("PayLifeInsteadOf:B")
                // a trial also pays snow mana with what an Aura adds to a snow land
                || cost.hasAnyKind(ManaAtom.IS_SNOW)
                // for these the payment prefers certain colors or sources
                || host.hasConverge() || sa.hasParam("AIManaPref") || host.hasSVar("AIManaPref") || host.hasSVar("AIPreference")) {
            return Collections.emptySet();
        }
        final CardCollection redundant = new CardCollection();
        final List<SpellAbility> payment = tryPayment(cost, sa, ai, checkPlayable, effect, redundant);
        if (payment != null && payment.size() > 1 && payment.stream().allMatch(ComputerUtilMana::isPlainTap)) {
            final Map<Card, Integer> amounts = new HashMap<>();
            int spare = ai.getManaPool().totalMana() - cost.getConvertedManaCost();
            for (final SpellAbility ma : payment) {
                final boolean undoable = ma.isUndoable();
                final int amount = TextUtil.split(predictMana(ma, sa, ai, ManaCostShard.GENERIC, ManaCostShard.GENERIC), ' ').length;
                ma.setUndoable(undoable);
                amounts.merge(ma.getHostCard(), amount, Integer::sum);
                spare += amount;
            }
            // a shard like {2/G} counts as two mana but one can pay it
            final boolean testAll = cost.hasAnyKind(ManaAtom.OR_2_GENERIC);
            final CardCollection sources = new CardCollection(payment.stream().map(SpellAbility::getHostCard));
            for (final Card source : new CardCollection(sources)) {
                // skip the slow test payment if the other sources make too little mana
                if (!testAll && amounts.get(source) > spare) {
                    continue;
                }
                redundant.add(source);
                final List<SpellAbility> smaller = tryPayment(cost, sa, ai, checkPlayable, effect, redundant);
                if (smaller != null && smaller.stream().allMatch(ma -> sources.contains(ma.getHostCard()) && isPlainTap(ma))) {
                    sources.remove(source);
                    spare -= amounts.get(source);
                } else {
                    redundant.remove(source);
                }
            }
        }
        return redundant;
    }

    private static List<SpellAbility> tryPayment(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai,
            final boolean checkPlayable, final boolean effect, final Collection<Card> unavailableSources) {
        // predicting mana can mark an ability as not undoable, which would change its score in the next payment
        final List<SpellAbility> undoable = ai.getCardsIn(ZoneType.Battlefield).stream()
                .flatMap(c -> getAIPlayableMana(c).stream()).filter(SpellAbility::isUndoable).collect(Collectors.toList());
        final List<SpellAbility> payment = payManaCost(new ManaCostBeingPaid(cost), sa, ai, true, checkPlayable, effect,
                Collections.emptyMap(), true, unavailableSources, null, Collections.emptySet(), Collections.emptySet(), 0);
        undoable.forEach(ma -> ma.setUndoable(true));
        return payment;
    }

    // costs only a tap, does nothing else, and its mana has no restriction or effect
    private static boolean isPlainTap(final SpellAbility ma) {
        final AbilityManaPart mana = ma.getManaPart();
        return ma.getSubAbility() == null && ma.getPayCosts().getCostParts().stream().allMatch(part -> part instanceof CostTap)
                && mana.getManaRestrictions().isEmpty() && !mana.isCannotCounterPaidWith() && !mana.addKeywords(null)
                && !mana.addsCounters(null) && !mana.getTriggersWhenSpent();
    }

    private static List<SpellAbility> payManaCost(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai,
            final boolean test, final boolean checkPlayable, final boolean effect,
            final Collection<Card> unavailableSources, final List<Mana> floatingManaSpent,
            final Collection<Card> reservedTappedCards, final Collection<Card> reservedSacrificedCards,
            final int reservedLife) {
        // caps can't change a test's result, and trials reset a half-paid filter cost or an offering or emerge choice
        final Map<Card, Integer> caps = test || cost.isPaid() || sa.isManaAbility() || sa.isOffering() || sa.isEmerge()
                ? Collections.emptyMap() : counterSources(ai);
        // spend counters only where the other sources can't pay
        if (!caps.isEmpty()) {
            final Map<Card, Integer> full = new HashMap<>(caps);
            caps.replaceAll((c, n) -> 0);
            // usually the other sources pay it all
            if (payManaCost(new ManaCostBeingPaid(cost), sa, ai, true, checkPlayable, effect, caps, true, unavailableSources,
                    null, reservedTappedCards, reservedSacrificedCards, reservedLife) == null) {
                caps.putAll(full);
                if (payManaCost(new ManaCostBeingPaid(cost), sa, ai, true, checkPlayable, effect, caps, true, unavailableSources,
                        null, reservedTappedCards, reservedSacrificedCards, reservedLife) != null) {
                    for (final Map.Entry<Card, Integer> source : caps.entrySet()) {
                        final int max = source.getValue();
                        int cap = 0;
                        source.setValue(cap);
                        while (cap < max && payManaCost(new ManaCostBeingPaid(cost), sa, ai, true, checkPlayable, effect, caps, true, unavailableSources,
                                null, reservedTappedCards, reservedSacrificedCards, reservedLife) == null) {
                            source.setValue(++cap);
                        }
                    }
                }
            }
        }
        return payManaCost(cost, sa, ai, test, checkPlayable, effect, caps, false, unavailableSources, floatingManaSpent,
                reservedTappedCards, reservedSacrificedCards, reservedLife);
    }

    private static List<SpellAbility> payManaCost(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai, final boolean test,
            boolean checkPlayable, boolean effect, final Map<Card, Integer> counterXCaps, final boolean trial,
            final Collection<Card> unavailableSources, final List<Mana> floatingManaSpent,
            final Collection<Card> reservedTappedCards, final Collection<Card> reservedSacrificedCards,
            final int reservedLife) {
        if ((sa.isOffering() && sa.getSacrificedAsOffering() == null) || (sa.isEmerge() && sa.getSacrificedAsEmerge() == null)) {
            // nothing was chosen
            return null;
        }

        // A filter's own cost is paid in the middle of another payment, which still needs what it has set aside.
        // The filter is among that; if it isn't, the ability is being activated on its own and starts afresh like any other.
        if (test || !sa.isManaAbility() || !AiCardMemory.isRememberedCard(ai, sa.getHostCard(), MemorySet.PAYS_TAP_COST)) {
            AiCardMemory.clearMemorySet(ai, MemorySet.PAYS_TAP_COST);
            AiCardMemory.clearMemorySet(ai, MemorySet.PAYS_SAC_COST);
        }
        // payments clear the shared cost memory, so put back what the forecast already committed
        for (final Card card : reservedTappedCards) {
            AiCardMemory.rememberCard(ai, card, MemorySet.PAYS_TAP_COST);
        }
        for (final Card card : reservedSacrificedCards) {
            AiCardMemory.rememberCard(ai, card, MemorySet.PAYS_SAC_COST);
        }
        adjustManaCostToAvoidNegEffects(cost, sa.getHostCard(), ai);

        List<Mana> manaSpentToPay = test ? new ArrayList<>() : sa.getPayingMana();
        List<SpellAbility> paymentList = Lists.newArrayList();
        final ManaPool manapool = ai.getManaPool();

        // Apply color/type conversion matrix if necessary (already done via autopay)
        if (ai.getControllingPlayer() == null) {
            manapool.restoreColorReplacements();
            CardPlayOption mayPlay = sa.getMayPlayOption();
            if (!effect) {
                if (sa.isSpell() && mayPlay != null) {
                    mayPlay.applyManaConvert(manapool);
                } else if (sa.isActivatedAbility() && sa.getGrantorStatic() != null && sa.getGrantorStatic().hasParam("ManaConversion")) {
                    AbilityUtils.applyManaColorConversion(manapool, sa.getGrantorStatic().getParam("ManaConversion"));
                }
            }
            if (sa.hasParam("ManaConversion")) {
                AbilityUtils.applyManaColorConversion(manapool, sa.getParam("ManaConversion"));
            }
            StaticAbilityManaConvert.manaConvert(manapool, ai, sa.getHostCard(), effect && !sa.isCastFromPlayEffect() ? null : sa);
            applyOwnManaConvert(manapool, ai, sa, effect);
        }

        // not worth checking if it makes sense to not spend floating first
        if (manapool.payManaCostFromPool(cost, sa, test, manaSpentToPay, floatingManaSpent)) {
            CostPayment.handleOfferings(sa, test, cost.isPaid());
            // paid all from floating mana
            return paymentList;
        }

        int phyLifeToPay = 2;
        boolean purePhyrexian = cost.containsOnlyPhyrexianMana();
        boolean hasConverge = sa.getHostCard().hasConverge();
        Multimap<ManaCostShard, SpellAbility> sourcesForShards = getSourcesForShards(cost, sa, ai, test, checkPlayable, hasConverge, unavailableSources);

        final CardCollection hand = otherCardsInHand(ai, sa);

        int testEnergyPool = ai.getCounters(CounterEnumType.ENERGY);
        int testLifeSpent = reservedLife;
        ManaCostShard toPay = null;
        List<SpellAbility> saExcludeList = new ArrayList<>();
        // the lands that cost life to tap (Manabarbs and its kin): none in nearly every game
        final List<TapDamageSource> painSources = ai.canLoseLife() && !ai.cantLoseForZeroOrLessLife()
                ? tapDamageSources(ai) : Collections.<TapDamageSource>emptyList();

        int rejectedLotusCost = -1;
        // Loop over mana needed
        while (!cost.isPaid()) {
            // A rejection only excludes a candidate. Any other iteration can change the payment state.
            final int previousLotusRejection = rejectedLotusCost;
            rejectedLotusCost = -1;
            while (!cost.isPaid() && !manapool.isEmpty()) {
                // would we ever not want to use pool mana?
                boolean found = false;
                for (byte color : ManaAtom.MANATYPES) {
                    if (manapool.tryPayCostWithColor(color, sa, cost, manaSpentToPay)) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    break;
                }
            }
            if (cost.isPaid()) {
                break;
            }

            if (sourcesForShards == null && !purePhyrexian) {
                // no mana abilities to use for paying
                break;
            }

            toPay = getNextShardToPay(cost, sourcesForShards);

            Collection<SpellAbility> saList = null;
            if (hasConverge &&
                    (toPay == ManaCostShard.GENERIC || toPay == ManaCostShard.X)) {
                final int unpaidColors = cost.getUnpaidColors() + cost.getColorsPaid() ^ ManaCostShard.COLORS_SUPERPOSITION;
                for (final MagicColor.Color b : ColorSet.fromMask(unpaidColors)) {
                    // try and pay other colors for converge
                    final ManaCostShard shard = ManaCostShard.valueOf(b.getColorMask());
                    saList = sourcesForShards.get(shard);
                    if (saList != null && !saList.isEmpty()) {
                        toPay = shard;
                        break;
                    }
                }
                if (saList == null || saList.isEmpty()) {
                    // failed to converge, revert to paying generic
                    saList = sourcesForShards.get(toPay);
                    hasConverge = false;
                }
            } else if (sourcesForShards == null && purePhyrexian) {
                // Phyrexian mana only: no valid mana sources, but can still pay life
                saList = Lists.newArrayList();
            } else {
                saList = sourcesForShards.get(toPay);
            }

            saList.removeAll(saExcludeList);

            final boolean ordinaryOrder = !hasConverge && !sa.hasParam("AIManaPref") && !sa.getHostCard().hasSVar("AIManaPref");
            if (ordinaryOrder) {
                saList = sparingSourcesFirst(saList, sourcesForShards, hand, cost, ai);
                if (toPay == ManaCostShard.GENERIC) {
                    saList = requiredSourcesFirst(saList, cost, sa);
                }
            }
            // Manabarbs and its kin: this is the final ordering, after mana preferences and multi-mana requirements
            saList = painfulSourcesLast(saList, ai, painSources);

            SpellAbility saPayment = saList.isEmpty() ? null : chooseManaAbility(cost, sa, ai, toPay, saList, checkPlayable || !test, paymentList);

            if (saPayment != null && ComputerUtilCost.isSacrificeSelfCost(saPayment.getPayCosts()) && sa.isTargeting(saPayment.getHostCard())) {
                // not a good idea to sac a card that you're targeting with the SA you're paying for
                saExcludeList.add(saPayment);
                continue;
            }

            // A human may spend a Lotus on any spell, so auto-pay and the playable scan must count it.
            if (saPayment != null && ai.isAI() && "BlackLotus".equals(saPayment.getParam("AILogic"))) {
                final int unpaidMana = cost.getConvertedManaCost();
                if (unpaidMana == previousLotusRejection || !SpecialCardAi.BlackLotus.shouldSpend(ai, unpaidMana)) {
                    rejectedLotusCost = unpaidMana;
                    saExcludeList.add(saPayment);
                    continue;
                }
            }

            if (saPayment == null) {
                boolean lifeInsteadOfBlack = toPay.isBlack() && ai.hasKeyword("PayLifeInsteadOf:B");
                if ((!toPay.isPhyrexian() && !lifeInsteadOfBlack)
                        || !canPayLifeForManaShard(ai, sa, phyLifeToPay)) {
                    // cannot pay
                    break;
                }
                if (test) {
                    phyLifeToPay += 2;
                }

                if (sa.hasParam("AIPhyrexianPayment")) {
                    if ("Never".equals(sa.getParam("AIPhyrexianPayment"))) {
                        break; // unwise to pay
                    } else if (sa.getParam("AIPhyrexianPayment").startsWith("OnFatalDamage.")) {
                        int dmg = Integer.parseInt(sa.getParam("AIPhyrexianPayment").substring(14));
                        if (ai.getOpponents().stream().noneMatch(PlayerPredicates.lifeLessOrEqualTo(dmg))) {
                            break; // no one to finish with the gut shot
                        }
                    }
                }

                if (toPay.isPhyrexian()) {
                    cost.payPhyrexian();
                    if (!test) {
                        sa.setSpendPhyrexianMana(true);
                    }
                } else if (lifeInsteadOfBlack) {
                    cost.decreaseShard(ManaCostShard.BLACK, 1);
                }

                if (!test) {
                    ai.payLife(2, sa, false);
                }
                continue;
            }

            if (test && saPayment != null && !canPayTestLifeCost(ai, saPayment, testLifeSpent)) {
                saExcludeList.add(saPayment);
                continue;
            }

            final int manaCostToActivate = getManaToActivate(saPayment);
            if (manaCostToActivate > 0) {
                if (test && !paymentList.isEmpty() && getManaToActivate(paymentList.get(paymentList.size() - 1)) > 0) {
                    // chaining filters risks misplay
                    saExcludeList.add(saPayment);
                    continue;
                }
                if (test && !hasFreeSourceForActivationCost(saPayment, sourcesForShards)) {
                    saExcludeList.add(saPayment);
                    continue;
                }
                // A Signet-like source is about to be activated: float the mana for its own cost first,
                // from a source the remaining cost can spare, so that its cost payment doesn't grab a
                // land that's needed for a colored shard.
                if (!test && !prepayFilterManaAbility(cost, sa, ai, saPayment, toPay, sourcesForShards, paymentList, effect, counterXCaps)) {
                    activeManaPart(saPayment).getManaPart().clearExpressChoice();
                    saExcludeList.add(saPayment);
                    continue;
                }
            }

            if (!chooseCounterX(saPayment, cost, counterXCaps)) {
                saExcludeList.add(saPayment);
                continue;
            }
            paymentList.add(saPayment);
            if (saPayment.getPayCosts().hasTapCost()) {
                AiCardMemory.rememberCard(ai, saPayment.getHostCard(), MemorySet.PAYS_TAP_COST);
            }

            final ManaCostShard triggeredShard = shardForTriggeredMana(cost, toPay, saPayment, ai, sourcesForShards);
            if (test) {
                // Check energy when testing
                CostPayEnergy energyCost = saPayment.getPayCosts().getCostEnergy();
                if (energyCost != null) {
                    testEnergyPool -= Integer.parseInt(energyCost.getAmount());
                    if (testEnergyPool < 0) {
                        // Can't pay energy cost
                        break;
                    }
                }

                String manaProduced = predictMana(saPayment, sa, ai, toPay, triggeredShard);
                payMultipleMana(cost, manaProduced, ai);
                testLifeSpent += getLifeCost(saPayment);
                // the mana to activate the ability has to come from the remaining sources
                if (manaCostToActivate > 0) {
                    cost.addManaCost(getManaCostToActivate(saPayment));
                }

                // remove to prevent re-usage since resources don't get consumed, unless a sacrifice source has fodder left
                if (!ManaSacrifice.canUseAgainInTest(ai, saPayment)) {
                    sourcesForShards.values().removeIf(CardTraitPredicates.isHostCard(saPayment.getHostCard()));
                }
            } else {
                final CostPayment pay = new CostPayment(saPayment.getPayCosts(), saPayment);
                if (!pay.payComputerCosts(new AiCostDecision(ai, saPayment, effect, true))) {
                    saPayment.setXManaCostPaid(null);
                    // saList can be a reordered copy, so exclude through the list that is applied on every pass
                    saExcludeList.add(saPayment);
                    continue;
                }

                if (ai.getController() instanceof PlayerControllerAi aic) {
                    aic.runPayingShard(triggeredShard, () -> ai.getGame().getStack().addAndUnfreeze(saPayment));
                } else {
                    ai.getGame().getStack().addAndUnfreeze(saPayment);
                }
                // subtract mana from mana pool
                manapool.payManaFromAbility(sa, cost, saPayment);

                if (hasConverge) {
                    // hack to prevent converge re-using sources
                    sourcesForShards.values().removeIf(CardTraitPredicates.isHostCard(saPayment.getHostCard()));
                } else if (!cost.isPaid() && saPayment.isActivatedAbility() && !saPayment.canPlay()) {
                    // need to consider if another use is now prevented
                    sourcesForShards.values().removeIf(s -> s == saPayment ||
                            (s.getHostCard().equals(saPayment.getHostCard()) && !s.canPlay()));
                }
            }
        }

        // clear the color or X picked for each source that was tried and then not used
        resetPayment(saExcludeList);
        CostPayment.handleOfferings(sa, test, cost.isPaid());

//        if (DEBUG_MANA_PAYMENT) {
//            System.err.printf("%s > [%s] payment has %s (%s +%d) for (%s) %s:%n\t%s%n%n",
//                    FThreads.debugGetCurrThreadId(), test ? "test" : "PROD", cost.isPaid() ? "*PAID*" : "failed", originalCost,
//                    extraMana, sa.getHostCard(), sa.toUnsuppressedString(), StringUtils.join(paymentPlan, "\n\t"));
//        }

        // The cost is still unpaid, so refund the mana and report
        if (!cost.isPaid()) {
            if (test && floatingManaSpent != null) {
                floatingManaSpent.addAll(manaSpentToPay);
            }
            manapool.refundMana(manaSpentToPay);
            if (test) {
                resetPayment(paymentList);
                // TODO should probably only record when canPlayAndPayFor
                // TODO doesn't count multiple copies filtered by dedupeCards
                Set<ManaCostBeingPaid> unpaid = AiCardMemory.getMemorySet(ai, AiCardMemory.MemorySetMana.UNPAID_COSTS);
                // a capped trial's shortfall says nothing about the cost itself
                if (unpaid != null && !trial) {
                    unpaid.add(cost);
                }
            } else {
                System.out.println("ComputerUtilMana: payManaCost() cost was not paid for " + sa + " (" +  sa.getHostCard().getName() + "). Didn't find what to pay for " + toPay);
                if (VetoLog.isEnabled()) {
                    // what the payer could use, for the report: the estimate said yes and the payer did not find it
                    int lands = 0;
                    int creatures = 0;
                    for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
                        if (c.isTapped() || c.isCreature() && c.isSick() && !c.hasKeyword(Keyword.HASTE)) {
                            continue;
                        }
                        if (c.isLand()) {
                            lands++;
                        } else if (c.isCreature()) {
                            creatures++;
                        }
                    }
                    VetoLog.note(ai, "pay-failed " + sa.getHostCard().getName() + " toPay=" + toPay
                            + " convoke=" + sa.getHostCard().hasKeyword(Keyword.CONVOKE) + " x=" + sa.getXManaCostPaid()
                            + " pool=" + ai.getManaPool().totalMana() + "(W" + ai.getManaPool().getAmountOfColor(forge.card.MagicColor.WHITE) + " U" + ai.getManaPool().getAmountOfColor(forge.card.MagicColor.BLUE)
                            + " B" + ai.getManaPool().getAmountOfColor(forge.card.MagicColor.BLACK) + " R" + ai.getManaPool().getAmountOfColor(forge.card.MagicColor.RED)
                            + " G" + ai.getManaPool().getAmountOfColor(forge.card.MagicColor.GREEN) + ")" + " untappedLands=" + lands + " readyCreatures=" + creatures
                            // the sources the payer gave up on (a cost it could not pay: Lion's Eye Diamond's discard, a sacrifice)
                            + " excluded=" + saExcludeList.stream().map(x -> x.getHostCard().getName()).distinct().sorted().collect(java.util.stream.Collectors.toList()));
                }
                sa.setSkip(true);
            }
            return null;
        }

        if (test) {
            if (floatingManaSpent != null) {
                floatingManaSpent.addAll(manaSpentToPay);
            }
            manapool.refundMana(manaSpentToPay);
            resetPayment(paymentList);
        }

        return paymentList;
    }

    // a source adding several mana that is needed either way goes first, so nothing else is tapped beside it for no reason
    private static Collection<SpellAbility> requiredSourcesFirst(final Collection<SpellAbility> shardProducers, final ManaCostBeingPaid cost, final SpellAbility sa) {
        final int generic = cost.getGenericManaAmount();
        if (generic < 2) {
            return shardProducers;
        }

        Map<Card, Integer> manaPerCard = null;
        int manaTotal = 0;
        List<SpellAbility> required = null;
        for (final SpellAbility ma : shardProducers) {
            final int amount = manaPerCard != null ? manaPerCard.get(ma.getHostCard()) : ma.totalAmountOfManaGenerated(sa, true);
            // a color fixer adds no mana beyond its cost, so Crystal Quarry's five mana don't make it required
            if (amount < 2 || onlyFixesColor(ma)) {
                continue;
            }
            if (manaPerCard == null) {
                manaPerCard = Maps.newHashMap();
                for (final SpellAbility source : shardProducers) {
                    manaPerCard.merge(source.getHostCard(), source.totalAmountOfManaGenerated(sa, true), Math::max);
                }
                for (final int mana : manaPerCard.values()) {
                    manaTotal += mana;
                }
            }
            if (manaTotal - manaPerCard.get(ma.getHostCard()) < cost.getConvertedManaCost()) {
                if (required == null) {
                    required = Lists.newArrayList();
                }
                required.add(ma);
            }
        }
        if (required == null) {
            return shardProducers;
        }

        for (final SpellAbility ma : shardProducers) {
            if (!required.contains(ma)) {
                required.add(ma);
            }
        }
        return required;
    }

    /**
     * Manabarbs and its kin: among the sources for a shard the ones that cost the least life come first (a creature or a
     * rock costs none, a land under Manabarbs one, a nonbasic one under Burning Earth two). The sort is stable, so the
     * scores of {@link #scoreManaProducingCard} still decide between sources that cost the same. Nothing changes
     * without a permanent that damages the one who taps a land.
     */
    private static Collection<SpellAbility> painfulSourcesLast(final Collection<SpellAbility> candidates, final Player ai,
            final List<TapDamageSource> sources) {
        if (sources.isEmpty() || candidates.size() < 2) {
            return candidates;
        }
        final Map<SpellAbility, Integer> damage = new IdentityHashMap<>();
        boolean any = false;
        for (final SpellAbility ma : candidates) {
            any |= damage.computeIfAbsent(ma, m -> tapDamage(ai, m, sources)) > 0;
        }
        if (!any) {
            return candidates;
        }
        final List<SpellAbility> list = new ArrayList<>(candidates);
        list.sort(Comparator.comparingInt((SpellAbility ma) -> damage.get(ma)));
        return list;
    }

    /**
     * Among the sources for a shard, prefer those whose use leaves every colour with an untapped source.
     * This never changes how many sources get tapped, only which.
     * Keeping enough sources of a colour for a card in hand (see keepSources) outranks the source scores,
     * so a held spell stays castable; leaving a colour untapped just to hide information only reorders
     * equally scored sources. Which cards are affordable is decided here, for each shard, so the sources
     * already used count with the mana they really made rather than an estimate.
     * A source that uses itself up (a spirit guide, a Treasure) or sacrifices another permanent (Ashnod's Altar)
     * keeps its scored place and does not count as keeping a colour available.
     */
    private static Collection<SpellAbility> sparingSourcesFirst(final Collection<SpellAbility> candidates,
            final Multimap<ManaCostShard, SpellAbility> sourcesForShards, final CardCollectionView hand,
            final ManaCostBeingPaid cost, final Player ai) {
        if (candidates.size() < 2) {
            return candidates;
        }
        final int[] keepSources = keepSources(hand, affordableAfterPaying(hand, ai, sourcesForShards, cost));

        // untapped sources per colour; a card counts once for every colour it can make
        final Map<Card, Integer> colorsOf = new HashMap<>();
        for (final SpellAbility ma : sourcesForShards.values()) {
            if (!usesUpSource(ma)) {
                colorsOf.merge(ma.getHostCard(), producedColors(ma, ai), (a, b) -> a | b);
            }
        }
        final int[] perColor = new int[MagicColor.WUBRG.length];
        for (final int mask : colorsOf.values()) {
            for (int i = 0; i < perColor.length; i++) {
                if ((mask & MagicColor.WUBRG[i]) != 0) {
                    perColor[i]++;
                }
            }
        }

        // the colours that would have no untapped source left after using this one
        final ToIntFunction<SpellAbility> drained = ma -> {
            final int mask = colorsOf.getOrDefault(ma.getHostCard(), 0);
            int res = 0;
            for (int i = 0; i < perColor.length; i++) {
                if ((mask & MagicColor.WUBRG[i]) != 0 && perColor[i] <= 1) {
                    res |= MagicColor.WUBRG[i];
                }
            }
            return res;
        };
        // the held colors that would be left with no source, or with one fewer than an affordable card needs
        final ToIntFunction<SpellAbility> drainedHeld = ma -> {
            final int mask = colorsOf.getOrDefault(ma.getHostCard(), 0);
            int res = 0;
            for (int i = 0; i < perColor.length; i++) {
                if ((mask & MagicColor.WUBRG[i]) != 0 && keepSources[i] > 0 && (perColor[i] <= 1 || perColor[i] == keepSources[i])) {
                    res |= MagicColor.WUBRG[i];
                }
            }
            return res;
        };

        final List<SpellAbility> list = new ArrayList<>(candidates);
        final int firstDrained = drained.applyAsInt(list.get(0));
        final int firstDrainedHeld = drainedHeld.applyAsInt(list.get(0));
        if (list.stream().allMatch(ma -> drained.applyAsInt(ma) == firstDrained && drainedHeld.applyAsInt(ma) == firstDrainedHeld)) {
            return candidates;
        }

        // a color fixer stays last even when it spares a color
        final Comparator<SpellAbility> byHeld = Comparator.<SpellAbility, Boolean>comparing(ComputerUtilMana::onlyFixesColor)
                .thenComparingInt(ma -> Integer.bitCount(drainedHeld.applyAsInt(ma)));
        final Comparator<SpellAbility> byAny = Comparator.comparingInt(ma -> Integer.bitCount(drained.applyAsInt(ma)));

        // stable sorts: ties keep the existing order, including the hand colour tie-break
        final List<SpellAbility> reusable = list.stream().filter(ma -> !usesUpSource(ma)).sorted(byHeld).collect(Collectors.toList());
        final Iterator<SpellAbility> nextReusable = reusable.iterator();
        list.replaceAll(ma -> usesUpSource(ma) ? ma : nextReusable.next());

        final int lead = scoreManaProducingCard(list.get(0).getHostCard());
        int end = 0;
        while (end < list.size() && !usesUpSource(list.get(end)) && scoreManaProducingCard(list.get(end).getHostCard()) == lead) {
            end++;
        }
        if (end > 1) {
            list.subList(0, end).sort(byHeld.thenComparing(byAny));
        }
        return list;
    }

    private static boolean usesUpSource(final SpellAbility ma) {
        return ComputerUtilCost.isSacrificeSelfCost(ma.getPayCosts()) || ManaSacrifice.isSacrificeMana(ma)
                || ma.getPayCosts().getCostParts().stream().anyMatch(part -> part instanceof CostExile && part.payCostFromSource());
    }

    private static int producedColors(final SpellAbility ma, final Player ai) {
        final SpellAbility part = activeManaPart(ma);
        final AbilityManaPart mp = part.getManaPart();
        if (mp == null) {
            return 0;
        }
        final Set<String> reflected = CardUtil.getReflectableManaColors(ma);
        int mask = triggeredColors(ma, ai);
        for (final byte c : MagicColor.WUBRG) {
            if (mp.canProduce(MagicColor.toShortString(c), part) || reflected.contains(MagicColor.toLongString(c))) {
                mask |= c;
            }
        }
        return mask;
    }

    // "Add {C}. If ..., instead add any color" scripts switch the root off and put the alternative in a sub-ability
    private static SpellAbility activeManaPart(final SpellAbility ma) {
        if (ma.getSubAbility() == null) {
            return ma;
        }
        for (SpellAbility part = ma; part != null; part = part.getSubAbility()) {
            if (part.getManaPart() != null && part.metConditions()) {
                return part;
            }
        }
        return ma;
    }

    private static String manaOf(final SpellAbility ma) {
        final SpellAbility part = activeManaPart(ma);
        return part.getManaPart().mana(part);
    }

    private static void resetPayment(List<SpellAbility> payments) {
        for (SpellAbility sa : payments) {
            activeManaPart(sa).getManaPart().clearExpressChoice();
            if (removableCounters(sa) >= 0) {
                sa.setXManaCostPaid(null);
            }
        }
    }

    /**
     * Counters this mana ability can remove from its host as its X cost, or -1 if it has no such cost, also costs mana, or makes combination mana.
     */
    private static int removableCounters(final SpellAbility ma) {
        final CostRemoveCounter remove = ma.getPayCosts().getCostPartByType(CostRemoveCounter.class);
        if (remove == null || remove.counter == null || !"X".equals(remove.getAmount()) || !remove.payCostFromSource()
                || !"Count$xPaid".equals(ma.getSVar("X")) || ma.getPayCosts().hasManaCost()
                || activeManaPart(ma).getManaPart().isComboMana()) {
            return -1;
        }
        final Card host = ma.getHostCard();
        final int counters = host.getCounters(remove.counter);
        // removing +1/+1 counters must leave the creature alive
        if (remove.counter.is(CounterEnumType.P1P1) && host.isCreature() && !host.hasKeyword(Keyword.UNDYING)) {
            return Math.max(0, Math.min(counters, host.getLethalDamage() - 1));
        }
        return counters;
    }

    // the battlefield sources whose X counters can be spent right now, with the most each can remove
    private static Map<Card, Integer> counterSources(final Player ai) {
        final Map<Card, Integer> sources = new HashMap<>();
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (!c.hasCounters()) {
                continue;
            }
            for (final SpellAbility ma : c.getManaAbilities()) {
                final int counters = removableCounters(ma);
                if (counters > 0) {
                    ma.setActivatingPlayer(ai);
                    if (ma.canPlay()) {
                        sources.merge(c, counters, Math::max);
                    }
                }
            }
        }
        return sources;
    }

    /**
     * Sets X to the fewest of its removable counters, the cost left to pay beyond its mana at X=0, and its cap from {@link #payManaCost}.
     * @return false if the source then makes no mana at all, with X and its color choice cleared
     */
    private static boolean chooseCounterX(final SpellAbility ma, final ManaCostBeingPaid cost, final Map<Card, Integer> caps) {
        final int counters = removableCounters(ma);
        if (counters < 0) {
            return true;
        }
        ma.setXManaCostPaid(0);
        final String base = GameActionUtil.generatedTotalMana(ma);
        final int owed = cost.getConvertedManaCost() - (base.isEmpty() ? 0 : TextUtil.split(base, ' ').length);
        ma.setXManaCostPaid(Math.max(0, Math.min(Math.min(counters, owed), caps.getOrDefault(ma.getHostCard(), Integer.MAX_VALUE))));
        if (GameActionUtil.generatedTotalMana(ma).isEmpty()) {
            ma.setXManaCostPaid(null);
            activeManaPart(ma).getManaPart().clearExpressChoice();
            return false;
        }
        return true;
    }

    /**
     * Before a filter mana ability (e.g. Azorius Signet) is activated for real, tap ordinary sources
     * for the mana it costs so that mana is floating when the ability's own cost gets paid.
     * Sources that the rest of the cost still needs for a colored shard are left alone.
     *
     * @return false if no suitable source could be found for (the rest of) that mana.
     */
    private static boolean prepayFilterManaAbility(final ManaCostBeingPaid cost, final SpellAbility sa, final Player ai,
            final SpellAbility filter, final ManaCostShard toPay, final Multimap<ManaCostShard, SpellAbility> sourcesForShards,
            final List<SpellAbility> paymentList, final boolean effect, final Map<Card, Integer> caps) {
        final Card filterHost = filter.getHostCard();
        final ManaPool manapool = ai.getManaPool();

        // what the cost will look like once the filter has produced its mana
        final ManaCostBeingPaid remaining = new ManaCostBeingPaid(cost);
        payMultipleMana(remaining, predictMana(filter, sa, ai, toPay, toPay), ai);

        final ManaCost toActivate = getManaCostToActivate(filter);
        final Set<SpellAbility> tried = new HashSet<>();
        while (true) {
            // what the floating mana leaves of the filter's cost; it stays in the pool to pay that cost
            final ManaCostBeingPaid toFloat = new ManaCostBeingPaid(toActivate);
            payMultipleMana(toFloat, floatingMana(manapool, filter), ai);
            if (toFloat.isPaid()) {
                return true;
            }
            final ManaCostShard shard = getNextShardToPay(toFloat, sourcesForShards);
            SpellAbility chosen = null;
            for (final SpellAbility m : sourcesForShards.get(shard)) {
                final Card host = m.getHostCard();
                if (host.equals(filterHost) || getManaToActivate(m) > 0 || tried.contains(m)) {
                    continue;
                }
                m.setActivatingPlayer(ai);
                if (!m.canPlay()) {
                    continue;
                }
                // the shards of the rest of the cost that only this source can still pay
                long needed = 0;
                for (final ManaCostShard other : remaining.getDistinctShards()) {
                    if (other.isGeneric() || other == ManaCostShard.X) {
                        continue;
                    }
                    final long others = sourcesForShards.get(other).stream().map(SpellAbility::getHostCard)
                            .filter(c -> !c.equals(host) && !c.equals(filterHost)).distinct().count();
                    needed += Math.max(0, remaining.getUnpaidShards(other) - others);
                }
                final boolean counterX = removableCounters(m) >= 0;
                if ((needed > 0 && !counterX) || !canPayShardWithSpellAbility(shard, ai, m, filter, toFloat, true, toFloat.getXManaCostPaidByColor())) {
                    continue;
                }
                if (counterX) {
                    final ManaCostBeingPaid remainingWithFloat = new ManaCostBeingPaid(remaining);
                    remainingWithFloat.addManaCost(toFloat.toManaCost());
                    if (!chooseCounterX(m, remainingWithFloat, caps)) {
                        continue;
                    }
                    // a counter source may be the last of a needed color if its extra mana covers those shards
                    if (TextUtil.split(predictMana(m, sa, ai, shard, shard), ' ').length - toFloat.getConvertedManaCost() < needed) {
                        m.setXManaCostPaid(null);
                        activeManaPart(m).getManaPart().clearExpressChoice();
                        continue;
                    }
                }
                chosen = m;
                break;
            }
            if (chosen == null) {
                return false;
            }
            tried.add(chosen);

            if (chosen.getPayCosts().hasTapCost()) {
                AiCardMemory.rememberCard(ai, chosen.getHostCard(), MemorySet.PAYS_TAP_COST);
            }
            if (!new CostPayment(chosen.getPayCosts(), chosen).
                    payComputerCosts(new AiCostDecision(ai, chosen, effect, true))) {
                if (chosen.getPayCosts().hasTapCost()) {
                    AiCardMemory.forgetCard(ai, chosen.getHostCard(), MemorySet.PAYS_TAP_COST);
                }
                chosen.setXManaCostPaid(null);
                continue;
            }
            ai.getGame().getStack().addAndUnfreeze(chosen);
            paymentList.add(chosen);
            final SpellAbility used = chosen;
            if (!used.canPlay()) {
                sourcesForShards.values().removeIf(s -> s == used || (s.getHostCard().equals(used.getHostCard()) && !s.canPlay()));
            }
        }
    }

    /**
     * Creates a mapping between the required mana shards and the available spell abilities to pay for them
     */
    private static Multimap<ManaCostShard, SpellAbility> getSourcesForShards(final ManaCostBeingPaid cost,
            final SpellAbility sa, final Player ai, final boolean test, final boolean checkPlayable,
            final boolean hasConverge, final Collection<Card> unavailableSources) {
        // arrange all mana abilities by color produced.
        final ListMultimap<Integer, SpellAbility> manaAbilityMap = groupSourcesByManaColor(ai, checkPlayable, unavailableSources);
        if (manaAbilityMap.isEmpty()) {
            // no mana abilities, bailing out
            return null;
        }
        if (DEBUG_MANA_PAYMENT) {
            System.out.println("DEBUG_MANA_PAYMENT: manaAbilityMap = " + manaAbilityMap);
        }

        // select which abilities may be used for each shard
        Multimap<ManaCostShard, SpellAbility> sourcesForShards = groupAndOrderToPayShards(ai, manaAbilityMap, cost);
        if (hasConverge) {
            // add extra colors for paying converge
            final int unpaidColors = cost.getUnpaidColors() + cost.getColorsPaid() ^ ManaCostShard.COLORS_SUPERPOSITION;
            for (final MagicColor.Color color : ColorSet.fromMask(unpaidColors)) {
                final byte b = color.getColorMask();
                final ManaCostShard shard = ManaCostShard.valueOf(b);
                if (!sourcesForShards.containsKey(shard)) {
                    if (ai.getManaPool().canPayForShardWithColor(shard, b)) {
                        for (SpellAbility saMana : manaAbilityMap.get((int)b)) {
                            sourcesForShards.get(shard).add(saMana);
                        }
                    }
                }
            }
        }

        sortManaAbilities(sourcesForShards, manaAbilityMap, ai, sa, cost);
        if (DEBUG_MANA_PAYMENT) {
            System.out.println("DEBUG_MANA_PAYMENT: sourcesForShards = " + sourcesForShards);
        }
        return sourcesForShards;
    }

    private static void setComboManaChoice(final Player ai, final SpellAbility manaAb, final ManaCostBeingPaid cost) {
        final StringBuilder choiceString = new StringBuilder();
        final AbilityManaPart comboMana = manaAb.getManaPart();

        int amount = manaAb.hasParam("Amount") ? AbilityUtils.calculateAmount(manaAb.getHostCard(), manaAb.getParam("Amount"), manaAb) : 1;
        final ManaCostBeingPaid testCost = new ManaCostBeingPaid(cost);
        final String[] comboColors = comboMana.getComboColors(manaAb).split(" ");
        for (int nMana = 1; nMana <= amount; nMana++) {
            String choice = "";
            // Use expressChoice first
            if (!comboMana.getExpressChoice().isEmpty()) {
                choice = comboMana.getExpressChoice();
                comboMana.clearExpressChoice();
                byte colorMask = ManaAtom.fromName(choice);
                if (manaAb.canProduce(choice) && satisfiesColorChoice(comboMana, choiceString, choice) && testCost.isAnyPartPayableWith(colorMask, ai.getManaPool())) {
                    choiceString.append(choice);
                    payMultipleMana(testCost, choice, ai);
                    continue;
                }
            }
            // check colors needed for cost
            if (!testCost.isPaid()) {
                // Loop over combo colors
                for (String color : comboColors) {
                    if (satisfiesColorChoice(comboMana, choiceString, choice) && testCost.needsColor(ManaAtom.fromName(color), ai.getManaPool())) {
                        payMultipleMana(testCost, color, ai);
                        if (nMana != 1) {
                            choiceString.append(" ");
                        }
                        choiceString.append(color);
                        choice = color;
                        break;
                    }
                }
                if (!choice.isEmpty()) {
                    continue;
                }
            }
            // check if combo mana can produce most common color in hand
            String commonColor = ComputerUtilCard.getMostProminentColor(ai.getCardsIn(ZoneType.Hand));
            if (!commonColor.isEmpty() && satisfiesColorChoice(comboMana, choiceString, MagicColor.toShortString(commonColor)) && comboMana.getComboColors(manaAb).contains(MagicColor.toShortString(commonColor))) {
                choice = MagicColor.toShortString(commonColor);
            } else {
                // default to first available color
                for (String c : comboColors) {
                    if (satisfiesColorChoice(comboMana, choiceString, c)) {
                        choice = c;
                        break;
                    }
                }
            }
            if (nMana != 1) {
                choiceString.append(" ");
            }
            choiceString.append(choice);
        }
        if (choiceString.toString().isEmpty()) {
            choiceString.append("0");
        }

        comboMana.setExpressChoice(choiceString.toString());
    }

    private static boolean satisfiesColorChoice(AbilityManaPart abMana, StringBuilder choices, String choice) {
        return !abMana.getOrigProduced().contains("Different") || !choices.toString().contains(choice);
    }

    private static boolean canPayShardWithSpellAbility(ManaCostShard toPay, Player ai, SpellAbility ma, SpellAbility sa, ManaCostBeingPaid cost, boolean checkCosts, Map<String, Integer> xManaCostPaidByColor) {
        final Card sourceCard = ma.getHostCard();

        // A Command-zone mana effect that is a piece of a known win combo is reserved for that combo's payoff.
        // Other Command-zone mana abilities (including unrelated commanders) keep their normal payment behavior.
        if (ai.isAI() && sourceCard.isInZone(ZoneType.Command)
                && ComboCatalog.isWinComboPiece(sourceCard)
                && !ComboCatalog.canUseCommandManaSourceFor(ai, sourceCard, sa)) {
            return false;
        }

        if (isManaSourceReserved(ai, sourceCard)) {
            return false;
        }

        // a mana ability that discards the hand (Lion's Eye Diamond) is not for paying a spell while the hand holds the
        // finisher or the engine of a storm deck: it was cracked with Tendrils of Agony in hand and the kill was gone
        if (ma != sa && ma.getPayCosts() != null && ma.getPayCosts().hasSpecificCostType(forge.game.cost.CostDiscard.class)
                && ai.isAI()
                && ComboPlan.holdsKillPiece(ai)) {
            return false;
        }

        // a mana ability that exiles another creature (Food Chain) is for a loop that goes round it, not for paying a
        // spell: paid like that it exiled the Craterhoof Behemoth that had just been cast, to cast a Squee
        if (ma != sa && ma.getPayCosts() != null && ai.isAI() && ma.getPayCosts().getCostParts().stream()
                .anyMatch(part -> part instanceof CostExile && !part.payCostFromSource()
                        && String.valueOf(part.getType()).contains("Creature"))) {
            return false;
        }

        if (toPay.isSnow() && !sourceCard.isSnow()) {
            return false;
        }

        final SpellAbility part = activeManaPart(ma);
        final AbilityManaPart m = part.getManaPart();
        if (!m.meetsManaRestrictions(sa)) {
            return false;
        }

        if (checkCosts) {
            // Check if AI can still play this mana ability
            ma.setActivatingPlayer(ai);
            if (!CostPayment.canPayAdditionalCosts(ma.getPayCosts(), ma, false)) {
                return false;
            }
            if (ma.getRestrictions() != null && ma.getRestrictions().isInstantSpeed()) {
                return false;
            }
        }

        if (m.isComboMana()) {
            for (String s : m.getComboColors(part).split(" ")) {
                if (toPay == ManaCostShard.COLORED_X && !ManaCostBeingPaid.canColoredXShardBePaidByColor(s, xManaCostPaidByColor)) {
                    continue;
                }

                if (!sa.allowsPayingWithShard(sourceCard, ManaAtom.fromName(s))) {
                    continue;
                }

                if (ai.getManaPool().canPayForShardWithColor(toPay, ManaAtom.fromName(s))) {
                    // usually we'll want to produce color that matches the shard
                    ColorSet shared = ColorSet.fromMask(toPay.getColorMask()).getSharedColors(ColorSet.fromNames(m.getComboColors(part).split(" ")));
                    // but other effects might still lead to a more permissive payment
                    if (!shared.isColorless()) {
                        m.setExpressChoice(shared.iterator().next().getShortName());
                    }
                    setComboManaChoice(ai, part, cost);
                    return true;
                }
            }
            return false;
        }

        if (ma.getApi() == ApiType.ManaReflected) {
            Set<String> reflected = CardUtil.getReflectableManaColors(ma);

            for (byte c : MagicColor.WUBRGC) {
                if (toPay == ManaCostShard.COLORED_X && !ManaCostBeingPaid.canColoredXShardBePaidByColor(MagicColor.toShortString(c), xManaCostPaidByColor)) {
                    continue;
                }

                if (!sa.allowsPayingWithShard(sourceCard, c)) {
                    continue;
                }

                if (ai.getManaPool().canPayForShardWithColor(toPay, c) && reflected.contains(MagicColor.toLongString(c))) {
                    m.setExpressChoice(MagicColor.toShortString(c));
                    return true;
                }
            }
            return false;
        }

        // pick the color for an ability that chooses it on resolution (Nykthos), and chooseColor uses this pick
        if (m.choosesColorOnResolution(part)) {
            final int[] amounts = m.amountsIfChosen(part);
            byte best = 0;
            int most = 0;
            for (int i = 0; i < amounts.length; i++) {
                final byte c = MagicColor.WUBRG[i];
                if (toPay == ManaCostShard.COLORED_X && !ManaCostBeingPaid.canColoredXShardBePaidByColor(MagicColor.toShortString(c), xManaCostPaidByColor)) {
                    continue;
                }
                if (!sa.allowsPayingWithShard(sourceCard, c) || !ai.getManaPool().canPayForShardWithColor(toPay, c)) {
                    continue;
                }
                if (amounts[i] > most) {
                    best = c;
                    most = amounts[i];
                }
            }
            if (best == 0) {
                return false;
            }
            m.setExpressChoice(MagicColor.toShortString(best));
            return true;
        }

        if (!sa.allowsPayingWithShard(sourceCard, MagicColor.fromName(m.getOrigProduced()))) {
            return false;
        }

        if (toPay == ManaCostShard.COLORED_X) {
            for (String s : m.mana(part).split(" ")) {
                if (ManaCostBeingPaid.canColoredXShardBePaidByColor(s, xManaCostPaidByColor)) {
                    return true;
                }
            }
            return false;
        }

        if (m.isAnyMana()) {
            byte colorChoice = 0;
            if (toPay.isOr2Generic()) {
                colorChoice = toPay.getColorMask();
            } else {
                // Generic/hybrid: prefer hand+battlefield identity over the W-first WUBRG scan.
                final byte prominent = toPay.isGeneric() || toPay.isMultiColor() ? CardFactoryUtil.getMostProminentColors(
                        ai.getCardsIn(ZoneType.Hand, ZoneType.Battlefield)) : 0;
                for (byte c : MagicColor.WUBRG) {
                    if ((prominent == 0 || (prominent & c) != 0) && ai.getManaPool().canPayForShardWithColor(toPay, c)) {
                        colorChoice = c;
                        break;
                    }
                }
            }
            m.setExpressChoice(MagicColor.toShortString(colorChoice));
        }

        return true;
    }

    // returns true if sourceCard is reserved as a mana source for payment
    // for the future spell to be cast in another phase. However, if the spell ability that is
    // being considered for casting is high priority, then mana source reservation will be ignored.
    private static boolean isManaSourceReserved(Player ai, Card sourceCard) {
        if (!ai.isAI() || !(ai.getController() instanceof PlayerControllerAi)) {
            return false;
        }

        final AiController flatMcAi = ((PlayerControllerAi)ai.getController()).getAi();
        if (flatMcAi.flatMonteCarloActive()) {
            // Flat Monte Carlo compares plays with every source free, and the heuristics reserve sources for the "next
            // spell" while they judge each candidate: a play it picked then found itself one or two mana short of its
            // own cost (Regal Force with six of seven, Force of Will with four of five) and was not cast
            return false;
        }

        // reserved for spell synchronization
        if (AiCardMemory.isRememberedCard(ai, sourceCard, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_NEXT_SPELL)) {
            return true;
        }

        PhaseType curPhase = ai.getGame().getPhaseHandler().getPhase();
        AiController aic = flatMcAi;

        // For combat tricks, always obey mana reservation
        if (curPhase == PhaseType.COMBAT_DECLARE_BLOCKERS || curPhase == PhaseType.CLEANUP) {
            if (ai.getGame().getPhaseHandler().isPlayerTurn(ai)) {
                AiCardMemory.clearMemorySet(ai, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_DECLBLK);
            } else {
                AiCardMemory.clearMemorySet(ai, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_ENEMY_DECLBLK);
                AiCardMemory.clearMemorySet(ai, AiCardMemory.MemorySet.CHOSEN_FOG_EFFECT);
            }
        } else if (AiCardMemory.isRememberedCard(ai, sourceCard, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_DECLBLK) ||
                AiCardMemory.isRememberedCard(ai, sourceCard, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_ENEMY_DECLBLK)) {
            // This mana source is held elsewhere for a combat trick.
            return true;
        }

        int chanceToReserve = aic.getIntProperty(AiProps.RESERVE_MANA_FOR_MAIN2_CHANCE);
        // TODO use Math.min(100 - AiAbilityDecision.rating(), chanceToReserve)
        if (chanceToReserve == 0 || !MyRandom.percentTrue(chanceToReserve)) {
            // using a reserved source might make rest of reservation pointless, but that's tricky to conclude
            return false;
        }

        if (curPhase == PhaseType.MAIN2 || curPhase == PhaseType.CLEANUP) {
            AiCardMemory.clearMemorySet(ai, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2);
        } else if (AiCardMemory.isRememberedCard(ai, sourceCard, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2)) {
            // mana source is held elsewhere for a Main 2 spell
            return true;
        }

        return false;
    }

    private static ManaCostShard getNextShardToPay(ManaCostBeingPaid cost, Multimap<ManaCostShard, SpellAbility> sourcesForShards) {
        List<ManaCostShard> shardsToPay = Lists.newArrayList(cost.getDistinctShards());
        // optimize order so that the shards with less available sources are considered first
        shardsToPay.sort(Comparator.comparingInt(shard -> sourcesForShards.get(shard).size()));
        // mind the priorities
        // * Pay mono-colored first
        // * Pay 2/C with matching colors
        // * pay hybrids
        // * pay phyrexian, keep mana for colorless
        // * pay generic
        return cost.getShardToPayByPriority(shardsToPay, ColorSet.WUBRG.getColor());
    }

    private static void adjustManaCostToAvoidNegEffects(ManaCostBeingPaid cost, final Card card, Player ai) {
        // Make mana needed to avoid negative effect a mandatory cost for the AI
        for (String manaPart : card.getSVar("ManaNeededToAvoidNegativeEffect").split(",")) {
            // convert long color strings to short color strings
            if (manaPart.isEmpty()) {
                continue;
            }

            byte mask = ManaAtom.fromName(manaPart);

            // make mana mandatory for AI
            if (!cost.needsColor(mask, ai.getManaPool()) && cost.getGenericManaAmount() > 0) {
                ManaCostShard shard = ManaCostShard.valueOf(mask);
                cost.increaseShard(shard, 1);
                cost.decreaseGenericMana(1);
            }
        }
    }

    /**
     * <p>
     * payMultipleMana.
     * </p>
     * @param mana
     *            a {@link java.lang.String} object.
     * @return a boolean.
     */
    private static String payMultipleMana(ManaCostBeingPaid testCost, String mana, final Player p) {
        List<String> unused = new ArrayList<>(4);
        for (String manaPart : TextUtil.split(mana, ' ')) {
            if (StringUtils.isNumeric(manaPart)) {
                for (int i = Integer.parseInt(manaPart); i > 0; i--) {
                    boolean wasNeeded = testCost.ai_payMana("1", p.getManaPool());
                    if (!wasNeeded) {
                        unused.add(Integer.toString(i));
                        break;
                    }
                }
            } else {
                String color = MagicColor.toShortString(manaPart);
                boolean wasNeeded = testCost.ai_payMana(color, p.getManaPool());
                if (!wasNeeded) {
                    unused.add(color);
                }
            }
        }
        return unused.isEmpty() ? null : StringUtils.join(unused, ' ');
    }

    /**
     * Find all mana sources.
     * @param manaAbilityMap The map of SpellAbilities that produce mana.
     * @return Were all mana sources found?
     */
    private static Multimap<ManaCostShard, SpellAbility> groupAndOrderToPayShards(final Player ai, final ListMultimap<Integer, SpellAbility> manaAbilityMap,
            final ManaCostBeingPaid cost) {
        // EnumMap-backed so keySet()/entries() iterate in ManaCostShard declaration order rather
        // than the enum's identity-hash order (which varies per JVM run). sortManaAbilities and
        // getNextShardToPay walk this keySet, so a nondeterministic order there made the AI's
        // choice of which source to tap - and thus its whole line of play - nondeterministic.
        SetMultimap<ManaCostShard, SpellAbility> res =
                MultimapBuilder.enumKeys(ManaCostShard.class).linkedHashSetValues().build();

        // filter abilities add their own cost to the cost when used, so keep sources at hand for it
        final List<ManaCostShard> shards = Lists.newArrayList(cost.getDistinctShards());
        boolean hasGenericFilters = false;
        for (final SpellAbility m : manaAbilityMap.get(ManaAtom.GENERIC)) {
            final ManaCost toActivate = getManaCostToActivate(m);
            if (toActivate == null) {
                continue;
            }
            hasGenericFilters |= toActivate.getGenericCost() > 0;
            for (final ManaCostShard shard : toActivate) {
                if (!shards.contains(shard)) {
                    shards.add(shard);
                }
            }
        }
        if ((cost.getGenericManaAmount() > 0 || cost.hasAnyKind(ManaAtom.OR_2_GENERIC) || hasGenericFilters) && manaAbilityMap.containsKey(ManaAtom.GENERIC)) {
            res.putAll(ManaCostShard.GENERIC, manaAbilityMap.get(ManaAtom.GENERIC));
        }

        // loop over cost parts
        for (ManaCostShard shard : shards) {
            if (DEBUG_MANA_PAYMENT) {
                System.out.println("DEBUG_MANA_PAYMENT: shard = " + shard);
            }
            if (shard == ManaCostShard.S) {
                res.putAll(shard, manaAbilityMap.get(ManaAtom.IS_SNOW));
                continue;
            }

            if (shard.isOr2Generic()) {
                Integer colorKey = (int) shard.getColorMask();
                if (manaAbilityMap.containsKey(colorKey)) {
                    res.putAll(shard, manaAbilityMap.get(colorKey));
                }
                if (manaAbilityMap.containsKey(ManaAtom.GENERIC)) {
                    res.putAll(shard, manaAbilityMap.get(ManaAtom.GENERIC));
                }
                continue;
            }

            if (shard == ManaCostShard.GENERIC) {
                continue;
            }

            for (Integer colorint : manaAbilityMap.keySet()) {
                // apply mana color change matrix here
                if (ai.getManaPool().canPayForShardWithColor(shard, colorint.byteValue())) {
                    for (SpellAbility sa : manaAbilityMap.get(colorint)) {
                        if (!res.get(shard).contains(sa)) {
                            res.put(shard, sa);
                        }
                    }
                }
            }
        }

        return res;
    }

    /**
     * Calculate the ManaCost for the given SpellAbility.
     * @param sa The SpellAbility to calculate for.
     * @param test test
     * @param extraMana extraMana
     * @return ManaCost
     */
    public static ManaCostBeingPaid calculateManaCost(final Cost cost, final SpellAbility sa, final Player payer, final boolean test, final int extraMana, final boolean effect) {
        Card host = sa.getHostCard();
        Zone castFromBackup = null;
        if (test && sa.isSpell() && !host.isInZone(ZoneType.Stack)) {
            castFromBackup = host.getCastFrom();
            host.setCastFrom(host.getLastKnownZone());
        }

        Cost payCosts;
        if (test) {
            payCosts = CostAdjustment.adjust(cost, sa, effect);
            // prevent asking Human when only predicting
            if (!payer.getController().isAI()) {
                sa.setMaxWaterbend(null);
            }
        } else {
            // when not testing CostPayment already handled raise
            payCosts = cost;
        }
        CostPartMana manapart = payCosts != null ? payCosts.getCostMana() : null;
        final ManaCost mana = payCosts != null ? ( manapart == null ? ManaCost.ZERO : manapart.getManaCostFor(sa) ) : ManaCost.NO_COST;

        ManaCostBeingPaid manaCost = new ManaCostBeingPaid(mana);

        // Tack xMana Payments into mana here if X is a set value
        if (manaCost.getXcounter() > 0 || extraMana > 0) {
            int manaToAdd = 0;
            int xCounter = manaCost.getXcounter();
            if (test && extraMana > 0) {
                final int multiplicator = Math.max(xCounter, 1);
                manaToAdd = extraMana * multiplicator;
            } else {
                manaToAdd = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("XAlternative", "X"), sa) * xCounter;
            }

            if (manaToAdd < 1 && payCosts != null && payCosts.getCostMana().getXMin() > 0) {
                // AI cannot really handle X costs properly but this keeps AI from violating rules
                manaToAdd = 1;
            }

            String xColor = sa.getXColor();
            if (xColor == null) {
                xColor = "1";
            }
            if (host.hasKeyword("Spend only colored mana on X. No more than one mana of each color may be spent this way.")) {
                xColor = "WUBRGX";
            }
            if (xCounter > 0) {
                manaCost.setXManaCostPaid(manaToAdd / xCounter, xColor);
            } else {
                manaCost.increaseShard(ManaCostShard.parseNonGeneric(xColor), manaToAdd);
            }

            if (!test) {
                sa.setXManaCostPaid(manaToAdd / xCounter);
            }
        }

        CostAdjustment.adjust(manaCost, sa, payer, null, test, effect);

        if ("NumTimes".equals(sa.getParam("Announce"))) { // e.g. the Adversary cycle
            ManaCost mkCost = sa.getPayCosts().getTotalMana();
            ManaCost mCost = ManaCost.ZERO;
            for (int i = 0; i < 10; i++) {
                mCost = ManaCost.combine(mCost, mkCost);
                ManaCostBeingPaid mcbp = new ManaCostBeingPaid(mCost);
                if (!canPayManaCost(mcbp, sa, sa.getActivatingPlayer(), true)) {
                    host.setSVar("NumTimes", "Number$" + i);
                    break;
                }
            }
        }

        if (test && sa.isSpell() && !host.isInZone(ZoneType.Stack)) {
            host.setCastFrom(castFromBackup);
        }

        return manaCost;
    }

    // This method can be used to estimate the total amount of mana available to the player,
    // including the mana available in that player's mana pool
    public static int getAvailableManaEstimate(final Player p) {
        return getAvailableManaEstimate(p, true);
    }
    public static int getAvailableManaEstimate(final Player p, final boolean checkPlayable) {
        int availableMana = 0;

        final CardCollectionView manaZones = CardCollection.combine(p.getCardsIn(ZoneType.Battlefield), p.getCardsIn(ZoneType.Command));
        final List<Card> srcs = CardLists.filter(manaZones, c -> !c.getManaAbilities().isEmpty());

        int maxProduced = 0;
        int producedWithCost = 0;
        int lifeSpent = 0;
        boolean hasSourcesWithNoManaCost = false;

        for (Card src : srcs) {
            maxProduced = 0;
            int lifeSpentByBest = 0;

            for (SpellAbility ma : src.getManaAbilities()) {
                ma.setActivatingPlayer(p);
                // mana that needs a sacrifice only counts when something that costs next to nothing can be given up
                if (!checkPlayable || ma.canPlay()) {
                    if (ManaSacrifice.isSacrificeMana(ma) && !ManaSacrifice.hasExpendableFodder(p, ma)) {
                        continue;
                    }
                    int costsToActivate = getManaToActivate(ma);
                    int producedTotal = -costsToActivate;
                    final int counters = removableCounters(ma);
                    final Integer xPaid = ma.getXManaCostPaid();
                    if (counters >= 0) {
                        ma.setXManaCostPaid(counters);
                    }
                    // a sub-ability can make the mana instead, when the first part's condition isn't met
                    for (SpellAbility part = ma; part != null; part = part.getSubAbility()) {
                        producedTotal += part.amountOfManaGenerated(true);
                    }
                    if (counters >= 0) {
                        ma.setXManaCostPaid(xPaid);
                    }
                    int lifeSpentByAbility = 0;
                    final int lifeCost = getLifeCost(ma);
                    if (lifeCost > 0) {
                        final int uses = maxLifeManaUses(p, ma, lifeSpent);
                        if (uses == 0) {
                            continue;
                        }
                        producedTotal *= uses;
                        lifeSpentByAbility = lifeCost * uses;
                    }

                    if (costsToActivate > 0) {
                        producedWithCost += producedTotal;
                    } else if (!hasSourcesWithNoManaCost) {
                        hasSourcesWithNoManaCost = true;
                    }

                    if (producedTotal > maxProduced || producedTotal == maxProduced && lifeSpentByAbility < lifeSpentByBest) {
                        maxProduced = producedTotal;
                        lifeSpentByBest = lifeSpentByAbility;
                    }
                }
            }

            availableMana += maxProduced;
            lifeSpent += lifeSpentByBest;
        }

        availableMana += p.getManaPool().totalMana();

        if (producedWithCost > 0 && !hasSourcesWithNoManaCost) {
            availableMana -= producedWithCost; // probably can't activate them, no other mana available
        }

        return availableMana;
    }

    /**
     * Renewable mana sources expected to remain available on the AI's next turn. Only battlefield permanents with
     * reusable mana abilities count: Command-zone effects such as Channel are temporary, cards in hand are not yet
     * sources, and one-shot sacrifice sources cannot be assumed to survive until the next turn.
     */
    public static CardCollection getManaSourcesForNextTurn(final Player ai) {
        final CardCollection sources = new CardCollection();
        if (ai == null) {
            return sources;
        }
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            for (final SpellAbility ability : getAIPlayableMana(c)) {
                final Cost cost = ability.getPayCosts();
                if (cost != null && cost.isReusuableResource()) {
                    sources.add(c);
                    break;
                }
            }
        }
        return sources;
    }

    /** A permanent of the table that damages whoever taps a land for mana (Manabarbs): its trigger and the effect of it. */
    private static final class TapDamageSource {
        final Card host;
        final Trigger trigger;
        final SpellAbility effect;

        TapDamageSource(final Card host, final Trigger trigger, final SpellAbility effect) {
            this.host = host;
            this.trigger = trigger;
            this.effect = effect;
        }
    }

    /**
     * The permanents of the table that damage the one who taps a land, found in one pass over the battlefield. Empty (and
     * no allocation beyond that) in the games without a Manabarbs, which are nearly all of them.
     */
    /**
     * The effect of this trigger of the host when it damages the one who taps a land for mana (to the player of {@code ai}),
     * or null. The one criterion for "a permanent that hurts the tapper": the damage sources and the removal exemption share it.
     */
    public static SpellAbility tapDamageEffect(final Card host, final Trigger t, final Player ai) {
        if (t.getMode() != TriggerType.TapsForMana) {
            return null;
        }
        final SpellAbility effect = t.ensureAbility();
        if (effect == null || effect.getApi() != ApiType.DealDamage) {
            return null;
        }
        final String defined = effect.getParamOrDefault("Defined", "");
        return defined.equals("TriggeredActivator") || defined.equals("You") && host.getController().equals(ai) ? effect : null;
    }

    /** The permanent damages the one who taps a land for mana: it has a trigger that {@link #tapDamageEffect} accepts. */
    public static boolean damagesWhoeverTaps(final Card host, final Player ai) {
        for (final Trigger t : host.getTriggers()) {
            if (tapDamageEffect(host, t, ai) != null) {
                return true;
            }
        }
        return false;
    }

    private static List<TapDamageSource> tapDamageSources(final Player ai) {
        List<TapDamageSource> found = null;
        for (final Card host : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            for (final Trigger t : host.getTriggers()) {
                final SpellAbility effect = tapDamageEffect(host, t, ai);
                if (effect != null) {
                    if (found == null) {
                        found = new ArrayList<>(2);
                    }
                    found.add(new TapDamageSource(host, t, effect));
                }
            }
        }
        return found == null ? Collections.<TapDamageSource>emptyList() : found;
    }

    private static int tapDamage(final Player ai, final Card source, final List<TapDamageSource> sources) {
        if (sources.isEmpty() || source == null || !source.isLand()) {
            return 0;
        }
        int total = 0;
        for (final TapDamageSource d : sources) {
            if (d.host == source) {
                continue; // the own triggers of a land (pain lands) are weighed by the sorting
            }
            final String valid = d.trigger.getParam("ValidCard");
            if (valid != null && !source.isValid(valid, d.host.getController(), d.host, null)) {
                continue;
            }
            int dmg = AbilityUtils.calculateAmount(d.host, d.effect.getParamOrDefault("NumDmg", "1"), d.effect);
            dmg = replaceTapDamage(ai, dmg, d.host);
            total += Math.max(0, dmg);
        }
        return total;
    }

    /**
     * The life that this one mana ability costs: what the permanents of the table do to whoever taps its land, plus the
     * damage of the ability itself (Ancient Tomb, the coloured ability of a pain land, City of Brass). Karplusan Forest's
     * colourless ability costs only the former, its coloured ones both.
     */
    private static int tapDamage(final Player ai, final SpellAbility ma, final List<TapDamageSource> sources) {
        return tapDamage(ai, ma.getHostCard(), sources) + ownTapDamage(ai, ma);
    }

    /** The damage to the controller that the mana ability itself deals: its own sub-abilities and the Taps triggers of its host. */
    private static int ownTapDamage(final Player ai, final SpellAbility ma) {
        final Card host = ma.getHostCard();
        if (host == null) {
            return 0;
        }
        int total = 0;
        for (SpellAbility sub = ma.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
            if (sub.getApi() == ApiType.DealDamage && sub.getParamOrDefault("Defined", "").equals("You")) {
                total += Math.max(0, replaceTapDamage(ai,
                        AbilityUtils.calculateAmount(host, sub.getParamOrDefault("NumDmg", "1"), sub), host));
            }
        }
        for (final Trigger t : host.getTriggers()) {
            if (t.getMode() != TriggerType.Taps && t.getMode() != TriggerType.TapsForMana) {
                continue;
            }
            final SpellAbility effect = t.ensureAbility();
            if (effect != null && effect.getApi() == ApiType.DealDamage && effect.getParamOrDefault("Defined", "").equals("You")) {
                total += Math.max(0, replaceTapDamage(ai,
                        AbilityUtils.calculateAmount(host, effect.getParamOrDefault("NumDmg", "1"), effect), host));
            }
        }
        return total;
    }

    /**
     * Applies the damage replacements that can affect a tap trigger. Player.staticReplaceDamage covers the older global
     * replacements, while Ojer Axonil is a card-specific DamageDone replacement and is not included there yet.
     * Check both possible orders with the existing replacements and keep the larger result: underestimating this cost
     * can make the AI spend life it needs to survive.
     */
    private static int replaceTapDamage(final Player ai, final int damage, final Card source) {
        int replaced = ai.staticReplaceDamage(damage, source, false);
        if (damage <= 0 || !source.isRed()) {
            return replaced;
        }
        for (final Card ojer : ai.getGame().getCardsIn(ZoneType.Battlefield)) {
            if (!"Ojer Axonil, Deepest Might".equals(ojer.getName())
                    || !ojer.getController().equals(source.getController())
                    || !ai.getOpponents().contains(ojer.getController())) {
                continue;
            }
            final int power = ojer.getNetPower();
            if (damage < power) {
                // Ojer first, then the other replacements (e.g. Furnace of Rath).
                final int ojerFirst = ai.staticReplaceDamage(power, source, false);
                // Or the other replacements first, then Ojer. Use the conservative order for the life estimate.
                replaced = Math.max(replaced, Math.max(power, ojerFirst));
            }
        }
        return replaced;
    }

    /**
     * The damage the AI takes when it taps this land for mana because of the permanents of the table, whoever controls
     * them: Manabarbs ("whenever a player taps a land for mana, 1 damage to that player"), Burning Earth for the nonbasic
     * lands, Scald for the Islands, and the like. A damage doubler is counted through the replacement.
     */
    public static int tapDamage(final Player ai, final Card source) {
        return ai == null ? 0 : tapDamage(ai, source, tapDamageSources(ai));
    }

    /**
     * The life that paying for this play costs through Manabarbs and its kin. The payment is the one the AI would make:
     * the sources that the payment logic picks for the cost (colours, the mana that a source makes more than one of, the
     * mana pool, the costs that are not mana), each tap of a land that hurts counted once. Zero with nothing on the table
     * that hurts, without a payment being worked out.
     */
    public static int estimateTapDamage(final Player ai, final SpellAbility sa) {
        return tapDamage(ai, estimateTapPayment(ai, sa));
    }

    /**
     * The mana abilities that the payment logic would tap for this play: empty when nothing on the table hurts the one who
     * taps a land (no payment is worked out then) or when it is not payable (the other checks say so).
     */
    public static List<SpellAbility> estimateTapPayment(final Player ai, final SpellAbility sa) {
        if (ai == null || sa == null || sa.getPayCosts() == null || sa.getPayCosts().getTotalMana() == null) {
            return Collections.emptyList();
        }
        if (tapDamageSources(ai).isEmpty()) {
            return Collections.emptyList();
        }
        final ManaCostBeingPaid cost = calculateManaCost(sa.getPayCosts(), sa, ai, true, 0, false);
        final List<SpellAbility> payment = payManaCost(cost, sa, ai, true, true, false);
        return payment == null ? Collections.<SpellAbility>emptyList() : payment;
    }

    /** The life that tapping the hosts of these mana abilities costs, each tap of a land that hurts counted once. */
    public static int tapDamage(final Player ai, final List<SpellAbility> payment) {
        if (payment.isEmpty()) {
            return 0;
        }
        final List<TapDamageSource> sources = tapDamageSources(ai);
        int damage = 0;
        for (final SpellAbility tap : payment) {
            damage += tapDamage(ai, tap, sources);
        }
        return damage;
    }

    public static CardCollection getAvailableManaSources(final Player ai, final boolean checkPlayable) {
        final CardCollectionView list = CardCollection.combine(ai.getCardsIn(ZoneType.Battlefield), ai.getCardsIn(ZoneType.Hand),
                ai.getCardsIn(ZoneType.Command));
        final List<Card> manaSources = CardLists.filter(list, c -> {
            if (ai.isAI() && ComputerUtil.sacrificePunished(ai, c) && c.isInZone(ZoneType.Battlefield)) {
                return false; // a Treasure that gives the AI poison counters when it is sacrificed (Bloodroot Apothecary)
            }
            for (final SpellAbility am : getAIPlayableMana(c)) {
                am.setActivatingPlayer(ai);
                if (!checkPlayable || (am.canPlay() && am.checkRestrictions(ai))) {
                    return true;
                }
            }
            return false;
        });

        final CardCollection sortedManaSources = new CardCollection();
        if (manaSources.isEmpty()) {
            return sortedManaSources;
        }

        final CardCollection otherManaSources = new CardCollection();
        final CardCollection useLastManaSources = new CardCollection();
        final CardCollection colorlessManaSources = new CardCollection();
        final CardCollection oneManaSources = new CardCollection();
        final CardCollection twoManaSources = new CardCollection();
        final CardCollection threeManaSources = new CardCollection();
        final CardCollection fourManaSources = new CardCollection();
        final CardCollection fiveManaSources = new CardCollection();
        final CardCollection anyColorManaSources = new CardCollection();

        // Sort mana sources
        // 1. Use lands that can only produce colorless mana without
        // drawback/cost first
        // 2. Search for mana sources that have a certain number of abilities
        // 3. Use lands that produce any color many
        // 4. all other sources (creature, costs, drawback, etc.)

        final boolean canDieToTapDamage = ai.canLoseLife() && !ai.cantLoseForZeroOrLessLife();
        final List<TapDamageSource> tapDamageSources = tapDamageSources(ai);
        final CardCollection painfulManaSources = new CardCollection();
        for (Card card : manaSources) {
            // exclude creature sources that will tap as a part of an attack declaration
            if (card.isCreature() && !card.hasKeyword(Keyword.VIGILANCE)
                    && ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_ATTACKERS, ai) && ai.getGame().getCombat().getAttackers().contains(card)) {
                continue;
            }
            // exclude cards that will deal lethal damage when tapped
            if (canDieToTapDamage) {
                boolean dealsLethalOnTap = false;
                for (Trigger t : card.getTriggers()) {
                    if (t.getMode() == TriggerType.Taps || t.getMode() == TriggerType.TapsForMana) {
                        SpellAbility trigSa = t.getOverridingAbility();
                        if (trigSa.getApi() == ApiType.DealDamage && trigSa.getParamOrDefault("Defined", "").equals("You")) {
                            int numDamage = AbilityUtils.calculateAmount(card, trigSa.getParam("NumDmg"), null);
                            numDamage = ai.staticReplaceDamage(numDamage, card, false);
                            if (ai.getLife() <= numDamage) {
                                dealsLethalOnTap = true;
                                break;
                            }
                        }
                    }
                }
                if (dealsLethalOnTap) {
                    continue;
                }
            }

            // Manabarbs and its kin: a land that hurts is used last (and only as far as the life goes, below)
            if (canDieToTapDamage && !tapDamageSources.isEmpty() && tapDamage(ai, card, tapDamageSources) > 0) {
                painfulManaSources.add(card);
                continue;
            }

            if (card.isCreature() || card.isEnchanted()) {
                otherManaSources.add(card);
                continue; // don't use creatures before other permanents
            }

            int usableManaAbilities = 0;
            boolean needsLimitedResources = false;
            boolean unpreferredCost = false;
            boolean producesAnyColor = false;
            final List<SpellAbility> manaAbilities = getAIPlayableMana(card);

            for (final SpellAbility m : manaAbilities) {
                if (activeManaPart(m).getManaPart().isAnyMana()) {
                    producesAnyColor = true;
                }

                final Cost cost = m.getPayCosts();

                if (cost != null) {
                    // if the AI can't pay the additional costs skip the mana ability
                    m.setActivatingPlayer(ai);
                    if (!CostPayment.canPayAdditionalCosts(m.getPayCosts(), m, false)) {
                        continue;
                    }

                    if (!cost.isReusuableResource()) {
                        for (CostPart part : cost.getCostParts()) {
                            if (part instanceof CostSacrifice && !part.payCostFromSource()) {
                                unpreferredCost = true;
                            }
                        }
                        needsLimitedResources = !unpreferredCost;
                    }
                }

                AbilitySub sub = m.getSubAbility();
                // We really shouldn't be hardcoding names here. ChkDrawback should just return true for them
                if (sub != null && !card.getName().equals("Pristine Talisman") && !card.getName().equals("Zhur-Taa Druid")) {
                    if (!SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay()) {
                        continue;
                    }
                    needsLimitedResources = true; // TODO: check for good drawbacks (gainLife)
                }
                usableManaAbilities++;
            }

            if (unpreferredCost) {
                useLastManaSources.add(card);
            } else if (needsLimitedResources) {
                otherManaSources.add(card);
            } else if (producesAnyColor) {
                anyColorManaSources.add(card);
            } else if (usableManaAbilities == 1) {
                if (manaOf(manaAbilities.get(0)).equals("C")) {
                    colorlessManaSources.add(card);
                } else {
                    oneManaSources.add(card);
                }
            } else if (usableManaAbilities == 2) {
                twoManaSources.add(card);
            } else if (usableManaAbilities == 3) {
                threeManaSources.add(card);
            } else if (usableManaAbilities == 4) {
                fourManaSources.add(card);
            } else {
                fiveManaSources.add(card);
            }
        }
        sortedManaSources.addAll(sortedManaSources.size(), colorlessManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), oneManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), twoManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), threeManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), fourManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), fiveManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), anyColorManaSources);
        //use better creatures later
        ComputerUtilCard.sortByEvaluateCreature(otherManaSources);
        Collections.reverse(otherManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), otherManaSources);
        // This should be things like sacrifice other stuff.
        ComputerUtilCard.sortByEvaluateCreature(useLastManaSources);
        Collections.reverse(useLastManaSources);
        sortedManaSources.addAll(sortedManaSources.size(), useLastManaSources);
        if (!painfulManaSources.isEmpty()) {
            // the cheapest lands first, so the life that they may cost (never the last point) buys the most mana
            final Map<Card, Integer> cost = new HashMap<>();
            for (final Card c : painfulManaSources) {
                cost.put(c, tapDamage(ai, c, tapDamageSources));
            }
            final List<Card> cheapestFirst = new ArrayList<>(painfulManaSources);
            cheapestFirst.sort(Comparator.comparingInt(cost::get));
            int tapBudget = ai.getLife() - 1;
            for (final Card c : cheapestFirst) {
                final int dmg = cost.get(c);
                if (dmg <= tapBudget) {
                    tapBudget -= dmg;
                    sortedManaSources.add(c);
                }
            }
        }

        if (DEBUG_MANA_PAYMENT) {
            System.out.println("DEBUG_MANA_PAYMENT: sortedManaSources = " + sortedManaSources);
        }
        return sortedManaSources;
    }

    private static ListMultimap<Integer, SpellAbility> groupSourcesByManaColor(final Player ai, boolean checkPlayable,
            final Collection<Card> unavailableSources) {
        final ListMultimap<Integer, SpellAbility> manaMap = ArrayListMultimap.create();

        for (final Card sourceCard : getAvailableManaSources(ai, checkPlayable)) {
            if (unavailableSources.contains(sourceCard)) {
                continue;
            }
            if (DEBUG_MANA_PAYMENT) {
                System.out.println("DEBUG_MANA_PAYMENT: groupSourcesByManaColor sourceCard = " + sourceCard);
            }
            for (final SpellAbility m : getAIPlayableMana(sourceCard)) {
                if (DEBUG_MANA_PAYMENT) {
                    System.out.println("DEBUG_MANA_PAYMENT: groupSourcesByManaColor m = " + m);
                }
                m.setActivatingPlayer(ai);
                if (checkPlayable && !m.canPlay()) {
                    continue;
                }

                // don't kill yourself
                final Cost abCost = m.getPayCosts();
                if (!ComputerUtilCost.checkLifeCost(ai, abCost, sourceCard, 1, m)) {
                    continue;
                }

                // don't use abilities with dangerous drawbacks
                // TODO this has already been checked earlier
                AbilitySub sub = m.getSubAbility();
                if (sub != null && !SpellApiToAi.Converter.get(sub).chkDrawbackWithSubs(ai, sub).willingToPlay()) {
                    continue;
                }

                manaMap.put(ManaAtom.GENERIC, m);

                for (final String color : CardUtil.canProduce(6, m, new HashSet<>())) {
                    manaMap.put((int) ManaAtom.fromName(color), m);
                }

                final int triggered = triggeredColors(m, ai);
                for (final byte color : MagicColor.WUBRG) {
                    if ((triggered & color) != 0) {
                        manaMap.put((int) color, m);
                    }
                }

                if (m.getHostCard().isSnow()) {
                    manaMap.put(ManaAtom.IS_SNOW, m);
                }
                if (DEBUG_MANA_PAYMENT) {
                    System.out.println("DEBUG_MANA_PAYMENT: groupSourcesByManaColor manaMap  = " + manaMap);
                }
            } // end of mana abilities loop
        } // end of mana sources loop

        return manaMap;
    }

    /**
     * <p>
     * determineLeftoverMana.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param player
     *            a {@link forge.game.player.Player} object.
     * @return a int.
     * @since 1.0.15
     */
    public static int determineLeftoverMana(final SpellAbility sa, final Player player, final boolean effect) {
        int max = 99;
        if (sa.hasParam("XMax")) {
            max = Math.min(max, AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("XMax"), sa));
        }
        if (sa.hasParam("AIXMax")) {
            // when maximum depends on X calculate once before to avoid running more expensive checks for higher limit
            sa.setXManaCostPaid(max);
            max = Math.min(max, AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("AIXMax"), sa));
        }
        for (int i = 1; i <= max; i++) {
            if (!canPayManaCost(sa.getRootAbility(), player, i, effect)) {
                return i - 1;
            }
        }
        return max;
    }

    /**
     * <p>
     * determineLeftoverMana.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param player
     *            a {@link forge.game.player.Player} object.
     * @param shardColor
     *            a mana shard to specifically test for.
     * @return a int.
     * @since 1.5.59
     */
    public static int determineLeftoverMana(final SpellAbility sa, final Player player, final String shardColor, final boolean effect) {
        ManaCost origCost = sa.getRootAbility().getPayCosts().getTotalMana();

        String shardSurplus = shardColor;
        for (int i = 1; i < 100; i++) {
            ManaCost extra = new ManaCost(shardSurplus);
            if (!canPayManaCost(new ManaCostBeingPaid(ManaCost.combine(origCost, extra)), sa, player, effect)) {
                return i - 1;
            }
            shardSurplus += " " + shardColor;
        }
        return 99;
    }

    // life paid to activate an ability, e.g. a mana ability like Channel
    static int getLifeCost(final SpellAbility sa) {
        if (sa == null || sa.getPayCosts() == null) {
            return 0;
        }
        int amount = 0;
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostPayLife payLife) {
                amount += payLife.getAbilityAmount(sa);
            }
        }
        return amount;
    }

    /** Whether a mana ability with a life cost can be activated repeatedly without tapping or consuming another resource. */
    private static boolean isRepeatableLifeManaAbility(final SpellAbility sa) {
        if (sa == null || sa.getPayCosts() == null || sa.getPayCosts().hasTapCost()) {
            return false;
        }
        boolean paysLife = false;
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostPayLife) {
                paysLife = true;
            } else if (!part.isReusable()) {
                return false;
            }
        }
        return paysLife;
    }

    /** Number of life-paid activations that can be counted without spending the player's last life. */
    private static int maxLifeManaUses(final Player player, final SpellAbility sa, final int lifeAlreadySpent) {
        final int lifeCost = getLifeCost(sa);
        if (lifeCost <= 0) {
            return 1;
        }
        int minimumLife = player.isAI() && sa.hasParam("AILifeThreshold") ? Integer.parseInt(sa.getParam("AILifeThreshold")) : 1;
        if (player.cantLoseForZeroOrLessLife()) {
            minimumLife = 0;
        }
        final int spendable = player.getLife() - lifeAlreadySpent - minimumLife;
        if (spendable < lifeCost) {
            return 0;
        }
        final int once = spendable / lifeCost;
        return isRepeatableLifeManaAbility(sa) ? once : 1;
    }

    /**
     * Test payments do not actually change life totals, so account for life committed to earlier activations here.
     * Otherwise a repeatable source such as Channel either gets used only once or appears to have unlimited life.
     */
    static boolean canPayTestLifeCost(final Player player, final SpellAbility sa, final int lifeAlreadySpent) {
        final int lifeCost = getLifeCost(sa);
        if (lifeCost <= 0) {
            return true;
        }
        for (final CostPart part : sa.getPayCosts().getCostParts()) {
            if (part instanceof CostPayLife payLife && !payLife.canPay(sa, player, false)) {
                return false;
            }
        }
        int minimumLife = player.isAI() && sa.hasParam("AILifeThreshold") ? Integer.parseInt(sa.getParam("AILifeThreshold")) : 1;
        if (player.cantLoseForZeroOrLessLife()) {
            minimumLife = 0;
        }
        return player.getLife() - lifeAlreadySpent - lifeCost >= minimumLife;
    }

    /**
     * <p>
     * getAIPlayableMana.
     * </p>
     *
     * @return a {@link java.util.List} object.
     */
    public static List<SpellAbility> getAIPlayableMana(Card c) {
        final List<SpellAbility> res = new ArrayList<>();
        for (final SpellAbility a : c.getManaAbilities()) {
            // the payment picks the color for a ChooseColor root, and a ChoosePlayer root chooses the payer
            final ApiType api = a.getApi();
            if (api != ApiType.Mana && api != ApiType.ManaReflected && api != ApiType.ChooseColor && api != ApiType.ChoosePlayer) {
                continue;
            }
            // a mana ability that itself costs mana is only usable if it's a filter
            final Cost cost = a.getPayCosts();
            if (cost.hasManaCost() && !isFilterManaAbility(a)) {
                continue;
            }

            if (a.getRestrictions() != null && a.getRestrictions().isInstantSpeed()) {
                continue;
            }

            if (!res.contains(a)) {
                if (cost.isReusuableResource() && !cost.hasManaCost()) {
                    res.add(0, a);
                } else {
                    res.add(res.size(), a);
                }
            }
        }
        return res;
    }

    /** The most mana the ability can add, using the best color if it chooses a color on resolution. */
    private static int mostManaGenerated(final SpellAbility ma) {
        final SpellAbility part = activeManaPart(ma);
        final AbilityManaPart mp = part.getManaPart();
        if (mp == null || !mp.choosesColorOnResolution(part)) {
            return part.amountOfManaGenerated(true);
        }
        return Arrays.stream(mp.amountsIfChosen(part)).max().orElse(0);
    }

    /** The pool's mana that may be spent on the ability. */
    private static String floatingMana(final ManaPool pool, final SpellAbility sa) {
        final List<String> mana = new ArrayList<>();
        for (final Mana m : pool) {
            if (m.meetsManaRestrictions(sa)) {
                mana.add(MagicColor.toShortString(m.getColor()));
            }
        }
        return StringUtils.join(mana, ' ');
    }

    /**
     * Amount of mana that has to be paid to activate a mana ability.
     */
    private static int getManaToActivate(final SpellAbility ma) {
        final ManaCost manaCost = getManaCostToActivate(ma);
        return manaCost == null ? 0 : manaCost.getCMC();
    }

    private static ManaCost getManaCostToActivate(final SpellAbility ma) {
        //TODO(correctness) this ignores cost modifiers, but might be too rare for the performance price
        final Cost cost = ma.getPayCosts();
        return cost == null || !cost.hasManaCost() ? null : cost.getCostMana().getMana();
    }

    /**
     * A "filter" mana ability produces at least as much mana as it costs, such as a Signet, a filter land or Chromatic Star.
     * Its only other costs are a tap or sacrificing a noncreature source.
     * These are the only mana abilities with a mana cost that the AI can pay for.
     */
    private static boolean isFilterManaAbility(final SpellAbility ma) {
        // an exhaust ability works only once per game
        if (ma.getApi() == ApiType.ManaReflected || ma.isExhaust()) {
            return false;
        }
        final Cost cost = ma.getPayCosts();
        final ManaCost manaCost = cost.getCostMana().getMana();
        if (manaCost.countX() > 0 || manaCost.getCMC() <= 0) {
            return false;
        }
        for (final CostPart part : cost.getCostParts()) {
            // the AI does not weigh what a sacrificed creature is worth
            final boolean sacrificesSelf = part instanceof CostSacrifice && part.payCostFromSource() && !ma.getHostCard().isCreature();
            if (!(part instanceof CostPartMana) && !(part instanceof CostTap) && !sacrificesSelf) {
                return false;
            }
        }
        final AbilityManaPart mp = activeManaPart(ma).getManaPart();
        if (mp == null || mp.isSpecialMana()) {
            return false;
        }
        return mostManaGenerated(ma) >= manaCost.getCMC();
    }

    // a test payment only charges a filter's cost to the rest, so check that another free source can pay it
    private static boolean hasFreeSourceForActivationCost(final SpellAbility filter, final Multimap<ManaCostShard, SpellAbility> sourcesForShards) {
        final ManaCost toActivate = getManaCostToActivate(filter);
        final List<ManaCostShard> shards = Lists.newArrayList(toActivate);
        if (toActivate.getGenericCost() > 0) {
            shards.add(ManaCostShard.GENERIC);
        }
        return shards.stream().allMatch(shard -> sourcesForShards.get(shard).stream()
                .anyMatch(m -> getManaToActivate(m) == 0 && !m.getHostCard().equals(filter.getHostCard())));
    }

    /** A filter that produces no more mana than it costs, so it only changes the color. */
    private static boolean onlyFixesColor(final SpellAbility ma) {
        final int toActivate = getManaToActivate(ma);
        return toActivate > 0 && mostManaGenerated(ma) <= toActivate;
    }

    /**
     * Matches list of creatures to shards in mana cost for convoking.
     *
     * @param cost      cost of convoked ability
     * @param list      creatures to be evaluated
     * @param artifacts
     * @param creatures
     * @return map between creatures and shards to convoke
     */
    public static Map<Card, ManaCostShard> getConvokeOrImproviseFromList(final ManaCost cost, List<Card> list, boolean artifacts, boolean creatures) {
        final Map<Card, ManaCostShard> convoke = new HashMap<>();
        Card convoked = null;
        if (creatures && !artifacts) {
            // Run for convoke but not improvise or waterbending
            for (ManaCostShard toPay : cost) {
                if (toPay.isSnow() || toPay.isColorless()) {
                    continue;
                }
                for (Card c : list) {
                    final int mask = c.getColor().getColor() & toPay.getColorMask();
                    if (mask != 0) {
                        convoked = c;
                        convoke.put(c, toPay);
                        break;
                    }
                }
                if (convoked != null) {
                    list.remove(convoked);
                }
                convoked = null;
            }
        }
        for (int i = 0; i < list.size() && i < cost.getGenericCost(); i++) {
            convoke.put(list.get(i), ManaCostShard.GENERIC);
        }
        return convoke;
    }
}
