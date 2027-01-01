package forge.ai.ability;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;

import forge.ai.*;
import forge.card.CardType;
import forge.card.CardTypeView;
import forge.card.ColorSet;
import forge.card.RemoveType;
import forge.card.mana.ManaCostShard;
import forge.game.CardTraitPredicates;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.ability.effects.AnimateEffectBase;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.cost.Cost;
import forge.game.cost.CostPutCounter;
import forge.game.keyword.Keyword;
import forge.game.mana.ManaCostBeingPaid;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityContinuous;
import forge.game.staticability.StaticAbilityLayer;
import forge.game.staticability.StaticAbilityMode;
import forge.game.zone.ZoneType;
import forge.util.FileSection;
import forge.util.collect.FCollectionView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * <p>
 * AbilityFactoryAnimate class.
 * </p>
 *
 * @author Forge
 * @version $Id: AbilityFactoryAnimate.java 17608 2012-10-20 22:27:27Z Max mtg $
 */

public class AnimateAi extends SpellAbilityAi {
    public static final String[] OPTIONAL_PARAMS = {
        "AITgts", "AITgtsStrict",
    };

    @Override
    protected boolean checkAiLogic(final Player ai, final SpellAbility sa, final String aiLogic) {
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        if ("Attacking".equals(aiLogic)) { // Launch the Fleet
            if (ph.getPlayerTurn().isOpponentOf(ai) || ph.getPhase().isAfter(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
                return false;
            }
            List<Card> list = CardLists.getTargetableCards(ai.getCreaturesInPlay(), sa);
            for (Card c : list) {
                if (ComputerUtilCard.doesCreatureAttackAI(ai, c)) {
                    sa.getTargets().add(c);
                }
            }
            return !sa.getTargets().isEmpty();
        }
        if ("EOT".equals(aiLogic) && ph.getPhase().isBefore(PhaseType.MAIN2)) {
            return false;
        }
        if ("BoneManCantRegenerate".equals(aiLogic)) {
            Card host = sa.getHostCard();
            String svar = AbilityUtils.getSVar(sa, sa.getParam("staticAbilities"));
            if (svar == null) {
                return false;
            }
            Map<String, String> map = FileSection.parseToMap(svar, FileSection.DOLLAR_SIGN_KV_SEPARATOR);
            if (!map.containsKey("Description")) {
                return false;
            }

            // check for duplicate static ability
            if (host.getStaticAbilities().anyMatch(CardTraitPredicates.hasParam("Description", map.get("Description")))) {
                return false;
            }
            // TODO check if Bone Man would deal damage to something that otherwise would regenerate
        }
        return super.checkAiLogic(ai, sa, aiLogic);
    }

    @Override
    protected boolean checkPhaseRestrictions(final Player ai, final SpellAbility sa, final PhaseHandler ph) {
        final Card source = sa.getHostCard();
        final Game game = ai.getGame();
        // Interrupt sacrifice effect
        if (!game.getStack().isEmpty()) {
            SpellAbility topStack = game.getStack().peekAbility();
            if (topStack.getApi() == ApiType.Sacrifice) {
                final String valid = topStack.getParamOrDefault("SacValid", "Card.Self");
                String num = topStack.getParamOrDefault("Amount", "1");
                final int nToSac = AbilityUtils.calculateAmount(topStack.getHostCard(), num, topStack);
                CardCollection list = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), valid,
                		ai.getWeakestOpponent(), topStack.getHostCard(), topStack);
                list = CardLists.filter(list, CardPredicates.canBeSacrificedBy(topStack, true));
                ComputerUtilCard.sortByEvaluateCreature(list);
                if (!list.isEmpty() && list.size() == nToSac && ComputerUtilCost.canPayCost(sa, ai, sa.isTrigger())) {
                    Card animatedCopy = becomeAnimated(source, sa);
                    list.add(animatedCopy);
                    list = CardLists.getValidCards(list, valid, ai.getWeakestOpponent(), topStack.getHostCard(),
                            topStack);
                    list = CardLists.filter(list, CardPredicates.canBeSacrificedBy(topStack, true));
                    if (ComputerUtilCard.evaluateCreature(animatedCopy) < ComputerUtilCard.evaluateCreature(list.get(0))
                            && list.contains(animatedCopy)) {
                        return true;
                    }
                }
            }
        }
        // Don't use instant speed animate abilities before AI's COMBAT_BEGIN
        if (!ph.is(PhaseType.COMBAT_BEGIN) && ph.isPlayerTurn(ai) && !isSorcerySpeed(sa, ai)
                && !sa.hasParam("ActivationPhases") && !"Permanent".equals(sa.getParam("Duration"))) {
            return false;
        }
        // Don't use instant speed animate abilities outside human's
        // COMBAT_DECLARE_ATTACKERS or if no attackers
        if (ph.getPlayerTurn().isOpponentOf(ai) && !"Permanent".equals(sa.getParam("Duration"))
                && (!ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)
                        || ph.inCombat() && game.getCombat().getAttackersOf(ai).isEmpty())) {
            return false;
        }
        // Don't activate during MAIN2 unless this effect is permanent
        if (ph.is(PhaseType.MAIN2) && !"Permanent".equals(sa.getParam("Duration")) && !"UntilYourNextTurn".equals(sa.getParam("Duration"))) {
            return false;
        }
        // Don't animate if the AI won't attack anyway or use as a potential blocker
        Player opponent = ai.getWeakestOpponent();
        // Activating as a potential blocker is only viable if it's an ability activated from a permanent, otherwise
        // the AI will waste resources
        boolean activateAsPotentialBlocker = "UntilYourNextTurn".equals(sa.getParam("Duration"))
                && !game.getPhaseHandler().isPlayerNextTurn(ai)
                && source.isPermanent();
        if (ph.isPlayerTurn(ai) && ai.getLife() < 6 && opponent.getLife() > 6
                && opponent.getZone(ZoneType.Battlefield).contains(CardPredicates.CREATURES)
                && !sa.hasParam("AILogic") && !"Permanent".equals(sa.getParam("Duration")) && !activateAsPotentialBlocker) {
            return false;
        }
        return true;
    }

    /**
     * An "until end of turn" animate of a land by itself (Celestial Colonnade, Mutavault, Mishra's Factory) whose mana the
     * other lands cannot make: it would tap itself to pay and be a tapped creature that cannot block or attack. Not
     * counted: a cost that has an X, and lands that have no mana ability.
     */
    public static boolean needsItsOwnMana(final Player ai, final SpellAbility ability) {
        final SpellAbility sa = ability.getRootAbility();
        final Card host = sa.getHostCard();
        if (sa.getApi() != ApiType.Animate || host == null || !host.isLand() || !host.isInZone(ZoneType.Battlefield)
                || host.isTapped() || host.getManaAbilities().isEmpty() || sa.getPayCosts() == null
                || sa.getPayCosts().getCostMana() == null || sa.costHasManaX() || sa.usesTargeting()
                || "Permanent".equals(sa.getParam("Duration"))
                || !"Self".equals(sa.getParamOrDefault("Defined", "Self"))) {
            return false;
        }
        final ManaCostBeingPaid cost = new ManaCostBeingPaid(sa.getPayCosts().getCostMana().getMana());
        final List<Card> others = new ArrayList<>();
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            if (c != host && !c.isTapped() && !c.getManaAbilities().isEmpty()) {
                others.add(c);
            }
        }
        if (others.size() < cost.getConvertedManaCost()) {
            return true;
        }
        for (final ManaCostShard shard : cost.getDistinctShards()) {
            if (shard.isGeneric() || shard.isColorless() || !shard.isMonoColor()) {
                continue;
            }
            int needed = cost.getUnpaidShards(shard);
            for (final Card c : others) {
                for (final SpellAbility ma : c.getManaAbilities()) {
                    if (ma.canProduce(shard.toString().replaceAll("[{}]", ""))) {
                        needed--;
                        break;
                    }
                }
            }
            if (needed > 0) {
                return true;
            }
        }
        return false;
    }

    /**
     * A permanent "{X}: CARDNAME has base power and toughness X/X" (Gigantoplasm, or a copy of it) that, with all the mana
     * that can be spared as X, would not make the creature any bigger: it changes nothing and, being permanent, is allowed
     * at any time, so the AI would otherwise repeat it at every priority pass. Also one on a permanent that is no
     * creature (Gigantoplasm copying an animated artifact), unless it is a Vehicle.
     */
    public static boolean isRedundantPermanentPtSet(final Player ai, SpellAbility sa) {
        sa = sa.getRootAbility();
        if (sa.getApi() != ApiType.Animate || sa.usesTargeting() || !"Permanent".equals(sa.getParam("Duration"))
                || !sa.hasParam("Power") || !sa.hasParam("Toughness")
                || !"Self".equals(sa.getParamOrDefault("Defined", "Self"))) {
            return false;
        }
        if (sa.hasParam("Keywords") || sa.hasParam("HiddenKeywords") || sa.hasParam("Types") || sa.hasParam("RemoveTypes")
                || sa.hasParam("Colors") || sa.hasParam("Abilities") || sa.hasParam("Triggers")
                || sa.hasParam("Replacements") || sa.hasParam("staticAbilities") || sa.hasParam("sVars")
                || sa.getSubAbility() != null) {
            return false; // might be worth it for what it grants
        }
        final Card host = sa.getHostCard();
        if (host == null || !host.isInZone(ZoneType.Battlefield)) {
            return false;
        }
        if (sa.costHasManaX() && sa.getSVar("X").equals("Count$xPaid")) {
            final int x = ComputerUtilMana.determineLeftoverMana(sa, ai, false);
            if (x <= 0) {
                return true; // nothing to size it with: also for a permanent that is no creature (X=0 at every priority pass)
            }
            sa.setXManaCostPaid(x);
        }
        if (!host.isCreature() && !host.getType().hasSubtype("Vehicle")) {
            // a copy of an animated artifact is no creature: its base power and toughness change nothing, and a free (X=0)
            // or repeated activation is wasted. A Vehicle is the exception, it is a creature once crewed (compared below).
            return true;
        }
        final Card animated = becomeAnimated(host, sa);
        return animated.getCurrentPower() + animated.getCurrentToughness() <= host.getCurrentPower() + host.getCurrentToughness();
    }

    /**
     * An "until end of turn" animate of the source itself (Mutavault, Mishra's Factory, a Vehicle's crew ability...)
     * that leaves it unable to attack or block is wasted mana, no matter how the board looks afterwards: e.g. a
     * tapped Mutavault is still a Rat that makes Pack Rat bigger, which a board evaluation happily counts as a gain.
     *
     * @return true if animating the host would not let it attack or block this turn and gives it nothing else
     */
    public static boolean isPointlessSelfAnimate(final Player ai, SpellAbility sa) {
        sa = sa.getRootAbility();
        if (sa.getApi() != ApiType.Animate || sa.usesTargeting() || sa.getSubAbility() != null) {
            return false;
        }
        if (!"Self".equals(sa.getParamOrDefault("Defined", "Self")) || sa.hasParam("Duration")) {
            // only plain "until end of turn" effects on the card itself
            return false;
        }
        if (sa.hasParam("Abilities") || sa.hasParam("Triggers") || sa.hasParam("Replacements")
                || sa.hasParam("staticAbilities") || sa.hasParam("sVars")) {
            // might be worth it for what it grants
            return false;
        }
        final Card host = sa.getHostCard();
        if (host == null || !host.isInZone(ZoneType.Battlefield)) {
            return false;
        }
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        final Combat combat = game.getCombat();
        if (combat != null && (combat.isAttacking(host) || combat.isBlocking(host))) {
            // already in combat, a bigger creature still matters
            return false;
        }
        if (host.isTapped()) {
            return true; // can't attack or block
        }
        if (ph.isPlayerTurn(ai)) {
            // summoning sick (after counting any haste it gets) or combat is over: it won't attack
            return ph.getPhase().isAfter(PhaseType.COMBAT_DECLARE_ATTACKERS)
                    || becomeAnimated(host, sa).isSick();
        }
        // opponent's turn: too late to block once blockers are declared
        return ph.getPhase().isAfter(PhaseType.COMBAT_DECLARE_BLOCKERS);
    }

    /**
     * Bait for a combat trick: an animated land that would only trade with the one creature that can block it is still
     * worth the mana when an instant pump in hand, paid for with mana left over after the animation (and not from the
     * land itself, which attacks), wins that fight. Deliberately narrow: exactly one possible blocker, a plain +N/+M
     * pump, and the pumped land has to kill the blocker and survive it. Several blockers, keywords and tricks of other
     * kinds are left to the ordinary attack decision.
     *
     * @param sa the animate ability of the AI's own permanent (a manland)
     */
    public static boolean hasBackingTrick(final Player ai, SpellAbility sa) {
        sa = sa.getRootAbility();
        final Card host = sa.getHostCard();
        if (host == null || !host.isLand() || !host.isInZone(ZoneType.Battlefield) || sa.getApi() != ApiType.Animate
                || sa.usesTargeting()) {
            return false;
        }
        final Card animated = becomeAnimated(host, sa);
        final List<Card> blockers = Lists.newArrayList();
        for (final Card c : ai.getWeakestOpponent().getCreaturesInPlay()) {
            if (CardPredicates.possibleBlockers(animated).test(c)) {
                blockers.add(c);
            }
        }
        if (blockers.size() != 1) {
            return false; // nothing to bait, or a double block the trick cannot be counted on to beat
        }
        final Card blocker = blockers.get(0);
        final int animateCost = sa.getPayCosts() != null && sa.getPayCosts().hasManaCost()
                ? sa.getPayCosts().getTotalMana().getCMC() : 0;
        // the animated land attacks and cannot pay for the trick
        final int spare = ComputerUtilMana.getAvailableManaEstimate(ai, true) - 1 - animateCost;
        for (final Card card : ai.getCardsIn(ZoneType.Hand)) {
            if (!card.isInstant()) {
                continue;
            }
            for (final SpellAbility trick : card.getSpellAbilities()) {
                if (!trick.isSpell() || trick.getApi() != ApiType.Pump || trick.getPayCosts() == null
                        || trick.getPayCosts().hasXInAnyCostPart() || trick.hasParam("KW")) {
                    continue;
                }
                final int cost = trick.getPayCosts().hasManaCost() ? trick.getPayCosts().getTotalMana().getCMC() : 0;
                if (cost > spare) {
                    continue;
                }
                final int att = AbilityUtils.calculateAmount(card, trick.getParamOrDefault("NumAtt", "0"), trick);
                final int def = AbilityUtils.calculateAmount(card, trick.getParamOrDefault("NumDef", "0"), trick);
                if (att < 0 || def < 0 || att + def == 0) {
                    continue;
                }
                final boolean kills = animated.getNetPower() + att >= blocker.getNetToughness();
                final boolean survives = animated.getNetToughness() + def > blocker.getNetPower();
                if (kills && survives) {
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    protected AiAbilityDecision checkApiLogic(Player aiPlayer, SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = aiPlayer.getGame();
        final PhaseHandler ph = game.getPhaseHandler();

        if (!game.getStack().isEmpty() && game.getStack().peekAbility().getApi() == ApiType.Sacrifice) {
            // Should I animate a card before i have to sacrifice something better?
            if (!isAnimatedThisTurn(aiPlayer, source)) {
                rememberAnimatedThisTurn(aiPlayer, source);
                return new AiAbilityDecision(100, AiPlayDecision.ResponseToStackResolve);
            }
        }
        if (needsItsOwnMana(aiPlayer, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }
        if (isPointlessSelfAnimate(aiPlayer, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.DoesntImpactCombat);
        }
        if (isRedundantPermanentPtSet(aiPlayer, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAffordX);
        }
        if (!ComputerUtilCost.checkTapTypeCost(aiPlayer, sa.getPayCosts(), source, sa, new CardCollection())) {
            return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
        }

        if (sa.costHasManaX()) {
            ComputerUtilCost.setMaxXValue(sa, aiPlayer, sa.isTrigger());
        }

        if (sa.usesTargeting()) {
            sa.resetTargets();
            return animateTgtAI(sa);
        }

        final List<Card> defined = AbilityUtils.getDefinedCards(source, sa.getParam("Defined"), sa);
        boolean bFlag = false;
        boolean givesHaste = sa.hasParam("Keywords") && sa.getParam("Keywords").contains("Haste");
        for (final Card c : defined) {
            bFlag |= !c.isCreature() && !c.isTapped()
                    && (!c.hasSickness() || givesHaste || !ph.isPlayerTurn(aiPlayer))
                    && !c.isEquipping();

            // A permanent Animate can be useful even when it leaves P/T unchanged: Figure-of-Destiny-style
            // transformations and Nog's Scout-to-Officer promotion change the creature types instead.
            if (!bFlag && (sa.hasParam("Types") || sa.hasParam("RemoveTypes") || sa.hasParam("RemoveCreatureTypes"))) {
                final Card animatedCopy = becomeAnimated(c, sa);
                bFlag = hasDifferentCardType(c, animatedCopy);
            }

            // for creatures that could be improved (like Figure of Destiny)
            if (!bFlag && c.isCreature() && ("Permanent".equals(sa.getParam("Duration")) || (!c.isTapped() && !c.isSick()))) {
                int power = -5;
                if (sa.hasParam("Power")) {
                    power = AbilityUtils.calculateAmount(c, sa.getParam("Power"), sa);
                }
                int toughness = -5;
                if (sa.hasParam("Toughness")) {
                    toughness = AbilityUtils.calculateAmount(c, sa.getParam("Toughness"), sa);
                }
                if (sa.hasParam("Keywords")) {
                    for (String keyword : sa.getParam("Keywords").split(" & ")) {
                        if (!c.hasKeyword(keyword)) {
                            bFlag = true;
                        }
                    }
                }
                if (power + toughness > c.getCurrentPower() + c.getCurrentToughness()) {
                    if (!c.isTapped() || (ph.inCombat() && game.getCombat().isAttacking(c))) {
                        bFlag = true;
                    }
                }
            }

            if (!isSorcerySpeed(sa, aiPlayer) && !"Permanent".equals(sa.getParam("Duration"))) {
                if (sa.isCrew() && c.isCreature()) {
                    // Do not try to crew a vehicle which is already a creature
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
                Card animatedCopy = becomeAnimated(c, sa);
                if (ph.isPlayerTurn(aiPlayer)
                        && !ComputerUtilCard.doesSpecifiedCreatureAttackAI(aiPlayer, animatedCopy)
                        && !hasBackingTrick(aiPlayer, sa)) {
                    return new AiAbilityDecision(0, AiPlayDecision.DoesntImpactCombat);
                }
                if (ph.getPlayerTurn().isOpponentOf(aiPlayer)
                        && !ComputerUtilCard.doesSpecifiedCreatureBlock(aiPlayer, animatedCopy)) {
                    return new AiAbilityDecision(0, AiPlayDecision.DoesntImpactCombat);
                }
                // also check if maybe there are static effects applied to the animated copy that would matter
                // (e.g. Myth Realized)
                if (animatedCopy.getCurrentPower() + animatedCopy.getCurrentToughness() >
                        c.getCurrentPower() + c.getCurrentToughness()) {
                    if (!isAnimatedThisTurn(aiPlayer, source)) {
                        if (!c.isTapped() || (ph.inCombat() && game.getCombat().isAttacking(c))) {
                            bFlag = true;
                        }
                    }
                }
            }
        }
        if (bFlag) {
            rememberAnimatedThisTurn(aiPlayer, source);
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    private static boolean hasDifferentCardType(final Card current, final Card projected) {
        final CardTypeView oldType = current.getType();
        final CardTypeView newType = projected.getType();
        return !new HashSet<>(oldType.getCoreTypes()).equals(new HashSet<>(newType.getCoreTypes()))
                || !new HashSet<>(oldType.getSupertypes()).equals(new HashSet<>(newType.getSupertypes()))
                || !new HashSet<>(oldType.getSubtypes()).equals(new HashSet<>(newType.getSubtypes()));
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        if (sa.usesTargeting()) {
            sa.resetTargets();
            return animateTgtAI(sa);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    // an effect that only sets P/T can shrink the AI's own creature
    private static boolean worthAnimating(final Player ai, final SpellAbility sa) {
        if (sa.getSubAbility() != null) {
            return true;
        }
        if (!sa.hasParam("Power") || !sa.hasParam("Toughness") || sa.hasParam("Types")
                || sa.hasParam("RemoveTypes") || sa.hasParam("Keywords") || sa.hasParam("HiddenKeywords")
                || sa.hasParam("Abilities") || sa.hasParam("Triggers") || sa.hasParam("Replacements")
                || sa.hasParam("staticAbilities") || sa.hasParam("Colors")) {
            return true;
        }
        final List<Card> defined = AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("Defined"), sa);
        if (defined.isEmpty()) {
            return true;
        }
        for (final Card c : defined) {
            if (!c.isCreature() || !c.getController().equals(ai)) {
                return true;
            }
            if (ComputerUtilCard.evaluateCreature(becomeAnimated(c, sa))
                    > ComputerUtilCard.evaluateCreature(c)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player aiPlayer, SpellAbility sa, boolean mandatory) {
        AiAbilityDecision decision;
        if (!mandatory && !sa.usesTargeting() && !worthAnimating(aiPlayer, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        if (sa.usesTargeting()) {
            decision = animateTgtAI(sa);
            if (decision.willingToPlay()) {
                return decision;
            } if (!mandatory) {
                return decision;
            }
            // fallback if animate is mandatory
            sa.resetTargets();
            List<Card> list = CardUtil.getValidCardsToTarget(sa);
            if (list.isEmpty()) {
                return decision;
            }
            // don't gift a beneficial effect to an opponent's creature if self-targeting is possible
            if (!sa.isCurse()) {
                List<Card> ownChoices = CardLists.filterControlledBy(list, aiPlayer);
                if (!ownChoices.isEmpty()) {
                    list = ownChoices;
                }
            }
            Card toAnimate = ComputerUtilCard.getWorstAI(list);
            rememberAnimatedThisTurn(aiPlayer, toAnimate);
            sa.getTargets().add(toAnimate);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    public boolean confirmAction(Player player, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        return player.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2);
    }

    private AiAbilityDecision animateTgtAI(final SpellAbility sa) {
        if (sa.getMaxTargets() == 0) {
            // this happens if an optional cost is skipped, e.g. Brave the Wilds
            return new AiAbilityDecision(80, AiPlayDecision.WillPlay);
        }
        final Player ai = sa.getActivatingPlayer();
        final Game game = ai.getGame();
        final PhaseHandler ph = game.getPhaseHandler();
        final String logic = sa.getParamOrDefault("AILogic", "");
        final boolean alwaysActivatePWAbility = sa.isPwAbility()
                && sa.getPayCosts().hasSpecificCostType(CostPutCounter.class)
                && sa.usesTargeting() && sa.getMinTargets() == 0;

        final CardType types = new CardType(true);
        if (sa.hasParam("Types")) {
            types.addAll(Arrays.asList(sa.getParam("Types").split(",")));
        }

        CardCollection list = CardLists.getTargetableCards(game.getCardsIn(ZoneType.Battlefield), sa);

        list = ComputerUtil.filterAITgts(sa, ai, list, false);

        // list is empty, no possible targets
        if (list.isEmpty() && !alwaysActivatePWAbility) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // something is used for animate into creature
        if (types.isCreature()) {
            Map<Card, Integer> data = Maps.newHashMap();
            for (final Card c : list) {
                // don't use Permanent animate on something that would leave the field
                if (c.hasSVar("EndOfTurnLeavePlay") && "Permanent".equals(sa.getParam("Duration"))) {
                    continue;
                }

                // non-Curse Animate not on Opponent Stuff if able
                if (c.getController().isOpponentOf(ai) && !sa.isCurse()) {
                    continue;
                }

                // if tapped it might not attack or block
                if (c.isTapped()) {
                    continue;
                }

                // make Animated copy and evaluate it
                final Card animatedCopy = becomeAnimated(c, sa);
                int aValue = ComputerUtilCard.evaluateCreature(animatedCopy);

                // animated creature has zero toughness, don't do that unless the card will receive a counter to buff its toughness
                if (animatedCopy.getNetToughness() <= 0) {
                    SpellAbility sub = sa.findSubAbilityByType(ApiType.PutCounter);
                    if (sub == null || !isAnimatedTargetDefined(sub.getParam("Defined")) || !"P1P1".equals(sub.getParam("CounterType"))
                            || !animatedCopy.canReceiveCounters(CounterEnumType.P1P1)) {
                        continue;
                    }
                }

                // if original is already a Creature,
                // evaluate their value to check if it becomes better
                if (c.isCreature()) {
                    int cValue = ComputerUtilCard.evaluateCreature(c);
                    if (cValue >= aValue)
                        continue;
                }

                // if its player turn,
                // check if its Permanent or that creature would attack
                if (ph.isPlayerTurn(ai)) {
                    if (!"Permanent".equals(sa.getParam("Duration"))
                            && !"UntilHostLeavesPlay".equals(sa.getParam("Duration"))
                            && !ComputerUtilCard.doesSpecifiedCreatureAttackAI(ai, animatedCopy)) {
                        continue;
                    }
                } else if (ph.inCombat() && game.getCombat().getDefendingPlayers().contains(ai)
                        && !ComputerUtilCard.doesSpecifiedCreatureBlock(ai, animatedCopy)) {
                    continue;
                }

                // store in map
                data.put(c, aValue);
            }

            // data is empty, no good targets
            if (data.isEmpty() && !alwaysActivatePWAbility) {
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }

            // get the best creature to be animated
            List<Card> maxList = Lists.newArrayList();
            int maxValue = 0;
            for (final Map.Entry<Card, Integer> e : data.entrySet()) {
                int v = e.getValue();
                if (v > maxValue) {
                    maxValue = v;
                    maxList.clear();
                }
                maxList.add(e.getKey());
            }

            // select the worst of the best
            final Card worst = ComputerUtilCard.getWorstAI(maxList);
            if (worst != null) {
                if (worst.isLand()) {
                    // e.g. Clan Guildmage, make sure we're not using the same land we want to animate to activate the ability
                    holdAnimatedTillMain2(ai, worst);
                    if (!ComputerUtilMana.canPayManaCost(sa, ai, 0, sa.isTrigger())) {
                        releaseHeldTillMain2(ai, worst);
                        return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
                    }
                }
                rememberAnimatedThisTurn(ai, worst);
                sa.getTargets().add(worst);
            }
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        } else if (logic.isEmpty() && sa.hasParam("Power") && sa.hasParam("Toughness")
                && !sa.hasParam("Keywords") && !sa.hasParam("Abilities")) {
            // Pure P/T-setting effect without card type or ability changes (e.g. Genemorph Imago):
            // buff own creatures that actually gain from it, or shrink an opponent's
            Card best = null;
            int bestGain = 0;
            for (final Card c : list) {
                if (!c.isCreature()) {
                    continue;
                }
                final Card animatedCopy = becomeAnimated(c, sa);
                int gain = ComputerUtilCard.evaluateCreature(animatedCopy) - ComputerUtilCard.evaluateCreature(c);
                if (c.getController().isOpponentOf(ai)) {
                    // making an opponent's creature smaller is worth as much as it loses
                    gain = -gain;
                }
                if (gain > bestGain) {
                    bestGain = gain;
                    best = c;
                }
            }
            if (best != null) {
                rememberAnimatedThisTurn(ai, best);
                sa.getTargets().add(best);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
        }

        if (logic.equals("Worst")) {
            Card worst = ComputerUtilCard.getWorstPermanentAI(list, false, false, false, false);
            if (worst != null) {
                sa.getTargets().add(worst);
                rememberAnimatedThisTurn(ai, worst);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }

        if (sa.hasParam("AITgts") && !list.isEmpty()) {
            //No logic, but we do have preferences. Pick the best among those?
            Card best = ComputerUtilCard.getBestAI(list);
            sa.getTargets().add(best);
            rememberAnimatedThisTurn(ai, best);
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        // This is reasonable for now. Kamahl, Fist of Krosa and a sorcery or
        // two are the only things
        // that animate a target. Those can just use AI:RemoveDeck:All until
        // this can do a reasonably good job of picking a good target
        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    public static Card becomeAnimated(final Card card, final SpellAbility sa) {
        final Card copy = CardCopyService.getLKICopy(card);
        becomeAnimated(copy, card.hasSickness(), sa);
        return copy;
    }
    private static void becomeAnimated(final Card card, final boolean hasOriginalCardSickness, final SpellAbility sa) {
        // duplicating AnimateEffect.resolve
        final Card source = sa.getHostCard();
        final Game game = sa.getActivatingPlayer().getGame();
        final long timestamp = game.getNextTimestamp();
        card.setSickness(hasOriginalCardSickness);

        // AF specific sa
        Integer power = null;
        if (sa.hasParam("Power")) {
            power = AbilityUtils.calculateAmount(source, sa.getParam("Power"), sa);
            if (power == 0 && "PTByCMC".equals(sa.getParam("AILogic"))) {
                power = card.getManaCost().getCMC();
            }
        }
        Integer toughness = null;
        if (sa.hasParam("Toughness")) {
            toughness = AbilityUtils.calculateAmount(source, sa.getParam("Toughness"), sa);
            if (toughness == 0 && "PTByCMC".equals(sa.getParam("AILogic"))) {
                toughness = card.getManaCost().getCMC();
            }
        }

        final List<String> types = Lists.newArrayList();
        if (sa.hasParam("Types")) {
            types.addAll(Arrays.asList(sa.getParam("Types").split(",")));
        }

        final List<String> removeTypes = Lists.newArrayList();
        if (sa.hasParam("RemoveTypes")) {
            removeTypes.addAll(Arrays.asList(sa.getParam("RemoveTypes").split(",")));
        }

        // allow ChosenType - overrides anything else specified
        if (types.contains("ChosenType")) {
            types.clear();
            types.add(source.getChosenType());
        }

        final List<String> keywords = Lists.newArrayList();
        if (sa.hasParam("Keywords")) {
            keywords.addAll(Arrays.asList(sa.getParam("Keywords").split(" & ")));
        }

        final List<String> removeKeywords = Lists.newArrayList();
        if (sa.hasParam("RemoveKeywords")) {
            removeKeywords.addAll(Arrays.asList(sa.getParam("RemoveKeywords").split(" & ")));
        }

        final List<String> hiddenKeywords = Lists.newArrayList();
        if (sa.hasParam("HiddenKeywords")) {
            hiddenKeywords.addAll(Arrays.asList(sa.getParam("HiddenKeywords").split(" & ")));
        }
        // allow SVar substitution for keywords
        for (int i = 0; i < keywords.size(); i++) {
            final String k = keywords.get(i);
            if (source.hasSVar(k)) {
                keywords.add(source.getSVar(k));
                keywords.remove(k);
            }
        }

        // colors to be added or changed to
        ColorSet finalColors = null;
        if (sa.hasParam("Colors")) {
            final String colors = sa.getParam("Colors");
            if (colors.equals("ChosenColor")) {
                finalColors = ColorSet.fromNames(source.getChosenColors());
            } else {
                finalColors = ColorSet.fromNames(colors.split(","));
            }
        }

        // abilities to add to the animated being
        final List<String> abilities = Lists.newArrayList();
        if (sa.hasParam("Abilities")) {
            abilities.addAll(Arrays.asList(sa.getParam("Abilities").split(",")));
        }

        // replacement effects to add to the animated being
        final List<String> replacements = Lists.newArrayList();
        if (sa.hasParam("Replacements")) {
            replacements.addAll(Arrays.asList(sa.getParam("Replacements").split(",")));
        }

        // triggers to add to the animated being
        final List<String> triggers = Lists.newArrayList();
        if (sa.hasParam("Triggers")) {
            triggers.addAll(Arrays.asList(sa.getParam("Triggers").split(",")));
        }

        // static abilities to add to the animated being
        final List<String> stAbs = Lists.newArrayList();
        if (sa.hasParam("staticAbilities")) {
            stAbs.addAll(Arrays.asList(sa.getParam("staticAbilities").split(",")));
        }

        // sVars to add to the animated being
        final List<String> sVars = Lists.newArrayList();
        if (sa.hasParam("sVars")) {
            sVars.addAll(Arrays.asList(sa.getParam("sVars").split(",")));
        }

        if (!AnimateEffectBase.typeParams(sa, types, removeTypes).isEmpty()) {
            final Set<RemoveType> remove = EnumSet.noneOf(RemoveType.class);
            for (final RemoveType rt : RemoveType.values()) {
                if (sa.hasParam("Remove" + rt)) {
                    remove.add(rt);
                }
            }
            // the copy is only evaluated, so the change goes on it directly without an effect in the game
            card.addChangedCardTypes(new CardType(types, true), new CardType(removeTypes, true), sa.hasParam("AddAllCreatureTypes"),
                    remove, timestamp, 0, false);
        }
        AnimateEffectBase.doAnimate(card, sa, power, toughness, null, finalColors,
                keywords, removeKeywords, hiddenKeywords,
                abilities, triggers, replacements, stAbs,
                timestamp, "Permanent");

        // check if animate added static Abilities
        ICardTraitChanges traits = card.getChangedCardTraits().get(timestamp, 0);
        if (traits != null) {
            for (StaticAbility stAb : traits.applyStaticAbility(Lists.newArrayList())) {
                if (stAb.checkMode(StaticAbilityMode.Continuous)) {
                    for (final StaticAbilityLayer layer : stAb.getLayers()) {
                        StaticAbilityContinuous.applyContinuousAbility(stAb, new CardCollection(card), layer);
                    }
                }
            }
        }

        // give sVars
        if (sa.hasParam("sVars")) {
            Map<String, String> sVarsMap = Maps.newHashMap();
            for (final String s : sa.getParam("sVars").split(",")) {
                String actualsVar = AbilityUtils.getSVar(sa, s);
                String name = s;
                if (actualsVar.startsWith("SVar:")) {
                    actualsVar = actualsVar.split("SVar:")[1];
                    name = actualsVar.split(":")[0];
                    actualsVar = actualsVar.split(":")[1];
                }
                sVarsMap.put(name, actualsVar);
            }
            card.addChangedSVars(sVarsMap, timestamp, 0);
        }
        ComputerUtilCard.applyStaticContPT(game, card, null);
    }

    private void rememberAnimatedThisTurn(Player ai, Card c) {
        AiCardMemory.rememberCard(ai, c, AiCardMemory.MemorySet.ANIMATED_THIS_TURN);
    }

    public static boolean isAnimatedThisTurn(Player ai, Card c) {
        return AiCardMemory.isRememberedCard(ai, c, AiCardMemory.MemorySet.ANIMATED_THIS_TURN);
    }

    private void holdAnimatedTillMain2(Player ai, Card c) {
        AiCardMemory.rememberCard(ai, c, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2);
    }

    private void releaseHeldTillMain2(Player ai, Card c) {
        AiCardMemory.forgetCard(ai, c, AiCardMemory.MemorySet.HELD_MANA_SOURCES_FOR_MAIN2);
    }

    @Override
    public boolean willPayUnlessCost(Player payer, SpellAbility sa, Cost cost, boolean alreadyPaid, FCollectionView<Player> payers) {
        if (sa.isKeyword(Keyword.RIOT)) {
            return !SpecialAiLogic.preferHasteForRiot(sa, payer);
        }
        return super.willPayUnlessCost(payer, sa, cost, alreadyPaid, payers);
    }

    /** The counters go on the animated card itself: the target, or the remembered animated card (Rise and Shine, whose overload needs it, #12058). */
    private static boolean isAnimatedTargetDefined(final String defined) {
        return "Targeted".equals(defined) || "Remembered".equals(defined);
    }
}
