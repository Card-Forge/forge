package forge.game.cost;

import forge.game.ability.AbilityUtils;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerController;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.util.Localizer;

import java.util.List;

import static forge.game.staticability.StaticAbilityMode.RollDiceIncrement;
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
        List<RollDiceEffect.DieRollResult> storedResults = RollDiceEffect.getResultsList(storedRolls, controller);
        int sides = Integer.parseInt(getType());
        List<StaticAbility> manipAbilities = StaticAbilityRollDiceMod.getDiceRerollAbilities(controller, payer, sides, storedResults);
        manipAbilities.addAll(StaticAbilityRollDiceMod.getDiceIncrementAbilities(controller, payer, sides, storedResults));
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
        List<RollDiceEffect.DieRollResult> storedResults = RollDiceEffect.getResultsList(List.of(pd.c), controller);
        List<StaticAbility> manipAbilities = StaticAbilityRollDiceMod.getDiceRerollAbilities(controller, payer, sides, storedResults);
        manipAbilities.addAll(StaticAbilityRollDiceMod.getDiceIncrementAbilities(controller, payer, sides, storedResults));
        if (manipAbilities.isEmpty()) {
            return false;
        }
        String message = Localizer.getInstance().getMessage("lblChooseAbilityToPlay");
        StaticAbility st = payer.getController().chooseAbilityToModifyWith(manipAbilities, message);
        if (st == null) {
            return false;
        }
        Card c = st.getHostCard();
        boolean paid = true;
        if (st.hasParam("Cost")) {
            final SpellAbility fakeSA = new SpellAbility.EmptySa(c, c.getController());
            fakeSA.setCardState(c.getCurrentState());
            Cost cost = new Cost(st.getParam("Cost"), false);
            paid = new CostPayment(cost, fakeSA).payCost(payer.getController().getCostDecisionMaker(payer, fakeSA, effect));
        }
        if (paid) {
            storedRolls.remove(Integer.valueOf(pd.c));
            int result = pd.c;
            if (st.hasParam("ModsLimit")) {
                st.incMayPlayTurn();
            }
            if (st.getMode().contains(RollDiceReroll)) {
                Player roller = hostCard.getController();
                if (st.hasParam("NewRoller")) {
                    roller = AbilityUtils.getDefinedPlayers(c, st.getParam("NewRoller"), st).getFirst();
                }
                result = RollDiceEffect.rollDiceForPlayer(sa, roller, 1, sides);
            } else if (st.getMode().contains(RollDiceIncrement)) {
                if (st.hasParam("ReplaceWith")) {
                    result =  AbilityUtils.calculateAmount(c, st.getParamOrDefault("ReplaceWith", "1"), st);
                } else {
                    int byAmount = AbilityUtils.calculateAmount(c, st.getParamOrDefault("ByAmount", "1"), st);
                    boolean isPositive = true;
                    if (!st.hasParam("CantDecrement")) {
                        message = Localizer.getInstance().getMessage("lblChooseRollIncrement", pd.c, byAmount);
                        isPositive = payer.getController().chooseBinary(sa, message, PlayerController.BinaryChoiceType.IncreaseOrDecrease);
                    }
                    result += isPositive ? byAmount : -byAmount;
                }
            }
            hostCard.replaceStoredRoll(storedRolls);
            if (sa instanceof SpellAbility.EmptySa) {
                hostCard.setSVar(resultSVar, Integer.toString(result));
            } else {
                sa.setSVar(resultSVar, Integer.toString(result));
            }
            return true;
        }
        return false;
    }
}
