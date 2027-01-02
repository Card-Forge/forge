package forge.web;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.gamemodes.net.EventFormat;
import forge.gamemodes.tournament.Tournament.AiMatches;
import forge.gamemodes.tournament.Tournament.BetweenRounds;
import forge.gamemodes.tournament.Tournament.GauntletLoss;
import forge.gamemodes.tournament.Tournament.MatchShape;
import forge.gamemodes.tournament.Tournament.Settings;
import forge.gamemodes.tournament.Tournament.Structure;
import forge.gui.GuiBase;
import forge.model.FModel;
import forge.util.storage.IStorage;
import forge.web.limited.OfflinePools;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Tests offline sealed driven from a browser. A pool is made, kept, opened, played and removed through the session's messages. */
public class OfflineSealedTest extends WebHubTest {
    private final List<String> made = new ArrayList<>();

    /** Core asks its questions through the installed GUI. The sessions must use the same GUI so the questions reach the browser. */
    @Override
    WebGuiBase gui() {
        return (WebGuiBase) GuiBase.getInterface();
    }

    @Override
    void afterDisconnecting() {
        final IStorage<DeckGroup> sealed = FModel.getDecks().getSealed();
        for (final String name : made) {
            if (sealed.contains(name)) {
                sealed.delete(name);
            }
        }
        made.clear();
    }

    /** Connects the host and opens the Limited page of the given kind ("SEALED" or "BOOSTER_DRAFT"). */
    private TestBrowser host(final String kind) throws InterruptedException {
        final TestBrowser host = connect("host");
        sessions.onMessage(host, TestBrowser.action("claimHost"));
        Assert.assertNotNull(host.awaitMatching("hello", h -> h.get("host").getAsBoolean()));
        sessions.onMessage(host, message("setName", "name", "Host"));
        sessions.onMessage(host, message("limitedOpen", "kind", kind));
        host.awaitMatching("hello", h -> "event".equals(h.get("screen").getAsString()), "the Limited page never opened");
        return host;
    }

    /** The editor opened on this pool. A session that kept an earlier test's editor resends that editor on connect. */
    private static JsonObject editorOn(final TestBrowser host, final String name) throws InterruptedException {
        return host.awaitMatching("editor", m -> m.has("state") && name.equals(m.getAsJsonObject("state").get("name").getAsString()));
    }

    private String name() {
        final String name = "Sealed test " + UUID.randomUUID().toString().substring(0, 8);
        made.add(name);
        return name;
    }

    private static JsonObject full(final String name, final boolean replace) {
        return message("sealedCreate", "product", "Full", "packs", 6, "name", name, "replace", replace, "players", 2);
    }

    // Fails if a pool is overwritten without the player confirming. Desktop asks before replacing a pool
    @Test(timeOut = 120_000)
    public void aTakenNameNeedsConfirming() throws Exception {
        final TestBrowser host = host("SEALED");
        final String name = name();
        sessions.onMessage(host, full(name, false));
        Assert.assertNotNull(editorOn(host, name));
        final Deck first = FModel.getDecks().getSealed().get(name).getHumanDeck();
        host.got.clear();
        sessions.onMessage(host, full(name, false));
        host.awaitMatching("nameTaken", m -> name.equals(m.get("name").getAsString()), "the taken name was not reported");
        Assert.assertSame(FModel.getDecks().getSealed().get(name).getHumanDeck(), first, "the pool was replaced without asking");
        sessions.onMessage(host, full(name, true));
        Assert.assertNotNull(editorOn(host, name));
        Assert.assertNotSame(FModel.getDecks().getSealed().get(name).getHumanDeck(), first, "a confirmed replace did not replace");
    }

    // Fails if a pool loses the player count or the tournament chosen for it, or a pool that replaces it keeps its tournament
    @Test(timeOut = 120_000)
    public void aPoolKeepsItsPlayersAndTournament() throws Exception {
        final TestBrowser host = host("SEALED");
        final String name = name();
        final JsonObject create = full(name, false);
        create.addProperty("players", 3);
        final Settings chosen = new Settings(Structure.ROUND_ROBIN, 3, 1, AiMatches.WEIGHTED, BetweenRounds.LOCKED, MatchShape.ONE_V_ONE, GauntletLoss.ENDS);
        create.add("tourney", new Gson().toJsonTree(chosen));
        sessions.onMessage(host, create);
        Assert.assertNotNull(editorOn(host, name));
        final DeckGroup pool = FModel.getDecks().getSealed().get(name);
        Assert.assertEquals(pool.getAiDecks().size(), 2);
        Assert.assertEquals(OfflinePools.planned(EventFormat.SEALED, pool), chosen);
        host.got.clear();
        sessions.onMessage(host, full(name, true));
        Assert.assertNotNull(editorOn(host, name));
        Assert.assertNull(OfflinePools.planned(EventFormat.SEALED, FModel.getDecks().getSealed().get(name)));
    }

    // Fails if a free-for-all from a draft pool seats no more than three opponents
    @Test(timeOut = 120_000)
    public void aDraftFreeForAllSeatsEveryOpponent() throws Exception {
        final String name = "Draft test " + UUID.randomUUID().toString().substring(0, 8);
        final DeckGroup group = new DeckGroup(name);
        group.setHumanDeck(TestDecks.of(name, "Forest", 40));
        for (int i = 0; i < 7; i++) {
            // Enough spells to keep an opening hand. A deck of only lands mulligans many times, and core waits at each one
            group.addAiDeck(TestDecks.of("Opponent " + (i + 1), "Mountain", 17, "Goblin Piker", 23));
        }
        final IStorage<DeckGroup> drafts = FModel.getDecks().getDraft();
        drafts.add(group);
        try {
            final TestBrowser host = host("BOOSTER_DRAFT");
            sessions.onMessage(host, message("poolOpen", "name", name));
            // A game count of 0 is ignored, so the saved games-per-match stays as other tests expect it
            sessions.onMessage(host, message("poolPlay", "name", name, "mode", "several", "opponent", 0, "count", 7, "games", 0));
            awaitTrue(() -> sessions.hostLobby() != null && sessions.hostLobby().getHostedMatch() != null
                    && sessions.hostLobby().getHostedMatch().getGame() != null, "the free-for-all never started");
            Assert.assertEquals(sessions.hostLobby().getHostedMatch().getGame().getRegisteredPlayers().size(), 8);
            awaitPriority(host);
            send(host, TestBrowser.action("leave"));
            host.awaitMatching("hello", h -> "event".equals(h.get("screen").getAsString()), "leaving did not return to the pool");
        } finally {
            drafts.delete(name);
        }
    }
}
