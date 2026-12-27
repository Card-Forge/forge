package forge.ai.ability;

import com.google.common.collect.Lists;
import forge.ai.*;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerPredicates;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.IterableUtil;

import java.util.List;
import java.util.Map;

public class ChooseCardAi extends SpellAbilityAi {

    /**
     * The rest of the logic not covered by the canPlayAI template is defined here
     */
    /**
     * The creature is already named by an effect this permanent made (Forcefield): paying again for the same creature
     * protects nothing more, it only empties the lands.
     */
    private static boolean alreadyShielded(final Card source, final Card creature) {
        if (source == null) {
            return false;
        }
        for (final Card e : source.getGame().getCardsIn(ZoneType.Command)) {
            if (e.getEffectSource() == source && e.getChosenCards().contains(creature)) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected AiAbilityDecision checkApiLogic(final Player ai, final SpellAbility sa) {
        if (sa.usesTargeting()) {
            sa.resetTargets();
            // search targetable Opponents
            final List<Player> oppList = ai.getOpponents().filter(PlayerPredicates.isTargetableBy(sa));

            if (oppList.isEmpty()) {
                return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
            }

            sa.getTargets().add(oppList.get(0));
        }
        if (unattachesToProtect(sa)) {
            // Akiri, Fearless Voyager: the equipment comes off and the creature is tapped to make it indestructible, which is
            // only worth {W} for an equipped creature that is about to be destroyed (not for every priority with spare mana)
            for (final Card c : ai.getCreaturesInPlay()) {
                if (c.isEquipped() && ComputerUtil.predictThreatenedObjects(ai, null, true).contains(c)) {
                    return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
                }
            }
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        final String perCard = perCardProblem(ai, sa);
        if (perCard != null) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    /**
     * Cards whose ability is a choice with no AI logic of its own, which the default above would play at every priority
     * (or at a moment that hurts the AI): the one reason to hold it back, or null.
     */
    private static String perCardProblem(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null) {
            return null;
        }
        final Game game = ai.getGame();
        if ("Koh, the Face Stealer".equals(host.getName())) {
            // 1 life for each choice: one is enough to take the abilities of a creature that has some, and none is needed
            // while the creatures it exiled have nothing to take
            if (host.hasChosenCard() || ai.getLife() <= 10) {
                return "koh-already-chosen";
            }
            for (final Card c : CardLists.getValidCards(game.getCardsIn(ZoneType.Exile), "Creature.ExiledWithSource", ai, host, sa)) {
                for (final SpellAbility ab : c.getSpellAbilities()) {
                    if (ab.isActivatedAbility() && !ab.isManaAbility()) {
                        return null;
                    }
                }
                if (!c.getTriggers().isEmpty()) {
                    return null;
                }
            }
            return "koh-nothing-to-take";
        }
        if ("Urza's Sylex".equals(host.getName())) {
            // everything but six lands each goes: only when the opponents lose clearly more than the AI does
            final CardCollection mine = new CardCollection();
            final CardCollection theirs = new CardCollection();
            for (final Card c : game.getCardsIn(ZoneType.Battlefield)) {
                if (c.isLand() || c.equals(host)) {
                    continue;
                }
                if (c.getController().equals(ai)) {
                    mine.add(c);
                } else if (c.getController().isOpponentOf(ai)) {
                    theirs.add(c);
                }
            }
            return ComputerUtilCard.evaluatePermanentList(theirs) > ComputerUtilCard.evaluatePermanentList(mine) * 3 / 2 + 100
                    ? null : "sylex-loses-more";
        }
        if (sa.hasParam("AtRandom") && sa.getParamOrDefault("Choices", "").contains("attackedThisTurn") && destroysTheChosen(sa)) {
            // Metzali, Tower of Triumph: the creature that is destroyed is chosen at random, so every creature that attacked
            // this turn must be one the AI is glad to lose, that is an opponent's
            final CardCollection choices = CardLists.getValidCards(game.getCardsIn(ZoneType.Battlefield), sa.getParam("Choices"), ai, host, sa);
            if (choices.isEmpty()) {
                return "nothing-attacked";
            }
            for (final Card c : choices) {
                if (!c.getController().isOpponentOf(ai)) {
                    return "could-destroy-its-own";
                }
            }
        }
        return null;
    }

    private static boolean destroysTheChosen(final SpellAbility sa) {
        for (SpellAbility node = sa; node != null; node = node.getSubAbility()) {
            if (node.getApi() == ApiType.Destroy) {
                return true;
            }
        }
        return false;
    }

    /** An ability that takes an equipment off a creature and gives it indestructible (Akiri, Fearless Voyager). */
    private static boolean unattachesToProtect(final SpellAbility sa) {
        boolean unattach = false;
        boolean indestructible = false;
        for (SpellAbility node = sa; node != null; node = node.getSubAbility()) {
            unattach |= node.getApi() == ApiType.Unattach;
            indestructible |= node.getApi() == ApiType.Pump && node.getParamOrDefault("KW", "").contains("Indestructible");
        }
        return unattach && indestructible;
    }

    /**
     * Checks if the AI will play a SpellAbility with the specified AiLogic
     */
    @Override
    protected boolean checkAiLogic(final Player ai, final SpellAbility sa, final String aiLogic) {
        final Card host = sa.getHostCard();
        final Game game = ai.getGame();

        List<ZoneType> choiceZone;
        if (sa.hasParam("ChoiceZone")) {
            choiceZone = ZoneType.listValueOf(sa.getParam("ChoiceZone"));
        } else {
            choiceZone = Lists.newArrayList(ZoneType.Battlefield);
        }
        CardCollectionView choices = game.getCardsIn(choiceZone);

        if (sa.hasParam("Choices")) {
            choices = CardLists.getValidCards(choices, sa.getParam("Choices"), host.getController(), host, sa);
        }
        if ("Chooser".equals(sa.getParam("ControlledByPlayer"))) {
            choices = CardLists.filterControlledBy(choices, ai.getOpponents());
        }

        if (aiLogic.equals("AtLeast1") || aiLogic.equals("OppPreferred")) {
            return !choices.isEmpty();
        } else if (aiLogic.equals("AtLeast2") || aiLogic.equals("BestBlocker")) {
            return choices.size() >= 2;
        } else if (aiLogic.equals("Clone")) {
            final String filter = "Permanent.YouDontCtrl,Permanent.nonLegendary";
            choices = CardLists.getValidCards(choices, filter, host.getController(), host, sa);
            return !choices.isEmpty();
        } else if (aiLogic.equals("Never")) {
            return false;
        } else if (aiLogic.equals("NeedsPrevention")) {
            if (!game.getPhaseHandler().is(PhaseType.COMBAT_DECLARE_BLOCKERS)) {
                return false;
            }
            final Combat combat = game.getCombat();
            choices = CardLists.filter(choices, c -> {
                if (!combat.isAttacking(c, ai) || !combat.isUnblocked(c) || alreadyShielded(host, c)) {
                    return false;
                }
                int ref = ComputerUtilAbility.getAbilitySourceName(sa).equals("Forcefield") ? 1 : 0;
                return ComputerUtilCombat.damageIfUnblocked(c, ai, combat, true) > ref;
            });
            return !choices.isEmpty();
        } else if (aiLogic.equals("Ashiok")) {
            final int loyalty = host.getCounters(CounterEnumType.LOYALTY) - 1;
            for (int i = loyalty; i >= 0; i--) {
                sa.setXManaCostPaid(i);
                choices = game.getCardsIn(choiceZone);
                choices = CardLists.getValidCards(choices, sa.getParam("Choices"), host.getController(), host, sa);
                if (!choices.isEmpty()) {
                    return true;
                }
            }

            return !choices.isEmpty();
        } else if (aiLogic.equals("RandomNonLand")) {
            return !CardLists.getValidCards(choices, "Card.nonLand", host.getController(), host, sa).isEmpty();
        } else if (aiLogic.equals("Duneblast")) {
            CardCollection aiCreatures = ai.getCreaturesInPlay();
            CardCollection oppCreatures = AiAttackController.choosePreferredDefenderPlayer(ai).getCreaturesInPlay();
            aiCreatures = CardLists.getNotKeyword(aiCreatures, Keyword.INDESTRUCTIBLE);
            oppCreatures = CardLists.getNotKeyword(oppCreatures, Keyword.INDESTRUCTIBLE);

            // Use it as a wrath, when the human creatures threat the ai's life
            if (aiCreatures.isEmpty() && ComputerUtilCombat.sumDamageIfUnblocked(oppCreatures, ai) >= ai.getLife()) {
                return true;
            }

            Card chosen = ComputerUtilCard.getBestCreatureAI(aiCreatures);
            aiCreatures.remove(chosen);
            int minGain = 200;

            return (ComputerUtilCard.evaluateCreatureList(aiCreatures) + minGain) < ComputerUtilCard
                    .evaluateCreatureList(oppCreatures);
        } else if (aiLogic.equals("OwnCard")) {
            CardCollectionView ownChoices = CardLists.filter(choices, CardPredicates.isController(ai));
            if (ownChoices.isEmpty()) {
                ownChoices = CardLists.filter(choices, CardPredicates.isControlledByAnyOf(ai.getAllies()));
            }
            return !ownChoices.isEmpty();
        } else if (aiLogic.equals("GoodCreature")) {
            for (Card choice : choices) {
                if (choice.isCreature() && ComputerUtilCard.evaluateCreature(choice) >= 250) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    @Override
    public AiAbilityDecision chkDrawback(Player ai, SpellAbility sa) {
        if (sa.hasParam("AILogic") && !checkAiLogic(ai, sa, sa.getParam("AILogic"))) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }

        return checkApiLogic(ai, sa);
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityAi#chooseSingleCard(forge.card.spellability.SpellAbility, java.util.List, boolean)
     */
    @Override
    public Card chooseSingleCard(final Player ai, final SpellAbility sa, Iterable<Card> options, boolean isOptional, Player targetedPlayer, Map<String, Object> params) {
        final Card host = sa.getHostCard();
        final Player ctrl = host.getController();
        String logic = sa.getParamOrDefault("AILogic", "");
        if (logic.contains("NotSelf")) {
            CardCollection opt = (CardCollection) options;
            if (opt.contains(host)) {
                opt.remove(host);
            }
            options = opt;
            logic = logic.replace("NotSelf", "");
        }
        Card choice = null;
        if (logic.isEmpty()) {
            // Base Logic is choose "best"
            choice = ComputerUtilCard.getBestAI(options);
        } else if ("WorstCard".equals(logic)) {
            choice = ComputerUtilCard.getWorstAI(options);
        } else if ("OwnCard".equals(logic)) {
            CardCollectionView ownChoices = CardLists.filter(options, CardPredicates.isController(ai));
            if (ownChoices.isEmpty()) {
                ownChoices = CardLists.filter(options, CardPredicates.isControlledByAnyOf(ai.getAllies()));
            }
            choice = ComputerUtilCard.getBestAI(ownChoices);
        } else if ("BestBlocker".equals(logic)) {
            if (IterableUtil.any(options, CardPredicates.UNTAPPED)) {
                options = CardLists.filter(options, CardPredicates.UNTAPPED);
            }
            choice = ComputerUtilCard.getBestCreatureAI(options);
        } else if ("Clone".equals(logic)) {
            final String filter = "Permanent.YouDontCtrl,Permanent.nonLegendary";
            CardCollection newOptions = CardLists.getValidCards(options, filter, ctrl, host, sa);
            if (!newOptions.isEmpty()) {
                options = newOptions;
            }
            choice = ComputerUtilCard.getBestAI(options);
        } else if ("RandomNonLand".equals(logic)) {
            options = CardLists.getValidCards(options, "Card.nonLand", host.getController(), host, sa);
            choice = Aggregates.random(options);
        } else if ("NeedsPrevention".equals(logic)) {
            final Game game = ai.getGame();
            final Combat combat = game.getCombat();
            CardCollectionView better = CardLists.filter(options, c -> {
                if (combat == null || !combat.isAttacking(c, ai) || !combat.isUnblocked(c)
                        || alreadyShielded(sa.getHostCard(), c)) {
                    return false;
                }
                int ref = ComputerUtilAbility.getAbilitySourceName(sa).equals("Forcefield") ? 1 : 0;
                return ComputerUtilCombat.damageIfUnblocked(c, ai, combat, true) > ref;
            });
            if (!better.isEmpty()) {
                choice = ComputerUtilCard.getBestAI(better);
            } else {
                choice = ComputerUtilCard.getBestAI(options);
            }
        } else if ("OppPreferred".equals(logic)) {
            CardCollectionView oppControlled = CardLists.filterControlledBy(options, ai.getOpponents());
            if (!oppControlled.isEmpty()) {
                choice = ComputerUtilCard.getBestAI(oppControlled);
            } else if (!isOptional) {
                CardCollectionView aiControlled = CardLists.filterControlledBy(options, ai);
                choice = ComputerUtilCard.getWorstAI(aiControlled);
            }
        } else if ("LowestCMCCreature".equals(logic)) {
            CardCollection creats = CardLists.filter(options, CardPredicates.CREATURES);
            creats = CardLists.filterToughness(creats, 1);
            if (creats.isEmpty()) {
                choice = ComputerUtilCard.getWorstAI(options);
            } else {
                creats.sort(CardLists.CmcComparator);
                choice = creats.get(0);
            }
        } else if ("NegativePowerFirst".equals(logic)) {
            Card lowest = Aggregates.itemWithMin(options, Card::getNetPower);
            if (lowest.getNetPower() <= 0) {
                choice = lowest;
            } else {
                choice = ComputerUtilCard.getBestCreatureAI(options);
            }
        } else if ("TangleWire".equals(logic)) {
            CardCollectionView betterList = CardLists.filter(options, c -> {
                if (c.isCreature()) {
                    return false;
                }
                for (SpellAbility sa1 : c.getAllSpellAbilities()) {
                    if (sa1.getPayCosts().hasTapCost()) {
                        return false;
                    }
                }
                return true;
            });
            if (!betterList.isEmpty()) {
                choice = betterList.get(0);
            } else {
                choice = ComputerUtilCard.getWorstPermanentAI(options, false, false, false, false);
            }
        } else if ("Duneblast".equals(logic)) {
            CardCollectionView aiCreatures = ai.getCreaturesInPlay();
            aiCreatures = CardLists.getNotKeyword(aiCreatures, Keyword.INDESTRUCTIBLE);

            if (aiCreatures.isEmpty()) {
                return null;
            }

            Card chosen = ComputerUtilCard.getBestCreatureAI(aiCreatures);
            return chosen;
        } else if ("OrzhovAdvokist".equals(logic)) {
            // the counters are taken unless the attack they cost is worth making (against the controller of the card)
            if (forge.ai.AttackRestrictionDeal.worthTaking(ai, sa.getHostCard().getController())) {
                choice = ComputerUtilCard.getBestAI(options);
                // TODO: would also be nice to take the counters if not in a good position to attack anyway
                //  – might also be good to do a separate AI for Noble Heritage
            }
        } else if ("Phylactery".equals(logic)) {
            CardCollection aiArtifacts = CardLists.filter(ai.getCardsIn(ZoneType.Battlefield), CardPredicates.ARTIFACTS);
            CardCollection indestructibles = CardLists.filter(aiArtifacts, CardPredicates.hasKeyword(Keyword.INDESTRUCTIBLE));
            CardCollection nonCreatures = CardLists.filter(aiArtifacts, CardPredicates.NON_CREATURES);
            CardCollection creatures = CardLists.filter(aiArtifacts, CardPredicates.CREATURES);
            if (!indestructibles.isEmpty()) {
                // Choose the worst (smallest) indestructible artifact so that the opponent would have to waste
                // removal on something unpreferred
                choice = ComputerUtilCard.getWorstAI(indestructibles);
            } else if (!nonCreatures.isEmpty()) {
                // The same as above, but for non-indestructible non-creature artifacts (they can't die in combat)
                choice = ComputerUtilCard.getWorstAI(nonCreatures);
            } else if (!creatures.isEmpty()) {
                // Choose the best (hopefully the fattest, whatever) creature so that hopefully it won't die too easily
                choice = ComputerUtilCard.getBestAI(creatures);
            }
        } else if ("NextTurnAttacker".equals(logic)) {
            choice = ComputerUtilCard.getBestCreatureToAttackNextTurnAI(ai, options);
        } else {
            choice = ComputerUtilCard.getBestAI(options);
            System.err.println("Bad ChooseCard AILogic value for " + host.getName() + " - reverting to default");
        }
        return choice;
    }
}
