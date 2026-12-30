package forge.game.event;

import forge.game.player.PlayerView;

/** @param blockingPlayer the player who just assigned a blocker, or null for any other change */
public record GameEventCombatChanged(PlayerView blockingPlayer) implements GameEvent {

    public GameEventCombatChanged() {
        this(null);
    }

    @Override
    public <T> T visit(IGameEventVisitor<T> visitor) {
        return visitor.visit(this);
    }

    /* (non-Javadoc)
     * @see java.lang.Object#toString()
     */
    @Override
    public String toString() {
        return "Combat changed";
    }
}
