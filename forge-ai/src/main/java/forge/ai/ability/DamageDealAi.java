package forge.ai.ability;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.ai.*;
import forge.card.MagicColor;
import forge.card.mana.ManaCost;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.card.*;
import forge.game.cost.Cost;
import forge.game.cost.CostPartMana;
import forge.game.cost.CostPutCounter;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerPredicates;
import forge.game.spellability.AbilitySub;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.TargetChoices;
import forge.game.spellability.TargetRestrictions;
import forge.game.staticability.StaticAbilityMustTarget;
import forge.game.zone.ZoneType;
import forge.util.MyRandom;
import forge.util.collect.FCollectionView;

import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.Pair;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import forge.util.IterableUtil;

public class DamageDealAi extends DamageAiBase {
    public static final String[] OPTIONAL_PARAMS = {
        "AIExpectAmount", "AITgts", "AITgtsStrict",
    };

    @Override
    public AiAbilityDecision chkDrawback(Player ai, SpellAbility sa) {
        final SpellAbility root = sa.getRootAbility();
        final String damage = sa.getParam("NumDmg");
        Card source = sa.getHostCard();
        int dmg = calculateDamageAmount(sa, source, damage);
        final String logic = sa.getParam("AILogic");

        if ("MadSarkhanDigDmg".equals(logic)) {
            return SpecialCardAi.SarkhanTheMad.considerDig(ai, sa);
        }

        if (damage.equals("X")) {
            if (sa.getSVar(damage).equals("Count$ChosenNumber")) {
                int energy = ai.getCounters(CounterEnumType.ENERGY);
                for (SpellAbility s : source.getSpellAbilities()) {
                    if ("PayEnergy".equals(s.getParam("AILogic"))) {
                        energy += AbilityUtils.calculateAmount(source, s.getParam("CounterNum"), sa);
                        break;
                    }
                }
                for (; energy > 0; energy--) {
                    if (damageTargetAI(ai, sa, energy, false)) {
                        dmg = ComputerUtilCombat.getEnoughDamageToKill(sa.getTargetCard(), energy, source, false, false);
                        if (dmg > energy || dmg < 1) {
                            continue; // in case the calculation gets messed up somewhere
                        }
                        root.setSVar("EnergyToPay", "Number$" + dmg);
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            if (sa.getSVar(damage).equals("Count$xPaid")) {
                // Life Drain
                if ("XLifeDrain".equals(logic)) {
                    if (doXLifeDrainLogic(ai, sa)) {
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }

                dmg = ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
            } else if (sa.getSVar(damage).equals("Count$CardsInYourHand") && source.isInZone(ZoneType.Hand)) {
                dmg--; // the card will be spent casting the spell, so actual damage is 1 less
            }
        }
        if (damageTargetAI(ai, sa, dmg, true)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
    }

    @Override
    protected AiAbilityDecision canPlay(Player ai, SpellAbility sa) {
        final Cost abCost = sa.getPayCosts();
        final Card source = sa.getHostCard();
        final String sourceName = ComputerUtilAbility.getAbilitySourceName(sa);

        final String damage = sa.getParam("NumDmg");
        int dmg = calculateDamageAmount(sa, source, damage);

        // Crater's Claws deals X plus 2 with ferocious; the 2 is not paid for, so it is kept apart from X and added to dmg below
        final int ferociousBonus = sourceName.equals("Crater's Claws") && ai.hasFerocious() ? 2 : 0;

        // Crater's Claws deals Y, which is already X plus 2 with ferocious, so it is not 0 before X is chosen and needs asking for here
        if (damage.equals("X") || sourceName.equals("Crater's Claws")
                || (dmg == 0 && source.getSVar("X").equals("Count$xPaid"))) {
            if (sa.getSVar("X").equals("Count$xPaid") || sa.getSVar(damage).equals("Count$xPaid")) {
                dmg = ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());

                // Try not to waste spells like Blaze or Fireball on early targets, try to do more damage with them if possible
                int holdChance = AiProfileUtil.getIntProperty(ai, AiProps.HOLD_X_DAMAGE_SPELLS_FOR_MORE_DAMAGE_CHANCE);
                if (MyRandom.percentTrue(holdChance)) {
                    int threshold = AiProfileUtil.getIntProperty(ai, AiProps.HOLD_X_DAMAGE_SPELLS_THRESHOLD);
                    boolean inDanger = ComputerUtil.aiLifeInDanger(ai, false, 0);
                    final int totalDmg = dmg + ferociousBonus; // what the spell will deal, not only what X pays for
                    boolean isLethal = sa.usesTargeting() && sa.getTargetRestrictions().canTgtPlayer() && totalDmg >= ai.getWeakestOpponent().getLife() && !ai.getWeakestOpponent().cantLoseForZeroOrLessLife();
                    if (totalDmg < threshold && ai.getGame().getPhaseHandler().getTurn() / 2 < threshold && !inDanger && !isLethal) {
                        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                    }
                }
            } else if (sa.getSVar(damage).contains("InYourHand") && source.isInZone(ZoneType.Hand)) {
                dmg -= - 1; // the card will be spent casting the spell, so actual damage is 1 less
            } else if (sa.getSVar(damage).equals("TargetedPlayer$CardsInHand")) {
                // cards that deal damage by the number of cards in target player's hand, e.g. Sudden Impact
                if (sa.getTargetRestrictions().canTgtPlayer()) {
                    int maxDmg = 0;
                    Player maxDamaged = null;
                    for (Player p : ai.getOpponents()) {
                        if (p.canBeTargetedBy(sa)) {
                            if (p.getCardsIn(ZoneType.Hand).size() > maxDmg) {
                                maxDmg = p.getCardsIn(ZoneType.Hand).size();
                                maxDamaged = p;
                            }
                        }
                    }
                    if (maxDmg > 0 && maxDamaged != null) {
                        if (shouldTgtP(ai, sa, maxDmg, false)) {
                            sa.resetTargets();
                            sa.getTargets().add(maxDamaged);
                            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                        }
                    } else {
                        return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
                    }
                }
            }
        }

        dmg += ferociousBonus;

        String logic = sa.getParamOrDefault("AILogic", "");
        if ("DiscardLands".equals(logic)) {
            dmg = 2;
        } else if (logic.startsWith("ProcRaid.")) {
            if (ai.getGame().getPhaseHandler().isPlayerTurn(ai) && ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
                for (Card potentialAtkr : ai.getCreaturesInPlay()) {
                    if (ComputerUtilCard.doesCreatureAttackAI(ai, potentialAtkr)) {
                        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                    }
                }
            }
            if (!ai.getCreaturesAttackedThisTurn().isEmpty()) {
                dmg = Integer.parseInt(logic.substring(logic.indexOf(".") + 1));
            }
        } else if ("WildHunt".equals(logic)) {
            // This dummy ability will just deal 0 damage, but holds the logic for the AI for Master of Wild Hunt
            dmg = ai.getCardsIn(ZoneType.Battlefield).stream()
                    .filter(CardPredicates.restriction("Creature.Wolf+untapped+YouCtrl+Other", ai, source, sa))
                    .mapToInt(Card::getNetPower)
                    .sum();
        } else if ("Triskelion".equals(logic)) {
            final int n = source.getCounters(CounterEnumType.P1P1);
            if (n > 0) {
                if (ComputerUtil.playImmediately(ai, sa)) {
                    /*
                     * Mostly used to ping the player with remaining counters. The issue with
                     * stacked effects might appear here.
                     */
                     if (damageTargetAI(ai, sa, n, true)) {
                         return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                     }
                     return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
                } else {
                    /*
                     * Only ping when stack is clear to avoid hassle of evaluating stacked effects
                     * like protection/pumps or over-killing target.
                     */
                    if (ai.getGame().getStack().isEmpty() && damageTargetAI(ai, sa, n, false)) {
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                    return new AiAbilityDecision(0, AiPlayDecision.StackNotEmpty);
                }
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } else if ("NinThePainArtist".equals(logic)) {
            // Make sure not to mana lock ourselves + make the opponent draw cards into an immediate discard
            if (ai.getGame().getPhaseHandler().is(PhaseType.END_OF_TURN)) {
                boolean doTarget = damageTargetAI(ai, sa, dmg, true);
                if (doTarget) {
                    Card tgt = sa.getTargetCard();
                    if (tgt != null) {
                        if (ai.getGame().getPhaseHandler().isPlayerTurn(tgt.getController())) {
                            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                        }
                        return new AiAbilityDecision(0, AiPlayDecision.WaitForEndOfTurn);
                    }
                }
            }
            return new AiAbilityDecision(0, AiPlayDecision.WaitForEndOfTurn);
        }

        if (sourceName.equals("Sorin, Grim Nemesis")) {
            int loyalty = source.getCounters(CounterEnumType.LOYALTY);
            for (; loyalty > 0; loyalty--) {
                if (damageTargetAI(ai, sa, loyalty, false)) {
                    dmg = ComputerUtilCombat.getEnoughDamageToKill(sa.getTargetCard(), loyalty, source, false, false);
                    if (dmg > loyalty || dmg < 1) {
                        continue;   // in case the calculation gets messed up somewhere
                    }
                    sa.setXManaCostPaid(dmg);
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        if (dmg <= 0) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // temporarily disabled until better AI
        if (!ComputerUtilCost.checkLifeCost(ai, abCost, source, 4, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }

        if (!ComputerUtilCost.checkSacrificeCost(ai, abCost, source, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }

        if (!ComputerUtilCost.checkRemoveCounterCost(abCost, source, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }

        // this class does not go through SpellAbilityAi#willPayCosts: Soul Spike must not exile castable cards (#13106)
        if (!ComputerUtilCost.checkExileFromHandCost(ai, abCost, source, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }

        if ("DiscardLands".equals(sa.getParam("AILogic")) && !ComputerUtilCost.checkDiscardCost(ai, abCost, source, sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.CantAfford);
        }

        if (ComputerUtil.preventRunAwayActivations(sa)) {
            return new AiAbilityDecision(0, AiPlayDecision.StopRunawayActivations);
        }

        // Try to chain damage/debuff effects
        Pair<SpellAbility, Integer> chainDmg = getDamagingSAToChain(ai, sa, damage);

        // test what happens if we chain this to another damaging spell
        if (chainDmg != null) {
            if (!damageTargetAI(ai, sa, dmg + chainDmg.getValue(), false)) {
                // won't play it even in chain
                return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
            }
            if (!chainDmg.getKey().canTarget(sa.getTargets().get(0))) {
                // we might be trying to chain a pump spell to a damage spell targeting a player, that won't work
                // so run an additional check to ensure that we want to cast the current spell separately
                sa.resetTargets();
                if (!damageTargetAI(ai, sa, dmg, false)) {
                    // could try to find another chain candidate
                    return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
                }
            } else {
                // we are about to decide to play this damage spell; if there's something chained to it, reserve mana for
                // the second spell so we don't misplay
                AiController aic = ((PlayerControllerAi)ai.getController()).getAi();
                aic.reserveManaSourcesForNextSpell(chainDmg.getKey(), sa);
            }
        } else if (!damageTargetAI(ai, sa, dmg, false)) {
            // simple targeting when there is no spell chaining plan
            return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
        }

        if ((damage.equals("X") && sa.getSVar(damage).equals("Count$xPaid")) ||
                sourceName.equals("Crater's Claws")) {
            // If I can kill my target by paying less mana, do it
            // minimalX adds the ferocious bonus itself, so it is given the most X that can be paid, not the damage that makes
            final Integer lethalX = sa.usesTargeting() ? minimalX(sa, dmg - ferociousBonus, source, sa.hasParam("NoPrevention")) : null;
            if (lethalX != null) {
                sa.setXManaCostPaid(lethalX);
            } else if (sa.usesTargeting() && !sa.getTargets().isTargetingAnyPlayer() && !sa.isDividedAsYouChoose()) {
                int actualPay = dmg;
                final boolean noPrevention = sa.hasParam("NoPrevention");
                for (final Card c : sa.getTargets().getTargetCards()) {
                    final int adjDamage = ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention);
                    if (adjDamage < actualPay) {
                        actualPay = adjDamage;
                    }
                }
                if (ferociousBonus > 0) {
                    actualPay = Math.max(0, actualPay - ferociousBonus);
                }
                sa.setXManaCostPaid(actualPay);
            }
        }

        if ("DiscardCMCX".equals(sa.getParam("AILogic"))) {
            final int cmc = sa.getXManaCostPaid();
             if (!ai.getZone(ZoneType.Hand).contains(CardPredicates.hasCMC(cmc))) {
                 return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
             }
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * <p>
     * dealDamageChooseTgtC.
     * </p>
     *
     * @param d
     *            a int.
     * @param noPrevention
     *            a boolean.
     * @param pl
     *            a {@link forge.game.player.Player} object.
     * @param mandatory
     *            a boolean.
     * @return a {@link forge.game.card.Card} object.
     */
    private Card dealDamageChooseTgtC(final Player ai, final SpellAbility sa, final int d, final boolean noPrevention,
            final Player pl, final boolean mandatory) {
        // wait until stack is empty (prevents duplicate kills)
        if (!sa.isTrigger() && !ai.getGame().getStack().isEmpty()) {
            //TODO: The original code is a blunt instrument that also blocks all use of removal as interrupts.
            //      Destroy, ChangeZone, DealDamage and Fight targeting skip creatures the stack already kills
            //      (ComputerUtil.filterCreaturesThatWillDieThisTurn), but other removal APIs don't yet (e.g. curse
            //      pumps, -1/-1 counters, gain control). Also missing: determine if something above the earlier removal
            //      on the stack invalidates it (shroud effect, pump against damage) so a new removal can/should be applied.
            //return null;
        }
        final TargetRestrictions tgt = sa.getTargetRestrictions();
        final Player activator = sa.getActivatingPlayer();
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        List<Card> hPlay = getTargetableCards(ai, sa, pl, tgt, activator, source, game);

        // Filter MustTarget requirements
        StaticAbilityMustTarget.filterMustTargetCards(ai, hPlay, sa);
        hPlay = CardLists.filter(hPlay, c -> canActuallyDamage(c, d, source, noPrevention));

        CardCollection killables = CardLists.filter(hPlay, c -> c.getSVar("Targeting").equals("Dies")
                || (ComputerUtilCombat.getEnoughDamageToKill(c, d, source, false, noPrevention) <= d)
                    && !ComputerUtil.canRegenerate(ai, c)
                    && !c.hasSVar("SacMe")
                    && !ComputerUtilCard.hasActiveUndyingOrPersist(c));

        // Filter AI-specific targets if provided
        killables = ComputerUtil.filterAITgts(sa, ai, killables, true);
        if (!mandatory) {
            killables = ComputerUtilCard.withoutHarmlessCreatures(ai, killables);
        }

        // Try not to target anything which will already be dead by the time the spell resolves
        killables = ComputerUtil.filterCreaturesThatWillDieThisTurn(ai, killables);

        Card targetCard = null;
        if (pl.isOpponentOf(ai) && activator.equals(ai) && !killables.isEmpty()) {
            return ComputerUtilCard.getBestRemovalTargetAI(ai, killables);
        }

        if (!mandatory) {
            // Nothing that the damage kills (protected creatures were left out above): the spell is held. A creature that
            // merely survives it is no target, not even the only one left unprotected (a Lightning Bolt at the 0/4 Crystal
            // Barricade while it keeps everything else safe, #3994). A mandatory trigger still has to pick one below.
            return null;
        }

        // Retry against the full legal target set. Prefer a target that can take damage, but a mandatory trigger
        // still has to choose a legal target when prevention makes every option deal zero.
        hPlay = getTargetableCards(pl, sa, pl, tgt, activator, source, game);
        StaticAbilityMustTarget.filterMustTargetCards(ai, hPlay, sa);
        final List<Card> legalTargets = Lists.newArrayList(hPlay);
        final List<Card> damageableTargets = CardLists.filter(hPlay, c -> canActuallyDamage(c, d, source, noPrevention));
        if (!damageableTargets.isEmpty()) {
            hPlay = damageableTargets;
        } else {
            hPlay = legalTargets;
        }
        List<Card> controlledByOpps = CardLists.filterControlledBy(hPlay, ai.getOpponents());

        if (!hPlay.isEmpty()) {
            if (pl.isOpponentOf(ai) && activator.equals(ai)) {
                targetCard = ComputerUtilCard.getBestRemovalTargetAI(ai, controlledByOpps);
            }
            if (targetCard == null) {
                targetCard = ComputerUtilCard.getWorstCreatureAI(hPlay);
            }

            return targetCard;
        }

        return null;
    }

    /**
     * <p>
     * dealDamageChooseTgtPW.
     * </p>
     *
     * @param d
     *            a int.
     * @param noPrevention
     *            a boolean.
     * @param pl
     *            a {@link forge.game.player.Player} object.
     * @param mandatory
     *            a boolean.
     * @return a {@link forge.game.card.Card} object.
     */
    private Card dealDamageChooseTgtPW(final Player ai, final SpellAbility sa, final int d, final boolean noPrevention,
                                       final Player pl, final boolean mandatory) {
        final TargetRestrictions tgt = sa.getTargetRestrictions();
        final Player activator = sa.getActivatingPlayer();
        final Card source = sa.getHostCard();
        final Game game = source.getGame();
        List<Card> hPlay = CardLists.filter(getTargetableCards(ai, sa, pl, tgt, activator, source, game), CardPredicates.PLANESWALKERS);

        CardCollection killables = CardLists.filter(hPlay, c -> c.getSVar("Targeting").equals("Dies")
                || (ComputerUtilCombat.getEnoughDamageToKill(c, d, source, false, noPrevention) <= d)
                && !ComputerUtil.canRegenerate(ai, c)
                && !c.hasSVar("SacMe"));

        // Filter AI-specific targets if provided
        killables = ComputerUtil.filterAITgts(sa, ai, killables, true);

        // We can kill a planeswalker, so go for it
        if (pl.isOpponentOf(ai) && activator.equals(ai) && !killables.isEmpty()) {
            return ComputerUtilCard.getBestPlaneswalkerAI(killables);
        }

        // We can hurt a planeswalker, so rank the one which is the best target
        if (!hPlay.isEmpty() && pl.isOpponentOf(ai) && activator.equals(ai)) {
            Card pw = ComputerUtilCard.getBestPlaneswalkerToDamage(hPlay);
            return pw == null && mandatory ? hPlay.get(0) : pw;
        }

        return null;
    }

    private List<Card> getTargetableCards(Player ai, SpellAbility sa, Player pl, TargetRestrictions tgt, Player activator, Card source, Game game) {
        List<Card> hPlay = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), tgt.getValidTgts(), activator, source, sa);

        if (activator.equals(ai)) {
            hPlay = CardLists.filterControlledBy(hPlay, pl);
        }

        final List<GameObject> objects = Lists.newArrayList(sa.getTargets());
        if (sa.hasParam("TargetUnique")) {
            objects.addAll(sa.getUniqueTargets());
        }
        for (final Object o : objects) {
            if (o instanceof Card) {
                hPlay.remove(o);
            }
        }
        hPlay = CardLists.getTargetableCards(hPlay, sa);
        return hPlay;
    }

    /**
     * <p>
     * damageTargetAI.
     * </p>
     *
     * @param saMe
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param dmg
     *            a int.
     * @return a boolean.
     */
    private boolean damageTargetAI(final Player ai, final SpellAbility saMe, final int dmg, final boolean immediately) {
        final TargetRestrictions tgt = saMe.getTargetRestrictions();

        if (tgt == null) {
            return damageChooseNontargeted(ai, saMe, dmg);
        }

        if (tgt.isRandomTarget()) {
            return false;
        }

        // The last suspend counter has already been removed when PlayEffect builds this spell.
        final Card host = saMe.getHostCard();
        final boolean castFromSuspend = saMe.isCastFromPlayEffect() && host != null
                && host.isInZone(ZoneType.Exile) && host.hasKeyword(Keyword.SUSPEND)
                && host.getCounters(CounterEnumType.TIME) == 0;
        return damageChoosingTargets(ai, saMe, tgt, dmg, saMe.isMandatory() || castFromSuspend,
                immediately || castFromSuspend);
    }

    /** Aim the simultaneous Valakut triggers at an opponent when the full batch is lethal. */
    private boolean chooseLethalValakutBatchTarget(final Player ai, final SpellAbility sa,
                                                   final TargetRestrictions restrictions, final int damage) {
        final Card source = sa.getHostCard();
        if (!sa.isTrigger() || source == null || !"Valakut, the Molten Pinnacle".equals(source.getName())
                || sa.getApi() != ApiType.DealDamage || restrictions == null || !restrictions.canTgtPlayer()) {
            return false;
        }
        final int triggers = Math.max(1,
                ((PlayerControllerAi) ai.getController()).getAi().getSimultaneousValakutDamageTriggers());
        for (final Player opponent : ai.getOpponents()) {
            if (!opponent.canLoseLife() || opponent.cantLoseForZeroOrLessLife() || !sa.canTarget(opponent)) {
                continue;
            }
            final int damagePerTrigger = ComputerUtilCombat.predictDamageTo(opponent, damage, source, false);
            if (damagePerTrigger > 0 && (long) damagePerTrigger * triggers >= opponent.getLife()) {
                sa.getTargets().add(opponent);
                return true;
            }
        }
        return false;
    }

    /**
     * The player to burn when the damage goes to the face. In multiplayer, the lowest life total alone is a poor
     * choice: it keeps punishing whoever is behind and spares a life-gain deck that is running away with the game.
     * Unless the damage brings the lowest opponent below 5 life (the same finishing range shouldTgtP looks at), aim at
     * the opponent the AI also sees as the biggest threat when it chooses whom to attack (board position and low life).
     * shouldTgtP judges going face on the lowest opponent, so the threat is only chosen when it can lose life, actually
     * takes damage from this source and does not profit from it; otherwise the lowest opponent stays the target.
     */
    public static Player chooseFaceTarget(final Player ai, final SpellAbility sa, final PlayerCollection targetableOpps,
            final Player weakest, final int dmg, final boolean noPrevention) {
        if (weakest == null || targetableOpps.size() < 2 || weakest.getLife() - dmg < 5) {
            return weakest;
        }
        final Player threat = AiAttackController.choosePreferredDefenderPlayer(ai);
        if (threat == null || threat.equals(weakest) || !targetableOpps.contains(threat) || !threat.canLoseLife()
                || !canActuallyDamage(threat, dmg, sa.getHostCard(), noPrevention)) {
            return weakest;
        }
        if ("OpponentGainLife".equals(sa.getParam("AILogic")) && ComputerUtil.lifegainPositive(threat, sa.getHostCard())) {
            return weakest;
        }
        return threat;
    }

    /**
     * <p>
     * damageChoosingTargets.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param tgt
     *            a {@link forge.game.spellability.TargetRestrictions} object.
     * @param dmg
     *            a int.
     * @param mandatory
     *            a boolean.
     * @return a boolean.
     */
    private boolean damageChoosingTargets(final Player ai, final SpellAbility sa, final TargetRestrictions tgt, int dmg,
            final boolean mandatory, boolean immediately) {
        final Card source = sa.getHostCard();
        final boolean noPrevention = sa.hasParam("NoPrevention");
        final Game game = source.getGame();
        final PhaseHandler phase = game.getPhaseHandler();
        final boolean divided = sa.isDividedAsYouChoose();
        final boolean oppTargetsChoice = sa.hasParam("TargetingPlayer");
        final String logic = sa.getParamOrDefault("AILogic", "");

        PlayerCollection targetableOpps = ai.getOpponents().filter(PlayerPredicates.isTargetableBy(sa));
        Player enemy = targetableOpps.min(PlayerPredicates.compareByLife());
        if (enemy == null) {
            enemy = ai.getWeakestOpponent();
        }
        final Player faceTarget = chooseFaceTarget(ai, sa, targetableOpps, enemy, dmg, noPrevention);

        if ("PowerDmg".equals(logic)) {
            // check if it is better to target the player instead, the original target is already set in PumpAi.pumpTgtAI()
            if (tgt.canTgtCreature() && tgt.canTgtPlayer() && shouldTgtP(ai, sa, dmg, noPrevention)
                    && sa.canTarget(faceTarget)) {
                sa.resetTargets();
                sa.getTargets().add(faceTarget);
            }
            return true;
        }

        // AssumeAtLeastOneTarget is used for cards with funky targeting implementation like Fight with Fire which would
        // otherwise confuse the AI by returning 0 unexpectedly during SA "AI can play" tests.
        if (sa.getMaxTargets() <= 0 && !logic.equals("AssumeAtLeastOneTarget")) {
            return false;
        }

        sa.resetTargets();
        TargetChoices tcs = sa.getTargets();

        if (chooseLethalValakutBatchTarget(ai, sa, tgt, dmg)) {
            return true;
        }

        // Do not use if would kill self
        if ("SelfDamage".equals(logic) && ai.getLife() <= Integer.parseInt(source.getSVar("SelfDamageAmount"))) {
            return false;
        }

        if ("Polukranos".equals(logic)) {
            int dmgTaken = 0;
            Card lastTgt = null;
            CardCollection humCreatures = CardLists.getTargetableCards(enemy.getCreaturesInPlay(), sa);
            ComputerUtilCard.sortByEvaluateCreature(humCreatures);
            // try to kill things without dying
            for (Card humanCreature : humCreatures) {
                if (FightAi.canKill(humanCreature, source, dmgTaken)) {
                    continue;
                }
                final int assignedDamage = ComputerUtilCombat.getEnoughDamageToKill(humanCreature, dmg, source, false, noPrevention);
                if (assignedDamage <= dmg
                        && humanCreature.getShieldCount() == 0 && !ComputerUtil.canRegenerate(humanCreature.getController(), humanCreature)) {
                    tcs.add(humanCreature);
                    sa.addDividedAllocation(humanCreature, assignedDamage);
                    lastTgt = humanCreature;
                    dmg -= assignedDamage;
                }
                // protection is already checked by target above
                dmgTaken += humanCreature.getNetPower();

                if (dmg == 0) {
                    return true;
                }
            }
            if (dmg > 0 && lastTgt != null) {
                final Integer already = sa.getDividedValue(lastTgt);
                sa.addDividedAllocation(lastTgt, (already == null ? 0 : already) + dmg); // a target without a share yet is 0, not a crash
                dmg = 0;
                return true;
            }
            // get safe target to dump damage
            for (Card humanCreature : humCreatures) {
                if (FightAi.canKill(humanCreature, source, 0)) {
                    continue;
                }
                tcs.add(humanCreature);
                sa.addDividedAllocation(humanCreature, dmg);
                dmg = 0;
                return true;
            }
        }

        immediately = immediately || ComputerUtil.playImmediately(ai, sa);

        final int fullDmg = dmg; // what one target would take: every target beyond the first costs {1} and splits the damage
        final boolean dividedEvenly = sa.hasParam("DivideEvenly");
        int totalTargetedSoFar = -1;
        while (sa.canAddMoreTarget()) {
            if (totalTargetedSoFar == tcs.size()) {
                // Avoid looping endlessly when choosing targets for cards with variable target number and type
                // like Jaya's Immolating Inferno
                break;
            }
            totalTargetedSoFar = tcs.size();
            if (dividedEvenly) {
                // what the next target would really take, whatever kind it is (a creature, a planeswalker, the player): one more
                // target costs {1} of X and the rest is split between one more. Always from the full amount, not from what the
                // last pass left, or every pass cuts it again
                dmg = Math.max(0, (fullDmg - tcs.size()) / (tcs.size() + 1));
            }
            if (oppTargetsChoice && sa.getActivatingPlayer().equals(ai) && !sa.isTrigger()) {
                // canPlayAI (sa activated by ai)
                Player targetingPlayer = AbilityUtils.getDefinedPlayers(source, sa.getParam("TargetingPlayer"), sa).get(0);
                sa.setTargetingPlayer(targetingPlayer);
                if (CardLists.getTargetableCards(ai.getGame().getCardsIn(sa.getTargetRestrictions().getZone()), sa).isEmpty()) {
                    return false;
                }
                return true;
            }

            if (tgt.canTgtPlaneswalker()) {
                // We can damage planeswalkers with this, consider targeting.
                Card c = dealDamageChooseTgtPW(ai, sa, dmg, noPrevention, enemy, false);
                // the chooser also offers a walker it can only hurt; an extra target of an evenly divided spell that does not die
                // to its share only takes {1} and damage away from the others
                if (c != null && dividedEvenly && !tcs.isEmpty()
                        && ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention) > dmg) {
                    c = null;
                }
                if (c != null && !shouldTgtP(ai, sa, dmg, noPrevention)) {
                    tcs.add(c);
                    if (divided) {
                        int assignedDamage = ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention);
                        assignedDamage = Math.min(dmg, assignedDamage);
                        sa.addDividedAllocation(c, assignedDamage);
                        dmg = dmg - assignedDamage;
                        if (dmg <= 0) {
                            break;
                        }
                    }
                    continue;
                }
            }

            if (tgt.canTgtCreature() && tgt.canTgtPlayer()) {
                if (shouldTgtP(ai, sa, dmg, noPrevention) && sa.canTarget(faceTarget) && !tcs.contains(faceTarget)) {
                    tcs.add(faceTarget);
                    if (divided) {
                        sa.addDividedAllocation(faceTarget, dmg);
                        break;
                    }
                    if (dividedEvenly && killsAlone(faceTarget, fullDmg, source, noPrevention)) {
                        break; // Fireball for exactly what it takes: a second target only costs {1} and halves the damage
                    }
                    continue;
                }

                // look for creature targets; currently also catches planeswalkers that can be killed immediately
                Card c = dealDamageChooseTgtC(ai, sa, dmg, noPrevention, enemy, false);
                if (c != null) {
                    //option to hold removal instead only applies for single targeted removal
                    if (sa.isSpell() && !divided && !immediately && sa.getMaxTargets() == 1) {
                        if (!ComputerUtilCard.useRemovalNow(sa, c, dmg, ZoneType.Graveyard)) {
                            return false;
                        }
                    }
                    tcs.add(c);
                    if (divided) {
                        final int assignedDamage = ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention);
                        if (assignedDamage <= dmg) {
                            sa.addDividedAllocation(c, assignedDamage);
                        }
                        dmg = dmg - assignedDamage;
                        if (dmg <= 0) {
                            break;
                        }
                    }
                    continue;
                }

                // When giving priority to targeting Creatures for mandatory
                // triggers feel free to add the Human after we run out of good targets

                // TODO: add check here if card is about to die from something
                // on the stack or from taking combat damage
            } else if (tgt.canTgtCreature() || tgt.canTgtPlaneswalker()) {
                final Card c = dealDamageChooseTgtC(ai, sa, dmg, noPrevention, enemy, mandatory);
                if (c != null) {
                    //option to hold removal instead only applies for single targeted removal
                    if (!immediately && sa.getMaxTargets() == 1 && !divided) {
                        if (!ComputerUtilCard.useRemovalNow(sa, c, dmg, ZoneType.Graveyard)) {
                            return false;
                        }
                    }
                    tcs.add(c);
                    if (divided) {
                        // if only other legal targets hurt own stuff just dump all dmg into this
                        final Card nextTarget = dealDamageChooseTgtC(ai, sa, dmg, noPrevention, enemy, mandatory);
                        boolean dump = false;
                        if (nextTarget != null && nextTarget.getController().equals(ai)) {
                            dump = true;
                        }
                        final int assignedDamage = dump ? dmg : ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention);
                        sa.addDividedAllocation(c, Math.min(assignedDamage, dmg));
                        dmg = dmg - assignedDamage;
                        if (dmg <= 0) {
                            break;
                        }
                    }
                    continue;
                }
            } else if ("OppAtTenLife".equals(logic)) {
                for (final Player p : ai.getOpponents()) {
                    if (sa.canTarget(p) && p.getLife() == 10) {
                        tcs.add(p);
                        return true;
                    }
                }
                return false;
            }
            // the player as one more target of an evenly divided spell is not a free ping: only when its share is lethal
            final boolean diluting = dividedEvenly && !tcs.isEmpty() && !killsAlone(faceTarget, dmg, source, noPrevention);
            if (sa.canTarget(faceTarget) && !tcs.contains(faceTarget) && sa.canAddMoreTarget() && !diluting) {
                boolean freePing = immediately || sa.getTargets().size() > 0;
                if (sa.isActivatedAbility()) {
                    if (phase.is(PhaseType.END_OF_TURN) && phase.isPlayerNextTurn(ai) && sa.getPayCosts().isReusuableResource()) {
                        freePing = true;
                    }
                    if (phase.is(PhaseType.MAIN2) && source.hasSVar("EndOfTurnLeavePlay")) {
                        freePing = true;
                    }
                    if ("PingAfterAttack".equals(logic) && phase.getPhase().isAfter(PhaseType.COMBAT_DECLARE_ATTACKERS) && phase.isPlayerTurn(ai)) {
                        freePing = true;
                    }
                }

                if ((freePing && !avoidTargetP(ai, sa))
                        || (((phase.is(PhaseType.END_OF_TURN) && phase.isPlayerNextTurn(ai))
                        || (isSorcerySpeed(sa, ai) && phase.is(PhaseType.MAIN2))
                        || ProwessTiming.worthBeforeCombat(ai, sa) // before combat, so the prowess trigger counts
                        || isFaceBurnWorthCasting(ai, sa) // an instant that can only hit the player (Skullcrack)
                        || ("BurnCreatures".equals(logic) && !enemy.getCreaturesInPlay().isEmpty()))
                        && ((sa.isPwAbility() && sa.getPayCosts().hasSpecificCostType(CostPutCounter.class))
                        || shouldTgtP(ai, sa, dmg, noPrevention)))) {
                    tcs.add(faceTarget);
                    if (divided) {
                        sa.addDividedAllocation(faceTarget, dmg);
                        break;
                    }
                }
            }
        }

        // fell through all the choices, no targets left?
        int minTgts = sa.getMinTargets();
        if (tcs.size() < minTgts || tcs.size() == 0) {
            if (mandatory) {
                // Sanity check: if there are any legal non-owned targets after the check (which may happen for complex cards like Rift Bolt),
                // choose a random opponent's target before forcing targeting of own stuff
                List<GameEntity> allTgtEntities = sa.getTargetRestrictions().getAllCandidates(sa);
                for (GameEntity ent : allTgtEntities) {
                    if ((ent instanceof Player && ((Player)ent).isOpponentOf(ai))
                            || (ent instanceof Card && ((Card)ent).getController().isOpponentOf(ai))) {
                        tcs.add(ent);
                    }
                    if (tcs.size() == minTgts) {
                        return true;
                    }
                }

                // If the trigger is mandatory, gotta choose my own stuff now
                return damageChooseRequiredTargets(ai, sa, tgt, dmg);
            }
            sa.resetTargets();
            return false;
        }

        // if opponent will gain life (ex. Fiery Justice), don't target only enemy player unless life gain is harmful or ignored
        if ("OpponentGainLife".equals(logic) && tcs.size() == 1 && tcs.contains(faceTarget) && ComputerUtil.lifegainPositive(faceTarget, source)) {
            sa.resetTargets();
            return false;
        }

        return true;
    }

    /**
     * <p>
     * damageChooseNontargeted.
     * </p>
     * @param ai
     *
     * @param saMe
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param dmg
     *            a int.
     * @return a boolean.
     */
    private boolean damageChooseNontargeted(Player ai, final SpellAbility saMe, final int dmg) {
        // TODO: Improve circumstances where the Defined Damage is unwanted
        final List<GameEntity> objects = AbilityUtils.getDefinedEntities(saMe.getHostCard(), saMe.getParam("Defined"), saMe);
        boolean urgent = false; // can it wait?
        boolean positive = false;

        for (final GameEntity o : objects) {
            if (o instanceof Card) {
                Card c = (Card) o;
                final int restDamage = ComputerUtilCombat.predictDamageTo(c, dmg, saMe.getHostCard(), false);
                if (!c.hasKeyword(Keyword.INDESTRUCTIBLE) && ComputerUtilCombat.getDamageToKill(c, false) <= restDamage) {
                    if (c.getController().equals(ai)) {
                        return false;
                    }
                    urgent = true;
                }
                if (c.getController().isOpponentOf(ai) ^ c.getName().equals("Stuffy Doll")) {
                    positive = true;
                }
            } else if (o instanceof Player) {
                final Player p = (Player) o;
                final int restDamage = ComputerUtilCombat.predictDamageTo(p, dmg, saMe.getHostCard(), false);
                if (restDamage > 0 && p.canLoseLife()) {
                    if (!p.isOpponentOf(ai) && restDamage + 3 >= p.getLife()) {
                        // from this spell will kill me
                        return false;
                    }
                    if (p.isOpponentOf(ai)) {
                        positive = true;
                        if (p.getLife() - 3 <= restDamage) {
                            urgent = true;
                        }
                    }
                }
            }
        }
        if ("Atarka's Command".equals(ComputerUtilAbility.getAbilitySourceName(saMe))) {
            // playReusable wrongly assumes that CharmEffect options are re-usable
            return positive;
        }
        if (!positive && !(saMe instanceof AbilitySub)) {
            return false;
        }
        if (!urgent && !playReusable(ai, saMe)) {
            // a spell that can only hurt the opponent has no other use, so it is not kept for later (Boltwave at 6+ life)
            return positive && (isFaceBurnWorthCasting(ai, saMe) || ProwessTiming.worthBeforeCombat(ai, saMe));
        }
        return true;
    }

    /**
     * <p>
     * damageChooseRequiredTargets.
     * </p>
     *
     * @param sa
     *            a {@link forge.game.spellability.SpellAbility} object.
     * @param tgt
     *            a {@link forge.game.spellability.TargetRestrictions} object.
     * @param dmg
     *            a int.
     * @return a boolean.
     */
    private boolean damageChooseRequiredTargets(final Player ai, final SpellAbility sa, final TargetRestrictions tgt, final int dmg) {
        // this is for Triggered targets that are mandatory
        final boolean noPrevention = sa.hasParam("NoPrevention");
        final boolean divided = sa.isDividedAsYouChoose();
        PlayerCollection opps = ai.getOpponents();

        while (sa.canAddMoreTarget()) {
            if (tgt.canTgtPlaneswalker()) {
                final Card c = dealDamageChooseTgtPW(ai, sa, dmg, noPrevention, ai, true);
                if (c != null) {
                    sa.getTargets().add(c);
                    if (divided) {
                        sa.addDividedAllocation(c, dmg);
                        break;
                    }
                    continue;
                }
            }

            // TODO: This currently also catches planeswalkers that can be killed (still necessary? Or can be removed?)
            if (tgt.canTgtCreature()) {
                final Card c = dealDamageChooseTgtC(ai, sa, dmg, noPrevention, ai, true);
                if (c != null) {
                    sa.getTargets().add(c);
                    if (divided) {
                        sa.addDividedAllocation(c, dmg);
                        break;
                    }
                    continue;
                }
            }

            if (!opps.isEmpty()) {
                Player opp = opps.getFirst();
                opps.remove(opp);
                if (sa.canTarget(opp)) {
                    if (sa.getTargets().add(opp)) {
                        if (divided) {
                            sa.addDividedAllocation(opp, dmg);
                            break;
                        }
                    }
                }
                continue;
            }

            // See if there's an indestructible target that can be used
            CardCollection indestructible = CardLists.filter(ai.getCardsIn(ZoneType.Battlefield),
                    (CardPredicates.CREATURES.or(CardPredicates.PLANESWALKERS))
                            .and(CardPredicates.hasKeyword(Keyword.INDESTRUCTIBLE))
                            .and(CardPredicates.isTargetableBy(sa))
            );

            if (!indestructible.isEmpty()) {
                Card c = ComputerUtilCard.getWorstPermanentAI(indestructible, false, false, false, false);
                sa.getTargets().add(c);
                if (divided) {
                    sa.addDividedAllocation(c, dmg);
                    break;
                }
                continue;
            }
            else if (tgt.canTgtPlaneswalker()) {
                // Second pass for planeswalkers: choose AI's worst planeswalker
                final Card c = ComputerUtilCard.getWorstPlaneswalkerToDamage(CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.PLANESWALKERS, CardPredicates.isTargetableBy(sa)));
                if (c != null) {
                    sa.getTargets().add(c);
                    if (divided) {
                        sa.addDividedAllocation(c, dmg);
                        break;
                    }
                    continue;
                }
            }

            if (sa.canTarget(ai)) {
                if (sa.getTargets().add(ai)) {
                    if (divided) {
                        sa.addDividedAllocation(ai, dmg);
                        break;
                    }
                    continue;
                }
            }

            // if we get here then there isn't enough targets, this is the only
            // time we can return false
            return false;
        }
        return true;
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        final Card source = sa.getHostCard();
        final String damage = sa.getParam("NumDmg");

        int dmg;
        if (damage.equals("X") && sa.getSVar(damage).equals("Count$xPaid") && sa.getPayCosts().hasXInAnyCostPart()) {
            dmg = ComputerUtilCost.setMaxXValue(sa, ai, true);
        } else {
            dmg = calculateDamageAmount(sa, source, damage);
        }

        if (!sa.usesTargeting()) {
            // If it's not mandatory check a few things
            if (mandatory) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            if (damageChooseNontargeted(ai, sa, dmg)) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        // Suspend's Play effect is optional, but the spell is lost if it is not cast after the last TIME counter.
        final boolean castFromSuspend = sa.isCastFromPlayEffect() && source != null && source.isInZone(ZoneType.Exile)
                && source.hasKeyword(Keyword.SUSPEND) && source.getCounters(CounterEnumType.TIME) == 0;
        final boolean mustChooseTarget = mandatory || castFromSuspend;
        final boolean targetsChosen = damageChoosingTargets(ai, sa, sa.getTargetRestrictions(), dmg, mustChooseTarget, true);
        if ((!targetsChosen && !mustChooseTarget) || (castFromSuspend && !sa.isTargetNumberValid())) {
            return new AiAbilityDecision(0, AiPlayDecision.TargetingFailed);
        }

        if (damage.equals("X") && sa.getSVar(damage).equals("Count$xPaid") && !sa.isDividedAsYouChoose()) {
            // If I can kill my target by paying less mana, do it
            int actualPay = 0;
            final boolean noPrevention = sa.hasParam("NoPrevention");

            //target is a player
            if (!sa.getTargets().isTargetingAnyCard()) {
                actualPay = dmg;
            }
            final Integer lethalX = minimalX(sa, dmg, source, noPrevention);
            if (lethalX != null) {
                sa.setXManaCostPaid(lethalX);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
            for (final Card c : sa.getTargets().getTargetCards()) {
                final int adjDamage = ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention);
                if (adjDamage > actualPay) {
                    actualPay = adjDamage;
                }
            }

            sa.setXManaCostPaid(actualPay);
        }

        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * The X that kills what is targeted for as little mana as possible, for X spells that hit a player alone or split their damage
     * evenly (Fireball): null when this does not apply and the caller decides. {@code maxX} is the most X that can be paid, before any
     * damage that X does not pay for (Crater's Claws' ferocious bonus, which is added here, once); each target beyond the first costs
     * {1}, and the split is rounded down, so n targets that need N each take N*n.
     */
    private static Integer minimalX(final SpellAbility sa, final int maxX, final Card source, final boolean noPrevention) {
        final boolean evenly = sa.hasParam("DivideEvenly");
        final TargetChoices tcs = sa.getTargets();
        final int targets = tcs.size();
        final boolean lonePlayer = targets == 1 && tcs.isTargetingAnyPlayer();
        if (targets == 0 || !(evenly || lonePlayer) || sa.isDividedAsYouChoose()) {
            return null;
        }
        final int cap = evenly ? maxX - (targets - 1) : maxX;
        if (cap <= 0) {
            return null;
        }
        // damage that is not X: Crater's Claws deals X plus 2 with a creature of power 4 or more
        final Player activator = sa.getActivatingPlayer();
        final int bonus = "Crater's Claws".equals(ComputerUtilAbility.getAbilitySourceName(sa)) && activator != null
                && activator.hasFerocious() ? 2 : 0;
        final int most = cap + bonus; // the most damage that the mana can make
        int need = 0; // the damage, before the bonus, that each target must be dealt
        for (final Card c : tcs.getTargetCards()) {
            need = Math.max(need, ComputerUtilCombat.getEnoughDamageToKill(c, most, source, false, noPrevention));
        }
        for (final Player p : tcs.getTargetPlayers()) {
            final int raw = leastLethalDamage(p, most, source, noPrevention);
            if (raw < 0) {
                return null; // it does not die to any damage that the mana can make (prevention, cannot lose life): nothing cheaper to find
            }
            need = Math.max(need, raw);
        }
        if (evenly) {
            return Math.min(cap, need * targets);
        }
        return Math.min(cap, Math.max(0, need - bonus));
    }

    private static int predictedDamage(final Player p, final int damage, final Card source, final boolean noPrevention) {
        return noPrevention ? p.staticReplaceDamage(damage, source, false)
                : ComputerUtilCombat.predictDamageTo(p, damage, source, false);
    }

    /**
     * The least damage that kills this player once replacement and prevention are applied (Furnace of Rath doubles it: 5 life takes
     * 3), found by a search up to {@code most}; -1 when even that is not enough.
     */
    private static int leastLethalDamage(final Player p, final int most, final Card source, final boolean noPrevention) {
        if (p == null || !p.canLoseLife() || p.cantLoseForZeroOrLessLife() || most <= 0 || p.getLife() <= 0
                || predictedDamage(p, most, source, noPrevention) < p.getLife()) {
            return -1;
        }
        int lo = 1;
        int hi = most;
        while (lo < hi) {
            final int mid = (lo + hi) >>> 1;
            if (predictedDamage(p, mid, source, noPrevention) >= p.getLife()) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    /** Whether this much damage, all of it to one player, is lethal for that player. */
    private static boolean killsAlone(final Player p, final int damage, final Card source, final boolean noPrevention) {
        if (p == null || !p.canLoseLife() || p.cantLoseForZeroOrLessLife()) {
            return false;
        }
        final int dealt = noPrevention ? p.staticReplaceDamage(damage, source, false)
                : ComputerUtilCombat.predictDamageTo(p, damage, source, false);
        return dealt >= p.getLife();
    }

    private static int calculateDamageAmount(SpellAbility sa, Card source, String damage) {
        if(damage == null)
            return 0;

        //Used when the value isn't yet known when making decisions, e.g. dice rolls.
        if(sa.hasParam("AIExpectAmount"))
            return AbilityUtils.calculateAmount(source, sa.getParam("AIExpectAmount"), sa);

        return AbilityUtils.calculateAmount(source, damage, sa);
    }

    private boolean doXLifeDrainLogic(Player ai, SpellAbility sa) {
        Card source = sa.getHostCard();
        String sourceName = ComputerUtilAbility.getAbilitySourceName(sa);

        // detect the top ability that actually targets in Drain Life and Soul Burn scripts
        SpellAbility saTgt = sa.getRootAbility();

        Player opponent = ai.getWeakestOpponent();

        // TODO: somehow account for the possible cost reduction?
        int dmg = ComputerUtilMana.determineLeftoverMana(sa, ai, MagicColor.toShortString(saTgt.getParam("XColor")), false);

        while (!ComputerUtilMana.canPayManaCost(sa, ai, dmg, false) && dmg > 0) {
            // TODO: ideally should never get here, currently put here as a precaution for complex mana base cases where the miscalculation might occur. Will remove later if it proves to never trigger.
            dmg--;
            System.out.println("Warning: AI could not pay mana cost for a XLifeDrain logic spell. Reducing X value to "+dmg);
        }

        // set the color map for black X for the purpose of Soul Burn
        // TODO: somehow generalize this calculation to allow other potential similar cards to function in the future
        if ("Soul Burn".equals(sourceName)) {
            Map<String, Integer> xByColor = Maps.newHashMap();
            xByColor.put("B", dmg - ComputerUtilMana.determineLeftoverMana(sa, ai, "R", false));
            source.setXManaCostPaidByColor(xByColor);
        }

        if (dmg < 3 && dmg < opponent.getLife()) {
            return false;
        }

        CardCollection creatures = ai.getOpponents().getCreaturesInPlay();

        Card tgtCreature = null;
        for (Card c : creatures) {
            int power = c.getNetPower();
            int toughness = c.getNetToughness();
            boolean canDie = !ComputerUtilCombat.combatantCantBeDestroyed(c.getController(), c);

            // Currently will target creatures with toughness 3+ (or power 5+)
            // and only if the creature can actually die, do not "underdrain"
            // unless the creature has high power
            if (canDie && toughness <= dmg && ((toughness == dmg && toughness >= 3) || power >= 5)) {
                tgtCreature = c;
                break;
            }
        }

        saTgt.resetTargets();
        saTgt.getTargets().add(tgtCreature != null && dmg < opponent.getLife() ? tgtCreature : opponent);

        saTgt.setXManaCostPaid(dmg);
        return true;
    }

    // Returns a pair of a SpellAbility (APIType DealDamage or Pump) and damage/debuff amount
    // The returned spell ability can be chained to "sa" to deal more damage (enough mana is available to cast both
    // and can be properly reserved).
    public static Pair<SpellAbility, Integer> getDamagingSAToChain(Player ai, SpellAbility sa, String damage) {
        if (!ai.getController().isAI()) {
            return null; // should only work for the actual AI player
        } else if (((PlayerControllerAi)ai.getController()).getAi().usesFullSimulation()) {
            // simulated AI shouldn't use paired decisions, it tries to find complex decisions on its own
            return null;
        }

        if (sa.getSubAbility() != null || sa.getParent() != null) {
            // Doesn't work yet for complex decisions where damage is only a part of the decision process
            return null;
        }

        // chaining to this could miscalculate
        if (sa.isDividedAsYouChoose()) {
            return null;
        }

        Game game = ai.getGame();
        int chance = AiProfileUtil.getIntProperty(ai, AiProps.CHANCE_TO_CHAIN_TWO_DAMAGE_SPELLS);

        if (chance > 0 && (ComputerUtilCombat.lifeInDanger(ai, game.getCombat()) || ComputerUtil.aiLifeInDanger(ai, true, 0))) {
            chance = 100; // in danger, do it even if normally the chance is low (unless chaining is completely disabled)
        }

        if (!MyRandom.percentTrue(chance)) {
            return null;
        }

        // Try to chain damage/debuff effects
        if (StringUtils.isNumeric(damage) || (damage.startsWith("-") && StringUtils.isNumeric(damage.substring(1)))) {
            // currently only works for predictable numeric damage
            CardCollection cards = new CardCollection();
            cards.addAll(ai.getCardsIn(ZoneType.Hand));
            cards.addAll(ai.getCardsIn(ZoneType.Battlefield));
            cards.addAll(ai.getCardsActivatableInExternalZones(true));
            for (Card c : cards) {
                if (c.getZone().getPlayer() != null && c.getZone().getPlayer() != ai && c.mayPlay(ai).isEmpty()) {
                    continue;
                }
                for (SpellAbility ab : c.getSpellAbilities()) {
                    if (ab.equals(sa) || ab.getSubAbility() != null) { // decisions for complex SAs with subs are not supported yet
                        continue;
                    }
                    if (ab.getActivatingPlayer() == null) {
                        ab.setActivatingPlayer(ai); // a spell still in hand has none, and canPlay() checks need one
                    }
                    if (!ab.canPlay()) {
                        continue;
                    }
                    // currently works only with cards that don't have additional costs (only mana is supported)
                    if (ab.getPayCosts().hasNoManaCost() || ab.getPayCosts().hasOnlySpecificCostType(CostPartMana.class)) {
                        String dmgDef = "";
                        if (ab.getApi() == ApiType.DealDamage) {
                            dmgDef = ab.getParamOrDefault("NumDmg", "0");
                        } else if (ab.getApi() == ApiType.Pump) {
                            dmgDef = ab.getParamOrDefault("NumDef", "0");
                            if (dmgDef.startsWith("-")) {
                                dmgDef = dmgDef.substring(1);
                            } else {
                                continue; // not a toughness debuff
                            }
                        }
                        if (StringUtils.isNumeric(dmgDef)) { // currently doesn't work for X and other dependent costs
                            if (sa.usesTargeting() && ab.usesTargeting()) {
                                // Ensure that the chained spell can target at least the same things (or more) as the current one
                                String[] validTgtsSa = sa.getTargetRestrictions().getValidTgts();
                                String[] validTgtsAb = ab.getTargetRestrictions().getValidTgts();
                                if (!validTgtsAb[0].equals("Any") && !Arrays.asList(validTgtsAb).containsAll(Arrays.asList(validTgtsSa))) {
                                    continue;
                                }

                                // FIXME: should it also check restrictions for targeting players?
                                ManaCost costSa = sa.getPayCosts().getTotalMana();
                                ManaCost costAb = ab.getPayCosts().getTotalMana(); // checked for null above
                                ManaCost total = ManaCost.combine(costSa, costAb);
                                SpellAbility combinedAb = ab.copyWithDefinedCost(new Cost(total, false));
                                // can we pay both costs?
                                if (ComputerUtilMana.canPayManaCost(combinedAb, ai, 0, false)) {
                                    return Pair.of(ab, Integer.parseInt(dmgDef));
                                }
                            }
                        }
                    }
                }
            }
        }

        return null;
    }

    @Override
    public boolean willPayUnlessCost(Player payer, SpellAbility sa, Cost cost, boolean alreadyPaid,
                                     FCollectionView<Player> payers) {
        if (!payer.canLoseLife() || payer.cantLoseForZeroOrLessLife()) {
            return false;
        }

        final Card hostCard = sa.getHostCard();

        final List<Card> definedSources = AbilityUtils.getDefinedCards(hostCard, sa.getParam("DamageSource"), sa);
        if (definedSources == null || definedSources.isEmpty()) {
            return false;
        }
        int dmg = AbilityUtils.calculateAmount(hostCard, sa.getParam("NumDmg"), sa);
        for (Card source : definedSources) {
            int predictedDamage = ComputerUtilCombat.predictDamageTo(payer, dmg, source, false);
            if (payer.getLife() < predictedDamage * 1.5) {
                return true;
            }
        }

        return super.willPayUnlessCost(payer, sa, cost, alreadyPaid, payers);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends GameEntity> T chooseSingleEntity(Player ai, SpellAbility sa, Collection<T> options,
            boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        final Card source = sa.getHostCard();
        final boolean noPrevention = sa.hasParam("NoPrevention");
        int dmg = calculateDamageAmount(sa, source, sa.getParam("NumDmg"));

        // Separate options into creatures and players
        final List<Card> legalOppCreatures = CardLists.filterControlledBy(
                IterableUtil.filter(options, Card.class), ai.getOpponents());
        List<Card> oppCreatures = CardLists.filter(legalOppCreatures,
                c -> canActuallyDamage(c, dmg, source, noPrevention));
        Iterable<Player> optionPlayers = IterableUtil.filter(options, Player.class);
        List<Player> oppPlayers = ai.getOpponents().filter(p -> IterableUtil.any(optionPlayers, p::equals));

        // First priority: kill opponent creatures
        if (!oppCreatures.isEmpty()) {
            CardCollection killables = CardLists.filter(oppCreatures, c ->
                    (ComputerUtilCombat.getEnoughDamageToKill(c, dmg, source, false, noPrevention) <= dmg)
                            && !ComputerUtil.canRegenerate(ai, c)
                            && !c.hasSVar("SacMe"));
            if (!killables.isEmpty()) {
                return (T) ComputerUtilCard.getBestCreatureAI(killables);
            }
        }

        // Second priority: target opponent player if beneficial
        if (!oppPlayers.isEmpty() && shouldTgtP(ai, sa, dmg, noPrevention)) {
            return (T) oppPlayers.get(0);
        }

        // Third priority: target any opponent creature (even if we can't kill it)
        if (!oppCreatures.isEmpty()) {
            return (T) ComputerUtilCard.getBestCreatureAI(oppCreatures);
        }

        // Fourth priority: target opponent player
        if (!oppPlayers.isEmpty()) {
            return (T) oppPlayers.get(0);
        }

        // A mandatory damage ability must still select a legal target even when every opposing creature prevents it.
        if (!isOptional && !legalOppCreatures.isEmpty()) {
            return (T) ComputerUtilCard.getBestCreatureAI(legalOppCreatures);
        }

        // If optional and only own stuff remains, don't choose
        if (isOptional) {
            return null;
        }

        // Mandatory: target teammate's worst creature before own
        List<Card> alliedCreatures = CardLists.filterControlledBy(
                IterableUtil.filter(options, Card.class), ai.getAllies());
        if (!alliedCreatures.isEmpty()) {
            return (T) ComputerUtilCard.getWorstCreatureAI(alliedCreatures);
        }

        // Mandatory: target own worst creature
        List<Card> ownCreatures = CardLists.filterControlledBy(
                IterableUtil.filter(options, Card.class), ai);
        if (!ownCreatures.isEmpty()) {
            return (T) ComputerUtilCard.getWorstCreatureAI(ownCreatures);
        }

        if (IterableUtil.any(optionPlayers, ai::equals)) {
            return (T) ai;
        }

        return null;
    }
}
