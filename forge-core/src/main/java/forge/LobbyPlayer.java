package forge;

import org.apache.commons.lang3.StringUtils;

import java.util.Objects;

/** 
 * This means a player's part unchanged for all games.
 * 
 * May store player's assets here.
 *
 */
public abstract class LobbyPlayer {
    protected PlayerIdentity identity;
    private String avatarCardImageKey;
    private String sleeveArtKey = "";
    private int sleeveArtOffset = 500;

    public LobbyPlayer(String name) {
        this(new PlayerIdentity(name, -1, -1, ""));
    }
    public LobbyPlayer(PlayerIdentity identity) {
        this.identity = identity;
    }

    public PlayerIdentity getIdentity() {
        return identity;
    }

    public String getName() {
        return identity.name();
    }
    public void setName(String name0) {
        if (StringUtils.isEmpty(name0)) { return; } //don't allow setting name to nothing
        identity = identity.named(name0);
    }

    @Override
    public int hashCode() {
        final int prime = 31;
        int result = 1;
        result = prime * result + identity.name().hashCode();
        result = prime * result + getClass().hashCode();
        return result;
    }

    /*
     * Two LobbyPlayers are equal if they have the same name.
     */
    @Override
    public boolean equals(Object obj) {
        if (this == obj) {
            return true;
        }
        if (obj == null) {
            return false;
        }
        if (getClass() != obj.getClass()) {
            return false;
        }
        LobbyPlayer other = (LobbyPlayer) obj;
        return Objects.equals(identity.name(), other.identity.name());
    }

    public int getAvatarIndex() {
        return identity.avatar();
    }
    public int getSleeveIndex() {
        return identity.sleeve();
    }
    public void setAvatarIndex(int avatarIndex) {
        identity = new PlayerIdentity(identity.name(), avatarIndex, identity.sleeve(), identity.aiProfile());
    }
    public void setSleeveIndex(int sleeveIndex) {
        identity = new PlayerIdentity(identity.name(), identity.avatar(), sleeveIndex, identity.aiProfile());
    }

    public String getAvatarCardImageKey() {
        return avatarCardImageKey;
    }
    public void setAvatarCardImageKey(String avatarImageKey0) {
        this.avatarCardImageKey = avatarImageKey0;
    }

    // empty means fall back to the built-in sleeveIndex
    public String getSleeveArtKey() {
        return sleeveArtKey == null ? "" : sleeveArtKey;
    }
    public void setSleeveArtKey(String sleeveArtKey0) {
        this.sleeveArtKey = sleeveArtKey0 == null ? "" : sleeveArtKey0;
    }

    // crop offset along the slack axis for a card-art sleeve; ignored for built-in sleeves
    public int getSleeveArtOffset() {
        return sleeveArtOffset;
    }
    public void setSleeveArtOffset(int sleeveArtOffset0) {
        this.sleeveArtOffset = sleeveArtOffset0;
    }

    public abstract void hear(LobbyPlayer player, String message);
}
