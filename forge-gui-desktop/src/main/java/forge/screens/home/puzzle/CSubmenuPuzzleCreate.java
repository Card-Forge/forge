package forge.screens.home.puzzle;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import javax.swing.JMenu;
import javax.swing.SwingUtilities;

import com.google.common.collect.Maps;

import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.puzzle.Puzzle;
import forge.gui.GuiBase;
import forge.gui.SOverlayUtils;
import forge.gui.framework.ICDoc;
import forge.gui.util.SGuiChoose;
import forge.gui.util.SOptionPane;
import forge.menus.IMenuProvider;
import forge.menus.MenuUtil;
import forge.util.Localizer;

public enum CSubmenuPuzzleCreate implements ICDoc, IMenuProvider {
    SINGLETON_INSTANCE;

    private VSubmenuPuzzleCreate view = VSubmenuPuzzleCreate.SINGLETON_INSTANCE;

    @Override
    public void register() {

    }

    @Override
    public void initialize() {
        view.getBtnStart().addActionListener(e -> startPuzzleCreate());
    }

    @Override
    public void update() {
        MenuUtil.setMenuProvider(this);
    }

    @Override
    public List<JMenu> getMenus() {
        final List<JMenu> menus = new ArrayList<>();
        menus.add(PuzzleGameMenu.getMenu());
        return menus;
    }

    private Map<String, List<String>> generateEmptyPuzzle(String firstPlayer) {
        Map<String, List<String>> emptyPuzzle = Maps.newHashMap();

        emptyPuzzle.put("metadata", Arrays.asList(
                "Name:New Puzzle",
                "URL:http://www.cardforge.org",
                "Goal:Win",
                "Turns:999",
                "Difficulty:Common",
                "Description:This is a completely empty puzzle placeholder."
                )
        );

        emptyPuzzle.put("state", Arrays.asList(
                "ActivePlayer=" + firstPlayer,
                "ActivePhase=upkeep",
                "HumanLife=20",
                "AILife=20"
                )
        );

        return emptyPuzzle;
    }

    private void startPuzzleCreate() {
        String firstPlayer = SGuiChoose.one(Localizer.getInstance().getMessage("lblWhoShouldBeFirstTakeTurn"),
                Arrays.asList("Human", "AI"));

        final Puzzle emptyPuzzle = new Puzzle(generateEmptyPuzzle(firstPlayer));

        SwingUtilities.invokeLater(() -> {
            SOverlayUtils.startGameOverlay();
            SOverlayUtils.showOverlay();
        });

        final HostedMatch hostedMatch = GuiBase.getInterface().hostMatch();
        hostedMatch.setStartGameHook(() -> {
            SOptionPane.showMessageDialog(Localizer.getInstance().getMessage("lblWelcomePuzzleModeMessage"),
                    Localizer.getInstance().getMessage("lblCreateNewPuzzle"), SOptionPane.WARNING_ICON);
            emptyPuzzle.applyToGame(hostedMatch.getGame());
            hostedMatch.refreshTitle();
        });

        hostedMatch.startMatch(Puzzle.prepareMatch(), GuiBase.getInterface().getNewGuiGame());

        SwingUtilities.invokeLater(SOverlayUtils::hideOverlay);
    }
}
