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
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static forge.game.staticability.StaticAbilityMode.RollDiceReroll;

public class StaticAbilityRollDiceMod {

    public static List<StaticAbility> getDiceRerollAbilities(final Player affected, final Player controller, List<RollDiceEffect.DieRollResult> rolls) {
        return getDiceModAbilities(List.of(RollDiceReroll), affected, controller, rolls, List.of());
    }

    public static boolean isValid(StaticAbility stAb, final Player controller, List<RollDiceEffect.DieRollResult> rolls, List<StaticAbility> modsUed) {
        Card c = stAb.getHostCard();
        if (controller != null && !stAb.getHostCard().getController().equals(controller)) {
            return false;
        }
        if (stAb.hasParam("ModsLimit")) {
            if (Integer.parseInt(stAb.getParam("ModsLimit")) <= stAb.getUsedThisTurn()) {
                return false;
            }
        }
        if (stAb.hasParam("ModsLimitPerEvent")) {
            if (Integer.parseInt(stAb.getParam("ModsLimitPerEvent")) <= Collections.frequency(modsUed, stAb)) {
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
        if (stAb.hasParam("Sides")) {
            Card host = stAb.getHostCard();
            int sides = AbilityUtils.calculateAmount(host, stAb.getParam("Sides"), stAb);
            affectedRolls.removeIf(r -> r.getSides() != sides);
        }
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

    public static List<StaticAbility> getDiceModAbilities(final List<StaticAbilityMode> modes, final Player affected, final Player controller, List<RollDiceEffect.DieRollResult> rolls, List<StaticAbility> modsUsed) {
        return filterStaticAbilities(modes, affected, controller, rolls, modsUsed).collect(Collectors.toList());
    }

    public static List<StaticAbility> getDiceModAbilities(final StaticAbilityMode mode, final Player affected, final Player controller, List<RollDiceEffect.DieRollResult> rolls, List<StaticAbility> modsUsed, boolean mandatoryOnly) {
        return filterStaticAbilities(List.of(mode), affected, controller, rolls, modsUsed).filter(st -> !mandatoryOnly || st.hasParam("Mandatory")).collect(Collectors.toList());
    }

    private static Stream<StaticAbility> filterStaticAbilities(final List<StaticAbilityMode> modes, final Player affected, final Player controller, List<RollDiceEffect.DieRollResult> rolls, List<StaticAbility> modsUsed) {
        return affected.getGame()
                .getCardsIn(ZoneType.STATIC_ABILITIES_SOURCE_ZONES)
                .stream()
                .flatMap(card -> card.getStaticAbilities().stream())
                .filter(stAb -> !Collections.disjoint(stAb.getMode(), modes) && stAb.checkConditions() && isValid(stAb, controller, rolls, modsUsed));
    }
}
