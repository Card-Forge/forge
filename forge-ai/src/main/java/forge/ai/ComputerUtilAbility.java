package forge.ai;

import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Lists;

import com.google.common.collect.Multimap;
import forge.card.CardStateName;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.card.CardCopyService;
import forge.game.card.CardLists;
import forge.game.cost.Cost;
import forge.game.cost.CostPart;
import forge.game.cost.CostPayEnergy;
import forge.game.cost.CostPutCounter;
import forge.game.cost.CostRemoveCounter;
import forge.game.keyword.Keyword;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.OptionalCost;
import forge.game.spellability.OptionalCostValue;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import forge.game.spellability.TargetChoices;
import forge.game.spellability.TargetRestrictions;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.ComparatorUtil;
import forge.util.IterableUtil;

public class ComputerUtilAbility {
    /** Keywords that let a card be used from the graveyard. */
    public static boolean hasGraveyardReuseKeyword(final Card card) {
        return card.hasKeyword(Keyword.DREDGE) || card.hasKeyword(Keyword.FLASHBACK)
                || card.hasKeyword(Keyword.UNEARTH) || card.hasKeyword(Keyword.ESCAPE)
                || card.hasKeyword(Keyword.JUMP_START) || card.hasKeyword(Keyword.RETRACE)
                || card.hasKeyword(Keyword.AFTERMATH) || card.hasKeyword(Keyword.ENCORE)
                || card.hasKeyword(Keyword.EMBALM) || card.hasKeyword(Keyword.ETERNALIZE)
                || card.hasKeyword(Keyword.DISTURB);
    }

    /** Broad classification; callers must separately determine whether an ability is useful. */
    public static boolean worksFromGraveyard(final Card card) {
        if (card == null || card.isLand()) {
            return false;
        }
        if (hasGraveyardReuseKeyword(card)) {
            return true;
        }
        for (Trigger trigger : card.getTriggers()) {
            if (trigger.getActiveZone() != null && trigger.getActiveZone().contains(ZoneType.Graveyard)) {
                return true;
            }
        }
        for (ReplacementEffect effect : card.getReplacementEffects()) {
            if (effect.getActiveZone() != null && effect.getActiveZone().contains(ZoneType.Graveyard)) {
                return true;
            }
        }
        for (StaticAbility ability : card.getStaticAbilities()) {
            if (ability.getActiveZone() != null && ability.getActiveZone().contains(ZoneType.Graveyard)) {
                return true;
            }
        }
        for (SpellAbility ability : card.getSpellAbilities()) {
            if (ability.isActivatedAbility() && ability.getRestrictions() != null
                    && ability.getRestrictions().getZone() == ZoneType.Graveyard) {
                return true;
            }
        }
        return false;
    }

    /** Whether this ability moves cards between the specified zones. */
    public static boolean isZoneChange(final SpellAbility ability, final ZoneType origin, final ZoneType destination) {
        return ability.getApi() == ApiType.ChangeZone && ability.hasParam("Origin")
                && !"All".equals(ability.getParam("Origin"))
                && ZoneType.listValueOf(ability.getParam("Origin")).contains(origin)
                && destination.name().equals(ability.getParam("Destination"));
    }

    public static CardCollection getAvailableLandsToPlay(final Game game, final Player player) {
        if (!game.getStack().isEmpty() || !game.getPhaseHandler().getPhase().isMain()) {
            return null;
        }

        //filter out cards that can't be played
        CardCollection landList = CardLists.filter(player.getCardsIn(ZoneType.Hand), c -> {
            if (!c.hasPlayableLandFace()) {
                return false;
            }
            return player.canPlayLand(c, false, c.getFirstSpellAbility());
        });

        final CardCollection landsNotInHand = new CardCollection(player.getCardsIn(ZoneType.Graveyard));
        landsNotInHand.addAll(game.getCardsIn(ZoneType.Exile));
        if (!player.getCardsIn(ZoneType.Library).isEmpty()) {
            landsNotInHand.add(player.getCardsIn(ZoneType.Library).get(0));
        }
        for (final Card crd : landsNotInHand) {
            if (!(crd.hasPlayableLandFace() || (crd.isFaceDown() && crd.getState(CardStateName.Original).getType().isLand()))) {
                continue;
            }
            if (!crd.mayPlay(player).isEmpty()) {
                landList.add(crd);
            }
        }
        return landList;
    }

