package forge.ai.ability;

import forge.ai.*;
import forge.card.MagicColor;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.combat.CombatUtil;
import forge.game.cost.Cost;
import forge.game.cost.CostDamage;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.collect.FCollectionView;

import java.util.function.Predicate;

public class DestroyAllAi extends SpellAbilityAi {

    private static final Predicate<Card> predicate = c -> !(c.hasKeyword(Keyword.INDESTRUCTIBLE) || c.getCounters(CounterEnumType.SHIELD) > 0 || c.hasSVar("SacMe"));

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellAiLogic#doTriggerAINoCost(forge.game.player.Player, java.util.Map, forge.card.spellability.SpellAbility, boolean)
     */
    @Override
    protected AiAbilityDecision doTriggerNoCost(Player ai, SpellAbility sa, boolean mandatory) {
        if (mandatory) {
            return super.doTriggerNoCost(ai, sa, mandatory);
        }

        return doMassRemovalLogic(ai, sa);
    }

    @Override
    public AiAbilityDecision chkDrawback(Player aiPlayer, SpellAbility sa) {
        return doMassRemovalLogic(aiPlayer, sa);
    }

    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, SpellAbility sa) {
        // AI needs to be expanded, since this function can be pretty complex
        // based on what the expected targets could be
        final String aiLogic = sa.getParamOrDefault("AILogic", "");

        if ("FellTheMighty".equals(aiLogic)) {
            return SpecialCardAi.FellTheMighty.consider(ai, sa);
        }

        return doMassRemovalLogic(ai, sa);
    }

    public static AiAbilityDecision doMassRemovalLogic(Player ai, SpellAbility sa) {
        final Card source = sa.getHostCard();
        final String logic = sa.getParamOrDefault("AILogic", "");

        // if we hit the whole board, the other opponents who are not the reason to cast this probably still suffer a bit too
        final int CREATURE_EVAL_THRESHOLD = 200 / (!sa.usesTargeting() ? ai.getOpponents().size() : 1);

        if (logic.equals("Always")) {
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        }

        String valid = sa.getParamOrDefault("ValidCards", "");

        if (valid.contains("X") && sa.getSVar("X").equals("Count$xPaid")) {
            ComputerUtilCost.setMaxXValue(sa, ai, sa.isTrigger());
        }

        if (ai.getOpponents().size() > 1 && !logic.equals("RaidingParty")) {
            return doMultiplayerRemovalLogic(ai, sa, valid);
        }

        for (Player opponent: ai.getOpponents()) {
            CardCollection opplist = CardLists.getValidCards(opponent.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);
            CardCollection ailist = CardLists.getValidCards(ai.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);

            opplist = CardLists.filter(opplist, predicate);
            ailist = CardLists.filter(ailist, predicate);
            if (opplist.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            // a wipe is for what threatens us: a lone Spellskite, or a creature that cannot attack (Moat), is not worth the card
            if (CardLists.getNotType(opplist, "Creature").isEmpty() && !"Always".equals(logic)) {
                final CardCollection threats = ComputerUtilCard.withoutHarmlessCreatures(ai, opplist);
                if (threats.isEmpty()) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
                opplist = threats;
            }

            if (sa.usesTargeting()) {
                sa.resetTargets();
                if (sa.canTarget(opponent)) {
                    sa.getTargets().add(opponent);
                    ailist.clear();
                } else {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            }

            // Special handling for Raiding Party
            if (logic.equals("RaidingParty")) {
                int numAiCanSave = Math.min(CardLists.count(ai.getCreaturesInPlay(), CardPredicates.isColor(MagicColor.WHITE).and(CardPredicates.UNTAPPED)) * 2, ailist.size());
                int numOppsCanSave = Math.min(CardLists.count(ai.getOpponents().getCreaturesInPlay(), CardPredicates.isColor(MagicColor.WHITE).and(CardPredicates.UNTAPPED)) * 2, opplist.size());

                if (numOppsCanSave < opplist.size() && (ailist.size() - numAiCanSave < opplist.size() - numOppsCanSave)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                } else if (numAiCanSave < ailist.size() && (opplist.size() - numOppsCanSave < ailist.size() - numAiCanSave)) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            }

            // If effect is destroying creatures and AI is about to lose, activate effect anyway no matter what!
            if ((!CardLists.getType(opplist, "Creature").isEmpty()) && (ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS))
                    && (ai.getGame().getCombat() != null && ComputerUtilCombat.lifeInSeriousDanger(ai, ai.getGame().getCombat()))) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            // If effect is destroying creatures and AI is about to get low on life, activate effect anyway if difference in lost permanents not very much
            if ((!CardLists.getType(opplist, "Creature").isEmpty()) && (ai.getGame().getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS))
                    && (ai.getGame().getCombat() != null && ComputerUtilCombat.lifeInDanger(ai, ai.getGame().getCombat()))
                    && ((ComputerUtilCard.evaluatePermanentList(ailist) - 6) >= ComputerUtilCard.evaluatePermanentList(opplist))) {
                return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
            }

            // if only creatures are affected evaluate both lists and pass only if human creatures are more valuable
            if (CardLists.getNotType(opplist, "Creature").isEmpty() && CardLists.getNotType(ailist, "Creature").isEmpty()) {
                if (ComputerUtilCard.evaluateCreatureList(ailist) + CREATURE_EVAL_THRESHOLD < ComputerUtilCard.evaluateCreatureList(opplist)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);

                }

                if (ai.getGame().getPhaseHandler().getPhase().isBefore(PhaseType.MAIN2)) {
                    return new AiAbilityDecision(0, AiPlayDecision.WaitForMain2);
                }

                // test whether the human can kill the ai next turn
                Combat combat = new Combat(opponent);
                boolean containsAttacker = false;
                for (Card att : opponent.getCreaturesInPlay()) {
                    if (ComputerUtilCombat.canAttackNextTurn(att, ai)) {
                        combat.addAttacker(att, ai);
                        containsAttacker = containsAttacker || opplist.contains(att);
                    }
                }
                if (!containsAttacker) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
                AiBlockController block = new AiBlockController(ai, false);
                block.assignBlockersForCombat(combat);

                if (ComputerUtilCombat.lifeInSeriousDanger(ai, combat)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            } // only lands involved
            else if (CardLists.getNotType(opplist, "Land").isEmpty() && CardLists.getNotType(ailist, "Land").isEmpty()) {
                if (ai.isCardInPlay("Crucible of Worlds") && !opponent.isCardInPlay("Crucible of Worlds")) {
                    // TODO Should care about any land recursion, not just Crucible of Worlds
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);

                }
                // evaluate the situation with creatures on the battlefield separately, as that's where the AI typically makes mistakes
                CardCollection aiCreatures = ai.getCreaturesInPlay();
                CardCollection oppCreatures = opponent.getCreaturesInPlay();
                if (!oppCreatures.isEmpty()) {
                    if (ComputerUtilCard.evaluateCreatureList(aiCreatures) < ComputerUtilCard.evaluateCreatureList(oppCreatures) + CREATURE_EVAL_THRESHOLD) {
                        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                    }
                }
                // check if the AI would lose more lands than the opponent would
                if (ComputerUtilCard.evaluatePermanentList(ailist) > ComputerUtilCard.evaluatePermanentList(opplist) + 1) {
                    return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
                }
            } // otherwise evaluate both lists by CMC and pass only if human permanents are more valuable
            else if ((ComputerUtilCard.evaluatePermanentList(ailist) + 3) >= ComputerUtilCard.evaluatePermanentList(opplist)) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }
            return new AiAbilityDecision(100, AiPlayDecision.WillPlay);

        }
        return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
    }
    

    /** The net gain, in creature value, that makes a wipe worth a card with several opponents: about two good creatures. */
    static final int MULTIPLAYER_MIN_GAIN = 500;

    /** The creature value a targeted wipe has to take from its player, the margin of the two player check. */
    private static final int TARGETED_CREATURE_MARGIN = 200;

    /**
     * With several opponents, every one of them counts, not just the next in turn order. A wipe is good when the AI loses
     * clearly less than its average opponent: trading its own board for that of one opponent only helps the others.
     */
    private static AiAbilityDecision doMultiplayerRemovalLogic(final Player ai, final SpellAbility sa, final String valid) {
        final AiAbilityDecision yes = new AiAbilityDecision(100, AiPlayDecision.WillPlay);
        final AiAbilityDecision no = new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final PlayerCollection opponents = ai.getOpponents();
        final CardCollection ours = removed(ai, ai, sa, valid);

        if (sa.usesTargeting()) {
            // only one player is hit: the one who loses the most, judged as in the two player check
            sa.resetTargets();
            Player best = null;
            int bestValue = 0;
            for (final Player opp : opponents) {
                if (!sa.canTarget(opp)) {
                    continue;
                }
                CardCollection hit = removed(ai, opp, sa, valid);
                final boolean creatures = CardLists.getNotType(hit, "Creature").isEmpty();
                if (creatures) {
                    // creatures that can't hurt us (Spellskite) are not worth the card
                    hit = ComputerUtilCard.withoutHarmlessCreatures(ai, hit);
                }
                if (hit.isEmpty()
                        || (creatures ? ComputerUtilCard.evaluateCreatureList(hit) <= TARGETED_CREATURE_MARGIN
                                : ComputerUtilCard.evaluatePermanentList(hit) <= 3)) {
                    continue;
                }
                final int value = ComputerUtilCard.evaluatePermanentList(hit);
                if (best == null || value > bestValue) {
                    best = opp;
                    bestValue = value;
                }
            }
            if (best == null) {
                return no;
            }
            sa.getTargets().add(best);
            return yes;
        }

        final CardCollection theirs = new CardCollection();
        for (final Player opp : opponents) {
            theirs.addAll(removed(ai, opp, sa, valid));
        }
        final boolean creaturesOnly = CardLists.getNotType(theirs, "Creature").isEmpty()
                && CardLists.getNotType(ours, "Creature").isEmpty();
        final CardCollection worthIt = creaturesOnly ? ComputerUtilCard.withoutHarmlessCreatures(ai, theirs) : theirs;
        if (worthIt.isEmpty()) {
            return no;
        }

        // about to lose to the attack going on
        if (ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) && ai.getGame().getCombat() != null
                && !CardLists.getType(worthIt, "Creature").isEmpty()
                && ComputerUtilCombat.lifeInSeriousDanger(ai, ai.getGame().getCombat())) {
            return yes;
        }

        final int count = opponents.size();
        if (creaturesOnly) {
            if (ComputerUtilCard.evaluateCreatureList(ours) * count + MULTIPLAYER_MIN_GAIN
                    < ComputerUtilCard.evaluateCreatureList(worthIt)) {
                return yes;
            }
            if (ph.getPhase().isBefore(PhaseType.MAIN2)) {
                return new AiAbilityDecision(0, AiPlayDecision.WaitForMain2);
            }
            return savesFromNextAttack(ai, opponents, worthIt) ? yes : no;
        }
        if (CardLists.getNotType(theirs, "Land").isEmpty() && CardLists.getNotType(ours, "Land").isEmpty()) {
            // without lands the board stays as it is: not while an opponent has the better one
            final int ourCreatures = ComputerUtilCard.evaluateCreatureList(ai.getCreaturesInPlay());
            for (final Player opp : opponents) {
                if (!opp.getCreaturesInPlay().isEmpty()
                        && ourCreatures < ComputerUtilCard.evaluateCreatureList(opp.getCreaturesInPlay()) + 200 / count) {
                    return no;
                }
            }
        }
        return (ComputerUtilCard.evaluatePermanentList(ours) + 3) * count < ComputerUtilCard.evaluatePermanentList(worthIt)
                ? yes : no;
    }

    private static CardCollection removed(final Player ai, final Player owner, final SpellAbility sa, final String valid) {
        return CardLists.filter(CardLists.getValidCards(owner.getCardsIn(ZoneType.Battlefield), valid, ai,
                sa.getHostCard(), sa), predicate);
    }

    /**
     * Whether the most dangerous opponent's next attack would be (almost) lethal and uses some of these creatures. Only
     * that attack, the one doing the most damage unblocked, has its blocks worked out, as that is the costly part.
     */
    static boolean savesFromNextAttack(final Player ai, final PlayerCollection opponents, final CardCollection removed) {
        Combat worst = null;
        int worstDamage = 0;
        for (final Player opp : opponents) {
            final Combat combat = new Combat(opp);
            boolean removesAttacker = false;
            int damage = 0;
            for (final Card att : opp.getCreaturesInPlay()) {
                if (ComputerUtilCombat.canAttackNextTurn(att, ai)) {
                    combat.addAttacker(att, ai);
                    removesAttacker |= removed.contains(att);
                    damage += ComputerUtilCombat.damageIfUnblocked(att, ai, combat, false);
                }
            }
            // blocks can only make an attack less dangerous
            if (!removesAttacker || !ComputerUtilCombat.lifeInSeriousDanger(ai, combat)) {
                continue;
            }
            // what none of our creatures can block (flyers against a ground board) is lethal whatever we block
            if (unblockableIsLethal(ai, opp)) {
                return true;
            }
            if (damage > worstDamage) {
                worst = combat;
                worstDamage = damage;
            }
        }
        if (worst == null) {
            return false;
        }
        new AiBlockController(ai, false).assignBlockersForCombat(worst);
        return ComputerUtilCombat.lifeInSeriousDanger(ai, worst);
    }

    /** Whether the attackers that none of the AI's creatures could block next turn are lethal on their own. */
    private static boolean unblockableIsLethal(final Player ai, final Player opp) {
        final Combat combat = new Combat(opp);
        boolean any = false;
        final CardCollection blockers = ai.getCreaturesInPlay();
        for (final Card att : opp.getCreaturesInPlay()) {
            if (!ComputerUtilCombat.canAttackNextTurn(att, ai)) {
                continue;
            }
            boolean blockable = false;
            for (final Card b : blockers) {
                if (CombatUtil.canBlock(att, b, true)) {
                    blockable = true;
                    break;
                }
            }
            if (!blockable) {
                combat.addAttacker(att, ai);
                any = true;
            }
        }
        return any && ComputerUtilCombat.lifeInSeriousDanger(ai, combat);
    }

    @Override
    public boolean willPayUnlessCost(Player payer, SpellAbility sa, Cost cost, boolean alreadyPaid, FCollectionView<Player> payers) {
        final Card source = sa.getHostCard();
        if (payers.size() > 1) {
            if (alreadyPaid) {
                return false;
            }
        }
        String valid = sa.getParamOrDefault("ValidCards", "");

        CardCollection ailist = CardLists.getValidCards(payer.getCardsIn(ZoneType.Battlefield), valid, source.getController(), source, sa);
        ailist = CardLists.filter(ailist, predicate);

        if (ailist.isEmpty()) {
            return false;
        }

        if (cost.hasSpecificCostType(CostDamage.class)) {
            if (!payer.canLoseLife()) {
                return false;
            }
            final CostDamage pay = cost.getCostPartByType(CostDamage.class);
            int realDamage = ComputerUtilCombat.predictDamageTo(payer, pay.getAbilityAmount(sa), source, false);
            if (realDamage > payer.getLife()) {
                return false;
            }
            if (realDamage > ailist.size() * 3) { // three life points per one creature
                return false;
            }
        }

        return super.willPayUnlessCost(payer, sa, cost, alreadyPaid, payers);
    }
}