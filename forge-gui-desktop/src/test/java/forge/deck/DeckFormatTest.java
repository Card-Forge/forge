package forge.deck;

import forge.ai.AITest;
import forge.game.GameFormat;
import forge.item.PaperCard;
import forge.model.FModel;
import org.testng.annotations.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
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
        assertNull(DeckFormat.CommanderDraft.getCommanderConformanceProblem(draftedFrom("CMM")));
        assertEquals(DeckFormat.CommanderDraft.getCommanderConformanceProblem(draftedFrom("CMR")),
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
        Files.writeString(user.resolve("Derived.txt"), "[format]\nName:Derived\nType:Casual\nBanned:Mana Crypt\n");
        final GameFormat.Collection archived = new GameFormat.Collection(new GameFormat.Reader(builtIn.toFile(), user.toFile(), true));
        assertEquals(archived.get("Derived").getBannedCardNames(), List.of("Mana Crypt"));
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
