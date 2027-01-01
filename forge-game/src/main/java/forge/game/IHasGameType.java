package forge.game;

public interface IHasGameType {
    GameType getGameType();

    /** The format every deck must be legal in, or null when none is set. */
    GameFormat getFormat();
}
