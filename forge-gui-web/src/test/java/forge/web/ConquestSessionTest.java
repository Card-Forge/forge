package forge.web;

import com.google.gson.JsonObject;
import forge.deck.Deck;
import forge.game.GameType;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.planarconquest.ConquestCommander;
import forge.gamemodes.planarconquest.ConquestData;
import forge.gamemodes.planarconquest.ConquestLocation;
import forge.gamemodes.planarconquest.ConquestPlane;
import forge.gamemodes.planarconquest.ConquestPreferences.CQPref;
import forge.gamemodes.planarconquest.ConquestUtil;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.campaign.planarconquest.ConquestGame;
import forge.web.deck.LegalityScope;
import forge.web.deck.DeckImport;
import forge.web.protocol.CampaignProtocol.CampaignResult;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Tests a conquest driven from a browser. */
public class ConquestSessionTest extends WebHubTest {
    @Override
    WebGuiBase gui() {
        return (WebGuiBase) GuiBase.getInterface();
    }

    @Override
    void afterDisconnecting() {
        ConquestFixture.cleanUp();
    }

    private TestBrowser hostInConquest(final ConquestData data) throws InterruptedException {
        final TestBrowser host = onTheShelf();
        send(host, message("campaignLoad", "name", data.getName()));
        host.awaitMatching("hello", h -> data.getName().equals(str(h, "campaignSave")), "the conquest did not open");
        host.awaitMatching("conquestState", s -> true, "the map was not sent");
        return host;
    }

    // Fails if Battle starts a match with a deck Conquest does not allow
    @Test(timeOut = 120_000)
    public void anIllegalDeckDoesNotBattle() throws Exception {
        final ConquestData data = ConquestFixture.create("Zendikar");
        final TestBrowser host = hostInConquest(data);
        FModel.getConquest().getModel().getSelectedCommander().getDeck().getMain().clear();
        send(host, TestBrowser.action("conquestBattle"));
        host.awaitMatching("error", e -> true, "the illegal deck was not reported");
        Assert.assertNull(FModel.getConquest().getActiveBattle());
    }

    // Fails if a browser without the host's seat can open a conquest
    @Test(timeOut = 120_000)
    public void aGuestCannotOpenConquest() throws Exception {
        final TestBrowser guest = connect("guest");
        sessions.onMessage(guest, message("setName", "name", "Guest"));
        // The guest is refused on the socket thread, before any campaign work is queued
        send(guest, message("campaignOpen", "mode", "planarconquest"));
        Assert.assertFalse(guest.got.stream().anyMatch(m -> "conquestSaves".equals(m.get("t").getAsString())));
    }

    private boolean devModeBefore;

    @BeforeClass
    public void allowTheWheelToBeSet() {
        WebTestSupport.initModel();
        devModeBefore = FModel.getPreferences().getPrefBoolean(FPref.DEV_MODE_ENABLED);
        FModel.getPreferences().setPref(FPref.DEV_MODE_ENABLED, true);
    }

    @AfterClass(alwaysRun = true)
    public void restoreDevMode() {
        FModel.getPreferences().setPref(FPref.DEV_MODE_ENABLED, devModeBefore);
    }

