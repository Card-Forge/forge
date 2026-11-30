package forge.game.card;

import java.util.Map;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.ability.ApiType;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

/**
 * Tevesh Szat's +1 draws two cards for a sacrificed permanent and a third only when that permanent was a commander.
 * The sacrificed card was remembered and never forgotten, so one sacrificed commander made every later +1 draw three,
 * even for a token, and a later +1 that sacrificed nothing still drew. Remembered cards also travel with the card
 * through zone changes, so a commander sacrificed by an earlier Tevesh (before it died and was recast) leaked too.
 */
public class TeveshSzatDoomOfFoolsTest extends AITest {
    private Game game;
    private Player p;
    private Card tevesh;
    private SpellAbility plusOne;

    private void setUp() {
        game = initAndCreateGame();
        p = game.getPlayers().get(1);
        tevesh = addCard("Tevesh Szat, Doom of Fools", p);
        fillLibrary(p, 20);
        game.getAction().checkStateEffects(true);
        findPlusOne();
    }

    private void findPlusOne() {
        plusOne = null;
        for (final SpellAbility sa : tevesh.getSpellAbilities()) {
            if (sa.getApi() == ApiType.Sacrifice) {
                plusOne = sa;
            }
        }
        AssertJUnit.assertNotNull("Tevesh Szat has its +1", plusOne);
    }

    /** How many cards resolving the +1 draws. */
    private int resolvePlusOne() {
        final int before = p.getCardsIn(ZoneType.Hand).size();
        plusOne.setActivatingPlayer(p);
        AbilityUtils.resolve(plusOne);
        game.getAction().checkStateEffects(true);
        return p.getCardsIn(ZoneType.Hand).size() - before;
    }

    /** Resolves the +1 with its controller answering "no" to "do you want to sacrifice". */
    private int resolvePlusOneDeclining() {
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message,
                    java.util.List<String> options, Card cardToShow, Map<String, Object> params) {
                return false;
            }
        });
        return resolvePlusOne();
    }

    private Card addCommander(final String name) {
        final Card commander = addCard(name, p);
        p.addCommander(commander);
        return commander;
    }

    @Test
    public void sacrificingATokenDrawsTwo() {
        setUp();
        final Card thrull = addToken("b_0_1_thrull", p);
        AssertJUnit.assertEquals(2, resolvePlusOne());
        AssertJUnit.assertFalse(thrull.isInPlay());
    }

    @Test
    public void sacrificingACommanderDrawsThree() {
        setUp();
        final Card commander = addCommander("Grizzly Bears");
        AssertJUnit.assertEquals(3, resolvePlusOne());
        AssertJUnit.assertFalse(commander.isInPlay());
    }

    @Test
    public void aTokenAfterACommanderDrawsTwo() {
        setUp();
        addCommander("Grizzly Bears");
        AssertJUnit.assertEquals(3, resolvePlusOne());
        final Card thrull = addToken("b_0_1_thrull", p);
        AssertJUnit.assertEquals("the commander sacrificed earlier must not count again", 2, resolvePlusOne());
        AssertJUnit.assertFalse(thrull.isInPlay());
    }

    @Test
    public void sacrificingNothingDrawsNothing() {
        setUp();
        AssertJUnit.assertEquals(0, resolvePlusOne());
    }

    @Test
    public void decliningToSacrificeDrawsNothing() {
        setUp();
        final Card thrull = addToken("b_0_1_thrull", p);
        AssertJUnit.assertEquals(0, resolvePlusOneDeclining());
        AssertJUnit.assertTrue(thrull.isInPlay());
    }

    @Test
    public void decliningAfterACommanderDrawsNothing() {
        setUp();
        addCommander("Grizzly Bears");
        AssertJUnit.assertEquals(3, resolvePlusOne());
        final Card thrull = addToken("b_0_1_thrull", p);
        AssertJUnit.assertEquals("declining is not a sacrifice, whatever was sacrificed before", 0, resolvePlusOneDeclining());
        AssertJUnit.assertTrue(thrull.isInPlay());
    }

    @Test
    public void sacrificingNothingAfterACommanderDrawsNothing() {
        setUp();
        addCommander("Grizzly Bears");
        AssertJUnit.assertEquals(3, resolvePlusOne());
        AssertJUnit.assertEquals("the commander sacrificed earlier is not a sacrifice for this +1", 0, resolvePlusOne());
    }

    @Test
    public void aCommanderSacrificedByAnEarlierTeveshDoesNotCount() {
        setUp();
        addCommander("Grizzly Bears");
        AssertJUnit.assertEquals(3, resolvePlusOne());
        // Tevesh leaves and comes back (e.g. dies and is recast from the command zone): a new object
        tevesh = game.getAction().moveToGraveyard(tevesh, null, null);
        tevesh = game.getAction().moveToPlay(tevesh, p, null, null);
        game.getAction().checkStateEffects(true);
        findPlusOne();
        addToken("b_0_1_thrull", p);
        AssertJUnit.assertEquals("a token sacrificed by the new Tevesh draws two", 2, resolvePlusOne());
    }
}
