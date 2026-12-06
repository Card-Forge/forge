package forge.ai.ability;

import forge.ai.*;
import forge.game.Game;
import forge.game.GameObject;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardLists;
import forge.game.card.CardPredicates;
import forge.game.combat.CombatUtil;
import forge.game.combat.Combat;
import forge.game.cost.Cost;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class PumpAllAi extends PumpAiBase {

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellAiLogic#canPlayAI(forge.game.player.Player, java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        final Card source = sa.getHostCard();
        final Game game = ai.getGame();
        final Combat combat = game.getCombat();
        final Cost abCost = sa.getPayCosts();
        final String logic = sa.getParamOrDefault("AILogic", "");

        if (logic.equals("UntapCombatTrick")) {
            PhaseHandler ph = ai.getGame().getPhaseHandler();
            if (!(ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS, ai)
                    || (!ph.isPlayerTurn(ai) && ph.is(PhaseType.COMBAT_DECLARE_ATTACKERS)))) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }

        if (abCost != null && source.hasSVar("AIPreference")) {
            if (!ComputerUtilCost.checkSacrificeCost(ai, abCost, source, sa, true)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
        }
        
        final Player opp = ai.getStrongestOpponent();

        if (sa.usesTargeting()) {
            if (sa.canTarget(opp) && sa.isCurse()) {
                sa.resetTargets();
                sa.getTargets().add(opp);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            if (sa.canTarget(ai) && !sa.isCurse()) {
                sa.resetTargets();
                sa.getTargets().add(ai);
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }
        }

        final int power = AbilityUtils.calculateAmount(source, sa.getParam("NumAtt"), sa);
        final int defense = AbilityUtils.calculateAmount(source, sa.getParam("NumDef"), sa);
        final List<String> keywords = sa.hasParam("KW") ? Arrays.asList(sa.getParam("KW").split(" & ")) : new ArrayList<>();
        final PhaseType phase = game.getPhaseHandler().getPhase();

        final String valid = sa.getParamOrDefault("ValidCards", "");

        CardCollection comp = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);
        CardCollection human = CardLists.getValidCards(opp.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);

        if (sa.isCurse()) {
            if (defense < 0) { // try to destroy creatures
                comp = CardLists.filter(comp, c -> {
                    if (c.getNetToughness() <= -defense) {
                        return true; // can kill indestructible creatures
                    }
                    return ComputerUtilCombat.getDamageToKill(c, false) <= -defense && !c.hasKeyword(Keyword.INDESTRUCTIBLE);
                }); // leaves all creatures that will be destroyed
                human = CardLists.filter(human, c -> {
                    if (c.getNetToughness() <= -defense) {
                        return true; // can kill indestructible creatures
                    }
                    return ComputerUtilCombat.getDamageToKill(c, false) <= -defense && !c.hasKeyword(Keyword.INDESTRUCTIBLE);
                }); // leaves all creatures that will be destroyed
            } // -X/-X end
            else if (power < 0) { // -X/-0
                if (phase.isAfter(PhaseType.COMBAT_DECLARE_BLOCKERS)
                        || phase.isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)
                        || game.getPhaseHandler().isPlayerTurn(sa.getActivatingPlayer())
                        || game.getReplacementHandler().isPreventCombatDamageThisTurn()) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
                int totalPower = 0;
                for (Card c : human) {
                    if (combat == null || !combat.isAttacking(c)) {
                        continue;
                    }
                    totalPower += Math.min(c.getNetPower(), power * -1);
                    if (phase == PhaseType.COMBAT_DECLARE_BLOCKERS && combat.isUnblocked(c)) {
                        if (ComputerUtilCombat.lifeInDanger(sa.getActivatingPlayer(), combat)) {
                            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                        }
                        totalPower += Math.min(c.getNetPower(), power * -1);
                    }
                    if (totalPower >= power * -2) {
                        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                    }
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            } // -X/-0 end
            
            if (comp.isEmpty() && ComputerUtil.activateForCost(sa, ai)) {
            	return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            // evaluate both lists and pass only if human creatures are more valuable
            boolean result = (ComputerUtilCard.evaluateCreatureList(comp) + 200) < ComputerUtilCard.evaluateCreatureList(human);
            return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        } // end Curse

        // before the stack is looked at: a spell cast from an ability that is still resolving (Discover) has that ability on the stack
        if (!sa.isCurse() && lethalWithPump(ai, comp, sa, defense, power, keywords)) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay); // the attack that follows is lethal: worth it, even for free
        }

        if (!game.getStack().isEmpty()) {
            boolean result = pumpAgainstRemoval(ai, sa, comp);
            return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        boolean result = ai.getCreaturesInPlay().anyMatch(c -> c.isValid(valid, source.getController(), source, sa)
                && ComputerUtilCard.shouldPumpCard(ai, sa, c, defense, power, keywords));
        if (!result && sa.isSpell() && sa.getHostCard().hasKeyword(Keyword.CASCADE)
                && (!(ai.getController() instanceof PlayerControllerAi)
                || ((PlayerControllerAi) ai.getController()).getAi().deckPlan(ai).combos.mayCascadeForTheFreeSpell(ai))) {
            // the free spell from cascade is worth the mana even when nothing is there to pump (Violent Outburst, #4210),
            // unless the deck plan keeps its cascade spells for the right moment (Living End)
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }
        return result ? new AiAbilityDecision(100, AiPlayDecision.WillPlay) : new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }

    /**
     * Whether the creatures of the AI, with this pump, kill an opponent in an attack now: before combat on the AI's own turn. The
     * pumps are judged one creature at a time elsewhere, and a keyword for all of them (Akroma's Will: flying, vigilance, double
     * strike; or protection from each colour) is worth nothing to any one of them and everything to the whole army. Each opposing
     * creature that can block takes away one attacker, the one that would have dealt the most; trample is not counted on.
     */
    private static boolean lethalWithPump(final Player ai, final List<Card> mine, final SpellAbility sa, final int defense,
                                          final int power, final List<String> keywords) {
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        if (!ph.isPlayerTurn(ai) || !ph.getPhase().isBefore(PhaseType.COMBAT_DECLARE_ATTACKERS)) {
            return false;
        }
        // an opponent's spell or ability on the stack may answer the pump (a Fog, removal): wait for it; the AI's own ability
        // that is resolving (Discover, a cascade) is what casts this spell
        for (final forge.game.spellability.SpellAbilityStackInstance si : ai.getGame().getStack()) {
            if (si.getSpellAbility().getActivatingPlayer() != null && si.getSpellAbility().getActivatingPlayer().isOpponentOf(ai)) {
                return false;
            }
        }
        for (final Player opp : ai.getOpponents()) {
            if (opp.getLife() <= 0 || !opp.canLoseLife()) {
                continue;
            }
            final List<Card> blockers = new ArrayList<>(opp.getCreaturesInPlay());
            int unblockable = 0;
            final List<Card> blockable = new ArrayList<>(); // pumped copies that one of the blockers can block
            final List<Integer> blockableDamage = new ArrayList<>();
            final List<Card> blocking = new ArrayList<>();
            for (final Card c : mine) {
                if (!c.isCreature() || !CombatUtil.canAttack(c, opp)) {
                    continue;
                }
                final Card pumped = ComputerUtilCard.getPumpedCreature(ai, sa, c, defense, power, keywords);
                final int damage = ComputerUtilCombat.damageIfUnblocked(pumped, opp, null, true);
                if (damage <= 0) {
                    continue;
                }
                final List<Card> canBlock = CardLists.filter(blockers, CardPredicates.possibleBlockers(pumped));
                if (canBlock.isEmpty()) {
                    unblockable += damage;
                } else {
                    blockable.add(pumped);
                    blockableDamage.add(damage);
                    for (final Card b : canBlock) {
                        if (!blocking.contains(b)) {
                            blocking.add(b);
                        }
                    }
                }
            }
            // the opponent blocks the biggest attackers with the biggest blockers; a blocked attacker with trample still
            // pushes through what its blocker cannot take
            final List<Integer> order = new ArrayList<>();
            for (int i = 0; i < blockable.size(); i++) {
                order.add(i);
            }
            order.sort((x, y) -> blockableDamage.get(y) - blockableDamage.get(x));
            blocking.sort((x, y) -> y.getNetToughness() - x.getNetToughness());
            int total = unblockable;
            for (int rank = 0; rank < order.size(); rank++) {
                final int i = order.get(rank);
                if (rank >= blocking.size()) {
                    total += blockableDamage.get(i); // no blocker left for it
                } else if (blockable.get(i).hasKeyword(Keyword.TRAMPLE)) {
                    total += Math.max(0, blockableDamage.get(i) - Math.max(0, blocking.get(rank).getNetToughness()));
                }
            }
            if (total >= opp.getLife()) {
                return true;
            }
        }
        return false;
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        // it might help so take it
        if (!sa.usesTargeting() && !sa.isCurse() && sa.hasParam("ValidCards") && sa.getParam("ValidCards").contains("YouCtrl")) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        // important to call canPlay first so targets are added if needed
        AiAbilityDecision decision = canPlay(ai, sa);
        if (mandatory && !decision.decision().willingToPlay()) {
            return new AiAbilityDecision(50, AiPlayDecision.MandatoryPlay);
        }
        return decision;
    }

    boolean pumpAgainstRemoval(Player ai, SpellAbility sa, List<Card> comp) {
        final List<GameObject> objects = ComputerUtil.predictThreatenedObjects(sa.getActivatingPlayer(), sa, true);
        for (final Card c : comp) {
            if (objects.contains(c)) {
                return true;
            }
        }
        return false;
    }
}
