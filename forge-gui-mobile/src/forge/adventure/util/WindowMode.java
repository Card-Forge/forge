package forge.adventure.util;

import com.badlogic.gdx.Application;
import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Graphics.DisplayMode;
import forge.Forge;
import forge.adventure.data.SettingData;
import forge.gui.GuiBase;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.OperatingSystem;

import java.util.ArrayList;
import java.util.List;

/**
 * The desktop display modes offered in the settings menus. They're stored as the fullScreen and borderlessFullScreen
 * settings, which the launcher reads before the preferences load, and mirrored to their preferences.
 * Desktop applies a change at once; the launcher reads the same settings on the next start.
 */
public enum WindowMode {
    WINDOWED("lblWindowed"),
    FULLSCREEN("lblFullScreen"),
    //fills the screen while other apps and monitors can be used without the game minimizing, see GameLauncher
    BORDERLESS("lblBorderlessFullScreen");

    private final String labelKey;

    WindowMode(String labelKey) {
        this.labelKey = labelKey;
    }

    public String getLabel() {
        return Forge.getLocalizer().getMessage(labelKey);
    }

    /**
     * Borderless is only offered on desktop: its window is set up by the desktop launcher, which mobile doesn't use,
     * and on macOS the menu bar and Dock would still cover the window.
     */
    private static boolean isBorderlessAvailable() {
        return !GuiBase.isMobile() && !OperatingSystem.isMac();
    }

    public static List<WindowMode> getAvailable() {
        List<WindowMode> modes = new ArrayList<>(List.of(values()));
        if (!isBorderlessAvailable()) {
            modes.remove(BORDERLESS);
        }
        return modes;
    }

    public static String[] getAvailableLabels() {
        return getAvailable().stream().map(WindowMode::getLabel).toArray(String[]::new);
    }

    public static WindowMode getCurrent() {
        SettingData settings = Config.instance().getSettingData();
        if (!settings.fullScreen) {
            return WINDOWED;
        }
        return settings.borderlessFullScreen && isBorderlessAvailable() ? BORDERLESS : FULLSCREEN;
    }

    public static WindowMode fromLabel(String label) {
        for (WindowMode mode : values()) {
            if (mode.getLabel().equals(label)) {
                return mode;
            }
        }
        return null;
    }

    public void apply() {
        SettingData settings = Config.instance().getSettingData();
        settings.fullScreen = this != WINDOWED;
        settings.borderlessFullScreen = this == BORDERLESS;
        Config.instance().saveSettings();
        FModel.getPreferences().setPref(FPref.UI_FULLSCREEN_MODE, settings.fullScreen);
        FModel.getPreferences().setPref(FPref.UI_BORDERLESS_FULLSCREEN, settings.borderlessFullScreen);
        FModel.getPreferences().save();
        applyToWindow();
    }

    // resizes the running desktop window to match the saved mode and video mode
    public static void applyToWindow() {
        if (Gdx.app.getType() != Application.ApplicationType.Desktop)
            return;
        WindowMode mode = getCurrent();
        Forge.setBorderlessFullscreen(mode == BORDERLESS);
        DisplayMode display = Gdx.graphics.getDisplayMode();
        // Linux borderless is really fullscreen, so as in the launcher it must not minimize on focus loss
        Forge.getDeviceAdapter().setAutoIconify(!(mode == BORDERLESS && OperatingSystem.isUnix()));
        if (mode == FULLSCREEN || (mode == BORDERLESS && OperatingSystem.isUnix())) {
            Gdx.graphics.setFullscreenMode(display);
        } else if (mode == BORDERLESS) {
            Gdx.graphics.setUndecorated(true);
            Gdx.graphics.setWindowedMode(display.width, display.height);
        } else {
            SettingData settings = Config.instance().getSettingData();
            int longSide = Math.max(settings.width, settings.height);
            int shortSide = Math.min(settings.width, settings.height);
            Gdx.graphics.setUndecorated(false);
            Gdx.graphics.setWindowedMode(Forge.isPortraitMode ? shortSide : longSide,
                    Forge.isPortraitMode ? longSide : shortSide);
        }
        Forge.updateMouseConfine();
    }
}
