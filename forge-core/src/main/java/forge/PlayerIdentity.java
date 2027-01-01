package forge;

/** An avatar or sleeve of -1 is not chosen yet. aiProfile is how the AI plays this player, or empty for the profile set in preferences. */
public record PlayerIdentity(String name, int avatar, int sleeve, String aiProfile) {
    public PlayerIdentity named(final String newName) {
        return new PlayerIdentity(newName, avatar, sleeve, aiProfile);
    }
}
