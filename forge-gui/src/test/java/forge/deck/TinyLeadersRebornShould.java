package forge.deck;

import forge.CardStorageReader;
import forge.StaticData;
import forge.deck.io.DeckSerializer;
import forge.game.GameFormat;
import forge.game.GameRules;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.item.PaperCard;
import forge.util.Lang;
import forge.util.Localizer;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Set;

import static org.testng.Assert.*;

public class TinyLeadersRebornShould {
    private static final DeckFormat TLR = DeckFormat.TinyLeadersReborn;
    private StaticData data;

    @BeforeClass
    public void loadRulesAndCards() throws Exception {
        Localizer.getInstance().initialize("en-US", "res/languages/");
        Lang.createInstance("en-US");
        File custom = Files.createTempDirectory("forge-tlr-test").toFile();
        data = new StaticData(new CardStorageReader("res/cardsfolder/", CardStorageReader.ProgressObserver.emptyObserver, true),
                null, "res/editions/", new File(custom, "editions").getPath(), "res/blockdata/", "latest", false);
        GameFormat format = new GameFormat.Collection(new GameFormat.Reader(new File("res/formats"), custom, false))
                .getFormat("Tiny Leaders: Reborn (TLR)");
        assertNotNull(format, "TLR must load when archived formats are disabled");
        data.setTinyLeadersRebornPredicate(format.getFilterRules());
        data.setTinyLeadersRebornCommanderPredicate(rules -> !format.getBannedCardNames().contains(rules.getName())
                && !format.getBannedAsCommanderCardNames().contains(rules.getName()));
        data.setTinyLeadersRebornCompanionPredicate(rules -> !format.getBannedAsCompanionCardNames().contains(rules.getName()));
    }

    @Test
    public void validatesFiftyCardsWithOneOrTwoCommanders() {
        Deck single = deck("Tymna the Weaver", 49);
        assertNull(TLR.getDeckConformanceProblem(single));
        single.getMain().add(card("Plains"), 1);
        assertNotNull(TLR.getDeckConformanceProblem(single));

        Deck partners = deck("Tymna the Weaver", 48);
        partners.getOrCreate(DeckSection.Commander).add(card("Kraum, Ludevic's Opus"), 1);
        assertNotNull(TLR.getDeckConformanceProblem(partners));
        partners.getOrCreate(DeckSection.Commander).removeAll(card("Kraum, Ludevic's Opus"));
        partners.getOrCreate(DeckSection.Commander).add(card("Ludevic, Necro-Alchemist"), 1);
        assertNull(TLR.getDeckConformanceProblem(partners));
        assertEquals(registered(GameType.TinyLeadersReborn, partners).getCommanders().size(), 2);
    }

    @Test
    public void appliesBanCategoriesAndPerFaceManaValues() {
        assertFalse(TLR.isLegalCard(card("Sol Ring")));
        assertFalse(TLR.isLegalCommander(card("Rograkh, Son of Rohgahh").getRules()));
        assertTrue(TLR.isLegalCard(card("Rograkh, Son of Rohgahh")));
        assertTrue(TLR.isLegalCard(card("Lutri, the Spellchaser")));
        assertFalse(data.getTinyLeadersRebornCompanionPredicate().test(card("Lutri, the Spellchaser").getRules()));
        assertTrue(TLR.isLegalCard(card("Fire // Ice")));
        assertTrue(TLR.isLegalCard(card("Bonecrusher Giant")));
        assertFalse(TLR.isLegalCard(card("Flaxen Intruder")));
        assertFalse(TLR.isLegalCard(card("Valki, God of Lies")));
        assertFalse(TLR.isLegalCard(card("Steel Seraph")));
    }

    @Test
    public void appliesColorIdentitySingletonAndSideboardLimit() {
        Deck deck = deck("Tymna the Weaver", 49);
        CardPool sideboard = deck.getOrCreate(DeckSection.Sideboard);
        sideboard.add(card("Plains"), 10);
        assertNull(TLR.getDeckConformanceProblem(deck));
        sideboard.add(card("Plains"), 1);
        assertNotNull(TLR.getDeckConformanceProblem(deck));
        sideboard.clear();
        sideboard.add(card("Island"), 1);
        assertNotNull(TLR.getDeckConformanceProblem(deck));
        sideboard.clear();
        sideboard.add(card("Swords to Plowshares"), 2);
        assertNotNull(TLR.getDeckConformanceProblem(deck));
    }

    @Test
    public void registersStartingLifeWithoutChangingOtherFormats() {
        Deck deck = deck("Tymna the Weaver", 49);
        assertTrue(new GameRules(GameType.TinyLeadersReborn).hasCommander());
        assertEquals(registered(GameType.TinyLeadersReborn, deck).getStartingLife(), 20);
        assertEquals(registered(GameType.Commander, deck).getStartingLife(), 40);
        assertEquals(registered(GameType.TinyLeaders, deck).getStartingLife(), 25);
        assertEquals(registered(GameType.DuelCommander, deck).getStartingLife(), 20);
    }

    @Test
    public void listsLegacyLegalDecksAndUnfinishedSavedTlrDecksForEditing() throws Exception {
        Deck legacy = deck("Tymna the Weaver", 49);
        assertTrue(DeckProxy.isTinyLeadersRebornDeck(legacy, true));

        Deck unfinished = new Deck("TLR draft");
        assertFalse(DeckProxy.isTinyLeadersRebornDeck(unfinished, true));
        unfinished.setDeckFormat(TLR);
        var file = Files.createTempFile("forge-tlr-deck", ".dck");
        try {
            DeckSerializer.writeDeck(unfinished, file.toFile());
            Deck saved = DeckSerializer.fromFile(file.toFile());
            assertTrue(DeckProxy.isTinyLeadersRebornDeck(saved, true));
            assertFalse(DeckProxy.isTinyLeadersRebornDeck(saved, false));
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static RegisteredPlayer registered(GameType type, Deck deck) {
        return RegisteredPlayer.forVariants(2, Set.of(type), deck, null, false, null, null);
    }

    private Deck deck(String commander, int cards) {
        Deck deck = new Deck();
        deck.getOrCreate(DeckSection.Commander).add(card(commander), 1);
        deck.getMain().add(card("Plains"), cards);
        return deck;
    }

    private PaperCard card(String name) {
        PaperCard card = data.getCommonCards().getCard(name);
        assertNotNull(card, name);
        return card;
    }
}
