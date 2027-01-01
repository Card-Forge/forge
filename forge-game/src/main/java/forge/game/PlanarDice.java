package forge.game;

import com.google.common.collect.ImmutableList;
import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import forge.game.ability.AbilityKey;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.event.GameEventRollDie;
import forge.game.player.Player;
import forge.game.replacement.ReplacementType;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityMode;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.game.trigger.TriggerType;
import forge.util.Localizer;

import java.util.ArrayList;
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

    public static PlanarDice roll(Player roller, PlanarDice riggedResult, SpellAbility sa) {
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
            List<StaticAbility> canRerollDice = StaticAbilityRollDiceMod.getDiceRerollAbilities(roller, p,  dieResult);
            if (!canRerollDice.isEmpty()) {
                String resultMessage = Localizer.getInstance().getMessage("lblPlanarDiceResult", dieResult.get(0).toString());
                p.getController().notifyOfValue(null, roller, resultMessage);
            }
            String message = Localizer.getInstance().getMessage("lblChooseRerollCard");
            List<StaticAbility> modsUsed = new ArrayList<>();
            RollDiceEffect.doModifications(message, dieResult, StaticAbilityMode.RollDiceReroll, roller, p, modsUsed,
                    rerollDice -> rerollDice.get(0).setPlanarDice(rollAction(rerollDice.get(0).getPlayer(), riggedResult)));
        }

        res = dieResult.get(0).getPlanarDice();
        Player newRoller = dieResult.get(0).getPlayer();

        String message = Localizer.getInstance().getMessage("lblPlanarDiceResult", res.toString());
        game.getAction().notifyOfValue(sa, roller, message, null);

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
        roller.getGame().fireEvent(new GameEventRollDie(thisRoll));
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
