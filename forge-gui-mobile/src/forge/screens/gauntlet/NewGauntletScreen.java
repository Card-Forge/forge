package forge.screens.gauntlet;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import forge.Forge;
import forge.assets.FSkinFont;
import forge.deck.Deck;
import forge.deck.DeckType;
import forge.deck.FDeckChooser;
import forge.game.GameType;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.gauntlet.GauntletRun;
import forge.gamemodes.gauntlet.GauntletUtil;
import forge.screens.LaunchScreen;
import forge.screens.home.NewGameMenu;
import forge.toolbox.FLabel;
import forge.toolbox.FTextArea;
import forge.toolbox.GuiChoose;
import forge.toolbox.ListChooser;
import forge.util.Utils;

public class NewGauntletScreen extends LaunchScreen {
    private static final float PADDING = Utils.scale(10);

    private final FTextArea lblDesc = add(new FTextArea(false,
            Forge.getLocalizer().getMessage("lblGauntletText1") + "\n\n" +
            Forge.getLocalizer().getMessage("lblGauntletText2") + "\n\n" +
            Forge.getLocalizer().getMessage("lblGauntletText3")));

    public NewGauntletScreen() {
        super(null, NewGameMenu.getMenu());

        lblDesc.setFont(FSkinFont.get(12));
        lblDesc.setTextColor(FLabel.getInlineLabelColor());
    }

    @Override
    protected void doLayoutAboveBtnStart(float startY, float width, float height) {
        float x = PADDING;
        float y = startY + PADDING;
        float w = width - 2 * PADDING;
        float h = height - y - PADDING;
        lblDesc.setBounds(x, y, w, h);
    }

    @Override
    protected void startMatch() {
        GuiChoose.oneOrNone(Forge.getLocalizer().getMessage("lblSelectGauntletType"), new String[] {
                Forge.getLocalizer().getMessage("lblQuickGauntlet"),
                Forge.getLocalizer().getMessage("lblCustomGauntlet"),
                Forge.getLocalizer().getMessage("lblGauntletContest"),
                Forge.getLocalizer().getMessage("lblQuickCommanderGauntlet"),
                Forge.getLocalizer().getMessage("lblCustomCommanderGauntlet"),
        }, result -> {
            if (result == null) { return; }

            if (Forge.getLocalizer().getMessage("lblQuickGauntlet").equals(result)) {
                createQuickGauntlet();
            } else if(Forge.getLocalizer().getMessage("lblCustomGauntlet").equals(result)) {
                createCustomGauntlet();
            } else if(Forge.getLocalizer().getMessage("lblQuickCommanderGauntlet").equals(result)) {
                createQuickCommandGauntlet();
            } else if(Forge.getLocalizer().getMessage("lblCustomCommanderGauntlet").equals(result)) {
                createCustomCommanderGauntlet();
            } else {
                createGauntletContest();
            }
        });
    }

    private void createQuickCommandGauntlet() {
        GuiChoose.getInteger(Forge.getLocalizer().getMessage("lblHowManyOpponents"), 3, 50, numOpponents -> {
            if (numOpponents == null) { return; }

            ListChooser<DeckType> chooser = new ListChooser<>(
                    Forge.getLocalizer().getMessage("lblChooseAllowedDeckTypeOpponents"), 0, 11, Arrays.asList(DeckType.COMMANDER_DECK,
                    DeckType.PRECON_COMMANDER_DECK,
                    DeckType.RANDOM_COMMANDER_DECK), null, allowedDeckTypes -> {
                        if (allowedDeckTypes == null || allowedDeckTypes.isEmpty()) {
                            return;
                        }

                        FDeckChooser.promptForDeck(Forge.getLocalizer().getMessage("lblSelectYourDeck"), GameType.Commander, false, userDeck -> {
                            if (userDeck == null) {
                                return;
                            }

                            launchGauntlet(GauntletIO.nextName(GauntletIO.PREFIX_COMMANDER), GauntletUtil.commanderDecks(numOpponents, allowedDeckTypes), true, userDeck);
                        });
                    });
            chooser.show(null, false); /*setting selectMax to true will select all available option*/
        });
    }

