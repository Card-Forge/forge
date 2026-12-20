package forge.game.ability.effects;

import java.util.Map;

import forge.game.ability.AbilityKey;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.TriggerType;
import forge.game.zone.ZoneType;
import forge.util.Localizer;

public class AbandonEffect extends SpellAbilityEffect {
    public static final String[] OPTIONAL_PARAMS = {
        "Optional", "RememberAbandoned",
    };


    /* (non-Javadoc)
     * @see forge.card.abilityfactory.SpellEffect#resolve(java.util.Map, forge.card.spellability.SpellAbility)
     */
    @Override
    public void resolve(SpellAbility sa) {
        Card source = sa.getHostCard();
        Player controller = source.getController();

        boolean isOptional = sa.hasParam("Optional");
        if (isOptional && !controller.getController().confirmAction(sa, null, Localizer.getInstance().getMessage("lblWouldYouLikeAbandonSource", source.getTranslatedName()), source, null)) {
            return;
        }

        if (sa.hasParam("RememberAbandoned")) {
            source.addRemembered(source);
        }

        controller.getZone(ZoneType.Command).remove(source);
        controller.getZone(ZoneType.SchemeDeck).add(source);

        controller.getGame().getTriggerHandler().clearActiveTriggers(source, null);
        controller.getGame().getTriggerHandler().registerActiveTrigger(source, false);

        final Map<AbilityKey, Object> runParams = AbilityKey.newMap();
        runParams.put(AbilityKey.Scheme, source);
        controller.getGame().getTriggerHandler().runTrigger(TriggerType.Abandoned, runParams, false);
    }

}
