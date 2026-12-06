package forge.ai;

import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class UntapAllAiTest extends AITest {

    // checks UntapAllAi itself (inside SpellAbilityAi.canPlay: restrictions, API logic, cost acceptance)
    private boolean willPlay(Player p, SpellAbility sa) {
        sa.setActivatingPlayer(p);
        return SpellApiToAi.Converter.get(sa).canPlayWithSubs(p, sa).willingToPlay();
    }

    private SpellAbility untapAllAbility(Card c) {
        for (SpellAbility sa : c.getSpellAbilities()) {
            if (sa.getApi() == ApiType.UntapAll && !sa.isSpell()) {
                return sa;
            }
        }
        throw new AssertionError("no UntapAll ability on " + c.getName());
    }

    @Test
    public void testDramaticReversalUntapsOwnTappedNonland() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        p.setTeam(0);
        Player opponent = game.getPlayers().get(0);
        opponent.setTeam(1);
        addCards("Island", 2, p);
        Card solRing = addCard("Sol Ring", p);
        solRing.setTapped(true);
        Card reversal = addCardToZone("Dramatic Reversal", p, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);

        AssertJUnit.assertTrue("AI should cast Dramatic Reversal when an own nonland permanent is tapped",
                willPlay(p, reversal.getSpellAbilities().get(0)));
    }

    @Test
    public void testDramaticReversalNotCastWithNothingTapped() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        p.setTeam(0);
        Player opponent = game.getPlayers().get(0);
        opponent.setTeam(1);
        addCards("Island", 2, p);
        addCard("Sol Ring", p);
        Card reversal = addCardToZone("Dramatic Reversal", p, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);

        AssertJUnit.assertFalse("AI should not cast Dramatic Reversal without a tapped own nonland permanent",
                willPlay(p, reversal.getSpellAbilities().get(0)));
    }

    @Test
    public void testActivatedUntapAllWithoutSubAbilityUnchanged() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        p.setTeam(0);
        Player opponent = game.getPlayers().get(0);
        opponent.setTeam(1);
        p.setLife(14, null);
        Card land = addCard("Forest", p);
        land.setTapped(true);
        addCard("Swamp", p);
        Card beledros = addCard("Beledros Witherbloom", p);
        Card patron = addCard("Patron of the Orochi", p);
        beledros.setSickness(false);
        patron.setSickness(false);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, p);

        AssertJUnit.assertFalse("Beledros Witherbloom should not pay 10 life to untap a single land",
                willPlay(p, untapAllAbility(beledros)));
        AssertJUnit.assertFalse("Patron of the Orochi should not use its activation as soon as one Forest is tapped",
                willPlay(p, untapAllAbility(patron)));
    }
}