    // Fails if a win is not recorded and rewarded exactly once, or another battle starts before its reward is claimed
    @Test
    public void aWinIsRecordedAndRewardedOnce() {
        final ConquestData data = ConquestFixture.create("Zendikar");
        final int shards = data.getAEtherShards();
        final int wheelShards = FModel.getConquestPreferences().getPrefInt(CQPref.AETHER_WHEEL_SHARDS);
        final int emblems = FModel.getConquestPreferences().getPrefInt(CQPref.PLANESWALK_CONQUER_EMBLEMS);
        final ConquestGame conquest = new ConquestGame();
        final CampaignTable table = new CampaignTable(conquest, data.getName());
        table.send(TestBrowser.action("conquestBattle"));
        table.send(message("devConquestWheel", "outcome", "SHARDS"));
        final CampaignResult result = table.finishGame(true);
        Assert.assertTrue(result.won());
        Assert.assertTrue(result.line().endsWith(Localizer.getInstance().getMessage("lblWebConquestFirstConquest")), "the result does not say the event is conquered");
        conquest.left("leave");

        final ConquestData model = FModel.getConquest().getModel();
        Assert.assertTrue(model.getCurrentPlaneData().hasConquered(model.getCurrentLocation()));
        Assert.assertEquals(model.getCurrentPlaneData().getEventRecord(model.getCurrentLocation()).getTotalWins(), 1);
        Assert.assertEquals(model.getPlaneswalkEmblems(), emblems);
        Assert.assertEquals(model.getAEtherShards(), shards + wheelShards);
        Assert.assertEquals(conquest.reward().steps().stream().map(s -> s.kind() + " " + s.amount()).toList(),
                List.of("WHEEL " + emblems, "AMOUNT " + wheelShards), "the first conquest's emblems are not shown with the wheel");

        // The reward may lead to a battle that cannot be refused, so no other battle starts until it is claimed
        table.send(TestBrowser.action("conquestBattle"));
        Assert.assertNull(FModel.getConquest().getActiveBattle(), "a battle started over a reward still to be shown");
        conquest.claim(table);
        Assert.assertNull(conquest.reward());
        table.send(TestBrowser.action("conquestBattle"));
        Assert.assertNotNull(FModel.getConquest().getActiveBattle(), "no battle starts after the reward is claimed");
    }

    // Fails if one unreadable save stops the other saves from being listed
    @Test
    public void anUnreadableSaveDoesNotHideTheOthers() throws Exception {
        final ConquestData data = ConquestFixture.create("Zendikar");
        final String broken = ConquestFixture.broken("<data><planeswalker>nothing a card database knows</planeswalker>");
        // A card with no name stops the read after the planeswalker and the place, before the planes
        final String halfRead = ConquestFixture.broken("<data><planeswalker art=\"1\" name=\"A-Ellywick Tumblestrum\" set=\"AFR\"/>"
                + "<currentLocation col=\"0\" plane=\"Zendikar\" regionIndex=\"0\" row=\"0\"/>"
                + "<unlockedCards><card art=\"1\" name=\"\" set=\"C16\"/></unlockedCards></data>");
        final List<String> names = new ConquestGame().saves().saves().stream().map(s -> s.name()).toList();
        Assert.assertTrue(names.contains(data.getName()), "the readable save is not listed");
        Assert.assertFalse(names.contains(broken), "a save with no planeswalker or place is listed");
        Assert.assertFalse(names.contains(halfRead), "a save with no planes is listed");
    }

    // The session lives longer than a test. Without this, the next test's browser would see an open editor or a removed conquest
    @AfterMethod(alwaysRun = true)
    public void leaveTheConquest() throws InterruptedException {
        leaveCampaign("planarconquest", "conquestSaves");
    }

    /** Opens the selected commander's deck in the editor and returns the editor's state. */
    private JsonObject editing(final TestBrowser host) throws InterruptedException {
        editor = host;
        send(host, message("conquestEditDeck", "commander", FModel.getConquest().getModel().getSelectedCommander().getName()));
        return host.awaitMatching("editor", e -> e.has("state"), "the editor did not open").getAsJsonObject("state");
    }

    /** Sends the message and returns the editor's state from its reply. */
    private JsonObject edited(final TestBrowser host, final JsonObject message) throws InterruptedException {
        send(host, message);
        return host.awaitMatching("editor", e -> e.has("state"), "the editor did not answer").getAsJsonObject("state");
    }

    private static List<String> mainNames(final JsonObject editorState) {
        final List<String> names = new ArrayList<>();
        editorState.getAsJsonArray("main").forEach(g -> g.getAsJsonObject().getAsJsonArray("cards")
                .forEach(c -> names.add(c.getAsJsonObject().get("name").getAsString())));
        return names;
    }

