package forge.deck;

import forge.ai.AITest;
import forge.game.GameFormat;
import forge.item.PaperCard;
import forge.model.FModel;
import org.apache.commons.lang3.Range;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertTrue;

public class DeckFormatTest extends AITest {

    private static PaperCard card(final String name, final String set) {
        final PaperCard card = FModel.getMagicDb().getCommonCards().getCard(name, set);
        assertNotNull(card, name + "|" + set);
        return card;
    }

    private static Deck draftedFrom(final String set) {
        final Deck deck = new Deck("Commander Draft test");
        deck.getOrCreate(DeckSection.Commander).add(card("Rishkar, Peema Renegade", "CMM"));
        deck.getOrCreate(DeckSection.Commander).add(card("Pianna, Nomad Captain", "CMM"));
        deck.getMain().add(card("Sol Ring", set));
        deck.getOrCreate(DeckSection.Sideboard).add(card("Command Tower", set));
        return deck;
    }

    @Test
    public void monocoloredLegendsPartnerOnlyInCommanderMastersDraft() {
        // Neither legend has partner, so only the Commander Masters rule lets them lead together
        assertNull(DeckFormat.named(DeckFormat.COMMANDER_DRAFT).getCommanderConformanceProblem(draftedFrom("CMM")));
        assertEquals(DeckFormat.named(DeckFormat.COMMANDER_DRAFT).getCommanderConformanceProblem(draftedFrom("CMR")),
                "has an illegal commander partnership");
    }

    @Test
    public void onlyCommanderDraftSetsMakeACommanderDraft() {
        assertTrue(DeckFormat.isCommanderDraft(Arrays.asList(card("Sol Ring", "CMR"), card("Sol Ring", "CLB"))));
        // Commander 2021 is a preconstructed set, so it has no draft rules of its own
        assertFalse(DeckFormat.isCommanderDraft(Arrays.asList(card("Sol Ring", "C21"), card("Sol Ring", "CLB"))));
    }

    @Test
    public void aUserFormatFileLoadsAndReplacesTheBuiltInOne() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        final Path user = Files.createTempDirectory("custom-formats");
        Files.writeString(builtIn.resolve("Standard.txt"), "[format]\nName:Standard\nType:Sanctioned\nBanned:Sol Ring\n");
        Files.writeString(user.resolve("Standard.txt"), "[format]\nName:Standard\nType:Sanctioned\nBanned:Mana Crypt\n");
        // Not one of the core files, which load without the archived-formats setting
        Files.writeString(user.resolve("Homebrew.txt"), "[format]\nName:Homebrew\nType:Casual\n");

