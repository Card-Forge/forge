package forge.card;

import forge.game.card.CardView;
import forge.game.card.CardView.CardStateView;
import forge.trackable.TrackableObject;
import forge.trackable.TrackableProperty;

import java.util.EnumSet;
import java.util.Map;

// Hash of everything a card frame can be drawn from: the tracked properties of the card, of all its faces and of its backup.
final class CardFrameFingerprint {
    private CardFrameFingerprint() {
    }

    // Properties that change often or only tell which copy this is, and are never drawn into a frame.
    static final EnumSet<TrackableProperty> NOT_DRAWN = EnumSet.of(
            TrackableProperty.Tapped, TrackableProperty.Sickness, TrackableProperty.Damage, TrackableProperty.AssignedDamage,
            TrackableProperty.LethalDamage, TrackableProperty.PreventNextDamage, TrackableProperty.ShieldCount,
            TrackableProperty.Attacking, TrackableProperty.Blocking, TrackableProperty.PhasedOut, TrackableProperty.ExertedThisTurn,
            TrackableProperty.Detained, TrackableProperty.MustBlockCards, TrackableProperty.AttachedCards, TrackableProperty.EntityAttachedTo,
            TrackableProperty.Controller, TrackableProperty.Owner, TrackableProperty.HiddenId, TrackableProperty.Object);

    // The faces are hashed by their own properties, a reference to one only holds its id.
    private static final EnumSet<TrackableProperty> FACES = EnumSet.of(
            TrackableProperty.CurrentState, TrackableProperty.AlternateState, TrackableProperty.LeftSplitState, TrackableProperty.RightSplitState);

    static int of(final CardView card) {
        int h = hashOf(card);
        final CardView backup = card.getBackup();
        if (backup != null && backup != card) {
            h = 31 * h + hashOf(backup);
        }
        return h;
    }

    private static int hashOf(final CardView card) {
        int h = propsHash(card);
        h = 31 * h + propsHash(card.getCurrentState());
        h = 31 * h + propsHash(card.getAlternateState());
        h = 31 * h + propsHash(card.getLeftSplitState());
        h = 31 * h + propsHash(card.getRightSplitState());
        return h;
    }

    private static int propsHash(final TrackableObject o) {
        if (o == null) {
            return 0;
        }
        int h = 1;
        for (final Map.Entry<TrackableProperty, Object> e : o.getProps().entrySet()) {
            final TrackableProperty key = e.getKey();
            if (NOT_DRAWN.contains(key) || FACES.contains(key)) {
                continue;
            }
            h = 31 * h + (key.ordinal() * 31 + e.getValue().hashCode());
        }
        return h;
    }
}