    /** Owned cards that are not in a deck, not exiled, not basic lands, and not a commander or the planeswalker, in name order. */
    private static List<PaperCard> spares(final ConquestData data) {
        final List<PaperCard> out = new ArrayList<>();
        for (final PaperCard card : data.getUnlockedCards()) {
            boolean used = card.equals(data.getPlaneswalker()) || data.isInExile(card) || card.getRules().getType().isBasicLand();
            for (final ConquestCommander c : data.getCommanders()) {
                used |= c.getCard().equals(card) || c.getDeck().getMain().countByName(card.getName()) > 0;
            }
            if (!used) {
                out.add(card);
            }
        }
        out.sort((a, b) -> a.getName().compareTo(b.getName()));
        return out;
    }

    /** A card the conquest does not own under any printing. */
    private static PaperCard stranger(final ConquestData data) {
        final Set<String> owned = new HashSet<>();
        data.getUnlockedCards().forEach(c -> owned.add(c.getName()));
        for (final PaperCard card : FModel.getMagicDb().getCommonCards().getUniqueCards()) {
            if (!owned.contains(card.getName()) && card.getRules().getType().isCreature() && !card.getRules().getType().isLegendary()) {
                return card;
            }
        }
        throw new AssertionError("every card is owned");
    }

    private static Deck storedDeck(final String name) {
        return FModel.getConquest().getDecks().get(name);
    }

    // Fails if the editor's catalogue lists a card that is exiled or not owned, or such a card can be added to the deck
    @Test(timeOut = 120_000)
    public void theEditorOffersOnlyOwnedCards() throws Exception {
        final TestBrowser host = hostInConquest(ConquestFixture.createWithSpares());
        final ConquestData data = FModel.getConquest().getModel();
        final PaperCard exiled = spares(data).get(0);
        data.exile(List.of(exiled));
        final JsonObject opened = editing(host);
        Assert.assertEquals(str(opened, "collection"), data.getName());
        send(host, message("catalogue", "request", 1, "text", "", "colours", "", "type", "any", "filters", "",
                "sort", "name", "offset", 0, "showAll", true));
        final JsonObject page = host.awaitMatching("catalogue", c -> true, "the catalogue did not answer");
        final Set<String> available = new HashSet<>();
        ConquestUtil.getAvailablePool().forEach(e -> available.add(e.getKey().getName()));
        final List<String> listed = new ArrayList<>();
        page.getAsJsonArray("rows").forEach(r -> listed.add(r.getAsJsonObject().get("name").getAsString()));
        Assert.assertFalse(listed.isEmpty(), "the catalogue is empty");
        Assert.assertTrue(available.containsAll(listed), "the catalogue lists cards that are not owned: " + listed);
        Assert.assertFalse(listed.contains(exiled.getName()), "an exiled card is offered");
        Assert.assertEquals(page.get("total").getAsInt(), available.size());

        final String stranger = stranger(data).getName();
        final JsonObject after = edited(host, message("editorEdit", "op", "add", "name", stranger, "to", "Main", "count", 1));
        Assert.assertFalse(mainNames(after).contains(stranger), "a card that is not owned was added");
        Assert.assertTrue(host.got.stream().anyMatch(m -> "notice".equals(m.get("t").getAsString())), "the refusal was not said");
        final JsonObject again = edited(host, message("editorEdit", "op", "add", "name", exiled.getName(), "to", "Main", "count", 1));
        Assert.assertFalse(mainNames(again).contains(exiled.getName()), "an exiled card was added");
    }

