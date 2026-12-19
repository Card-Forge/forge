package forge.game.ability.effects;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.game.PlanarDice;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.cost.Cost;
import forge.game.event.GameEventRollDice;
import forge.game.event.GameEventRollDie;
import forge.game.player.Player;
import forge.game.player.PlayerCollection;
import forge.game.player.PlayerController;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.game.trigger.TriggerType;
import forge.util.Lang;
import forge.util.Localizer;
import forge.util.MyRandom;
import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.function.Consumer;

import static forge.game.staticability.StaticAbilityMode.RollDiceIncrement;
import static forge.game.staticability.StaticAbilityMode.RollDiceReplace;
import static forge.game.staticability.StaticAbilityMode.RollDiceReroll;

public class RollDiceEffect extends SpellAbilityEffect {

    public static String makeFormatedDescription(SpellAbility sa) {
        StringBuilder sb = new StringBuilder();
        final String key = "ResultSubAbilities";
        if (sa.hasParam(key)) {
            String [] diceAbilities = sa.getParam(key).split(",");
            for (String ab : diceAbilities) {
                String [] kv = ab.split(":");
                String desc = sa.getAdditionalAbility(kv[0]).getDescription();
                if (!desc.isEmpty()) {
                    sb.append("\n").append(desc);
                }
            }
        }

        return sb.toString();
    }

    public static class DieRollResult {
        private int index;
        private int naturalValue;
        private int modifiedValue;
        private int sides;
        private Player player;
        private PlanarDice planarDice;

        public DieRollResult(int index, int naturalValue, int modifiedValue, int sides, Player player) {
            this.index =index;
            this.naturalValue = naturalValue;
            this.modifiedValue = modifiedValue;
            this.sides = sides;
            this.player = player;
        }

        public DieRollResult(PlanarDice planarDice, Player player) {
            this.planarDice = planarDice;
            this.player = player;
            this.sides = 6;
        }

        public int getIndex() {
            return index;
        }

        public void setIndex(int index) {
            this.index = index;
        }

        public Player getPlayer() {
            return player;
        }

        public void setPlayer(Player player) {
            this.player = player;
        }

        public int getNaturalValue() {
            return naturalValue;
        }
        public int getModifiedValue() {
            return modifiedValue;
        }

        public void setNaturalValue(int naturalValue) {
            this.naturalValue = naturalValue;
        }
        public void setModifiedValue(int modifiedValue) {
            this.modifiedValue = modifiedValue;
        }

        public int getSides() {
            return sides;
        }

        public void setSides(int sides) {
            this.sides = sides;
        }

        public PlanarDice getPlanarDice() { return planarDice; }
        public void setPlanarDice (PlanarDice planarDice) { this.planarDice = planarDice; }

        public boolean equals(Object otherResult) {
            return otherResult instanceof DieRollResult && this.index == ((DieRollResult) otherResult).index;
        }

        @Override
        public String toString() {
            return planarDice != null ? planarDice.toString() : String.valueOf(modifiedValue);
        }
    }

    public static List<DieRollResult> getResultsList(List<Integer> naturalResults, int sides, Player player) {
        List<DieRollResult> results = new ArrayList<>();
        for (int i = 0; i < naturalResults.size(); i++) {
            int r = naturalResults.get(i);
            results.add(new DieRollResult(i, r, r, sides, player));
        }
        return results;
    }

    public static List<Integer> getNaturalResults(List<DieRollResult> results) {
        List<Integer> naturalResults = new ArrayList<>();
        for (DieRollResult r : results) {
            naturalResults.add(r.getNaturalValue());
        }
        return naturalResults;
    }

    public static List<Integer> getFinalResults(List<DieRollResult> results) {
        List<Integer> naturalResults = new ArrayList<>();
        for (DieRollResult r : results) {
            naturalResults.add(r.getModifiedValue());
        }
        return naturalResults;
    }

    public static List<Integer> getFinalResults(List<DieRollResult> results, Player player) {
        List<Integer> naturalResults = new ArrayList<>();
        for (DieRollResult r : results) {
            if (r.getPlayer().equals(player)) {
                naturalResults.add(r.getModifiedValue());
            }
        }
        return naturalResults;
    }

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#getStackDescription(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected String getStackDescription(SpellAbility sa) {
        final PlayerCollection player = getTargetPlayers(sa);

