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
package forge.ai.ability;

import java.util.Map;

import forge.ai.*;
import forge.ai.simulation.AiCardLists;
import forge.ai.simulation.AlurenPlan;
import forge.ai.simulation.DoomsdayPile;
import forge.ai.simulation.LifeDrawGuard;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.cost.*;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.*;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import forge.util.collect.FCollectionView;

public class DrawAi extends SpellAbilityAi {

    /**
     * Asmodeus the Archfiend: the draws exile the top cards face down instead, and returning them costs as much life.
     * Drawing is refused when the library would run low or the cards already exiled with it, plus these, would cost more
     * than the life the AI can spare. The AI keeps {@link LifeDrawGuard#LIFE_FLOOR} (eight) life in reserve on top of that:
     * the same floor Griselbrand's life payment uses, so that the AI is not left in burn or attack range once the cards come
     * back, and the library keeps three cards beyond the draw so that it is not decked by the draw.
     */
    public static boolean drawsIntoExile(final Player ai, final SpellAbility sa) {
        if (sa.usesTargeting() || !"You".equals(sa.getParamOrDefault("Defined", "You"))) {
            return false;
        }
        for (final Card c : ai.getCardsIn(ZoneType.Battlefield)) {
            for (final forge.game.replacement.ReplacementEffect re : c.getReplacementEffects()) {
                if (re.getMode() != forge.game.replacement.ReplacementType.Draw || !re.hasParam("ReplaceWith")) {
                    continue;
                }
                final String svar = c.getSVar(re.getParam("ReplaceWith"));
                if (!svar.contains("Destination$ Exile")) {
                    continue;
                }
                final int cards = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("NumCards", "1"), sa);
                final int exiled = forge.game.card.CardLists.filter(ai.getCardsIn(ZoneType.Exile),
                        forge.game.card.CardPredicates.isExiledWith(c)).size();
                if (ai.getCardsIn(ZoneType.Library).size() < cards + 3 || ai.getLife() < exiled + cards + LifeDrawGuard.LIFE_FLOOR) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final String PEACE_IN_OUR_TIME = "PeaceInOurTime";
    /** The peace counters on Peace in Our Time that win the game for its controller at their upkeep. */
    private static final int PEACE_WINNING_COUNTERS = 12;

    /**
     * Peace in Our Time: the player may draw at the beginning of combat; if they do they can't attack this turn and the
     * enchantment gets a peace counter. The card is taken unless
     * <ul>
     * <li>the attack it gives up is lethal (an attack that wins the game beats a card),</li>
     * <li>the counter it adds would let an opponent win at their next upkeep, or</li>
     * <li>the attack it gives up is worth more than a card.</li>
     * </ul>
     * Taking it is always right when the counter wins the game for the AI itself, unless the attack wins right now.
     */
    private static boolean refusesPeaceInOurTime(final Player ai, final SpellAbility sa) {
        return PEACE_IN_OUR_TIME.equals(sa.getParam("AILogic")) && !peaceInOurTimeDraw(ai, sa);
    }

    private static boolean peaceInOurTimeDraw(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        // judge the attack on the opponent the combat logic would pick, which also weighs monarch, initiative and life loss
        final Player defender = AiAttackController.choosePreferredDefenderPlayer(ai, true);
        final boolean thisTurn = ai.getGame().getPhaseHandler().isPlayerTurn(ai);
        if (AttackRestrictionDeal.attackIsLethal(ai, defender, thisTurn)) {
            return false;
        }
        final Player controller = host.getController();
        if (host.getCounters(CounterEnumType.PEACE) + 1 >= PEACE_WINNING_COUNTERS) {
            return controller.equals(ai) || !controller.isOpponentOf(ai);
        }
        return AttackRestrictionDeal.worthTakingForGlobalAttackRestriction(ai, defender, thisTurn);
    }

    /* (non-Javadoc)
     * @see forge.ai.SpellAbilityAi#checkApiLogic(forge.game.player.Player, forge.game.spellability.SpellAbility)
     */
    @Override
    protected AiAbilityDecision checkApiLogic(Player ai, SpellAbility sa) {
        if (refusesPeaceInOurTime(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        Card hostCard = sa.getHostCard();
        PhaseHandler ph = ai.getGame().getPhaseHandler();
        boolean aboutToBeMyTurn = ph.isPlayerNextTurn(ai) && ph.is(PhaseType.END_OF_TURN);

        if (!targetAI(ai, sa, false)) {
            return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
        }

        if (sa.usesTargeting()) {
            final Player player = sa.getTargets().getFirstTargetedPlayer();
            if (player != null && player.isOpponentOf(ai) && !killsOpponent(ai, player, sa)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (drawsIntoExile(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (ComputerUtil.playImmediately(ai, sa)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        // Don't tap creatures that may be able to block
        if (ComputerUtil.waitForBlocking(sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.WaitForCombat);
        }

        if (!canLoot(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (ComputerUtilCost.isSacrificeSelfCost(sa.getPayCosts())) {
            // Canopy lands and other cards that sacrifice themselves to draw cards

            if (hostCard.isLand()) {
                if (aboutToBeMyTurn && ai.getLandsInPlay().size() >= 5) {
                    return new AiAbilityDecision(80, AiPlayDecision.WillPlay);
                }
                return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
            }

            if (hostCard.isToken() && (hostCard.getType().hasSubtype("Clue") || hostCard.getType().hasSubtype("Blood"))) {
                if (ph.isPlayerTurn(ai)) {
                    if (ph.getPhase().isAfter(PhaseType.DRAW) && ai.getCardsIn(ZoneType.Hand).isEmpty()) {
                        return new AiAbilityDecision(90, AiPlayDecision.WillPlay);
                    }
                } else {
                    if (aboutToBeMyTurn) {
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                    // TODO: Other reasons to draw a card is searching for answers
                }

                return new AiAbilityDecision(0, AiPlayDecision.AnotherTime);
            }

            if (ph.isPlayerTurn(ai)) {
                if (ph.getPhase().isAfter(PhaseType.DRAW) && ai.getCardsIn(ZoneType.Hand).isEmpty()) {
                    return new AiAbilityDecision(60, AiPlayDecision.WillPlay);
                }
            } else {
                if (aboutToBeMyTurn) {
                    return new AiAbilityDecision(80, AiPlayDecision.WillPlay);
                }
            }

            return new AiAbilityDecision(0, AiPlayDecision.CostNotAcceptable);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /*
     * (non-Javadoc)
     * 
     * @see forge.ai.SpellAbilityAi#willPayCosts(forge.game.player.Player,
     * forge.game.spellability.SpellAbility, forge.game.cost.Cost,
     * forge.game.card.Card)
     */
    @Override
    protected boolean willPayCosts(Player payer, SpellAbility sa, Cost cost, Card source) {
        if (!ComputerUtilCost.checkCreatureSacrificeCost(payer, cost, source, sa)) {
            return false;
        }

        if (!ComputerUtilCost.checkLifeCost(payer, cost, source, 4, sa)) {
            return false;
        }

        // Griselbrand: life for cards, only while the life, the library and the hand can take them
        if (payer.isAI() && LifeDrawGuard.reckless(payer, sa, null)) {
            return false;
        }

        if (!ComputerUtilCost.checkDiscardCost(payer, cost, source, sa)) {
            AiCostDecision aiDecisions = new AiCostDecision(payer, sa, false);
            for (final CostPart part : cost.getCostParts()) {
                if (part instanceof CostDiscard) {
                    PaymentDecision decision = part.accept(aiDecisions);
                    if (null == decision)
                        return false;
                    for (Card discard : decision.cards) {
                        if (!ComputerUtil.isWorseThanDraw(payer, discard)) {
                            return false;
                        }
                    }
                }
            }
        }

        if (!ComputerUtilCost.checkRemoveCounterCost(cost, source, sa)) {
            return false;
        }

        return true;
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
        if (drawsThroughDoomsdayPile(ai, sa)) {
            return true; // the pile is drawn through in the main phase it was made in, with the cards in hand
        }
        // Sacrificing a creature in response to something dangerous is generally good in any phase
        boolean isSacCost = false;
        if (sa.getPayCosts() != null && sa.getPayCosts().hasSpecificCostType(CostSacrifice.class)) {
            isSacCost = true;
        }

        // Don't use draw abilities before main 2 if possible
        if (ph.getPhase().isBefore(PhaseType.MAIN2) && !sa.hasParam("ActivationPhases")
                && !ComputerUtil.castSpellInMain1(ai, sa) && !isSacCost) {
            return false;
        }

        return super.checkPhaseRestrictions(ai, sa, ph);
    }

    /*
     * (non-Javadoc)
     * 
     * @see
     * forge.ai.SpellAbilityAi#checkPhaseRestrictions(forge.game.player.Player,
     * forge.game.spellability.SpellAbility, forge.game.phase.PhaseHandler,
     * java.lang.String)
     */
    @Override
    protected boolean checkPhaseRestrictions(Player ai, SpellAbility sa, PhaseHandler ph, String logic) {
        if (drawsThroughDoomsdayPile(ai, sa)) {
            return true;
        }
        if (logic.equals(PEACE_IN_OUR_TIME)) {
            return true; // timed by the card: the choice comes at the beginning of combat and is decided in checkApiLogic
        }
        if (logic.equals("VeilOfSummer")) {
            return SpecialCardAi.VeilOfSummer.consider(ai, sa); // this is more of a counterspell than a true draw card, so it's timed by the card-specific logic
        } else if (logic.startsWith("LifeLessThan.")) {
            // LifeLessThan logic presupposes activation as soon as possible in an
            // attempt to save the AI from dying
            return true;
        } else if (logic.equals("RespondToOwnActivation")) {
            return !ai.getGame().getStack().isEmpty() && ai.getGame().getStack().peekAbility().getHostCard().equals(sa.getHostCard());
        } else if ((!ph.isPlayerNextTurn(ai) || ph.getPhase().isBefore(PhaseType.END_OF_TURN))
                && !sa.hasParam("PlayerTurn") && !isSorcerySpeed(sa, ai)
                && ai.getCardsIn(ZoneType.Hand).size() > 1 && !ComputerUtil.activateForCost(sa, ai)
                && !"YawgmothsBargain".equals(logic)) {
            return false;
        }
        return super.checkPhaseRestrictions(ai, sa, ph, logic);
    }

    /**
     * Whether this draw, aimed at an opponent, ends the game for them: it takes their whole library (they lose at their
     * next draw, targetAI aims it there) or comes with a life loss of the same size that kills them. Every other draw
     * at an opponent is a gift and is not made.
     */
    private static boolean killsOpponent(final Player ai, final Player opp, final SpellAbility sa) {
        try {
            final SpellAbility root = sa.getRootAbility();
            int n;
            if (sa.costHasManaX() && root.getXManaCostPaid() != null) {
                n = root.getXManaCostPaid();
            } else {
                n = AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParamOrDefault("NumCards", "1"), sa);
            }
            if (n <= 0) {
                return false;
            }
            if (n >= opp.getCardsIn(ZoneType.Library).size() && opp.canDraw() && !opp.cantLoseCheck(GameLossReason.Milled)
                    && !opp.isCardInPlay("Laboratory Maniac")) {
                return true;
            }
            final SpellAbility loseLife = sa.findSubAbilityByType(ApiType.LoseLife);
            return loseLife != null && "Targeted".equals(loseLife.getParam("Defined")) && opp.canLoseLife()
                    && n >= opp.getLife();
        } catch (final RuntimeException e) {
            return false;
        }
    }

    /** The draw of an ability that takes cards out of a library that is already a Doomsday pile (see DoomsdayPile). */
    private static boolean drawsThroughDoomsdayPile(final Player ai, final SpellAbility sa) {
        try {
            if (sa.usesTargeting() && !sa.canTarget(ai)) {
                return false;
            }
            final int numCards = sa.hasParam("NumCards")
                    ? AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("NumCards"), sa) : 1;
            return DoomsdayPile.drawsThroughPile(ai, numCards);
        } catch (final RuntimeException e) {
            return false;
        }
    }

    @Override
    public AiAbilityDecision chkDrawback(Player ai, SpellAbility sa) {
        if (targetAI(ai, sa, sa.isTrigger() && !sa.isOptionalTrigger())) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
    }

    /**
     * Check if looter (draw + discard) effects are worthwhile
     */
    private boolean canLoot(Player ai, SpellAbility sa) {
        final SpellAbility sub = sa.findSubAbilityByType(ApiType.Discard);
        if (sub != null) {
            final Card source = sa.getHostCard();
            final String sourceName = ComputerUtilAbility.getAbilitySourceName(sa);

            int numHand = ai.getCardsIn(ZoneType.Hand).size();
            if ("Jace, Vryn's Prodigy".equals(sourceName) && ai.getCardsIn(ZoneType.Graveyard).size() > 3) {
                return !ai.isCardInPlay("Jace, Telepath Unbound");
            }
            if (source.isSpell() && ai.getCardsIn(ZoneType.Hand).contains(source)) {
                numHand--; // remember to count looter card if it is a spell in hand
            }
            int numDraw = 1;

            if (sa.hasParam("NumCards")) {
                String numDrawStr = sa.getParam("NumCards");
                if (numDrawStr.equals("X") && sa.getSVar(numDrawStr).equals("Count$Converge")) {
                    numDraw = ComputerUtilMana.getConvergeCount(sa, ai);
                } else {
                    numDraw = AbilityUtils.calculateAmount(source, numDrawStr, sa);
                }
            }
            int numDiscard = 1;
            if (sub.hasParam("NumCards")) {
                numDiscard = AbilityUtils.calculateAmount(source, sub.getParam("NumCards"), sub);
            }
            if (numHand == 0 && numDraw == numDiscard) {
                return false; // no looting since everything is dumped
            }
            if (numHand + numDraw < numDiscard) {
                return false; // net loss of cards
            }
        }
        return true;
    }

    private boolean targetAI(final Player ai, final SpellAbility sa, final boolean mandatory) {
        final Card source = sa.getHostCard();
        final Game game = ai.getGame();
        final String logic = sa.getParamOrDefault("AILogic", "");
        final boolean considerPrimary = logic.equals("ConsiderPrimary");
        final boolean drawback = sa.getParent() != null && !considerPrimary;
        boolean assumeSafeX = false; // if true, the AI will assume that the X value has been set to a value that is safe to draw

        int computerHandSize = ai.getCardsIn(ZoneType.Hand).size();
        final int computerLibrarySize = ai.getCardsIn(ZoneType.Library).size();
        final int computerMaxHandSize = ai.getMaxHandSize();

        final SpellAbility root = sa.getRootAbility();

        final SpellAbility gainLife = sa.findSubAbilityByType(ApiType.GainLife);
        final SpellAbility loseLife = sa.findSubAbilityByType(ApiType.LoseLife);
        final SpellAbility getPoison = sa.findSubAbilityByType(ApiType.Poison);

        //if a spell is used don't count the card
        if (sa.isSpell() && source.isInZone(ZoneType.Hand)) {
            computerHandSize -= 1;
        }

        int numCards = 1;
        if (sa.hasParam("NumCards")) {
            numCards = AbilityUtils.calculateAmount(source, sa.getParam("NumCards"), sa);
        }

        if (sa.costHasManaX() && sa.getRootAbility().getXManaCostPaid() == null && source != null
                && AiCardLists.has(AiCardLists.Role.DREDGE_REFILL, source)) {
            // Breakthrough for the dredge line: X=0 draws four and throws the hand away, which is the point.
            sa.getRootAbility().setXManaCostPaid(0);
        }

        boolean xPaid = false;
        final String num = sa.getParam("NumCards");
        if (num != null && num.equals("X")) {
            if (sa.getSVar(num).equals("Count$xPaid")) {
                // Set PayX here to maximum value.
                if (drawback && root.getXManaCostPaid() != null) {
                    numCards = root.getXManaCostPaid();
                } else {
                    numCards = ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
                    // try not to overdraw
                    int safeDraw = Math.abs(Math.min(computerMaxHandSize - computerHandSize, computerLibrarySize - 3));
                    if (source.isInstant() || source.isSorcery()) { safeDraw++; } // card will be spent
                    numCards = Math.min(numCards, safeDraw);

                    // assuming CostPayLife is the one with X
                    if (sa.getPayCosts().hasSpecificCostType(CostPayLife.class)) {
                        // [Necrologia, Pay X Life : Draw X Cards]
                        // Don't draw more than what's "safe" and don't risk a near death experience
                        boolean aggroAI = AiProfileUtil.getBoolProperty(ai, AiProps.PLAY_AGGRO);
                        while (ComputerUtil.aiLifeInDanger(ai, aggroAI, numCards) && numCards > 0) {
                            numCards--;
                        }
                    }

                    root.setXManaCostPaid(numCards);
                    assumeSafeX = true;
                }
                xPaid = true;
            } else if (sa.getSVar(num).equals("Count$Converge")) {
                numCards = ComputerUtilMana.getConvergeCount(sa, ai);
            }
        }

        // Logic for cards that require special handling
        if ("YawgmothsBargain".equals(logic)) {
            return SpecialCardAi.YawgmothsBargain.consider(ai, sa);
        }

        // Generic logic for all cards that do not need any special handling

        // TODO: if xPaid and one of the below reasons would fail, instead of
        // bailing reduce toPay amount to acceptable level
        if (sa.usesTargeting()) {
            sa.resetTargets();

            // if it wouldn't draw anything and its not mandatory, skip it
            if (numCards == 0 && !mandatory && !drawback) {
                return false;
            }

            PlayerCollection players = game.getPlayers().filter(PlayerPredicates.isTargetableBy(sa));

            if (players.isEmpty()) {
                return false;
            }

            PlayerCollection opps = players.filter(PlayerPredicates.isOpponentOf(ai));

            for (Player oppA : opps) {
                if (sa.isCurse() && ai.canDraw() && oppA.canLoseLife()) { // Risk Factor
                    if (numCards >= computerLibrarySize - 3) {
                        if (ai.isCardInPlay("Laboratory Maniac")) {
                            sa.getTargets().add(oppA);
                            return true;
                        }
                    } else if (computerHandSize + numCards <= computerMaxHandSize) {
                        sa.getTargets().add(oppA);
                        return true;
                    }
                }

                // try to kill opponent
                if (oppA.cantLoseCheck(GameLossReason.Milled) || !oppA.canDraw()) {
                    continue;
                }

                // try to mill opponent
                if (numCards >= oppA.getCardsIn(ZoneType.Library).size()) {
                    // but only it he doesn't have Laboratory Maniac
                    // also disable it for other checks later too
                    if (oppA.isCardInPlay("Laboratory Maniac")) {
                        continue;
                    }

                    sa.getTargets().add(oppA);
                    return true;
                }

                // try to make opponent pay to death
                if (loseLife != null && oppA.canLoseLife()) {
                    // loseLife for Target
                    if (loseLife.hasParam("Defined") && "Targeted".equals(loseLife.getParam("Defined"))) {
                        // currently all Draw / Lose cards use the same value
                        // for drawing and losing life
                        if (numCards >= oppA.getLife()) {
                            if (xPaid) {
                                root.setXManaCostPaid(oppA.getLife());
                            }
                            sa.getTargets().add(oppA);
                            return true;
                        }
                    }
                }

                // that opponent can gain life and also lose life and that life gain is negative
                if (gainLife != null && oppA.canGainLife() && oppA.canLoseLife() && ComputerUtil.lifegainNegative(oppA, source)) {
                    if (gainLife.hasParam("Defined") && "Targeted".equals(gainLife.getParam("Defined"))) {
                        if (numCards >= oppA.getLife()) {
                            if (xPaid) {
                                root.setXManaCostPaid(oppA.getLife());
                            }
                            sa.getTargets().add(oppA);
                            return true;
                        }
                    }
                }

                // try to make opponent lose to poison
                // currently only Caress of Phyrexia
                if (getPoison != null && oppA.canReceiveCounters(CounterEnumType.POISON)) {
                    if (oppA.getPoisonCounters() + numCards > 9) {
                        sa.getTargets().add(oppA);
                        return true;
                    }
                }
                // we're trying to save ourselves from death
                // (e.g. Bargain), so target the opp anyway
                if (logic.startsWith("LifeLessThan.")) {
                    int threshold = Integer.parseInt(logic.substring(logic.indexOf(".") + 1));
                    sa.getTargets().add(oppA);
                    return ai.getLife() < threshold;
                }
            }
            
            boolean aiTarget = sa.canTarget(ai) && (mandatory || ai.canDraw());
            // checks what the ai prevent from casting it on itself
            // if spell is not mandatory
            if (aiTarget && !ai.cantLose()) {
                if (numCards >= computerLibrarySize - 3 && !DoomsdayPile.drawsThroughPile(ai, numCards)) {
                    if (xPaid) {
                        numCards = computerLibrarySize - 1;
                        if (numCards <= 0 && !mandatory) {
                            // not drawing anything, so don't do it
                            return false;
                        }
                    } else if (!ai.isCardInPlay("Laboratory Maniac")) {
                        aiTarget = false;
                    }
                }

                if (loseLife != null && ai.canLoseLife()) {
                    if (numCards >= ai.getLife() + 5) {
                        if (xPaid) {
                            numCards = Math.min(numCards, ai.getLife() - 5);
                            if (numCards <= 0) {
                                aiTarget = false;
                            }
                        } else {
                            aiTarget = false;
                        }
                    }
                }

                if (getPoison != null && ai.canReceiveCounters(CounterEnumType.POISON)) {
                    if (numCards + ai.getPoisonCounters() >= 8) {
                        aiTarget = false;
                    }
                }

                if (xPaid) {
                    root.setXManaCostPaid(numCards);
                }
            }

            if (aiTarget) {
                if (!ai.isCardInPlay("Laboratory Maniac") && computerHandSize + numCards > computerMaxHandSize && game.getPhaseHandler().isPlayerTurn(ai)) {
                    if (xPaid) {
                        numCards = computerMaxHandSize - computerHandSize;
                        if (source.isInZone(ZoneType.Hand)) {
                            numCards++; // the card will be spent
                        }
                        root.setXManaCostPaid(numCards);
                    } else {
                        // Don't draw too many cards and then risk discarding cards at EOT
                        if (!drawback && !mandatory) {
                            return false;
                        }
                    }
                }

                sa.getTargets().add(ai);
                return true;
            }

            // try to benefit ally
            for (Player ally : ai.getAllies()) {
                // try to select ally to help
                if (!sa.canTarget(ally) || !ally.canDraw()) {
                    continue;
                }

                // use xPaid abilities only for itself
                if (xPaid) {
                    continue;
                }

                // ally would draw more than it can
                if (numCards >= ally.getCardsIn(ZoneType.Library).size()) {
                    if (!ally.isCardInPlay("Laboratory Maniac")) {
                        continue;
                    }
                }

                // ally would lose because of life lost
                if (loseLife != null && ally.canLoseLife()) {
                    if (numCards < ai.getLife() - 5) {
                        continue;
                    }
                }

                // ally would lose because of poison
                if (getPoison != null && ally.canReceiveCounters(CounterEnumType.POISON) && ally.getPoisonCounters() + numCards > 9) {
                        continue;
                }

                sa.getTargets().add(ally);
                return true;
            }

            // no nice targets, don't do it
            if (!mandatory) {
                return false;
            }

            // still try to target opponent first
            Player oppMin = opps.min(PlayerPredicates.compareByLife());
            if (oppMin != null) {
                sa.getTargets().add(oppMin);
                return true;
            }

            // final solution for a possible target
            Player result = players.min(PlayerPredicates.compareByLife());
            if (result != null) {
                sa.getTargets().add(result);
                return true;
            }
        } else if (!mandatory) {
            // ability is not targeted

            // TODO: consider if human is the defined player

            if ((numCards == 0 || !ai.canDraw()) && !drawback) {
                return false;
            }

            if (numCards >= computerLibrarySize - 3 && !DoomsdayPile.drawsThroughPile(ai, numCards)) {
                if (ai.isCardInPlay("Laboratory Maniac") && !ai.cantWin()) {
                    return true;
                }
                // Don't deck yourself
                return false;
            }

            if (computerHandSize + numCards > computerMaxHandSize
                    && !AlurenPlan.digging(ai)) {
                // Don't draw too many cards and then risk discarding cards at EOT
                 if (game.getPhaseHandler().isPlayerTurn(ai)
                        && !sa.isTrigger()
                        && !assumeSafeX
                        && !drawback) {
                     return false;
                 }

                if (computerHandSize > computerMaxHandSize) {
                    // Don't make my hand size get too big if already at max
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        // a trigger does not go through checkApiLogic: the choice to draw is decided here
        if (refusesPeaceInOurTime(ai, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        if (targetAI(ai, sa, mandatory)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityAi#confirmAction(forge.game.player.Player, forge.card.spellability.SpellAbility, forge.game.player.PlayerActionConfirmMode, java.lang.String)
     */
    @Override
    public boolean confirmAction(Player player, SpellAbility sa, PlayerActionConfirmMode mode, String message, Map<String, Object> params) {
        if ("AttackTaxDraw".equals(sa.getParam("AILogic"))
                && !forge.ai.AttackRestrictionDeal.worthTaking(player, sa.getHostCard().getController())) {
            return false; // The Second Doctor: the card is not worth an attack it wants to make
        }
        int numCards = sa.hasParam("NumCards") ? AbilityUtils.calculateAmount(sa.getHostCard(), sa.getParam("NumCards"), sa) : 1;
        // AI shouldn't mill itself
        if (numCards < player.getZone(ZoneType.Library).size())
            return true;
        // except it has Laboratory Maniac
        return player.isCardInPlay("Laboratory Maniac");
    }

    @Override
    public boolean willPayUnlessCost(Player payer, SpellAbility sa, Cost cost, boolean alreadyPaid, FCollectionView<Player> payers) {
        final Card host = sa.getHostCard();
        final String aiLogic = sa.getParam("UnlessAI");

        if ("LowPriority".equals(aiLogic) && MyRandom.getRandom().nextInt(100) < 67) {
            return false;
        }

        // Risk Factor Effects
        for (Player p : AbilityUtils.getDefinedPlayers(host, sa.getParam("Defined"), sa)) {
            if (p.isOpponentOf(payer)) {
                if (!p.canDraw()) {
                    return false;
                }
                if (cost.hasSpecificCostType(CostDamage.class)) {
                    if (!payer.canLoseLife()) {
                        continue;
                    }
                    final CostDamage pay = cost.getCostPartByType(CostDamage.class);
                    int realDamage = ComputerUtilCombat.predictDamageTo(payer, pay.getAbilityAmount(sa), host, false);
                    if (payer.getLife() < realDamage * 2) {
                        return false;
                    }
                }
            }
        }
        // TODO add logic for Discard + Draw Effects

        return super.willPayUnlessCost(payer, sa, cost, alreadyPaid, payers);
    }
}
