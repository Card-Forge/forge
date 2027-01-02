package forge.gamemodes.tournament;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import org.testng.annotations.Test;

import com.google.gson.Gson;

import forge.PlayerIdentity;
import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.DeckSection;
import forge.deck.io.DeckSerializer;
import forge.game.Game;
import forge.game.GameEndReason;
import forge.game.GameType;
import forge.game.Match;
import forge.game.player.Player;
import forge.gamemodes.gauntlet.Gauntlet;
import forge.gamemodes.gauntlet.GauntletData;
import forge.gamemodes.gauntlet.GauntletIO;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.GauntletLoss;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.localinstance.properties.ForgeConstants;
import forge.player.GamePlayerUtil;

public class TournamentFieldTest extends AITest {
    /** Two teams of two in a best of one, with the player on the first. */
    private static Tournament tournament() {
        return new Tournament("Test", new Settings(Structure.SINGLE_ELIMINATION, 0, 1, AiMatches.WEIGHTED, BetweenRounds.FREE, MatchShape.TWO_V_TWO, GauntletLoss.ENDS),
                List.of("P0", "P1", "P2", "P3"), 1);
    }

    private static List<PlayerIdentity> players() {
        return List.of(new PlayerIdentity("P0", 0, 0, ""), new PlayerIdentity("P1", 1, 1, "Default"), new PlayerIdentity("P2", 2, 2, ""),
                new PlayerIdentity("P3", 3, 3, ""));
    }

    private static List<Deck> decks() {
        return List.of(new Deck("Entered"), new Deck("Other"), new Deck("Third"), new Deck("Fourth"));
    }

    @Test
    public void winGoesToTheTeamThatWonTheGame() {
        initAndCreateGame();
        Tournament t = tournament();
        TournamentField field = new TournamentField(t, players(), GameType.Constructed, Set.of(), decks());
        TournamentRunner r = new TournamentRunner(field, new TournamentRunner.Host() {
            @Override
            public void open(TournamentPairing pairing) { }
            @Override
            public void save() { }
            @Override
            public void changed() { }
        });
        r.ready(0);
        TournamentPairing pairing = r.onScreen();
        // Every seat has the same player name, so only the team can tell the sides apart
        Match match = new Match(field.rules(), field.players(pairing, seat -> new LobbyPlayerAi("Same", null)), "Test");
        int winner = Tournament.entrants(pairing).get(1);
        Game game = match.createGame();
        for (Player p : game.getPlayers()) {
            if (p.getRegisteredPlayer().getTeamNumber() == 0) {
                p.concede();
            }
        }
        game.setGameOver(GameEndReason.AllOpposingTeamsLost);
        r.gameEnded(pairing, match);
        assertEquals(t.view().champion(), winner);
    }

    @Test
    public void savedDecksKeepTheirCardsAndFormat() {
        initAndCreateGame();
        Deck deck = new Deck("Mine");
        deck.getMain().add("Runeclaw Bear", 2);
        deck.getMain().add("Forest", 3);
        deck.getOrCreate(DeckSection.Sideboard).add("Shock", 1);
        Tournament t = tournament();
        TournamentField field = new TournamentField(t, players(), GameType.CommanderDraft, Set.of(GameType.Commander), decks());
        assertTrue(field.change(1, deck));

        Gson gson = new Gson();
        TournamentField.Saved saved = field.save();
        TournamentField.Saved read = gson.fromJson(gson.toJson(saved), TournamentField.Saved.class);
        assertEquals(read, saved);
        TournamentField loaded = TournamentField.fromSaved(t, read);
        assertEquals(loaded.deck(0).getName(), "Entered");
        assertEquals(loaded.deck(1).getMain(), deck.getMain());
        assertEquals(loaded.deck(1).get(DeckSection.Sideboard), deck.get(DeckSection.Sideboard));
    }

    @Test
    public void gauntletOpponentsFollowTheirFileNumbers() throws IOException {
        initAndCreateGame();
        File dir = Files.createTempDirectory("gauntlet").toFile();
        for (String file : List.of("10 Ten", "2 Two", "Extra", "01 One")) {
            Deck deck = new Deck(file.replaceAll("^\\d+ ", ""));
            deck.getMain().add("Forest", 1);
            DeckSerializer.writeDeck(deck, new File(dir, file + ".dck"));
        }
        assertEquals(GauntletIO.read(dir).getDecks().stream().map(Deck::getName).toList(), List.of("One", "Two", "Ten", "Extra"));
    }

    @Test
    public void gauntletDetailsAreReadFromItsFolder() throws IOException {
        initAndCreateGame();
        File dir = Files.createTempDirectory("gauntlet").toFile();
        Deck deck = new Deck("One");
        deck.getMain().add("Forest", 1);
        DeckSerializer.writeDeck(deck, new File(dir, "01 One.dck"));
        assertEquals(GauntletIO.read(dir).getTitle(), dir.getName());
        Files.writeString(new File(dir, "gauntlet.txt").toPath(), "[metadata]\nName=Modern Metagame\nDescription=Ranked decks from weakest to strongest.\nDate=2021-10\nFormat=\n");
        Gauntlet g = GauntletIO.read(dir);
        assertEquals(g.getTitle(), "Modern Metagame");
        assertEquals(g.getDatedTitle(), "Modern Metagame (October 2021)");
        assertEquals(g.getDetails(), new Gauntlet.Details("Modern Metagame", "Ranked decks from weakest to strongest.", null, "2021-10", null));
    }

