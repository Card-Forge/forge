package forge.game.card.perpetual;

import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.staticability.StaticAbilityContinuous;
import forge.game.staticability.StaticAbilityLayer;
import forge.game.zone.ZoneType;

public record PerpetualTypes(long timestamp, Card effect) implements PerpetualInterface {

    @Override
    public long getTimestamp() {
        return timestamp;
    }

    @Override
    public void applyEffect(Card c) {
        if (effect.getZone() == null) {
            effect.getOwner().getZone(ZoneType.Command).add(effect);
        }
        // the remembered set matches by id, so the new object has to replace the old one
        effect.removeRemembered(c);
        effect.addRemembered(c);
        // apply now so the new object has the change before the next static check
        StaticAbilityContinuous.applyContinuousAbility(effect.getStaticAbilities().getFirst(), StaticAbilityLayer.TYPE, CardCollection.EMPTY);
        c.updateTypesForView();
    }

}