        if(sa.hasParam("ToVisitYourAttractions")) {
            if (player.size() == 1 && player.get(0).equals(sa.getActivatingPlayer()))
                return "Roll to Visit Your Attractions.";
            else
                return String.format("%s %s to visit their Attractions.", Lang.joinHomogenous(player), Lang.joinVerb(player, "roll"));
        }

        StringBuilder stringBuilder = new StringBuilder();
        if (player.size() == 1 && player.get(0).equals(sa.getActivatingPlayer())) {
            stringBuilder.append("Roll ");
        } else {
            stringBuilder.append(player).append(" rolls ");
        }
        stringBuilder.append(sa.getParamOrDefault("Amount", "a")).append(" d");
        stringBuilder.append(sa.getParamOrDefault("Sides", "6"));
        if (sa.hasParam("IgnoreLower")) {
            stringBuilder.append(" and ignore the lower roll");
        }
        stringBuilder.append(".");
        return stringBuilder.toString();
    }

    public static int rollDiceForPlayer(SpellAbility sa, Player player, int amount, int sides) {
        boolean toVisitAttractions = sa != null && sa.hasParam("ToVisitYourAttractions");
        return rollDiceForPlayer(sa, player, amount, sides, 0, 0, null, toVisitAttractions);
    }
    public static int rollDiceForPlayerToVisitAttractions(Player player) {
        return rollDiceForPlayer(null, player, 1, 6, 0, 0, null, true);
    }
    private static int rollDiceForPlayer(SpellAbility sa, Player player, int amount, int sides, int ignore, int modifier, List<Integer> rollsResult, boolean toVisitAttractions) {
        if (amount == 0) {
            return 0;
        }

        Map<Player, Integer> ignoreChosenMap = Maps.newHashMap();
        Set<Card> dicePTExchanges = new HashSet<>();

        List<Integer> ignored = new ArrayList<>();
        List<Integer> naturalRolls = rollAction(amount, sides, ignore, ignored, ignoreChosenMap, dicePTExchanges, player);

        if (sa != null && sa.hasParam("UseHighestRoll")) {
            naturalRolls.subList(0, naturalRolls.size() - 1).clear();
        }
        List<DieRollResult> resultsList = getResultsList(naturalRolls, sides, player);
        List<StaticAbility> modsUsed = new ArrayList<>();

        // Reroll Phase:
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            List<StaticAbility> canRerollDice = StaticAbilityRollDiceMod.getDiceRerollAbilities(player, p, resultsList);
            StringBuilder sb = new StringBuilder();
            if (!canRerollDice.isEmpty()) {
                String rollResults = StringUtils.join(getNaturalResults(resultsList), ", ");
                String resultMessage = toVisitAttractions ? "lblAttractionRollResult" : "lblPlayerRolledResult";
                sb.append(Localizer.getInstance().getMessage(resultMessage, player, rollResults));
                p.getController().notifyOfValue(sa, player, sb.toString());
            }
            String message = Localizer.getInstance().getMessage("lblChooseRerollCard");
            doModifications(message, resultsList, RollDiceReroll, player, p, modsUsed);
        }

        // Modification Phase:
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            String message = Localizer.getInstance().getMessage("lblChooseRollIncrementCard");
            doModifications(message, resultsList, RollDiceIncrement, player, p, modsUsed);
        }

        // Socketed Sprocketer
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            String message = Localizer.getInstance().getMessage("lblChooseRollIncrementCard");
            doModifications(message, resultsList, RollDiceReplace, player, p, modsUsed);
        }

        // Vedalken Exchange
        CardCollection vedalkenSwaps = new CardCollection(dicePTExchanges);
        if (!vedalkenSwaps.isEmpty()) {
            DieRollResult rollToSwap;
            do {
                rollToSwap = player.getController().chooseRollToSwap(resultsList);
                if (rollToSwap == null) {break;}

                String message = Localizer.getInstance().getMessage("lblChooseCardToDiceSwap", rollToSwap.getModifiedValue());
                Card c = player.getController().chooseSingleEntityForEffect(vedalkenSwaps, sa, message, null);
                int cPower = c.getCurrentPower();
                int cToughness = c.getCurrentToughness();
                String labelPower = Localizer.getInstance().getMessage("lblPower");
                String labelToughness = Localizer.getInstance().getMessage("lblToughness");
                List<String> choices = Arrays.asList(labelPower, labelToughness);
                String powerOrToughness = player.getController().chooseRollSwapValue(choices, rollToSwap.getModifiedValue(), cPower, cToughness);
                if (powerOrToughness != null) {
                    int tempRollValue = rollToSwap.getModifiedValue();
                    if (powerOrToughness.equals(labelPower)) {
                        rollToSwap.setModifiedValue(cPower);
                        c.addNewPT(tempRollValue, cToughness, player.getGame().getNextTimestamp(), 0);
                    } else if (powerOrToughness.equals(labelToughness)) {
                        rollToSwap.setModifiedValue(cToughness);
                        c.addNewPT(cPower, tempRollValue, player.getGame().getNextTimestamp(), 0);
                    } else {
                        throw new IllegalStateException("Unexpected value: " + powerOrToughness);
                    }
                    vedalkenSwaps.remove(c);
                }
            } while (!vedalkenSwaps.isEmpty());
        }

        //Notify of results
        if (amount > 0) {
            StringBuilder sb = new StringBuilder();
            String rollResults = StringUtils.join(getFinalResults(resultsList), ", ");
            String resultMessage = toVisitAttractions ? "lblAttractionRollResult" : "lblPlayerRolledResult";
            sb.append(Localizer.getInstance().getMessage(resultMessage, player, rollResults));
            if (!ignored.isEmpty()) {
                sb.append("\r\n").append(Localizer.getInstance().getMessage("lblIgnoredRolls",
                        StringUtils.join(ignored, ", ")));
            }
            if (!modsUsed.isEmpty()) {
                sb.append("\r\n").append(Localizer.getInstance().getMessage("lblNaturalRolls",
                        StringUtils.join(getNaturalResults(resultsList), ", ")));
            }
            player.getGame().getAction().notifyOfValue(sa, player, sb.toString(), null);
            player.addDieRollThisTurn(getFinalResults(resultsList));
        }

        List<Integer> rolls = Lists.newArrayList();
        int oddResults = 0;
        int evenResults = 0;
        int differentResults = 0;
        int countMaxRolls = 0;
        for (DieRollResult i : resultsList) {
            int naturalRoll = i.getNaturalValue();
            final int modifiedRoll = i.getModifiedValue() + modifier;

            i.setModifiedValue(modifiedRoll);

            if (!rolls.contains(modifiedRoll)) {
                differentResults++;
            }
            rolls.add(modifiedRoll);
            if (modifiedRoll % 2 == 0) {
                evenResults++;
            } else {
                oddResults++;
            }
            if (naturalRoll == sides) {
                countMaxRolls++;
            }
        }
        if (sa != null) {
            if (sa.hasParam("EvenOddResults")) {
                sa.setSVar("EvenResults", Integer.toString(evenResults));
                sa.setSVar("OddResults", Integer.toString(oddResults));
            }
            if (sa.hasParam("DifferentResults")) {
                sa.setSVar("DifferentResults", Integer.toString(differentResults));
            }
            if (sa.hasParam("MaxRollsResults")) {
                sa.setSVar("MaxRolls", Integer.toString(countMaxRolls));
            }
        }
        SpellAbility sourceSA = sa != null ? sa.getRootAbility() : null;
        int rollNum = 1;
        for (DieRollResult roll : resultsList) {
            Player p = roll.getPlayer();
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
            runParams.put(AbilityKey.Sides, sides);
            runParams.put(AbilityKey.Result, roll.getModifiedValue());
            runParams.put(AbilityKey.NaturalResult, roll.getNaturalValue());
            runParams.put(AbilityKey.RolledToVisitAttractions, toVisitAttractions);
            runParams.put(AbilityKey.Number, p.getNumRollsThisTurn() - amount + rollNum);
            runParams.put(AbilityKey.SourceSA, sourceSA);
            p.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDie, runParams, false);
            rollNum++;
        }
        for (Player p: player.getGame().getPlayersInTurnOrder(player)) {
            List<Integer> finalResultsForPlayer = getFinalResults(resultsList, p);
            if (finalResultsForPlayer.isEmpty()) continue;
            final Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(p);
            runParams.put(AbilityKey.Sides, sides);
            runParams.put(AbilityKey.Result, finalResultsForPlayer);
            runParams.put(AbilityKey.RolledToVisitAttractions, toVisitAttractions);
            runParams.put(AbilityKey.SourceSA, sourceSA);
            p.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDieOnce, runParams, false);
        }
        List<Integer> finalResults;
        if (rollsResult != null) {
            rollsResult.addAll(getFinalResults(resultsList));
            finalResults = rollsResult;
        } else {
            finalResults = getFinalResults(resultsList);
        }
        return finalResults.stream().reduce(0, Integer::sum);
    }

    /**
     * Performs the dice rolling action with support for replacements, ignoring rolls, and tracking results.
     *
     * @param amount          number of dice to roll
     * @param sides           number of sides on each die
     * @param ignore          number of lowest rolls to automatically ignore
     * @param ignored         list to store ignored roll results
     * @param ignoreChosenMap mapping of players to number of rolls they can choose to ignore
     * @param player          the player performing the roll
     * @return list of final roll results after applying ignores and replacements, sorted in ascending order
     */
    @SuppressWarnings("unchecked")
    private static List<Integer> rollAction(int amount, int sides, int ignore, List<Integer> ignored, Map<Player, Integer> ignoreChosenMap, Set<Card> dicePTExchanges, Player player) {
        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(player);
        repParams.put(AbilityKey.Sides, sides);
        repParams.put(AbilityKey.Number, amount);
        repParams.put(AbilityKey.Ignore, ignore);
        repParams.put(AbilityKey.DicePTExchanges, dicePTExchanges);
        repParams.put(AbilityKey.IgnoreChosen, ignoreChosenMap);
        switch (player.getGame().getReplacementHandler().run(ReplacementType.RollDice, repParams)) {
            case NotReplaced:
                break;
            case Updated: {
                amount = (int) repParams.get(AbilityKey.Number);
                ignore = (int) repParams.get(AbilityKey.Ignore);
                //noinspection unchecked
                ignoreChosenMap = (Map<Player, Integer>) repParams.get(AbilityKey.IgnoreChosen);
                break;
            }
            default:
                break;
        }

        List<Integer> naturalRolls = new ArrayList<>();

        for (int i = 0; i < amount; i++) {
            int roll = MyRandom.getRandom().nextInt(sides) + 1;
            player.getGame().fireEvent(new GameEventRollDie(sides, roll));
            player.roll();
            naturalRolls.add(roll);
        }
        player.getGame().fireEvent(new GameEventRollDice(sides, naturalRolls));

        naturalRolls.sort(null);

        // Ignore lowest rolls
        if (ignore > 0) {
            for (int i = ignore - 1; i >= 0; --i) {
                ignored.add(naturalRolls.get(i));
                naturalRolls.remove(i);
            }
        }
        // Player chooses to ignore rolls
        for (Player chooser : ignoreChosenMap.keySet()) {
            for (int ig = 0; ig < ignoreChosenMap.get(chooser); ig++) {
                Integer ign = chooser.getController().chooseRollToIgnore(naturalRolls);
                ignored.add(ign);
                naturalRolls.remove(ign);
            }
        }

        return naturalRolls;
    }

    private static void resolveSub(SpellAbility sa, int num) {
        Map<String, SpellAbility> diceAbilities = sa.getAdditionalAbilities();
        SpellAbility resultAbility = null;
        for (Map.Entry<String, SpellAbility> e : diceAbilities.entrySet()) {
            String diceKey = e.getKey();
            if (diceKey.contains("-")) {
                String[] ranges = diceKey.split("-");
                if (Integer.parseInt(ranges[0]) <= num && Integer.parseInt(ranges[1]) >= num) {
                    resultAbility = e.getValue();
                    break;
                }
            } else if (StringUtils.isNumeric(diceKey) && Integer.parseInt(diceKey) == num) {
                resultAbility = e.getValue();
                break;
            }
        }
        if (resultAbility != null) {
            AbilityUtils.resolve(resultAbility);

        } else if (sa.hasAdditionalAbility("Else")) {
            AbilityUtils.resolve(sa.getAdditionalAbility("Else"));
        }
    }

    public static void doModifications(String message, List<DieRollResult> resultsList, StaticAbilityMode mode, Player affected, Player controller, List<StaticAbility> modsUed) {
        doModifications(message, resultsList, mode, affected, controller, modsUed,
                (rerolls -> {
                    List<Integer> naturalRolls = new ArrayList<>();
                    int sides = 6;
                    for (DieRollResult r : rerolls) {
                        sides = r.getSides();
                        int roll = MyRandom.getRandom().nextInt(sides) + 1;
                        controller.getGame().fireEvent(new GameEventRollDie(sides, roll));
                        r.getPlayer().roll();
                        r.setNaturalValue(roll);
                        r.setModifiedValue(roll);
                        naturalRolls.add(roll);
                    }
                    controller.getGame().fireEvent(new GameEventRollDice(sides, naturalRolls));
                }));
    }

    public static void doModifications(String message, List<DieRollResult> resultsList, StaticAbilityMode mode, Player affected, Player controller, List<StaticAbility> modsUed, Consumer<List<DieRollResult>> rerollFunction) {
        List<StaticAbility> modifications = StaticAbilityRollDiceMod.getDiceModAbilities(mode, affected, controller,  resultsList, modsUed, false);
        boolean mandatory = false;
        do {
            while (!modifications.isEmpty()) {
                StaticAbility st;
                if (mandatory) {
                    st = modifications.get(0);
                } else {
                    st = controller.getController().chooseAbilityToModifyWith(modifications, message);
                    if (st == null) break;
                }
                Card c = st.getHostCard();
                List<DieRollResult> filteredResults = StaticAbilityRollDiceMod.affectedRolls(st, resultsList);
                List<DieRollResult> chosenDice;
                if (st.hasParam("AsManyAsPossible")) {
                    chosenDice = filteredResults;
                } else {
                    int max = 1;
                    if (st.hasParam("OneOrMore")) {
                        max = filteredResults.size();
                    }
                    int min = 0;
                    if (st.hasParam("Mandatory")) {
                        min = 1;
                    }
                    chosenDice = controller.getController().chooseDiceToReroll(filteredResults, min, max);
                    if (chosenDice.isEmpty()) {
                        break;
                    }
                }
                boolean paid = true;
                if (st.hasParam("Cost")) {
                    final SpellAbility fakeSA = new SpellAbility.EmptySa(c, c.getController());
                    fakeSA.setCardState(c.getCurrentState());
                    Cost cost = new Cost(st.getParam("Cost"), false);
                    paid = controller.getController().payCostDuringRoll(cost, fakeSA);
                }
                if (paid) {
                    modsUed.add(st);
                    if (st.hasParam("NewRoller")) {
                        Player newRoller = AbilityUtils.getDefinedPlayers(c, st.getParam("NewRoller"), st).getFirst();
                        for (DieRollResult r : chosenDice) {
                            r.setPlayer(newRoller);
                        }
                    }
                    if (st.hasParam("ModsLimit")) {
                        st.incMayPlayTurn();
                    }
                    if (RollDiceReroll.equals(mode)) {
                        rerollFunction.accept(chosenDice);
                    }
                    if (RollDiceIncrement.equals(mode)) {
                        for (DieRollResult rollToModify : chosenDice) {
                            boolean isPositive = true;
                            int byAmount = AbilityUtils.calculateAmount(c, st.getParamOrDefault("ByAmount", "1"), st);
                            if (!st.hasParam("CantDecrement")) {
                                message = Localizer.getInstance().getMessage("lblChooseRollIncrement", rollToModify, byAmount);
                                isPositive = rollToModify.getPlayer().getController().chooseBinary(null, message, PlayerController.BinaryChoiceType.IncreaseOrDecrease);
                            }
                            int increment = isPositive ? byAmount : -byAmount;
                            rollToModify.setModifiedValue(rollToModify.getModifiedValue() + increment);
                        }
                    }
                    if (RollDiceReplace.equals(mode)) {
                        for (DieRollResult rollToModify : chosenDice) {
                            if (st.hasParam("NewResult")) {
                                int replaceWith = AbilityUtils.calculateAmount(c, st.getParamOrDefault("NewResult", "1"), st);
                                rollToModify.setModifiedValue(replaceWith);
                            }
                        }
                    }
                }
                modifications = StaticAbilityRollDiceMod.getDiceModAbilities(mode, affected, controller, resultsList, modsUed, mandatory);
            }
            mandatory = true;
            modifications = StaticAbilityRollDiceMod.getDiceModAbilities(mode, affected, controller, resultsList, modsUed, mandatory);
        } while (!modifications.isEmpty());
    }

    private int rollDice(SpellAbility sa, Player player, int amount, int sides) {
        final Card host = sa.getHostCard();
        final int modifier = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Modifier", "0"), sa);
        final int ignore = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("IgnoreLower", "0"), sa);

        List<Integer> rolls = new ArrayList<>();
        int total = rollDiceForPlayer(sa, player, amount, sides, ignore, modifier, rolls, sa.hasParam("ToVisitYourAttractions"));

        if (sa.hasParam("UseDifferenceBetweenRolls")) {
            total = Collections.max(rolls) - Collections.min(rolls);
        }

        if (sa.hasParam("StoreResults")) {
            host.addStoredRolls(rolls);
        }
        if (sa.hasParam("ResultSVar")) {
            sa.setSVar(sa.getParam("ResultSVar"), Integer.toString(total));
        }
        if (sa.hasParam("ChosenSVar")) {
            int chosen = player.getController().chooseNumber(sa, Localizer.getInstance().getMessage("lblChooseAResult"), rolls, player);
            String message = Localizer.getInstance().getMessage("lblPlayerChooseValue", player, chosen);
            player.getGame().getAction().notifyOfValue(sa, player, message, player);
            sa.setSVar(sa.getParam("ChosenSVar"), Integer.toString(chosen));
            if (sa.hasParam("OtherSVar")) {
                int other = rolls.get(0);
                for (int i = 1; i < rolls.size(); ++i) {
                    if (rolls.get(i) != chosen) {
                        other = rolls.get(i);
                        break;
                    }
                }
                sa.setSVar(sa.getParam("OtherSVar"), Integer.toString(other));
            }
        }

        if (sa.hasParam("SubsForEach")) {
            for (Integer roll : rolls) {
                resolveSub(sa, roll);
            }
        } else {
            resolveSub(sa, total);
        }

        if (sa.hasParam("NoteDoubles")) {
            Set<Integer> unique = new HashSet<>();
            for (Integer roll : rolls) {
                if (!unique.add(roll)) {
                    sa.setSVar("Doubles", "1");
                }
            }
        }

        return total;
    }

    /* (non-Javadoc)
     * @see forge.card.ability.SpellAbilityEffect#resolve(forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();

        int amount = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Amount", "1"), sa);
        int sides = AbilityUtils.calculateAmount(host, sa.getParamOrDefault("Sides", "6"), sa);
        boolean rememberHighest = sa.hasParam("RememberHighestPlayer");

        final PlayerCollection playersToRoll = getTargetPlayers(sa);
        List<Integer> results = new ArrayList<>(playersToRoll.size());

        for (Player player : playersToRoll) {
            if (sa.hasParam("RerollResults")) {
                rerollDice(sa, host, player, sides);
            } else {
                int result = rollDice(sa, player, amount, sides);
                results.add(result);
                if (sa.hasParam("ToVisitYourAttractions")) {
                    player.visitAttractions(result);
                }
            }
        }
        if (rememberHighest) {
            int highest = 0;
            for (Integer result : results) {
                if (highest < result) {
                    highest = result;
                }
            }
            for (int i = 0; i < results.size(); ++i) {
                if (highest == results.get(i)) {
                    host.addRemembered(playersToRoll.get(i));
                }
            }
        }
    }

    private void rerollDice(SpellAbility sa, Card host, Player roller, int sides) {
        List<DieRollResult> storedResults = getResultsList(host.getStoredRolls(), sides, roller);
        List<DieRollResult> toReroll = roller.getController().chooseDiceToReroll(storedResults, 0, storedResults.size());

        List<Integer> rerolls = new ArrayList<>();
        rollDiceForPlayer(sa, roller, toReroll.size(), sides, 0, 0, rerolls, false);

        storedResults.removeAll(toReroll);
        for (DieRollResult r: storedResults) {
            rerolls.add(r.getModifiedValue());
        }
        host.replaceStoredRoll(rerolls);
    }
}
