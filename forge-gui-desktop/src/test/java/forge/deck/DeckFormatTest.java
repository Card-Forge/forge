package forge.deck;

import forge.ai.AITest;
import forge.deck.io.DeckSerializer;
import forge.game.GameFormat;
import forge.item.PaperCard;
import forge.model.FModel;
import forge.util.Localizer;
import forge.util.MyRandom;
import org.testng.annotations.Test;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;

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
    public void freeCommandersFollowTheDraftedSets() {
        assertEquals(DeckFormat.getFreeCommanders(Collections.singletonList(card("Sol Ring", "CMR"))),
                Collections.singletonList("The Prismatic Piper"));
        // Basic lands are added after the draft, so a Baldur's Gate Forest is not a drafted Baldur's Gate card
        assertEquals(DeckFormat.getFreeCommanders(Arrays.asList(card("Sol Ring", "CMR"), card("Forest", "CLB"))),
                Collections.singletonList("The Prismatic Piper"));
        assertEquals(DeckFormat.getFreeCommanders(Arrays.asList(card("Sol Ring", "CMR"), card("Sol Ring", "CLB"))),
                Arrays.asList("The Prismatic Piper", "Faceless One"));
    }

    @Test
    public void anyCardsCanCommandWithoutLegalityChecks() {
        final PaperCard solRing = card("Sol Ring", "CMR");
        final PaperCard forest = card("Forest", "CMR");
        final PaperCard swords = card("Swords to Plowshares", "CMR");
        assertTrue(DeckFormat.Commander.isAllowedCommander(solRing.getRules(), false));
        assertFalse(DeckFormat.Commander.isAllowedCommander(solRing.getRules(), true));
        assertFalse(DeckFormat.Oathbreaker.isAllowedCommander(solRing.getRules(), false));

        final Deck deck = new Deck("Free-for-all test");
        deck.getOrCreate(DeckSection.Commander).add(solRing);
        assertEquals(DeckFormat.Commander.getPartnerableCommander(deck, forest, false), solRing);
        assertNull(DeckFormat.Commander.getPartnerableCommander(deck, forest, true));

        deck.getOrCreate(DeckSection.Commander).add(forest);
        assertNotNull(DeckFormat.Commander.getPartnerableCommander(deck, swords, false));
        assertNull(DeckFormat.Commander.getPartnerableCommander(deck, swords, true));
        assertNull(DeckFormat.Commander.getPartnerableCommander(deck, forest, false));
        assertEquals(DeckFormat.Commander.getIllegalCommanderWarning(deck, swords, solRing),
                Localizer.getInstance().getMessage("lblConfirmExtraCommander", swords.getName()));
    }

    @Test
    public void anyCardsInTheCommanderSectionSurviveSavingAndLoading() throws IOException {
        final Deck deck = new Deck("Free-for-all test");
        deck.getOrCreate(DeckSection.Commander).add(card("Sol Ring", "CMR"));
        deck.getOrCreate(DeckSection.Commander).add(card("Forest", "CMR"));
        deck.getOrCreate(DeckSection.Commander).add(card("Swords to Plowshares", "CMR"));

        final File file = File.createTempFile("free-for-all", ".dck");
        try {
            DeckSerializer.writeDeck(deck, file);
            final List<String> loaded = DeckSerializer.fromFile(file).getCommanders().stream()
                    .map(PaperCard::getName).sorted().collect(Collectors.toList());
            assertEquals(loaded, Arrays.asList("Forest", "Sol Ring", "Swords to Plowshares"));
        } finally {
            assertTrue(file.delete());
        }
    }

    @Test
    public void generatedDecksMeetTheFormatsDeckRules() {
        final Random previousRandom = MyRandom.getRandom();
        MyRandom.setRandom(new Random(0));
        try {
            // Vintage has a restricted list. Canadian Highlander needs 100 cards, one copy of each, under a points cap
            for (final String name : List.of("Vintage", "Canadian Highlander")) {
                final GameFormat format = FModel.getFormats().get(name);
                final Deck deck = DeckgenUtil.buildFormatColorDeck(List.of("Random 1", "Random 2"), format, true);
                assertNull(format.getDeckConformanceProblem(deck), name);
                assertNull(DeckFormat.Constructed.getDeckConformanceProblem(deck), name);
            }
        } finally {
            MyRandom.setRandom(previousRandom);
        }
    }
}
