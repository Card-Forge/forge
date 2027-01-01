package forge.game.cost;

import forge.game.ability.effects.RollDiceEffect;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.util.Localizer;

import java.util.ArrayList;
import java.util.List;

import static forge.game.staticability.StaticAbilityMode.RollDiceIncrement;
import static forge.game.staticability.StaticAbilityMode.RollDiceReplace;
import static forge.game.staticability.StaticAbilityMode.RollDiceReroll;

public class CostRemoveStoredRoll extends CostPart {

    private static final long serialVersionUID = 1L;
    private final String resultSVar;
    private final String mode;
    private final String validResult;

    public CostRemoveStoredRoll(String mode, String sides, String resultSVar, String amount, String validResult, String description) {
        super(amount, sides, description);
        this.mode = mode;
        this.resultSVar = resultSVar;
        this.validResult = validResult;
    }

    public String getValidResult() {
        return validResult;
    }

    @Override
    public boolean canPay(SpellAbility ability, Player payer, boolean effect) {
        if (mode.equals("Remove") && getAmount().equals("All")) {
            return true;
        }
        Card hostCard = ability.getHostCard();
        Player controller = hostCard.getController();
        List<Integer> storedRolls = hostCard.getStoredRolls();
        if (storedRolls == null || storedRolls.isEmpty()) {
            return false;
        }
        if (validResult != null && !storedRolls.contains(Integer.parseInt(validResult))) {
            return false;
        }
        if (mode.equals("Remove")) {
            return true;
        }
        int sides = Integer.parseInt(getType());
        List<RollDiceEffect.DieRollResult> storedResults = RollDiceEffect.getResultsList(storedRolls, sides, controller);
        List<StaticAbility> manipAbilities = StaticAbilityRollDiceMod.getDiceModAbilities(List.of(RollDiceReroll, RollDiceIncrement, RollDiceReplace), controller, payer, storedResults, List.of());
        return !manipAbilities.isEmpty();
    }

    @Override
    public <T> T accept(ICostVisitor<T> visitor) {
        return visitor.visit(this);
    }

    @Override
    public boolean isReusable() { return true; }

    @Override
    public String toString() {
        final StringBuilder sb = new StringBuilder();
        if (mode.equals("Remove")) {
            sb.append("Uninstall");
            if (getAmount().equals("All")) {
                sb.append(" all results");
            } else if (validResult != null){
                sb.append(" a ").append(validResult);
            } else {
                sb.append(" a result");
            }
        } else {
            sb.append("Reroll ").append(getAmount());
            if (this.getTypeDescription() == null) {
                sb.append("d").append(getType());
            } else {
                sb.append(" ").append(this.getTypeDescription());
            }
        }
        sb.append(" from CARDNAME");
        return sb.toString();
    }

    @Override
    public boolean payAsDecided(Player payer, PaymentDecision pd, SpellAbility sa, boolean effect) {
        if (pd == null && !getAmount().equals("All")) {
            return false;
        }
        Card hostCard = sa.getHostCard();
        Player controller = hostCard.getController();
        List<Integer> storedRolls = hostCard.getStoredRolls();
        if (mode.equals("Remove")) {
            if (getAmount().equals("All")) {
                hostCard.replaceStoredRoll(List.of());
                return true;
            } else if (validResult != null) {
                int valid = Integer.parseInt(validResult);
                if (storedRolls.contains(valid)) {
                    storedRolls.remove(Integer.valueOf(valid));
                    hostCard.replaceStoredRoll(storedRolls);
                } else {
                    return false;
                }
            } else {
                storedRolls.remove(Integer.valueOf(pd.c));
                hostCard.replaceStoredRoll(storedRolls);
            }
            if (sa instanceof SpellAbility.EmptySa) {
                hostCard.setSVar(resultSVar, "" + pd.c);
            } else {
                sa.setSVar(resultSVar, "" + pd.c);
            }
            return true;
        }
        int sides = Integer.parseInt(getType());
        List<RollDiceEffect.DieRollResult> storedResults = RollDiceEffect.getResultsList(List.of(pd.c), sides, controller);
        List<StaticAbility> modsUsed = new ArrayList<>();
        String message = Localizer.getInstance().getMessage("lblChooseAbilityToPlay");
        RollDiceEffect.doModifications(message, storedResults, RollDiceReroll, payer, controller, modsUsed);
        RollDiceEffect.doModifications(message, storedResults, RollDiceIncrement, payer, controller, modsUsed);
        RollDiceEffect.doModifications(message, storedResults, RollDiceReplace, payer, controller, modsUsed);
        modsUsed.removeIf(st -> !st.hasParam("Cost"));
        if (modsUsed.isEmpty()) {
            return false;
        }
        hostCard.replaceStoredRoll(storedRolls);
        if (sa instanceof SpellAbility.EmptySa) {
            hostCard.setSVar(resultSVar, Integer.toString(storedResults.get(0).getModifiedValue()));
        } else {
            sa.setSVar(resultSVar, Integer.toString(storedResults.get(0).getModifiedValue()));
        }
        return true;
    }
}
