package forge.screens.home.gauntlet;

import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import forge.deck.Deck;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gui.GuiChoose;
import forge.toolbox.FOptionPane;
import forge.util.Localizer;

/** What the two gauntlet builders share: saving the list of decks and opening a saved one. */
final class GauntletBuilds {
    private GauntletBuilds() {
    }

    /** Saves the decks as a gauntlet the player has not started. Returns its name, or null if it was not saved. */
    static String save(final String typed, final List<Deck> decks, final boolean commander) {
        // A started contest keeps its name, which can have characters that cleaning removes
        final String name = GauntletIO.list().stream().map(Gauntlet::getName).filter(typed.trim()::equalsIgnoreCase).findFirst()
                .orElseGet(() -> GauntletIO.cleanName(typed));
        // Warn if no name
        if (name.isEmpty()) {
            FOptionPane.showMessageDialog(
                    "Please name your gauntlet using the 'Gauntlet Name' box.",
                    "Save Error!",
                    FOptionPane.ERROR_ICON);
            return null;
        }
        if (decks.isEmpty()) {
            FOptionPane.showMessageDialog(Localizer.getInstance().getMessage("lblGauntletNeedsDeck"), "Save Error!", FOptionPane.ERROR_ICON);
            return null;
        }

        if (GauntletIO.isTaken(name)) {
            if (GauntletRun.isPlaying(name) || !FOptionPane.showConfirmDialog(
                    "There is already a gauntlet named '" + name + "'.\n"
                            + "All progress and data will be overwritten. Continue?",
                    "Overwrite Gauntlet?")) { return null; }
        }
        // Confirm if a new gauntlet will be created
        else if (!FOptionPane.showConfirmDialog(
                "This will create a new gauntlet named '" + name + "'. Continue?",
                "Create Gauntlet?")) { return null; }

        GauntletIO.create(name, decks, commander, null);
        return name;
    }

    /** Has the player choose one of their gauntlets. Null if they choose none. */
    static Gauntlet open(final boolean commander) {
        return GuiChoose.oneOrNone(Localizer.getInstance().getMessage("btnLoadaGauntlet"), GauntletIO.list().stream()
                .filter(g -> g.isCommander() == commander && !g.isQuick())
                .sorted(Comparator.comparing(Gauntlet::getName, String.CASE_INSENSITIVE_ORDER)).collect(Collectors.toList()));
    }
}
