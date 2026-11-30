package forge.game;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.event.GameEventRollDie;
import forge.game.player.Player;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.game.trigger.TriggerType;
import forge.util.Localizer;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Represents the planar dice for Planechase games.
 *
 */
public enum PlanarDice {
    Planeswalk,
    Chaos,
    Blank;

    public static PlanarDice roll(Player roller, PlanarDice riggedResult) {
        final Game game = roller.getGame();
        int rolls = 1;
        Map<Player, Integer> ignoreChosenMap = Maps.newHashMap();

        final Map<AbilityKey, Object> repParams = AbilityKey.mapFromAffected(roller);
        repParams.put(AbilityKey.Number, rolls);
        repParams.put(AbilityKey.IgnoreChosen, ignoreChosenMap);

        switch (game.getReplacementHandler().run(ReplacementType.RollPlanarDice, repParams)) {
            case NotReplaced:
                break;
            case Updated: {
                rolls = (int) repParams.get(AbilityKey.Number);
                //noinspection unchecked
                ignoreChosenMap = (Map<Player, Integer>) repParams.get(AbilityKey.IgnoreChosen);
                break;
            }
        }

        List<PlanarDice> results = Lists.newArrayList();
        for (int r = 0; r < rolls; r++) {
            PlanarDice thisRoll = rollAction(roller, riggedResult);
            results.add(thisRoll);
        }

        // Player chooses to ignore rolls
        for (Player chooser : ignoreChosenMap.keySet()) {
            for (int ig = 0; ig < ignoreChosenMap.get(chooser); ig++) {
                results.remove(chooser.getController().choosePDRollToIgnore(results));
            }
        }
        PlanarDice res = results.get(0);
        List<RollDiceEffect.DieRollResult> dieResult = List.of(new RollDiceEffect.DieRollResult(res, roller));
        for (Player p: roller.getGame().getPlayersInTurnOrder(roller)) {
            List<StaticAbility> canRerollDice = StaticAbilityRollDiceMod.getDiceRerollAbilities(roller, p, 6, dieResult);
            if (!canRerollDice.isEmpty()) {
                game.fireEvent(new GameEventRollDie(res));
                String message = Localizer.getInstance().getMessage("lblPlanarDiceResult", res.toString());
                p.getController().notifyOfValue(null, roller, message);
            }
            while (!canRerollDice.isEmpty()) {
                String message = Localizer.getInstance().getMessage("lblChooseRerollCard");
                StaticAbility st = p.getController().chooseAbilityToModifyWith(canRerollDice, message);
                if (st == null) break;
                Card c = st.getHostCard();
                boolean paid = true;
                if (st.hasParam("Cost")) {
                    SpellAbility modifierSA = c.getFirstSpellAbility();
                    Cost cost = new Cost(st.getParam("Cost"), false);
                    paid = p.getController().payCostDuringRoll(cost, modifierSA);
                }
                if (paid) {
                    if (st.hasParam("NewRoller")) {
                        Player newRoller = AbilityUtils.getDefinedPlayers(c, st.getParam("NewRoller"), st).getFirst();
                        dieResult.get(0).setPlayer(newRoller);
                    }
                    dieResult.get(0).setPlanarDice(rollAction(dieResult.get(0).getPlayer(), riggedResult));
                    if (st.hasParam("ModsLimit")) {
                        String[] parts = c.getSVar("ModsThisTurn").split("\\$");
                        int activationsThisTurn = Integer.parseInt(parts[1]);
                        activationsThisTurn += 1;
                        c.setSVar("ModsThisTurn", "Number$" + activationsThisTurn);
                    }
                }
                canRerollDice = StaticAbilityRollDiceMod.getDiceRerollAbilities(roller, p, 6, dieResult);
            }
        }

        res = dieResult.get(0).getPlanarDice();
        Player newRoller = dieResult.get(0).getPlayer();

        game.fireEvent(new GameEventRollDie(res));
        String message = Localizer.getInstance().getMessage("lblPlanarDiceResult", res.toString());
        game.getAction().notifyOfValue(null, roller, message, null);

        final Map<AbilityKey, Object> resRepParams = AbilityKey.mapFromAffected(newRoller);
        resRepParams.put(AbilityKey.Result, res);

        switch (game.getReplacementHandler().run(ReplacementType.PlanarDiceResult, resRepParams)) {
            case NotReplaced:
                break;
            case Updated: {
                res = (PlanarDice) resRepParams.get(AbilityKey.Result);
                break;
            }
        }

        Map<AbilityKey, Object> runParams = AbilityKey.mapFromPlayer(newRoller);
        runParams.put(AbilityKey.Result, res);
        game.getTriggerHandler().runTrigger(TriggerType.PlanarDice, runParams, false);

        // Also run normal RolledDie and RolledDieOnce triggers
        runParams = AbilityKey.mapFromPlayer(newRoller);
        runParams.put(AbilityKey.Sides, 6);
        runParams.put(AbilityKey.Result, 0);
        newRoller.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDie, runParams, false);


        runParams = AbilityKey.mapFromPlayer(newRoller);
        runParams.put(AbilityKey.Sides, 6);
        runParams.put(AbilityKey.Result, Arrays.asList(0));
        newRoller.getGame().getTriggerHandler().runTrigger(TriggerType.RolledDieOnce, runParams, false);

        if (res == Chaos) {
            runParams = AbilityKey.mapFromPlayer(roller);
            roller.getGame().getTriggerHandler().runTrigger(TriggerType.ChaosEnsues, runParams, false);
        }

        return res;
    }

    public static PlanarDice rollAction(Player roller, PlanarDice riggedResult) {
        PlanarDice thisRoll = Blank;
        int i = forge.util.MyRandom.getRandom().nextInt(6);
        roller.roll();
        if (riggedResult != null)
            thisRoll = riggedResult;
        else if (i == 0)
            thisRoll = Planeswalk;
        else if (i == 1)
            thisRoll = Chaos;
        return thisRoll;
    }

    /**
     * Parses a string into an enum member.
     * @param value to parse
     * @return enum equivalent
     */
    public static PlanarDice smartValueOf(String value) {
        final String valToCompate = value.trim();
        for (final PlanarDice v : PlanarDice.values()) {
            if (v.name().compareToIgnoreCase(valToCompate) == 0) {
                return v;
            }
        }

        throw new RuntimeException("Element " + value + " not found in PlanarDice enum");
    }

    public static final ImmutableList<PlanarDice> values = ImmutableList.copyOf(values());
}
