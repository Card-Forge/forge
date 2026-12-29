package forge.player;

import forge.LobbyPlayer;
import forge.PlayerIdentity;
import forge.game.Game;
import forge.game.player.IGameEntitiesFactory;
import forge.game.player.Player;
import forge.game.player.PlayerController;
import forge.util.GuiDisplayUtil;

public class LobbyPlayerHuman extends LobbyPlayer implements IGameEntitiesFactory {
    private final AutoYieldStore yieldStore = new AutoYieldStore();

    public AutoYieldStore getYieldStore() { return yieldStore; }

    public LobbyPlayerHuman(final String name) {
        super(name);
    }
    public LobbyPlayerHuman(final PlayerIdentity identity) {
        super(identity);
    }

    @Override
    public PlayerController createMindSlaveController(final Player master, final Player slave) {
        return new PlayerControllerHuman(slave, this, (PlayerControllerHuman)master.getController());
    }

    @Override
    public Player createIngamePlayer(final Game game, final int id) {
        final Player player = new Player(GuiDisplayUtil.personalizeHuman(getName()), game, id);
        final PlayerControllerHuman controller = new PlayerControllerHuman(game, player, this);
        player.setFirstController(controller);
        return player;
    }

    @Override
    public void hear(final LobbyPlayer player, final String message) {
        //hostedMatch.getController().hear(player, message);
    }
}