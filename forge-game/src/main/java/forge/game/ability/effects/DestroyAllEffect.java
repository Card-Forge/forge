package forge.game.ability.effects;

import forge.game.player.PlayerController;
import java.util.Map;

import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.ability.AbilityKey;
import forge.game.ability.AbilityUtils;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.card.CardCollectionView;
import forge.game.card.CardLists;
import forge.game.card.CardZoneTable;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import forge.util.Localizer;
import forge.util.Lang;
import forge.util.TextUtil;

public class DestroyAllEffect extends SpellAbilityEffect {

    @Override
    protected String getStackDescription(SpellAbility sa) {
        if (sa.hasParam("SpellDescription")) {
            return sa.getParam("SpellDescription");
        }

        final StringBuilder sb = new StringBuilder();
        final boolean noRegen = sa.hasParam("NoRegen");
        String what = sa.getParamOrDefault("ValidDescription", "");
        if (what.isEmpty()) {
            final String valid = sa.getParamOrDefault("ValidCards", "Permanent");
            what = Lang.joinHomogenous(java.util.Arrays.stream(valid.split(","))
                    .map(v -> Lang.getInstance().formatValidDesc(v, true, false)).collect(java.util.stream.Collectors.toList()), null, "and");
        }
        sb.append("Destroy all ").append(what.replaceFirst("(?i)^all ", "")).append(".");

        if (noRegen) {
            sb.append(" They can't be regenerated.");
        }

        return sb.toString();
    }

    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#resolve(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        boolean noRegen = sa.hasParam("NoRegen");
        final Card card = sa.getHostCard();
        final boolean isOptional = sa.hasParam("Optional");
        final Game game = sa.getActivatingPlayer().getGame();
        final String desc = sa.getParamOrDefault("ValidDescription", "");

        Player targetPlayer = sa.getTargets().getFirstTargetedPlayer();
        String valid = sa.getParamOrDefault("ValidCards", "");

        // Ugh. If calculateAmount needs to be called with DestroyAll it _needs_
        // to use the X variable
        // We really need a better solution to this
        if (valid.contains("X")) {
            valid = TextUtil.fastReplace(valid,
                    "X", Integer.toString(AbilityUtils.calculateAmount(card, "X", sa)));
        }

        CardCollectionView list = game.getCardsIn(ZoneType.Battlefield);

        if (targetPlayer != null) {
            list = CardLists.filterControlledBy(list, targetPlayer);
        }

        list = AbilityUtils.filterListByType(list, valid, sa);

        final boolean remDestroyed = sa.hasParam("RememberDestroyed");
        if (remDestroyed) {
            card.clearRemembered();
        }

        if (sa.hasParam("RememberAllObjects")) {
            card.addRemembered(list);
        }
        if (list.isEmpty() && isOptional) {
            return;
        }
        if (isOptional) {
            final CardCollectionView destroyable = CardLists.filter(list, Card::canBeDestroyed);
            final Card cardToShow = destroyable.size() == 1 ? destroyable.get(0) : null;
            if (!sa.getActivatingPlayer().getController().confirmAction(sa, null,
                    Localizer.getInstance().getMessage("lblWouldYouLikeDestroy", desc), cardToShow,
                    PlayerController.affectedCardsParams(destroyable))) {
                return;
            }
        }
        // exclude cards that can't be destroyed at this moment
        list = CardLists.filter(list, Card::canBeDestroyed);

        list = GameActionUtil.orderCardsByTheirOwners(game, list, ZoneType.Graveyard, sa);

        Map<AbilityKey, Object> params = AbilityKey.newMap();
        CardZoneTable zoneMovements = AbilityKey.addCardZoneTableParams(params, sa);

        for (Card c : list) {
            if (sa.hasParam("NoRegenValid")) {
                noRegen = c.isValid(sa.getParam("NoRegenValid"), sa.getActivatingPlayer(), card, sa);
            }
            if (game.getAction().destroy(c, sa, !noRegen, params) && remDestroyed) {
                card.addRemembered(zoneMovements.getLastStateBattlefield().get(c));
            }
        }

        zoneMovements.triggerChangesZoneAll(game, sa);
    }

}