    private void createQuickGauntlet() {
        GuiChoose.getInteger(Forge.getLocalizer().getMessage("lblHowManyOpponents"), 3, 50, numOpponents -> {
            if (numOpponents == null) { return; }

            ListChooser<DeckType> chooser = new ListChooser<>(
                    Forge.getLocalizer().getMessage("lblChooseAllowedDeckTypeOpponents"), 0, 11, Arrays.asList(DeckType.CUSTOM_DECK,
                    DeckType.PRECONSTRUCTED_DECK,
                    DeckType.QUEST_OPPONENT_DECK,
                    DeckType.COLOR_DECK,
                    DeckType.STANDARD_COLOR_DECK,
                    DeckType.STANDARD_CARDGEN_DECK,
                    DeckType.MODERN_COLOR_DECK,
                    DeckType.PIONEER_CARDGEN_DECK,
                    DeckType.HISTORIC_CARDGEN_DECK,
                    DeckType.MODERN_CARDGEN_DECK,
                    DeckType.LEGACY_CARDGEN_DECK,
                    DeckType.VINTAGE_CARDGEN_DECK,
                    DeckType.PAUPER_CARDGEN_DECK,
                    DeckType.THEME_DECK), null, allowedDeckTypes -> {
                        if (allowedDeckTypes == null || allowedDeckTypes.isEmpty()) {
                            return;
                        }

                        FDeckChooser.promptForDeck(Forge.getLocalizer().getMessage("lblSelectYourDeck"), GameType.Gauntlet, false, userDeck -> {
                            if (userDeck == null) {
                                return;
                            }

                            launchGauntlet(GauntletIO.nextName(GauntletIO.PREFIX_QUICK), GauntletUtil.quickDecks(numOpponents, allowedDeckTypes, null), false, userDeck);
                        });
                    });
            chooser.show(null, false); /*setting selectMax to true will select all available option*/
        });
    }

    private void createCustomGauntlet() {
        GuiChoose.getInteger(Forge.getLocalizer().getMessage("lblHowManyOpponents"), 3, 50, numOpponents -> {
            if (numOpponents == null) { return; }

            promptForAiDeck(new ArrayList<>(), false, numOpponents);
        });
    }

    private void createCustomCommanderGauntlet() {
        GuiChoose.getInteger(Forge.getLocalizer().getMessage("lblHowManyOpponents"), 3, 50, numOpponents -> {
            if (numOpponents == null) { return; }

            promptForAiDeck(new ArrayList<>(), true, numOpponents);
        });
    }

    private void promptForAiDeck(final List<Deck> decks, final boolean commander, final int numOpponents) {
        final int opponentNum = decks.size() + 1;
        final GameType gameType = commander ? GameType.CommanderGauntlet : GameType.Gauntlet;
        FDeckChooser.promptForDeck(Forge.getLocalizer().getMessage("lblSelectDeckForOpponent") + " " + opponentNum + " / " + numOpponents, gameType, true, aiDeck -> {
            if (aiDeck == null) { return; }

            decks.add(aiDeck);

            if (opponentNum < numOpponents) {
                promptForAiDeck(decks, commander, numOpponents);
            }
            else {
                //once all ai decks have been selected, prompt for user deck
                FDeckChooser.promptForDeck(Forge.getLocalizer().getMessage("lblSelectYourDeck"), gameType, false, userDeck -> {
                    if (userDeck == null) { return; }

                    launchGauntlet(GauntletIO.nextName(GauntletIO.PREFIX_CUSTOM), decks, commander, userDeck);
                });
            }
        });
    }

    private void createGauntletContest() {
        GuiChoose.oneOrNone(Forge.getLocalizer().getMessage("lblSelectGauntletContest"), GauntletIO.contests(), contest -> {
            if (contest == null) { return; }

            FDeckChooser.promptForDeck(Forge.getLocalizer().getMessage("lblSelectYourDeck"), contest.isCommander() ? GameType.CommanderGauntlet : GameType.Gauntlet, false, userDeck -> {
                if (userDeck == null) { return; }

                //create copy of contest to use as gauntlet
                launchGauntlet(GauntletIO.freeName(contest.getName()), contest.getDecks(), contest.isCommander(), userDeck);
            });
        });
    }

    private void launchGauntlet(final String name, final List<Deck> decks, final boolean commander, final Deck userDeck) {
        if (GauntletRun.canStart()) {
            GauntletRun.start(GauntletIO.create(name, decks, commander, userDeck));
        }
    }
}