    /** Ends the gauntlet's run with the player's next match, which is its only one if they win. */
    private static void endRun(Gauntlet g, boolean won) {
        Tournament t = g.getRun().tournament();
        TournamentPairing pairing = t.pairingOf(0);
        int mine = Tournament.entrants(pairing).indexOf(0);
        t.report(pairing, won ? mine : 1 - mine, (mine == 0) == won ? List.of(1, 0) : List.of(0, 1), Tournament.Decided.PLAYED);
        g.save();
        g.settle();
    }

    @Test
    public void onlyAWonRunCompletesItsContest() throws IOException {
        initAndCreateGame();
        assertTrue(ForgeConstants.USER_GAUNTLET_DIR.replace(File.separatorChar, '/').contains("/target/test-home/"), ForgeConstants.USER_GAUNTLET_DIR);
        // A new folder each run, because its completion is kept in the test home
        File dir = Files.createTempDirectory("contest").toFile();
        Deck deck = new Deck("One");
        deck.getMain().add("Forest", 1);
        DeckSerializer.writeDeck(deck, new File(dir, "01 One.dck"));
        Files.writeString(new File(dir, "gauntlet.txt").toPath(), "[metadata]\nName=One: " + dir.getName() + "\nFormat=Modern\n");
        Gauntlet contest = GauntletIO.read(dir);

        Gauntlet run = GauntletIO.startContest(contest, deck);
        // A folder's name cannot have the title's colon
        assertEquals(run.getName(), "One " + dir.getName());
        endRun(run, false);
        assertFalse(GauntletIO.isCompleted(contest));

        Gauntlet edited = GauntletIO.create(run.getName(), List.of(deck), false, deck);
        assertEquals(GauntletIO.read(edited.getFolder()).getDetails().format(), "Modern");
        endRun(edited, true);
        assertFalse(GauntletIO.isCompleted(contest));
        GauntletIO.delete(edited);

        run = GauntletIO.startContest(contest, deck);
        GauntletIO.rename(run, "Renamed " + dir.getName());
        run = GauntletIO.read(run.getFolder());
        endRun(run, true);
        assertTrue(GauntletIO.isCompleted(contest));
        GauntletIO.delete(run);
    }

    /** The old file has one win over three opponents. */
    @Test
    public void oldGauntletKeepsItsPlace() throws IOException {
        initAndCreateGame();
        File dir = Files.createTempDirectory("gauntlets").toFile();
        try (InputStream old = getClass().getResourceAsStream("Custom_1.dat")) {
            Files.copy(old, new File(dir, "Custom_1.dat").toPath());
        }
        GauntletData.convertOld(dir);
        Gauntlet g = GauntletIO.read(new File(dir, "Custom_1"));
        assertEquals(g.getWins(), 1);
        assertEquals(g.getUserDeck().getName(), "Mine");
        TournamentPairing next = g.getRun().tournament().pairingOf(0);
        assertEquals(g.getRun().deck(Tournament.entrants(next).get(1)).getName(), "Second");
        assertEquals(g.getDecks().get(1).getMain().countAll(), 5);
        assertTrue(new File(dir, "Custom_1.dat.bak").isFile());
    }

    @Test
    public void poolGauntletPlaysTheChosenOpponents() {
        initAndCreateGame();
        DeckGroup pool = new DeckGroup("Pool");
        pool.setHumanDeck(new Deck("Mine"));
        for (String name : List.of("A", "B", "C")) {
            pool.addAiDeck(new Deck(name));
        }
        TournamentField field = TournamentField.enterPool(pool, GameType.Sealed, players().get(0),
                new Settings(Structure.GAUNTLET, 0, 1, AiMatches.WEIGHTED, BetweenRounds.FREE, MatchShape.ONE_V_ONE, GauntletLoss.REPLAYS), List.of(2, 0));
        assertEquals(field.deck(1).getName(), "C");
        assertEquals(field.player(1).name(), GamePlayerUtil.poolOpponents("Pool", 3).get(2).name());
    }

    @Test
    public void newGauntletRunKeepsAnUnreadableSave() throws IOException {
        initAndCreateGame();
        File dir = Files.createTempDirectory("gauntlet").toFile();
        Deck deck = new Deck("One");
        deck.getMain().add("Forest", 1);
        DeckSerializer.writeDeck(deck, new File(dir, "01 One.dck"));
        File save = TournamentSaves.poolSave(dir);
        Files.writeString(save.toPath(), "damaged");
        GauntletIO.read(dir).newRun(deck, players().get(0), 0);
        assertEquals(Files.readString(new File(dir, save.getName() + ".bak").toPath()), "damaged");
    }
}