    // Fails if a card added in the editor is not in the next battle's deck, or the map does not get the deck's new size on close
    @Test(timeOut = 120_000)
    public void anEditedDeckIsTheDeckFoughtWith() throws Exception {
        final TestBrowser host = hostInConquest(ConquestFixture.createWithSpares());
        final ConquestData data = FModel.getConquest().getModel();
        final String spare = spares(data).get(0).getName();
        final int size = data.getSelectedCommander().getDeck().getMain().countAll();
        editing(host);
        Assert.assertTrue(mainNames(edited(host, message("editorEdit", "op", "add", "name", spare, "to", "Main", "count", 1))).contains(spare));
        send(host, TestBrowser.action("editorClose"));
        host.awaitMatching("conquestState", s -> s.getAsJsonObject("commander").get("deckSize").getAsInt() == size + 1,
                "the map was not told the deck's new size");
        onUi(() -> {
            final ConquestLocation loc = data.getCurrentLocation();
            final PreparedMatch prepared = FModel.getConquest().prepareBattle(loc.getEvent().createBattle(loc, 0), null);
            try {
                Assert.assertEquals(prepared.human().getDeck().getMain().countByName(spare), 1, "the battle's deck lacks the card added");
            } finally {
                FModel.getConquest().cancelBattle();
            }
        });
    }

    // Fails if an import adds a card that is not owned, drops an owned card listed under another printing, or refuses the basic lands
    @Test(timeOut = 120_000)
    public void importTakesOnlyOwnedCards() throws Exception {
        final TestBrowser host = hostInConquest(ConquestFixture.createWithSpares());
        final ConquestData data = FModel.getConquest().getModel();
        PaperCard owned = null;
        PaperCard otherPrinting = null;
        for (final PaperCard spare : spares(data)) {
            for (final PaperCard printing : FModel.getMagicDb().getCommonCards().getAllCards(spare.getName())) {
                if (!printing.getEdition().equals(spare.getEdition())) {
                    owned = spare;
                    otherPrinting = printing;
                }
            }
        }
        Assert.assertNotNull(owned, "the conquest owns no spare card with a second printing");
        final String stranger = stranger(data).getName();
        final int forests = data.getSelectedCommander().getDeck().getMain().countByName("Forest");
        final String list = "1 " + owned.getName() + " (" + otherPrinting.getEdition() + ")\n1 " + stranger + "\n5 Forest\n";
        Assert.assertNotEquals(DeckImport.read(list, LegalityScope.of(GameType.PlanarConquest, null)).deck().getMain().toFlatList().get(0), owned,
                "the list names the printing owned, so it shows nothing");
        editing(host);
        send(host, message("importRead", "request", 7, "text", list, "format", "PlanarConquest", "unrestricted", false));
        final JsonObject read = host.awaitMatching("importResult", r -> true, "the list was not read");
        Assert.assertEquals(read.getAsJsonArray("lines").get(0).getAsJsonObject().get("kind").getAsString(), "read");
        Assert.assertEquals(read.getAsJsonArray("lines").get(1).getAsJsonObject().get("kind").getAsString(), "problem",
                "a card that is not owned was not marked");
        Assert.assertEquals(read.getAsJsonArray("lines").get(2).getAsJsonObject().get("kind").getAsString(), "read");
        Assert.assertEquals(read.getAsJsonObject("summary").get("notImported").getAsInt(), 1);

        final JsonObject added = edited(host, message("importCommit", "text", list, "name", "Imported", "format", "PlanarConquest",
                "unrestricted", false, "action", "add"));
        Assert.assertTrue(mainNames(added).contains(owned.getName()), "the owned card was left out");
        Assert.assertFalse(mainNames(added).contains(stranger), "a card that is not owned was imported");
        final Deck stored = storedDeck(data.getSelectedCommander().getName());
        Assert.assertEquals(stored.getMain().count(owned), 1, "the card went in as a printing that is not owned");
        Assert.assertEquals(stored.getMain().countByName("Forest"), forests + 5);
    }