    public static CardCollection getAvailableCards(final Game game, final Player player) {
        CardCollection all = new CardCollection(player.getCardsIn(ZoneType.Hand));

        all.addAll(player.getCardsIn(ZoneType.Graveyard));
        for (Player p : game.getPlayers()) {
            if (!p.getCardsIn(ZoneType.Library).isEmpty()) {
                all.add(p.getCardsIn(ZoneType.Library).get(0));
            }
        }
        all.addAll(IterableUtil.filter(player.getCardsIn(ZoneType.Command), c -> !c.isImmutable() || c.isEmblem()
            || "Planar Dice".equals(c.getName())));
        all.addAll(game.getCardsIn(ZoneType.Exile));
        all.addAll(game.getCardsIn(ZoneType.Battlefield));
        return all;
    }

    // A copy that remembers the zone it would be cast from, which restrictions like Drannith Magistrate read
    public static Card asCastFromCurrentZone(final Card card) {
        final Card copy = CardCopyService.getLKICopy(card);
        copy.setLKICMC(-1); // to reset the cmc
        copy.setLastKnownZone(card.getGame().getStackZone()); // so restrictions see the cmc it has on the stack
        copy.setCastFrom(card.getZone());
        return copy;
    }

    // Use instead of sa.checkRestrictions for a spell that has not been put on the stack yet
    public static boolean checkRestrictions(final SpellAbility sa, final Player player) {
        final Card host = sa.getHostCard();
        if (!sa.isSpell() || host == null || host.isInZone(ZoneType.Stack)) {
            return sa.checkRestrictions(player);
        }
        final Card face = Objects.requireNonNullElse(sa.getAlternateHost(host), host);
        final Card copy = asCastFromCurrentZone(face);
        copy.setCastFrom(host.getZone());
        return sa.checkRestrictions(copy, player);
    }

    public static List<SpellAbility> getSpellAbilities(final CardCollectionView all, final Player activator) {
        final List<SpellAbility> spellAbilities = Lists.newArrayList();
        for (final Card c : all) {
            Multimap<SpellAbility, SpellAbility> unhiddenAltCost = ArrayListMultimap.create();
            List<SpellAbility> possible = c.getAllPossibleAbilities(activator, false, unhiddenAltCost);
            for (SpellAbility sa : unhiddenAltCost.keySet()) {
                if (possible.contains(sa)) {
                    // when SA can also be played as basic exclude its AltCost to prevent redundant check later
                    possible.removeAll(unhiddenAltCost.get(sa));
                }
            }
            spellAbilities.addAll(possible);
        }
        return spellAbilities;
    }

    /**
     * Returns whether an unpromised Gift spell has a delayed trigger that returns its exiled target to the battlefield.
     * Check both the parsed Execute ability and its SVar text because copied or constructed abilities may only retain
     * one of those representations.
     */
    public static boolean hasUnpromisedGiftReturn(final SpellAbility sa) {
        if (sa == null) {
            return false;
        }
        final SpellAbility root = sa.getRootAbility();
        if (!root.isSpell() || root.isGiftPromised() || root.getHostCard() == null) {
            return false;
        }
        for (SpellAbility sub = root.getSubAbility(); sub != null; sub = sub.getSubAbility()) {
            if (sub.getApi() != ApiType.DelayedTrigger
                    || !sub.getParamOrDefault("ConditionPresent", "").contains("PromisedGift")
                    || !"EQ0".equals(sub.getParamOrDefault("ConditionCompare", ""))) {
                continue;
            }
            final SpellAbility execute = sub.getAdditionalAbility("Execute");
            final String executeName = sub.getParamOrDefault("Execute", "");
            final String executeText = executeName.isEmpty() ? "" : root.getHostCard().getSVar(executeName);
            final boolean returnsFromExile = execute != null && execute.getApi() == ApiType.ChangeZone
                    && "Exile".equals(execute.getParam("Origin"))
                    && "Battlefield".equals(execute.getParam("Destination"));
            final boolean scriptReturnsFromExile = executeText != null && executeText.contains("DB$ ChangeZone")
                    && executeText.contains("Origin$ Exile") && executeText.contains("Destination$ Battlefield");
            if (returnsFromExile || scriptReturnsFromExile) {
                return true;
            }
        }
        return false;
    }

