package forge.ai.ability;

import com.google.common.collect.Lists;
import forge.ai.*;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.*;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseHandler;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.PlayerPredicates;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.trigger.Trigger;
import forge.game.trigger.TriggerType;
import forge.game.zone.MagicStack;
import forge.game.zone.ZoneType;
import forge.util.Aggregates;
import forge.util.IterableUtil;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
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
        // Akiri, Fearless Voyager: only worth {W} to save an equipped creature, and not again while one is still on the stack
        if (unattachesToProtect(sa) && (isOwnAbilityOnTop(ai, sa.getHostCard())
                || !IterableUtil.any(ai.getCreaturesInPlay(), c -> canBeSavedByUnattaching(ai, sa, c)))) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        final String perCard = perCardProblem(ai, sa);
        if (perCard != null) {
            return new AiAbilityDecision(0, AiPlayDecision.CantPlayAi);
        }
        return new AiAbilityDecision(100, AiPlayDecision.WillPlay);
    }

    // cards whose choice has no AI logic of its own and would be played at every priority: why to hold back, or null
    private static String perCardProblem(final Player ai, final SpellAbility sa) {
        final Card host = sa.getHostCard();
        if (host == null) {
            return null;
        }
        final Game game = ai.getGame();
        if ("Koh, the Face Stealer".equals(host.getName())) {
            // 1 life for each choice: hold while the current one is useful, or while no exiled creature would be
            if (ai.getLife() <= 10 || IterableUtil.any(host.getChosenCards(), ChooseCardAi::givesKohAbilities)) {
                return "koh-already-chosen";
            }
            final CardCollection exiled = CardLists.getValidCards(game.getCardsIn(ZoneType.Exile), "Creature.ExiledWithSource", ai, host, sa);
            return IterableUtil.any(exiled, ChooseCardAi::givesKohAbilities) ? null : "koh-nothing-to-take";
        }
        if ("Urza's Sylex".equals(host.getName())) {
            // everything but six lands each goes: only when the opponents lose clearly more than the AI and its allies do
            int ourLoss = 0;
            int theirLoss = 0;
            for (final Player p : game.getPlayers()) {
                final int loss = sylexLoss(p, host);
                if (p.isOpponentOf(ai)) {
                    theirLoss += loss;
                } else {
                    ourLoss += loss;
                }
            }
            return theirLoss > ourLoss * 3 / 2 + 5 ? null : "sylex-loses-more";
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

    // what Urza's Sylex takes from this player: nonland permanents, and the lands beyond the six they keep
    private static int sylexLoss(final Player p, final Card sylex) {
        final CardCollection destroyed = CardLists.filter(p.getCardsIn(ZoneType.Battlefield),
                c -> !c.equals(sylex) && !c.hasKeyword(Keyword.INDESTRUCTIBLE));
        final int excessLands = Math.min(CardLists.count(destroyed, CardPredicates.LANDS), p.getLandsInPlay().size() - 6);
        return ComputerUtilCard.evaluatePermanentList(CardLists.filter(destroyed, c -> !c.isLand()))
                + 2 * Math.max(0, excessLands);
    }

    // whether Koh would get an activated or triggered ability it can use from this card
    private static boolean givesKohAbilities(final Card card) {
        for (final SpellAbility ab : card.getSpellAbilities()) {
            if (ab.isActivatedAbility() && !ab.isManaAbility() && ab.getRestrictions().getZone() == ZoneType.Battlefield) {
                return true;
            }
        }
        for (final Trigger t : card.getTriggers()) {
            // entering or being cast has already happened to Koh
            final boolean self = "Card.Self".equals(t.getParam("ValidCard"));
            final boolean spent = self && (t.getMode() == TriggerType.SpellCast
                    || t.getMode() == TriggerType.ChangesZone && "Battlefield".equals(t.getParam("Destination")));
            if (!spent && t.getParamOrDefault("TriggerZones", "Battlefield").contains("Battlefield")) {
                return true;
            }
        }
        return false;
    }

    // whether indestructible saves this equipped creature from a threat on the stack or in combat
    private static boolean canBeSavedByUnattaching(final Player ai, final SpellAbility sa, final Card c) {
        if (!c.isEquipped() || c.hasKeyword(Keyword.INDESTRUCTIBLE)) {
            return false;
        }
        // blocks are not known earlier, and combat damage has been dealt later
        final PhaseHandler ph = ai.getGame().getPhaseHandler();
        final boolean beforeDamage = ph.is(PhaseType.COMBAT_DECLARE_BLOCKERS) || ph.is(PhaseType.COMBAT_FIRST_STRIKE_DAMAGE);
        // threat prediction only counts destroy effects for a saviour that is itself the pump
        SpellAbility pump = sa;
        while (pump.getApi() != ApiType.Pump) {
            pump = pump.getSubAbility();
        }
        // indestructible does not save from zero toughness: some Equipment has to be able to come off
        return ComputerUtil.predictCreatureWillDieThisTurn(ai, c, pump, !beforeDamage)
                && IterableUtil.any(c.getEquippedBy(), e -> survivesWithout(c, e));
    }

    // whether toughness is left without this Equipment, worked out from the recorded bonuses so the game is not touched
    private static boolean survivesWithout(final Card creature, final Card equipment) {
        boolean changesWhatItIs = false;
        final List<String> granted = new ArrayList<>();
        for (final StaticAbility st : equipment.getStaticAbilities()) {
            // base toughness from the Equipment: what is left underneath is not recorded
            if (st.hasParam("SetPower") || st.hasParam("SetToughness")) {
                return false;
            }
            for (final String keyword : st.getParamOrDefault("AddKeyword", "").split(" & ")) {
                if (!keyword.isEmpty()) {
                    granted.add(keyword.split(":")[0].toLowerCase(Locale.ROOT));
                }
            }
            changesWhatItIs |= st.hasParam("AddType") || st.hasParam("AddAllCreatureTypes") || st.hasParam("AddColor") || st.hasParam("SetColor");
        }
        // with power and toughness switched, it is the power bonuses that make up toughness
        final boolean switched = creature.getAmountOfKeyword("CARDNAME's power and toughness are switched") % 2 != 0;
        final CardCollection sources = new CardCollection(creature.getGame().getCardsIn(ZoneType.Battlefield));
        sources.addAll(creature.getGame().getCardsIn(ZoneType.Command));

        int toughness = creature.getNetToughness();
        for (final Card source : sources) {
            for (final StaticAbility st : source.getStaticAbilities()) {
                int bonus = 0;
                for (final Pair<Integer, Integer> boost : creature.getPTBoostTable().column((long) st.getId()).values()) {
                    bonus += switched ? boost.getLeft() : boost.getRight();
                }
                if (source.equals(equipment)) {
                    toughness -= bonus;
                } else if (changesWhatItIs || mayNeedEquipment(st, creature, granted)) {
                    // assume the worst: the bonus goes too
                    toughness -= Math.max(0, bonus);
                }
            }
        }
        return toughness > 0;
    }

    // whether a bonus could depend on the Equipment being worn (Kemba) or on a keyword it grants (Favorable Winds)
    private static boolean mayNeedEquipment(final StaticAbility st, final Card creature, final List<String> granted) {
        final String amounts = (st.getSVar(st.getParamOrDefault("AddPower", "")) + st.getSVar(st.getParamOrDefault("AddToughness", ""))
                + st.getSVar(st.getParamOrDefault("CheckSVar", ""))).toLowerCase(Locale.ROOT);
        final String all = amounts + st.getMapParams().values().toString().toLowerCase(Locale.ROOT);
        if (IterableUtil.any(granted, keyword -> all.contains("with" + keyword) || all.contains("haskeyword" + keyword))) {
            return true;
        }
        // another Equipment on the creature speaks of "equipped" but stays, unless its amount counts Equipment
        final boolean otherEquipment = st.getHostCard().isEquipment() && creature.equals(st.getHostCard().getEquipping());
        final String text = otherEquipment ? amounts : all;
        return text.contains("equip") || text.contains("attach") || text.contains("modified");
    }

    private static boolean isOwnAbilityOnTop(final Player ai, final Card host) {
        final MagicStack stack = ai.getGame().getStack();
        if (stack.isEmpty() || stack.isResolving()) {
            return false;
        }
        final SpellAbility top = stack.peekAbility();
        return host.equals(top.getHostCard()) && ai.equals(top.getActivatingPlayer()) && top.isActivatedAbility();
    }

    private static boolean destroysTheChosen(final SpellAbility sa) {
        for (SpellAbility node = sa; node != null; node = node.getSubAbility()) {
            if (node.getApi() == ApiType.Destroy) {
                return true;
            }
        }
        return false;
    }

    // takes an Equipment off a creature and gives it indestructible (Akiri, Fearless Voyager)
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
        if (unattachesToProtect(sa) && IterableUtil.all(options, CardPredicates.CREATURES)) {
            // the creature (not the Equipment): only one in danger, or none at all if the threat is gone
            choice = ComputerUtilCard.getBestCreatureAI(CardLists.filter(options, c -> canBeSavedByUnattaching(ai, sa, c)));
        } else if (unattachesToProtect(sa) && IterableUtil.all(options, Card::isEquipment)) {
            choice = ComputerUtilCard.getBestAI(CardLists.filter(options, e -> survivesWithout(e.getEquipping(), e)));
        } else if ("Koh, the Face Stealer".equals(host.getName())) {
            final CardCollection useful = CardLists.filter(options, ChooseCardAi::givesKohAbilities);
            choice = ComputerUtilCard.getBestAI(useful.isEmpty() ? options : useful);
        } else if (logic.isEmpty()) {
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