    // Fails if a conquest's messages are answered out of order, as can happen when they run on separate threads
    @Test(timeOut = 120_000)
    public void messagesAreAnsweredInTheOrderSent() throws Exception {
        final TestBrowser host = hostInConquest(ConquestFixture.create("Zendikar"));
        host.forget();
        sessions.onMessage(host, message("catalogue", "request", 1, "text", "", "colours", "", "type", "any", "filters", "",
                "sort", "name", "offset", 0, "showAll", true, "source", "collection"));
        sessions.onMessage(host, TestBrowser.action("trading"));
        host.awaitMatching("catalogue", c -> true, "the collection was not listed");
        host.awaitMatching("trading", c -> true, "the collection was not counted");
        final List<String> types = new ArrayList<>();
        host.got.forEach(m -> types.add(m.get("t").getAsString()));
        Assert.assertTrue(types.indexOf("catalogue") < types.indexOf("trading"), "the later message was answered first: " + types);
    }

    private TestBrowser onTheShelf() throws InterruptedException {
        return onTheShelf("planarconquest", "conquestSaves");
    }

    // Fails if a plane can be unlocked without the emblems or entered while locked, an unlock does not charge exactly once, or going back costs anything
    @Test(timeOut = 120_000)
    public void unlockingSpendsOnce() throws Exception {
        final TestBrowser host = hostInConquest(ConquestFixture.create("Zendikar"));
        final ConquestData data = FModel.getConquest().getModel();
        final ConquestPlane alara = FModel.getPlanes().get("Alara");
        final int cost = data.getPlaneUnlockCost();
        final int few = data.getPlaneswalkEmblems();
        Assert.assertTrue(few < cost, "the conquest can already afford a plane");
        send(host, message("conquestPlaneswalk", "plane", "Alara", "unlock", true));
        host.awaitMatching("error", e -> true, "an unlock that cannot be paid for was not refused");
        Assert.assertFalse(data.isPlaneUnlocked(alara));
        Assert.assertEquals(data.getPlaneswalkEmblems(), few);
        Assert.assertEquals(data.getCurrentPlane().getName(), "Zendikar");

        data.rewardPlaneswalkEmblems(cost);
        send(host, message("conquestPlaneswalk", "plane", "Alara", "unlock", false));
        host.awaitMatching("error", e -> true, "a locked plane was entered without unlocking it");
        Assert.assertEquals(data.getCurrentPlane().getName(), "Zendikar");
        Assert.assertEquals(data.getPlaneswalkEmblems(), few + cost);

        send(host, message("conquestPlaneswalk", "plane", "Alara", "unlock", true));
        host.awaitMatching("conquestState", s -> "Alara".equals(s.get("plane").getAsString()), "the map is not the new plane's");
        host.awaitMatching("campaignBar", b -> balance(b, "IMG_PW_BADGE_COMMON") == few, "the bar does not show the emblems spent");
        Assert.assertEquals(data.getPlaneswalkEmblems(), few);
        final ConquestData saved = new ConquestData(data.getDirectory());
        Assert.assertEquals(saved.getCurrentPlane().getName(), "Alara");
        Assert.assertEquals(saved.getPlaneswalkEmblems(), few);
        Assert.assertTrue(saved.isPlaneUnlocked(alara));

        // Going back to an unlocked plane is free, even when the request asks to unlock it
        send(host, message("conquestPlaneswalk", "plane", "Zendikar", "unlock", true));
        host.awaitMatching("conquestState", s -> "Zendikar".equals(s.get("plane").getAsString()), "the player did not go back");
        Assert.assertEquals(data.getPlaneswalkEmblems(), few);
    }

    // Fails if a name containing a path finds a folder outside the saves. A delete would then remove that folder
    @Test
    public void aNameWithAPathInItFindsNothing() {
        final ConquestData data = ConquestFixture.create("Zendikar");
        final String folder = data.getDirectory().getName();
        Assert.assertNotNull(ConquestGame.find(data.getName()));
        Assert.assertNull(ConquestGame.find("../saves/" + folder));
        Assert.assertNull(ConquestGame.find("..\\saves\\" + folder));
        Assert.assertNull(ConquestGame.find(folder + "/."));
    }
}