        final GameFormat.Collection formats = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), user.toFile(), false));

        assertEquals(formats.get("Standard").getBannedCardNames(), List.of("Mana Crypt"));
        assertNotNull(formats.get("Homebrew"));
        long standards = 0;
        for (final GameFormat format : formats.getOrderedList()) {
            if (format.getName().equals("Standard")) {
                standards++;
            }
        }
        assertEquals(standards, 1);

        Files.writeString(builtIn.resolve("Derived.txt"), "[format]\nName:Derived\nType:Casual\nCardPool:Standard\nBanned:Sol Ring\n");
        Files.writeString(user.resolve("Derived.txt"), "[format]\nName:Derived\nType:Casual\nBanned:Black Lotus\n");
        final GameFormat.Collection archived = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), user.toFile(), true));
        // The user file keeps the built-in file's CardPool, so its bans add to the user Standard's
        assertEquals(archived.get("Derived").getBannedCardNames(), List.of("Mana Crypt", "Black Lotus"));
    }

    @Test
    public void aUserFormatFileCannotTakeAnInternalFormatsName() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        final Path user = Files.createTempDirectory("custom-formats");
        Files.createDirectory(builtIn.resolve("Internal"));
        Files.writeString(builtIn.resolve("Internal").resolve("Limited.txt"), "[format]\nName:Limited\nType:Internal\n");
        Files.writeString(user.resolve("Limited.txt"), "[format]\nName:Limited\nType:Casual\nBanned:Sol Ring\n");

        final GameFormat.Collection formats = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), user.toFile(), false));

        assertEquals(formats.get("Limited").getFormatType(), GameFormat.FormatType.INTERNAL);
        assertTrue(formats.get("Limited").getBannedCardNames().isEmpty());
        for (final GameFormat format : formats.getFilterList()) {
            assertFalse(format.getName().equals("Limited"));
        }
    }

    @Test
    public void aUserFormatFileKeepsTheDeckRulesItLeavesOut() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        final Path user = Files.createTempDirectory("custom-formats");
        Files.writeString(builtIn.resolve("Commander.txt"), "[format]\nName:Commander\nType:Casual\nCommandZone:true\nDeckSize:99\nSignatureSpell:true\n");
        Files.writeString(user.resolve("Commander.txt"), "[format]\nName:Commander\nType:Casual\nBanned:Sol Ring\nSignatureSpell:false\n");

        final GameFormat commander = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), user.toFile(), false)).get("Commander");

        assertEquals(commander.getBannedCardNames(), List.of("Sol Ring"));
        assertTrue(commander.getDeckRules().commandZone());
        assertEquals(commander.getDeckRules().deckSize(), Range.is(99));
        assertFalse(commander.getDeckRules().signatureSpell());
    }

    @Test
    public void aFormatFileInheritsWhatItDoesNotDeclareThroughAChain() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        Files.writeString(builtIn.resolve("Base.txt"), "[format]\nName:Base\nType:Casual\nCommandZone:true\nDeckSize:99\nSideboard:0-10\nBanned:Sol Ring\n");
        Files.writeString(builtIn.resolve("Middle.txt"), "[format]\nName:Middle\nType:Casual\nExtends:Base\nDeckSize:58\nSignatureSpell:true\n");
        Files.writeString(builtIn.resolve("Leaf.txt"), "[format]\nName:Leaf\nType:Casual\nExtends:Middle\nSignatureSpell:false\n");
        final PaperCard rebalanced = FModel.getMagicDb().getCommonCards().getCard("A-Akki Ronin");
        assertNotNull(rebalanced);

        final GameFormat leaf = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), null, true)).get("Leaf");

        assertTrue(leaf.getDeckRules().commandZone());
        assertEquals(leaf.getDeckRules().deckSize(), Range.is(58));
        assertEquals(leaf.getDeckRules().sideboard(), Range.of(0, 10));
        assertFalse(leaf.getDeckRules().signatureSpell());
        assertEquals(leaf.getBannedCardNames(), List.of("Sol Ring"));
        // An inherited ban list is a card pool, so rebalanced cards stay out
        assertFalse(leaf.getFilterRules().test(rebalanced));
    }

    @Test
    public void aFormatFileExtendingAMissingFormatExtendsConstructed() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        Files.writeString(builtIn.resolve("Constructed.txt"), "[format]\nName:Constructed\nType:Internal\nDeckSize:60+\nMaxCopies:4\n");
        Files.writeString(builtIn.resolve("Homebrew.txt"), "[format]\nName:Homebrew\nType:Casual\nExtends:Nothing\nSideboard:0-3\n");

        final GameFormat.DeckRules rules = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), null, true))
                .get("Homebrew").getDeckRules();

        assertEquals(rules.deckSize(), Range.of(60, Integer.MAX_VALUE));
        assertEquals(rules.maxCopies(), Integer.valueOf(4));
        assertEquals(rules.sideboard(), Range.of(0, 3));
    }

    @Test
    public void onlyAFormatWithACardPoolExcludesRebalancedCards() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        Files.writeString(builtIn.resolve("Standard.txt"), "[format]\nName:Standard\nType:Sanctioned\nBanned:Sol Ring\n");
        Files.writeString(builtIn.resolve("Modern.txt"), "[format]\nName:Modern\nType:Sanctioned\n");
        final PaperCard rebalanced = FModel.getMagicDb().getCommonCards().getCard("A-Akki Ronin");
        assertNotNull(rebalanced);

        final GameFormat.Collection formats = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), null, false));

        assertTrue(formats.get("Modern").getFilterRules().test(rebalanced));
        assertFalse(formats.get("Standard").getFilterRules().test(rebalanced));
    }

    @Test
    public void aFormatFileDeclaresItsDeckRules() throws IOException {
        final Path builtIn = Files.createTempDirectory("formats");
        Files.writeString(builtIn.resolve("Standard.txt"),
                "[format]\nName:Standard\nType:Sanctioned\nDeckSize:40-45\nSideboard:0+\nMaxCopies:any\nSections:Planes, Schemes\n");

        final GameFormat.DeckRules rules = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), null, false))
                .get("Standard").getDeckRules();

        assertEquals(rules.deckSize(), Range.of(40, 45));
        assertEquals(rules.sideboard(), Range.of(0, Integer.MAX_VALUE));
        assertEquals(rules.maxCopies(), Integer.valueOf(Integer.MAX_VALUE));
        assertEquals(rules.sections(), EnumSet.of(DeckSection.Planes, DeckSection.Schemes));
    }

    @Test
    public void freeCommandersFollowTheDraftedSets() {
        assertEquals(DeckFormat.getFreeCommanders(Collections.singletonList(card("Sol Ring", "CMR"))),
                Collections.singletonList("The Prismatic Piper"));
        // Basic lands are added after the draft, so a Baldur's Gate Forest is not a drafted Baldur's Gate card
        assertEquals(DeckFormat.getFreeCommanders(Arrays.asList(card("Sol Ring", "CMR"), card("Forest", "CLB"))),
                Collections.singletonList("The Prismatic Piper"));
        assertEquals(DeckFormat.getFreeCommanders(Arrays.asList(card("Sol Ring", "CMR"), card("Sol Ring", "CLB"))),
                Arrays.asList("The Prismatic Piper", "Faceless One"));
    }
}
