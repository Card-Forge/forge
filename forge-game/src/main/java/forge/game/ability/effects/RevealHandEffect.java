package forge.game.ability.effects;

import forge.game.player.PlayerController;
import java.util.List;

import forge.game.ability.SpellAbilityEffect;
import forge.game.card.*;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Lang;
import forge.util.Localizer;

public class RevealHandEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        final StringBuilder sb = new StringBuilder();

        final List<Player> tgtPlayers = getTargetPlayers(sa);
        final int numTgts = tgtPlayers.size();

        if (numTgts <= 0) {
            sb.append("Error - no target players for RevealHand.");
        } else if (sa.hasParam("Look")) {
            sb.append(sa.getActivatingPlayer()).append(" looks at ").append(Lang.joinHomogenous(tgtPlayers));
            sb.append("'s ").append(numTgts == 1 ? "hand." :  "hands.");
        } else {
            sb.append(Lang.joinHomogenous(tgtPlayers)).append(numTgts == 1 ? " reveals" :  " reveal");
            sb.append(" their ").append(numTgts == 1 ? "hand." :  "hands.");
        }

        return sb.toString();
    }

    @Override
    public void resolve(SpellAbility sa) {
        final Card host = sa.getHostCard();
        final boolean optional = sa.hasParam("Optional");

        for (final Player p : getTargetPlayers(sa)) {
            if (!p.isInGame()) {
                continue;
            }
            CardCollectionView hand = p.getCardsIn(ZoneType.Hand);
            if (sa.hasParam("RevealType")) {
                hand = CardLists.getType(hand, sa.getParam("RevealType"));
            }
            if (optional) {
                final Card cardToShow = hand.size() == 1 ? hand.get(0) : null;
                if (!p.getController().confirmAction(sa, null,
                        Localizer.getInstance().getMessage("lblDoYouWantRevealYourHand"), cardToShow,
                        PlayerController.affectedCardsParams(hand))) {
                    continue;
                }
            }
            if (sa.hasParam("Look")) {
                sa.getActivatingPlayer().getController().reveal(hand, ZoneType.Hand, p);
            } else {
                host.getGame().getAction().reveal(hand, p);
            }
            if (sa.hasParam("RememberRevealed")) {
                host.addRemembered(hand);
            }
            if (sa.hasParam("ImprintRevealed")) {
                host.addImprintedCards(hand);
            }
            if (sa.hasParam("RememberRevealedPlayer")) {
                host.addRemembered(p);
            }
        }
    }
}
