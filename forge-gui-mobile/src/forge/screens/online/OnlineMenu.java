package forge.screens.online;

import static forge.screens.online.OnlineLobbyScreen.getGameLobby;

import forge.Forge;
import forge.assets.FImage;
import forge.assets.FSkinImage;
import forge.gamemodes.net.server.FServerManager;
import forge.gamemodes.net.server.HostingServer;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.menu.FMenuItem;
import forge.menu.FPopupMenu;
import forge.model.FModel;
import forge.screens.FScreen;
import forge.toolbox.FOptionPane;

public class OnlineMenu extends FPopupMenu {
    public enum OnlineScreen {
        Lobby("lblPlayOnline", FSkinImage.FAVICON, OnlineLobbyScreen.class, null),
        Chat("lblChat", FSkinImage.QUEST_NOTES, OnlineChatScreen.class, null),
        ServerUrl("lblServerURL", FSkinImage.INFORMATION, null, ServerAddressesDialog::show),
        Disconnect("lblDisconnect", FSkinImage.DELETE, null, OnlineMenu::handleDisconnect);

        private final FMenuItem item;
        private final Class<? extends FScreen> screenClass;
        private final Runnable customAction;
        private FScreen screen;

        OnlineScreen(final String caption0, final FImage icon0, final Class<? extends FScreen> screenClass0, final Runnable customAction0) {
            screenClass = screenClass0;
            customAction = customAction0;
            item = new FMenuItem(Forge.getLocalizer().getMessage(caption0), icon0, e -> {
                if (customAction != null) {
                    customAction.run();
                    return;
                }
                Forge.back(); //remove current screen from chain
                open();
                setPreferredScreen(OnlineScreen.this);
            });
        }
        
        private void initializeScreen() {
            if (screen == null) { //don't initialize screen until it's opened the first time
                try {
                    screen = screenClass.getConstructor().newInstance();
                    screen.setHeaderCaption(Forge.getLocalizer().getMessage("lblPlayOnline") + " - " + item.getText());
                }
                catch (Exception e) {
                    e.printStackTrace();
                    return;
                }
            }
            update();
        }

        public void open() {
            initializeScreen();
            Forge.openScreen(screen);
        }

        public void setAsBackScreen(boolean replace) {
            initializeScreen();
            Forge.setBackScreen(screen, replace);
        }

        public FScreen getScreen() {
            initializeScreen();
            return screen;
        }

        public void update(){
            Disconnect.item.setEnabled(getGameLobby() != null);
            ServerUrl.item.setEnabled(HostingServer.isHosting());
        }
    }

    private static final ForgePreferences prefs = FModel.getPreferences();
    private static final OnlineMenu menu = new OnlineMenu();
    private static OnlineScreen preferredScreen;

    static {
        try {
            preferredScreen = OnlineScreen.valueOf(prefs.getPref(FPref.PLAY_ONLINE_SCREEN));
        }
        catch (Exception ex) {
            ex.printStackTrace();
            preferredScreen = OnlineScreen.Lobby;
            prefs.setPref(FPref.PLAY_ONLINE_SCREEN, preferredScreen.name());
            prefs.save();
        }
    }

    public static OnlineScreen getPreferredScreen() {
        return preferredScreen;
    }
    public static void setPreferredScreen(OnlineScreen preferredScreen0) {
        if (preferredScreen == preferredScreen0) { return; }
        preferredScreen = preferredScreen0;
        prefs.setPref(FPref.PLAY_ONLINE_SCREEN, preferredScreen.name());
        prefs.save();
    }

    public static OnlineMenu getMenu() {
        return menu;
    }

    private OnlineMenu() {
    }

    private static void handleDisconnect() {
        FOptionPane.showConfirmDialog(
                Forge.getLocalizer().getMessage("lblLeaveLobbyDescription"),
                Forge.getLocalizer().getMessage("lblDisconnect"), result -> {
                    if (result) {
                        if (HostingServer.isHosting()) {
                            FServerManager.getInstance().unsetReady();
                            FServerManager.getInstance().stopServer();
                        }

                        if (OnlineLobbyScreen.getfGameClient() != null)
                            OnlineLobbyScreen.closeClient();

                        OnlineLobbyScreen.clearGameLobby();
                        setPreferredScreen(OnlineScreen.Lobby);
                        final FScreen lobby = OnlineScreen.Lobby.getScreen();
                        if (Forge.getCurrentScreen() == lobby) {
                            lobby.revalidate();
                        } else {
                            Forge.openScreen(lobby, true);
                        }
                    }
                });
    }

    @Override
    protected void buildMenu() {
        FScreen currentScreen = Forge.getCurrentScreen();
        for (OnlineScreen ngs : OnlineScreen.values()) {
            addItem(ngs.item);
            ngs.item.setSelected(currentScreen == ngs.screen);
        }
    }
}
