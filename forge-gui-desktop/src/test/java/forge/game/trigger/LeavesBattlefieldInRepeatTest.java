package forge.game.trigger;

import forge.ai.AITest;
import forge.ai.simulation.GameSimulator;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class LeavesBattlefieldInRepeatTest extends AITest {

    @Test
    public void mesmericFiendReturnsCardWhenSacrificedToFadeAway() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player fiendOwner = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, caster);

        // nobody can pay {1}, so every creature makes its controller sacrifice a permanent
        Card fiend = addCard("Mesmeric Fiend", fiendOwner);
        addCard("Grizzly Bears", fiendOwner);
        addCard("Grizzly Bears", caster);
        addCard("Grizzly Bears", caster);

        Card charm = addCardToZone("Thraben Charm", caster, ZoneType.Exile);
        fiend.addRemembered(charm);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = addCardToZone("Fade Away", caster, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        resolveLikeStack(game, sa);

        AssertJUnit.assertFalse(game.getCardState(fiend).isInPlay());

        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals("Mesmeric Fiend", game.getStack().peekAbility().getHostCard().getName());

        GameSimulator.resolveStack(game, fiendOwner);
        AssertJUnit.assertTrue(caster.getZone(ZoneType.Hand).contains(game.getCardState(charm)));
    }

    @Test
    public void mesmericFiendTriggerSurvivesLaterPlayerPaying() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player opponent = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, caster);

        // the Fiend is sacrificed first, then the opponent pays {1} with mana while Fade Away is still resolving
        Card fiend = addCard("Mesmeric Fiend", caster);
        Card bears = addCard("Grizzly Bears", opponent);
        addCard("Forest", opponent);

        Card charm = addCardToZone("Thraben Charm", opponent, ZoneType.Exile);
        fiend.addRemembered(charm);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = addCardToZone("Fade Away", caster, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        resolveLikeStack(game, sa);

        AssertJUnit.assertFalse(game.getCardState(fiend).isInPlay());
        AssertJUnit.assertTrue(game.getCardState(bears).isInPlay());

        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(1, game.getStack().size());
        AssertJUnit.assertEquals("Mesmeric Fiend", game.getStack().peekAbility().getHostCard().getName());
    }

    @Test
    public void bloodArtistSeesEverySacrificeOfFadeAwayOnce() {
        Game game = initAndCreateGame();
        Player caster = game.getPlayers().get(0);
        Player opponent = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, caster);

        // nobody can pay {1}, so all four creatures are sacrificed, Blood Artist before the opponent's Bears
        addCard("Blood Artist", caster);
        addCard("Grizzly Bears", caster);
        addCard("Grizzly Bears", opponent);
        addCard("Grizzly Bears", opponent);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = addCardToZone("Fade Away", caster, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(caster);
        resolveLikeStack(game, sa);
        AssertJUnit.assertTrue(game.getCardsIn(ZoneType.Battlefield).isEmpty());

        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(4, game.getStack().size());
    }

    @Test
    public void bloodArtistSeesDeathsBeforeTokenRepeat() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        addCard("Blood Artist", p);
        addCard("Grizzly Bears", p);
        addCard("Grizzly Bears", game.getPlayers().get(1));
        game.getAction().checkStateEffects(true);

        // the token RepeatEach after the DestroyAll must not lose the dying creatures' triggers
        SpellAbility sa = addCardToZone("March of Souls", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        resolveLikeStack(game, sa);
        AssertJUnit.assertEquals(3, game.getCardsIn(ZoneType.Battlefield).size());

        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        AssertJUnit.assertEquals(3, game.getStack().size());
    }

    @Test
    public void bloodArtistSeesEveryCreatureDyingWithIt() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(0);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, p);
        addCard("Blood Artist", p);
        addCard("Grizzly Bears", p);
        addCard("Grizzly Bears", game.getPlayers().get(1));
        game.getAction().checkStateEffects(true);

        SpellAbility sa = addCardToZone("Wrath of God", p, ZoneType.Hand).getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        resolveLikeStack(game, sa);
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();

        // Blood Artist itself plus both Bears, each exactly once
        AssertJUnit.assertEquals(3, game.getStack().size());
    }

    // the stack is frozen while a spell resolves, so triggers wait instead of running at once
    private static void resolveLikeStack(Game game, SpellAbility sa) {
        game.getStack().freezeStack(sa);
        AbilityUtils.resolve(sa);
        game.getStack().unfreezeStack();
    }
}
