package forge.game.card;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.simulation.GameSimulator;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class CardCopyServiceTest extends AITest {

    // Q, Stacking the Deck: the cast copy of Share the Spoils must let players play the cards it exiles
    @Test
    public void castCopyOfShareTheSpoilsLetsPlayersPlayExiledCards() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        Player opp = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        Card spoils = addCardToZone("Share the Spoils", p, ZoneType.Exile);
        addCardToZone("Grizzly Bears", p, ZoneType.Library);
        addCardToZone("Grizzly Bears", opp, ZoneType.Library);
        game.getAction().checkStateEffects(true);

        SpellAbility play = AbilityFactory.getAbility("DB$ Play | Defined$ Self | ValidSA$ Spell | WithoutManaCost$ True | Optional$ True | CopyCard$ True", spoils);
        play.setActivatingPlayer(p);
        AbilityUtils.resolve(play);
        GameSimulator.resolveStack(game, opp);
        game.getAction().checkStaticAbilities();

        Card copy = p.getCardsIn(ZoneType.Battlefield).stream()
                .filter(c -> c.getName().equals("Share the Spoils")).findFirst().orElseThrow();
        AssertJUnit.assertTrue(copy.isToken());
        Card exiled = p.getCardsIn(ZoneType.Exile).stream()
                .filter(c -> c.getName().equals("Grizzly Bears")).findFirst().orElseThrow();
        AssertJUnit.assertEquals(copy, exiled.getExiledWith());
        AssertJUnit.assertFalse(exiled.mayPlay(p).isEmpty());
    }
}
