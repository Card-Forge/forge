package forge.game.ability.effects;

import java.util.Arrays;
import forge.game.player.PlayerController;
import java.util.List;

import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.util.Localizer;


public class ControlExchangeEffect extends SpellAbilityEffect {

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#getStackDescription(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    protected String getStackDescription(SpellAbility sa) {
        Card object1 = null;
        Card object2 = null;
        CardCollectionView tgts = null;
        if (sa.usesTargeting()) {
            tgts = sa.getTargets().getTargetCards();
            if (tgts.size() > 0) {
                object1 = tgts.get(0);
            }
        }
        if (sa.hasParam("Defined")) {
            List<Card> cards = AbilityUtils.getDefinedCards(sa.getHostCard(), sa.getParam("Defined"), sa);
            object2 = cards.isEmpty() ? null : cards.get(0);
            if (cards.size() > 1 && !sa.usesTargeting()) {
                object1 = cards.get(1);
            }
        } else if (tgts.size() > 1) {
            object2 = tgts.get(1);
        }

        if (object1 == null || object2 == null) {
            return "";
        }

        return object1 + " exchanges controller with " + object2;
    }

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#resolve(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        Card host = sa.getHostCard();
        Game game = host.getGame();
        Card object1 = null;
        Card object2 = null;

        CardCollectionView tgts = null;
        if (sa.usesTargeting()) {
            tgts = sa.getTargets().getTargetCards();
            if (tgts.size() > 0) {
                object1 = tgts.get(0);
            }
        }
        if (sa.hasParam("Defined")) {
            final List<Card> cards = AbilityUtils.getDefinedCards(host, sa.getParam("Defined"), sa);
            object2 = cards.isEmpty() ? null : cards.get(0);
            if (cards.size() > 1 && !sa.usesTargeting()) {
                object1 = cards.get(1);
            }
        } else if (tgts.size() > 1) {
            object2 = tgts.get(1);
        }

        if (object1 == null || object2 == null || !object1.isInPlay() || !object2.isInPlay()
                || object1.isPhasedOut() || object2.isPhasedOut()) {
            return;
        }

        final Player player1 = object1.getController();
        final Player player2 = object2.getController();

        if (!object2.canBeControlledBy(player1) || !object1.canBeControlledBy(player2)) {
            return;
        }

        if (sa.hasParam("Optional") && !sa.getActivatingPlayer().getController().confirmAction(sa, null,
                Localizer.getInstance().getMessage("lblExchangeControl",
                        object1.getTranslatedName(),
                        object2.getTranslatedName()), object1.equals(object2) ? object1 : null,
                PlayerController.affectedCardsParams(Arrays.asList(object1, object2)))) {
            return;
        }

        final long tStamp = game.getNextTimestamp();
        object2.addTempController(player1, tStamp);
        object1.addTempController(player2, tStamp);
        if (sa.hasParam("RememberExchanged")) {
            host.addRemembered(object1);
            host.addRemembered(object2);
        }
    }

}
