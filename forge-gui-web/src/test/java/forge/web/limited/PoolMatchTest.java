package forge.web.limited;

import forge.LobbyPlayer;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.SealedCardPoolGenerator;
import forge.gui.GuiBase;
import forge.model.FModel;
import forge.util.storage.IStorage;
import forge.web.PlayerSettings;
import forge.web.WebGuiBase;
import forge.web.WebTestSupport;
import forge.web.match.WebGuiGame;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotEquals;
import static org.testng.Assert.assertSame;

/** Tests that core's limited matches are played at the browser's table when the web gives them one. */
public class PoolMatchTest {
    private record Started(GameRules rules, List<RegisteredPlayer> players, RegisteredPlayer human) { }

    private String pool;

    @BeforeClass
    public void setUp() {
        WebTestSupport.initModel();
    }

    @AfterMethod(alwaysRun = true)
    public void cleanUp() {
        ui().playSolo(null);
        final IStorage<DeckGroup> kept = FModel.getDecks().getSealed();
        if (pool != null && kept.contains(pool)) {
            kept.delete(pool);
        }
    }

    // Fails if a match is not started at the browser's table, or an opponent is not the same player each time
    @Test
    public void matchIsPlayedAtTheBrowsersTableAgainstTheSameOpponent() {
        pool = "Pool match test " + UUID.randomUUID().toString().substring(0, 8);
        final SealedCardPoolGenerator gen = SealedCardPoolGenerator.createFull(6);
        final DeckGroup group = gen.buildDeckGroup(pool, gen.getCardPool(false), 2, false);
        FModel.getDecks().getSealed().add(group);

        final List<Started> started = new ArrayList<>();
        ui().playSolo(new WebGuiBase.SoloTable(() -> new WebGuiGame(PlayerSettings.saved()),
                (match, rules, players, human, begin) -> started.add(new Started(rules, players, human))));
        final List<Deck> ai = FModel.getDecks().getSealed().get(pool).getAiDecks();
        final List<Integer> opponents = List.of(0, 1, 0);
        for (final int opponent : opponents) {
            FModel.getLimitedMatch().startMatch(GameType.Sealed, group.getHumanDeck(), List.of(ai.get(opponent)));
        }

        assertEquals(started.size(), opponents.size());
        for (int i = 0; i < started.size(); i++) {
            final Started match = started.get(i);
            assertEquals(match.rules().getGameType(), GameType.Sealed);
            assertSame(match.players().get(0), match.human());
            assertEquals(cards(match.players().get(1).getDeck()), cards(ai.get(opponents.get(i))));
        }
        final LobbyPlayer first = opponent(started.get(0));
        final LobbyPlayer again = opponent(started.get(2));
        assertEquals(again.getName(), first.getName());
        assertEquals(again.getAvatarIndex(), first.getAvatarIndex());
        assertNotEquals(opponent(started.get(1)).getName(), first.getName());
    }

    private static LobbyPlayer opponent(final Started match) {
        return match.players().get(1).getPlayer();
    }

    private static WebGuiBase ui() {
        return (WebGuiBase) GuiBase.getInterface();
    }

    private static List<String> cards(final Deck deck) {
        return deck.getMain().toFlatList().stream().map(c -> c.getName()).sorted().toList();
    }
}