    /**
     * Do not spend mana on a Spectacle spell at its full cost while a damage activation can enable its cheaper cost.
     * The enabler and the Spectacle spell must both remain payable from the current mana sources; otherwise the AI
     * could spend the only source for the Spectacle cost and end up unable to cast the discounted spell.
     */
    public static boolean shouldWaitForSpectacleEnabler(final Player player, final SpellAbility sa) {
        if (player == null || sa == null || !sa.isSpell() || sa.isSpectacle()
                || sa.getHostCard() == null || !sa.getHostCard().hasKeyword(Keyword.SPECTACLE)
                || player.getOpponentLostLifeThisTurn() > 0) {
            return false;
        }

        sa.setActivatingPlayer(player);
        final Cost baseCost = sa.getPayCosts();
        if (!baseCost.isOnlyManaCost()) {
            return false;
        }

        for (final SpellAbility spectacle : sa.getHostCard().getSpellAbilities()) {
            if (!spectacle.isSpell() || !spectacle.isSpectacle() || !spectacle.getPayCosts().isOnlyManaCost()
                    || spectacle.getPayCosts().getTotalMana().compareTo(baseCost.getTotalMana()) >= 0) {
                continue;
            }
            spectacle.setActivatingPlayer(player);

            // An unused damage activation on the battlefield can be used before paying for the Spectacle spell.
            for (final Card card : player.getCardsIn(ZoneType.Battlefield)) {
                if (hasOpponentDamageActivation(card, player, true, spectacle)) {
                    return true;
                }
            }

            // A permanent in hand such as Seal of Fire can be cast first, then its activated damage ability can enable
            // Spectacle on the next priority check. Reserve enough mana for both the permanent and the follow-up spell.
            for (final Card card : player.getCardsIn(ZoneType.Hand)) {
                if (card == sa.getHostCard() || !card.isPermanent()
                        || !canCastPermanent(card, player, spectacle)) {
                    continue;
                }
                if (hasOpponentDamageActivation(card, player, false, spectacle)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean canCastPermanent(final Card card, final Player player, final SpellAbility followUp) {
        for (final SpellAbility cast : card.getSpellAbilities()) {
            if (!cast.isSpell()) {
                continue;
            }
            cast.setActivatingPlayer(player);
            if (cast.canPlay() && ComputerUtilCost.canPayCost(cast, player, false)
                    && canPayCostsTogether(cast, followUp, player)) {
                return true;
            }
        }
        return false;
    }

    /** Check that paying an action does not consume the mana needed for the cheaper follow-up spell. */
    private static boolean canPayCostsTogether(final SpellAbility action, final SpellAbility followUp, final Player player) {
        if (action.getPayCosts() == null || followUp.getPayCosts() == null) {
            return false;
        }
        final Cost combined = action.getPayCosts().copy();
        combined.add(followUp.getPayCosts().copy());
        // An ability that taps its own permanent cannot also use that permanent as a mana source for the follow-up.
        final Card source = action.getHostCard();
        final boolean tapsSource = action.isActivatedAbility() && action.getPayCosts().hasTapCost()
                && source != null && source.isInPlay();
        final boolean wasTapped = source != null && source.isTapped();
        if (tapsSource && wasTapped) {
            return false;
        }
        try {
            if (tapsSource) {
                source.setTapped(true);
            }
            // Check both spell/ability contexts because mana sources can impose different payment restrictions.
            return ComputerUtilMana.canPayManaCost(combined, action, player, 0, false)
                    && ComputerUtilMana.canPayManaCost(combined, followUp, player, 0, false);
        } finally {
            if (tapsSource) {
                source.setTapped(wasTapped);
            }
        }
    }

    private static boolean hasOpponentDamageActivation(final Card card, final Player player, final boolean requirePlayable,
                                                        final SpellAbility followUp) {
        for (final SpellAbility ability : card.getSpellAbilities()) {
            if (!ability.isActivatedAbility() || ability.getApi() != ApiType.DealDamage) {
                continue;
            }
            final TargetRestrictions restrictions = ability.getTargetRestrictions();
            if (restrictions == null || !restrictions.canTgtPlayer()) {
                continue;
            }

            final String damageParam = ability.getParam("NumDmg");
            if (damageParam == null) {
                continue;
            }
            if (!requirePlayable && (!ability.getPayCosts().getTotalMana().isZero()
                    || (!ability.getPayCosts().isFree() && !ComputerUtilCost.isSacrificeSelfCost(ability.getPayCosts())))) {
                continue;
            }
            final int damage = AbilityUtils.calculateAmount(card, damageParam, ability);
            if (damage <= 0) {
                continue;
            }

            ability.setActivatingPlayer(player);
            if (requirePlayable && (!ability.canPlay() || !ComputerUtilCost.canPayCost(ability, player, false)
                    || !canPayCostsTogether(ability, followUp, player))) {
                continue;
            }
            for (final Player opponent : player.getOpponents()) {
                final int predicted = ability.hasParam("NoPrevention")
                        ? opponent.staticReplaceDamage(damage, card, false)
                        : ComputerUtilCombat.predictDamageTo(opponent, damage, card, false);
                if (opponent.canLoseLife() && ability.canTarget(opponent) && predicted > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Ugin's Labyrinth normally returns its imprinted card at the opponent's end step. It can be returned sooner
     * when the Labyrinth is threatened, but only when the card will still be castable without using the Labyrinth's
     * mana ability (which is paid for by tapping the Labyrinth itself).
     */
    public static boolean shouldWaitForUginLabyrinthReturn(final Player player, final SpellAbility sa) {
        if (player == null || sa == null || !"ReturnCastable".equals(sa.getParam("AILogic"))) {
            return false;
        }
        final Card labyrinth = sa.getHostCard();
        if (labyrinth == null || labyrinth.getExiledCards().isEmpty()) {
            return false;
        }

        final Game game = player.getGame();
        final boolean opponentEndStep = game.getPhaseHandler().is(PhaseType.END_OF_TURN)
                && game.getPhaseHandler().isPlayerNextTurn(player);
        final boolean responseNeeded = isUginLabyrinthThreatened(player, labyrinth);
        if (!opponentEndStep && !responseNeeded) {
            return true;
        }
        if (labyrinth.isTapped()) {
            return true;
        }

        final boolean wasTapped = labyrinth.isTapped();
        try {
            labyrinth.setTapped(true);
            return !canCastCardNow(player, labyrinth.getExiledCards().getFirst(), labyrinth);
        } finally {
            labyrinth.setTapped(wasTapped);
        }
    }

    private static boolean isUginLabyrinthThreatened(final Player player, final Card labyrinth) {
        final Game game = player.getGame();
        if (game.getStack().isEmpty()) {
            return false;
        }
        final SpellAbility top = game.getStack().peekAbility();
        if (top == null || top.getHostCard() == null || top.getActivatingPlayer() == null
                || !top.getActivatingPlayer().isOpponentOf(player)) {
            return false;
        }
        if (top.usesTargeting() && top.findTargetedCards().contains(labyrinth)) {
            if (top.getApi() == ApiType.Destroy) {
                return true;
            }
            if (top.getApi() == ApiType.ChangeZone) {
                final String destination = top.getParamOrDefault("Destination", "");
                if (!destination.isEmpty() && !"Battlefield".equals(destination)) {
                    return true;
                }
            }
        }

        // Pithing Needle / Disruptor Flute choose a name as they enter. Take the card back while the return ability
        // is still available, before that name choice can disable it.
        for (final StaticAbility ability : top.getHostCard().getStaticAbilities()) {
            if (ability.checkMode(StaticAbilityMode.CantBeActivated)
                    && ability.getParamOrDefault("ValidCard", "").contains("NamedCard")) {
                return true;
            }
        }
        return false;
    }

    /** Whether at least one normal or alternative spell cost on this card can be paid now. */
    public static boolean canCastCardNow(final Player player, final Card card) {
        return canCastCardNow(player, card, null);
    }

    private static boolean canCastCardNow(final Player player, final Card card, final Card excludedManaSource) {
        if (player == null || card == null) {
            return false;
        }
        final List<SpellAbility> options = getOriginalAndAltCostAbilities(Lists.newArrayList(card.getSpellAbilities()), player);
        for (final SpellAbility candidate : options) {
            if (!candidate.isSpell()) {
                continue;
            }
            candidate.setActivatingPlayer(player);
            if (!ComputerUtilCost.canPayCost(candidate, player, false)) {
                continue;
            }
            if (excludedManaSource != null && candidate.getPayCosts() != null
                    && candidate.getPayCosts().hasManaCost()) {
                final ManaCostBeingPaid manaCost = ComputerUtilMana.calculateManaCost(
                        candidate.getPayCosts(), candidate, player, true, 0, false);
                final CardCollection usedSources = ComputerUtilMana.getManaSourcesToPayCost(
                        manaCost, candidate, player, false);
                if (usedSources == null || usedSources.contains(excludedManaSource)) {
                    continue;
                }
            }
            return true;
        }
        return false;
    }

    public static List<SpellAbility> getOriginalAndAltCostAbilities(final List<SpellAbility> originList, final Player activator) {
        List<SpellAbility> originListWithAddCosts = Lists.newArrayList();
        for (SpellAbility sa : originList) {
            // If this spell has alternative additional costs, add them instead of the unmodified SA itself
            sa.setActivatingPlayer(activator);
            originListWithAddCosts.addAll(GameActionUtil.getAdditionalCostSpell(sa));
        }

        final List<SpellAbility> newAbilities = Lists.newArrayList();
        for (SpellAbility sa : originListWithAddCosts) {
            // determine which alternative costs are cheaper than the original and prioritize them
            List<SpellAbility> saAltCosts = GameActionUtil.getAlternativeCosts(sa, activator, false);
            List<SpellAbility> priorityAltSa = Lists.newArrayList();
            List<SpellAbility> otherAltSa = Lists.newArrayList();
            for (SpellAbility altSa : saAltCosts) {
                if (sa.getPayCosts().isOnlyManaCost()
                        && altSa.getPayCosts().isOnlyManaCost() && sa.getPayCosts().getTotalMana().compareTo(altSa.getPayCosts().getTotalMana()) == 1) {
                    // the alternative cost is strictly cheaper, so why not? (e.g. Omniscience etc.)
                    priorityAltSa.add(altSa);
                } else {
                    otherAltSa.add(altSa);
                }
            }

            // add alternative costs as additional spell abilities
            newAbilities.addAll(priorityAltSa);
            newAbilities.add(sa);
            newAbilities.addAll(otherAltSa);
        }

        final List<SpellAbility> result = Lists.newArrayList();
        for (SpellAbility sa : newAbilities) {
            sa.setActivatingPlayer(activator);

            // Optional cost selection through the AI controller
            boolean choseOptCost = false;
            List<OptionalCostValue> list = GameActionUtil.getOptionalCostValues(sa);
            if (!list.isEmpty()) {
                list = activator.getController().chooseOptionalCosts(sa, list);
                if (!list.isEmpty()) {
                    // still check base spell first in case of Promise Gift
                    if (list.stream().anyMatch(ocv -> ocv.getType().equals(OptionalCost.PromiseGift))) {
                        result.add(sa);
                    }
                    result.add(GameActionUtil.addOptionalCosts(sa, list));
                    choseOptCost = true;
                }
            }

            // Add only one ability: either the one with preferred optional costs, or the original one if there are none
            if (!choseOptCost) {
                result.add(sa);
            }
        }

        return result;
    }

    /**
     * A permanent that pays off for each spell its controller casts (Up the Beanstalk draws a card for each spell of mana
     * value 5 or more) goes before the first spell of the list it would pay off for: cast after it, it only misses the card (#4278).
     */
    public static void putCastPayoffsFirst(final List<SpellAbility> list) {
        for (int i = 1; i < list.size(); i++) {
            final SpellAbility payoff = list.get(i);
            if (!payoff.isSpell() || payoff.getHostCard() == null || !payoff.getHostCard().isPermanent()) {
                continue;
            }
            for (int j = 0; j < i; j++) {
                if (paysOffFor(payoff, list.get(j))) {
                    list.remove(i);
                    list.add(j, payoff);
                    break;
                }
            }
        }
    }

    public static boolean paysOffFor(final SpellAbility payoff, final SpellAbility spell) {
        final Card host = payoff.getHostCard();
        final Card cast = spell.getHostCard();
        if (!spell.isSpell() || cast == null || cast == host) {
            return false;
        }
        for (final Trigger t : host.getTriggers()) {
            if (t.getMode() != TriggerType.SpellCast || !"You".equals(t.getParam("ValidActivatingPlayer"))
                    || !t.hasParam("TriggerZones") || !t.getParam("TriggerZones").contains("Battlefield")) {
                continue;
            }
            if (!t.hasParam("ValidCard") || cast.isValid(t.getParam("ValidCard").split(","), host.getController(), host, t)) {
                return true;
            }
        }
        return false;
    }

    public static SpellAbility getTopSpellAbilityOnStack(Game game, SpellAbility sa) {
        Iterator<SpellAbilityStackInstance> it = game.getStack().iterator();

        if (!it.hasNext()) {
            return null;
        }

        SpellAbility tgtSA = it.next().getSpellAbility();
        // Grab the topmost spellability that isn't this SA and use that for comparisons
        if (sa.equals(tgtSA) && game.getStack().size() > 1) {
            if (!it.hasNext()) {
                return null;
            }
            tgtSA = it.next().getSpellAbility();
        }
        return tgtSA;
    }

    public static SpellAbility getFirstCopySASpell(List<SpellAbility> spells) {
        SpellAbility sa = null;
        for (SpellAbility spell : spells) {
            if (spell.getApi() == ApiType.CopySpellAbility) {
                sa = spell;
                break;
            }
        }
        return sa;
    }

    public static Card getAbilitySource(SpellAbility sa) {
        return sa.getOriginalHost() != null ? sa.getOriginalHost() : sa.getHostCard();
    }

    public static String getAbilitySourceName(SpellAbility sa) {
        final Card c = getAbilitySource(sa);
        return c != null ? c.getName() : "";
    }

    public static CardCollection getCardsTargetedWithApi(Player ai, CardCollection cardList, SpellAbility sa, ApiType api) {
        // Returns a collection of cards which have already been targeted with the given API either in the parent ability,
        // in the sub ability, or by something on stack. If "sa" is specified, the parent and sub abilities of this SA will
        // be checked for targets. If "sa" is null, only the stack instances will be checked.
        CardCollection targeted = new CardCollection();
        if (sa != null) {
            SpellAbility saSub = sa.getRootAbility();
            while (saSub != null) {
                if (saSub.getApi() == api && saSub.getTargets() != null) {
                    for (Card c : cardList) {
                        if (saSub.getTargets().getTargetCards().contains(c)) {
                            // Was already targeted with this API in a parent or sub SA
                            targeted.add(c);
                        }
                    }
                }
                saSub = saSub.getSubAbility();
            }
        }
        for (SpellAbilityStackInstance si : ai.getGame().getStack()) {
            for (SpellAbility ab = si.getSpellAbility(); ab != null; ab = ab.getSubAbility()) {
                TargetChoices tc = ab == si.getSpellAbility() ? si.getTargetChoices() : ab.getTargets();
                if (ab.getApi() == api && tc != null) {
                    for (Card c : cardList) {
                        // TODO: somehow ensure that the detected SA won't be countered
                        if (tc.getTargetCards().contains(c)) {
                            // Was already targeted by a spell ability instance on stack
                            targeted.add(c);
                        }
                    }
                }
            }
        }

        return targeted;
    }

    public static boolean isFullyTargetable(SpellAbility sa) {
        SpellAbility sub = sa;
        while (sub != null) {
            if (sub.usesTargeting() && sub.getTargetRestrictions().getNumCandidates(sub) < sub.getMinTargets()) {
                return false;
            }
            sub = sub.getSubAbility();
        }
        return true;
    }

    public final static Comparator<SpellAbility> saEvaluator = Comparator.comparing(sa -> new SortKey(sa, false));

    /**
     * Everything the evaluator order depends on, computed once per SpellAbility. Keys are compared
     * lexicographically, so the order is always a valid total preorder (antisymmetric and transitive), which
     * strict sorts such as Android's TimSort require. The previous version returned early from pairwise rules
     * (e.g. "FreeSpellAI" returned -1 in both directions) and so could contradict itself.
     */
    public static final class SortKey implements Comparable<SortKey> {
        private final int activateLast, lowPriorityDie, energyPump, zeroCmcFirst, freeSpellFirst, enablerFirst, score;

        private SortKey(SpellAbility sa, boolean safeToEvaluateCreatures) {
            // we want the highest costs first
            // TODO support alternative strategies like going wide with attackers
            final int cmc = sa.getPayCosts().getTotalMana().getCMC();

            // deprioritize SAs explicitly marked as preferred to be activated last compared to all other SAs
            activateLast = sa.hasParam("AIActivateLast") ? 1 : 0;
            // deprioritize planar die roll marked with AIRollPlanarDieParams:LowPriority$ True
            lowPriorityDie = isLowPriorityPlanarDieRoll(sa) ? 1 : 0;
            // deprioritize pump spells with pure energy cost (can be activated last,
            // since energy is generally scarce, plus can benefit e.g. Electrostatic Pummeler)
            energyPump = pureEnergyPumpAmount(sa) > 0 ? 1 : 0;
            // use 0 cmc abilities first (might be a Mox)
            zeroCmcFirst = cmc == 0 && ApiType.Mana != sa.getApi() ? 0 : 1;
            final Card host = sa.getHostCard();
            freeSpellFirst = host != null && host.hasSVar("FreeSpellAI") ? 0 : 1;
            // a cheap permanent that rewards casting big spells (Up the Beanstalk) goes before the big spell it pays off on (#4278)
            enablerFirst = sa.isSpell() && rewardsBigSpellInHand(sa) ? 0 : 1;

            int s = cmc + getSpellAbilityPriority(sa);
            // if both are creature spells sort them after
            if (safeToEvaluateCreatures) {
                // try to align the scales: if priority swings in either direction extra evaluation matters less
                s += Math.round(ComputerUtilCard.evaluateCreature(sa) / (10.5f + Math.abs(s)));
            }
            score = s;
        }

        @Override
        public int compareTo(SortKey o) {
            int r = Integer.compare(activateLast, o.activateLast);
            if (r != 0) return r;
            r = Integer.compare(lowPriorityDie, o.lowPriorityDie);
            if (r != 0) return r;
            r = Integer.compare(energyPump, o.energyPump);
            if (r != 0) return r;
            r = Integer.compare(zeroCmcFirst, o.zeroCmcFirst);
            if (r != 0) return r;
            r = Integer.compare(freeSpellFirst, o.freeSpellFirst);
            if (r != 0) return r;
            r = Integer.compare(enablerFirst, o.enablerFirst);
            if (r != 0) return r;
            // higher score first
            return Integer.compare(o.score, score);
        }

        /** The permanent has a "whenever you cast a spell with mana value N or greater" trigger and another spell in hand qualifies. */
        private static boolean rewardsBigSpellInHand(SpellAbility sa) {
            final Card host = sa.getHostCard();
            if (host == null || !host.isPermanent() || !host.isInZone(ZoneType.Hand) || host.getController() == null) {
                return false;
            }
            for (final Trigger t : host.getTriggers()) {
                if (t.getMode() != TriggerType.SpellCast || !"You".equals(t.getParam("ValidActivatingPlayer"))) {
                    continue;
                }
                final String valid = t.getParamOrDefault("ValidCard", "");
                final int at = valid.indexOf("cmcGE");
                if (at < 0) {
                    continue;
                }
                try {
                    final int min = Integer.parseInt(valid.substring(at + 5).replaceAll("\\D.*$", ""));
                    for (final Card c : host.getController().getCardsIn(ZoneType.Hand)) {
                        if (c != host && !c.isLand() && c.getCMC() >= min) {
                            return true;
                        }
                    }
                } catch (final NumberFormatException e) {
                    // not a plain number: no preference
                }
            }
            return false;
        }

        private static boolean isLowPriorityPlanarDieRoll(SpellAbility sa) {
            if (ApiType.RollPlanarDice != sa.getApi() || sa.getHostCard() == null) {
                return false;
            }
            final Game game = sa.getHostCard().getGame();
            if (game.getActivePlanes() == null) {
                return false;
            }
            for (Card c : game.getActivePlanes()) {
                if (c.hasSVar("AIRollPlanarDieParams") && c.getSVar("AIRollPlanarDieParams").toLowerCase().matches(".*lowpriority\\$\\s*true.*")) {
                    return true;
                }
            }
            return false;
        }

        private static int pureEnergyPumpAmount(SpellAbility sa) {
            if (sa.getApi() == ApiType.Pump && sa.getPayCosts().getCostEnergy() != null
                    && sa.getPayCosts().hasOnlySpecificCostType(CostPayEnergy.class)) {
                final Integer amount = sa.getPayCosts().getCostEnergy().convertAmount();
                return amount == null ? 0 : amount;
            }
            return 0;
        }

        private static int getSpellAbilityPriority(SpellAbility sa) {
            int p = 0;
            Card source = sa.getHostCard();
            final Player ai = source == null ? sa.getActivatingPlayer() : source.getController();
            if (ai == null) {
                System.err.println("Error: couldn't figure out the activating player and host card for SA: " + sa);
                return 0;
            }

            if (source != null) {
                // puts creatures in front of spells
                if (source.isCreature()) {
                    p += 1;
                }
                if (ComputerUtilCard.isCardRemAIDeck(sa.getOriginalHost() != null ? sa.getOriginalHost() : source)) {
                    p -= 10;
                }
                if (source.hasSVar("AIPriorityModifier")) {
                    p += Integer.parseInt(source.getSVar("AIPriorityModifier"));
                }
                // try to use it before it's gone
                if (source.isInPlay() && source.hasSVar("EndOfTurnLeavePlay")) {
                    p += 1;
                }
                // prefer spells from hand when it can lower risk of discarding
                if (source.isInZone(ZoneType.Hand) && !ai.isUnlimitedHandSize()) {
                    p += Math.max(0, CardLists.count(ai.getCardsIn(ZoneType.Hand), c -> !c.hasSVar("DiscardMe")) - ai.getMaxHandSize());
                }
                // don't play equipment before having any creatures
                if (source.isEquipment() && ai.getCreaturesInPlay().isEmpty()) {
                    p -= 9;
                }
                // don't equip stuff in main 2 if there's more stuff to cast at the moment
                if (sa.getApi() == ApiType.Attach && !sa.isCurse() && source.getGame().getPhaseHandler().getPhase().isAfter(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
                    p -= 1;
                }
                // 1. increase chance of using Surge effects
                // 2. non-surged versions are usually inefficient
                if (source.hasKeyword(Keyword.SURGE) && !sa.isSurged()) {
                    p -= 9;
                }
                // move snap-casted spells to front
                if (source.isInZone(ZoneType.Graveyard) && source.mayPlay(sa.getMayPlay()) != null) {
                    p += 50;
                }
                // if the profile specifies it, deprioritize Storm spells in an attempt to build up storm count
                if (source.hasKeyword(Keyword.STORM) && ai.getController() instanceof PlayerControllerAi) {
                    p -= (((PlayerControllerAi) ai.getController()).getAi().getIntProperty(AiProps.PRIORITY_REDUCTION_FOR_STORM_SPELLS));
                }

                for (Trigger trig : source.getTriggers()) {
                    if (!"Battlefield".equals(trig.getParam("TriggerZones"))) {
                        continue;
                    }
                    final TriggerType mode = trig.getMode();
                    // benefit from Magecraft abilities
                    if ((mode == TriggerType.SpellCast || mode == TriggerType.SpellCastOrCopy) && "You".equals(sa.getParam("ValidActivatingPlayer"))) {
                        p += 1;
                    }
                }

                for (StaticAbility sta : source.getStaticAbilities()) {
                    final Set<StaticAbilityMode> mode = sta.getMode();
                    // reduce cost to enable more plays
                    if (mode.contains(StaticAbilityMode.ReduceCost) && "You".equals(sta.getParam("Activator"))) {
                        p += 1;
                    }
                }
            }

            // positive and/or cheaper altcosts, try to take advantage while they're enabled
            if (sa.isSurged() || sa.isProwl() || sa.isSpectacle()) {
                p += 9;
            }

            // sort planeswalker abilities with most costly first
            if (sa.isPwAbility()) {
                final CostPart cost = sa.getPayCosts().getCostParts().get(0);
                if (cost instanceof CostRemoveCounter) {
                    p += cost.convertAmount() == null ? 1 : cost.convertAmount();
                } else if (cost instanceof CostPutCounter) {
                    p -= cost.convertAmount();
                }
                if (sa.hasParam("Ultimate")) {
                    p += 9;
                }
            }

            if (ApiType.DestroyAll == sa.getApi()) {
                // check boardwipe earlier
                p += 4;
            } else if (sa.isManaAbility()) {
                // keep mana abilities for paying
                p -= 9;
            }

            // try to use mana ritual before casting spells to maximize potential mana
            if ("ManaRitual".equals(sa.getParam("AILogic"))) {
                p += 9;
            }

            if ((sa.isPlotting() || sa.isForetelling() || sa.isKeyword(Keyword.SUSPEND)) && ai.getTurn() > 10) {
                // less time in late game, prefer something that affects board right away
                p -= 1;
            }

            return p;
        }
    }

    /**
     * A comparator for a single sort run: each SpellAbility's key is computed once and reused, which is both
     * faster (creature evaluation is expensive) and guarantees every comparison sees the same values.
     */
    public static Comparator<SpellAbility> cachedEvaluator(final boolean safeToEvaluateCreatures) {
        final Map<SpellAbility, SortKey> cache = new IdentityHashMap<>();
        return (a, b) -> cache.computeIfAbsent(a, sa -> new SortKey(sa, safeToEvaluateCreatures))
                .compareTo(cache.computeIfAbsent(b, sa -> new SortKey(sa, safeToEvaluateCreatures)));
    }

    /**
     * Puts the best spells first, then orders the creature spells among themselves. Falls back to a stable sort
     * instead of throwing if the ordering is ever inconsistent.
     *
     * @return true if the fallback sort was needed (the evaluator is inconsistent and should be reported)
     */
    public static boolean sortSpellAbilities(final List<SpellAbility> all) {
        final boolean fellBack = ComparatorUtil.safeSort(all, cachedEvaluator(false));
        return sortCreatureSpells(all) || fellBack;
    }

    private static boolean sortCreatureSpells(final List<SpellAbility> all) {
        // try to smoothen power creep by making CMC less of a factor
        final List<SpellAbility> creatures = AiController.filterListByApi(Lists.newArrayList(all), ApiType.PermanentCreature);
        if (creatures.size() <= 1) {
            return false;
        }
        // TODO this doesn't account for nearly identical creatures where one is a newer but more cost efficient variant
        final boolean fellBack = ComparatorUtil.safeSort(creatures, cachedEvaluator(true));
        int idx = 0;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).getApi() == ApiType.PermanentCreature) {
                all.set(i, creatures.get(idx));
                idx++;
            }
        }
        return fellBack;
    }
}
