package forge.game.cost;

import forge.game.ability.AbilityUtils;
import forge.game.ability.effects.RollDiceEffect;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.staticability.StaticAbilityRollDiceMod;
import forge.util.Localizer;

import java.util.List;

public class CostRerollDice extends CostPart {

    private static final long serialVersionUID = 1L;

    @Override
    public boolean canPay(SpellAbility ability, Player payer, boolean effect) {
        Card hostCard = ability.getHostCard();
        Player controller = hostCard.getController();
        List<RollDiceEffect.DieRollResult> storedRolls = RollDiceEffect.getResultsList(hostCard.getStoredRolls(), controller);
        return !StaticAbilityRollDiceMod.getDiceRerollAbilities(controller, payer, 6, storedRolls).isEmpty();
    }

    @Override
    public <T> T accept(ICostVisitor<T> visitor) {
        return visitor.visit(this);
    }

    @Override
    public String toString() {
        return "Reroll";
    }

    @Override
    public boolean payAsDecided(Player payer, PaymentDecision pd, SpellAbility sa, boolean effect) {
        Card hostCard = sa.getHostCard();
        Player controller = hostCard.getController();
        List<RollDiceEffect.DieRollResult> storedRolls = RollDiceEffect.getResultsList(hostCard.getStoredRolls(), controller);
        List<StaticAbility> rerollAbilities = StaticAbilityRollDiceMod.getDiceRerollAbilities(controller, payer, 6, storedRolls);
        if (rerollAbilities.isEmpty()) {
            return false;
        }
        String message = Localizer.getInstance().getMessage("lblChooseRerollCard");
        StaticAbility st = payer.getController().chooseAbilityToModifyWith(rerollAbilities, message);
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
            if (st.hasParam("ModsLimit")) {
                st.incMayPlayTurn();
            }
            if (st.hasParam("NewRoller")) {
                sa.setActivatingPlayer(AbilityUtils.getDefinedPlayers(c, st.getParam("NewRoller"), st).getFirst());
            } else {
                sa.setActivatingPlayer(hostCard.getController());
            }
            return true;
        }
        return false;
    }
}
