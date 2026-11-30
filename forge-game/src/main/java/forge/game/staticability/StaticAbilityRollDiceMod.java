package forge.game.staticability;

import forge.game.ability.AbilityUtils;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.card.Card;
import forge.game.cost.Cost;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Expressions;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static forge.game.staticability.StaticAbilityMode.RollDiceIncrement;
import static forge.game.staticability.StaticAbilityMode.RollDiceIncrementAll;
import static forge.game.staticability.StaticAbilityMode.RollDiceReroll;

public class StaticAbilityRollDiceMod {

    public static List<StaticAbility> getDiceRerollAbilities(final Player affected, final Player controller, int sides, List<RollDiceEffect.DieRollResult> rolls) {
        return filterStaticAbilities(RollDiceReroll, affected, controller, sides, rolls).collect(Collectors.toList());
    }

    public static List<StaticAbility> getDiceIncrementAbilities(final Player affected, final Player controller, int sides, List<RollDiceEffect.DieRollResult> rolls) {
        return filterStaticAbilities(RollDiceIncrement, affected, controller, sides, rolls).collect(Collectors.toList());
    }

    public static List<StaticAbility> getDiceIncrementAllAbilities(final Player affected, int sides, List<RollDiceEffect.DieRollResult> rolls) {
        return filterStaticAbilities(RollDiceIncrementAll, affected, null, sides, rolls).collect(Collectors.toList());
    }

    public static boolean isValid(StaticAbility stAb, final Player affected, final Player controller, int sides, List<RollDiceEffect.DieRollResult> rolls) {
        Card c = stAb.getHostCard();
        if (controller != null && !stAb.getHostCard().getController().equals(controller)) {
            return false;
        }
        if (stAb.hasParam("ModsLimit")) {
            String[] parts = c.getSVar("ModsThisTurn").split("\\$");
            if (Integer.parseInt(stAb.getParam("ModsLimit")) <= Integer.parseInt(parts[1])) {
                return false;
            }
        }
        if (stAb.hasParam("Sides")) {
            if (AbilityUtils.calculateAmount(c, stAb.getParam("Sides"), stAb) != sides) {
                return false;
            }
        }
        if (affectedRolls(stAb, rolls).isEmpty()) {
            return false;
        }
        if (stAb.hasParam("Cost")) {
            SpellAbility modifierSA = c.getFirstSpellAbility();
            Cost cost = new Cost(stAb.getParam("Cost"), false);
            if (!cost.canPay(modifierSA, stAb.getHostCard().getController(), false)) {
                return false;
            }
        }
        return true;
    }

    public static List<RollDiceEffect.DieRollResult> affectedRolls(StaticAbility stAb, List<RollDiceEffect.DieRollResult> rolls) {
        ArrayList<RollDiceEffect.DieRollResult> affectedRolls = new ArrayList<>(rolls);
        affectedRolls.removeIf(r -> !stAb.matchesValidParam("ValidPlayer", r.getPlayer()));
        if (stAb.hasParam("ValidResult")) {
            affectedRolls.removeIf(r -> r.getPlanarDice() != null);
            if (affectedRolls.isEmpty()) {
                return affectedRolls;
            }
            Card host = stAb.getHostCard();
            String compare = stAb.getParam("ValidResult");
            String operator = compare.substring(0, 2);
            String operand = compare.substring(2);

            final int operandValue = AbilityUtils.calculateAmount(host, operand, stAb);

            affectedRolls.removeIf(r -> !Expressions.compare(r.getModifiedValue(), operator, operandValue));
        }
        return affectedRolls;
    }

    private static Stream<StaticAbility> filterStaticAbilities(final StaticAbilityMode mode, final Player affected, final Player controller, int sides, List<RollDiceEffect.DieRollResult> rolls) {
        return affected.getGame()
                .getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)
                .stream()
                .flatMap(card -> card.getStaticAbilities().stream())
                .filter(stAb -> stAb.checkConditions(mode) && isValid(stAb, affected, controller, sides, rolls));
    }
}
