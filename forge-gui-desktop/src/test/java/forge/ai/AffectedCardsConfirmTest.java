package forge.ai;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.player.PlayerController;

/**
 * Which cards the confirmation grid shows: only cards, each once, and never the host, which has its own place.
 * Kept apart from the other tests as it only needs the helpers, not a running prompt.
 */
public class AffectedCardsConfirmTest extends AITest {

    @SuppressWarnings("unchecked")
    private static List<Card> affectedOf(final Map<String, Object> params) {
        return (List<Card>) params.get(PlayerController.AFFECTED_CARDS);
    }

    @Test
    public void duplicateCardsAreListedOnceInOrder() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(0);
        final Card bears = addCard("Grizzly Bears", p);
        final Card elf = addCard("Llanowar Elves", p);

        final List<Card> affected = affectedOf(PlayerController.affectedCardsParams(Arrays.asList(elf, bears, elf, bears)));
        AssertJUnit.assertEquals(Arrays.asList(elf, bears), affected);
    }

    @Test
    public void singleCardIsKept() {
        final Game game = initAndCreateGame();
        final Card land = addCard("Forest", game.getPlayers().get(0));

        final List<Card> affected = affectedOf(PlayerController.affectedCardsParams(Collections.singletonList(land)));
        AssertJUnit.assertEquals(Collections.singletonList(land), affected);
    }

    @Test
    public void playersAreSkippedButCardsOfAMixedListStay() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(0);
        final Card bears = addCard("Grizzly Bears", p);

        final List<Object> mixed = Arrays.asList(p, bears, game.getPlayers().get(1));
        AssertJUnit.assertEquals(Collections.singletonList(bears), affectedOf(PlayerController.affectedCardsParams(mixed)));
    }

    @Test
    public void onlyPlayersGiveNoAffectedCards() {
        final Game game = initAndCreateGame();
        final Map<String, Object> params = PlayerController.affectedCardsParams(new java.util.ArrayList<>(game.getPlayers()));
        AssertJUnit.assertFalse(params.containsKey(PlayerController.AFFECTED_CARDS));
    }

    @Test
    public void hostIsLeftOutOfTheGrid() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(0);
        final Card paladin = addCard("Talus Paladin", p);
        final Card bears = addCard("Grizzly Bears", p);
        final Card elf = addCard("Llanowar Elves", p);

        // Talus Paladin is one of the allies it pumps, it must not show up beside itself
        final List<Card> shown = PlayerController.distinctAffectedCards(paladin, Arrays.asList(paladin, bears, elf, bears));
        AssertJUnit.assertEquals(Arrays.asList(bears, elf), shown);
    }

    @Test
    public void hostAloneLeavesAnEmptyGrid() {
        final Game game = initAndCreateGame();
        final Card bears = addCard("Grizzly Bears", game.getPlayers().get(0));

        AssertJUnit.assertTrue(PlayerController.distinctAffectedCards(bears, Arrays.asList(bears, bears)).isEmpty());
    }

    @Test
    public void singleTargetOtherThanTheHostIsShown() {
        final Game game = initAndCreateGame();
        final Player p = game.getPlayers().get(0);
        final Card stripMine = addCard("Strip Mine", p);
        final Card land = addCard("Forest", game.getPlayers().get(1));

        // Strip Mine's sacrifice cost prompt: the host stays the host, the target land is the one affected card
        AssertJUnit.assertEquals(Collections.singletonList(land),
                PlayerController.distinctAffectedCards(stripMine, Collections.singletonList(land)));
    }
}
