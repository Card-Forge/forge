package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.AiPlayDecision;
import forge.ai.ComputerUtil;
import forge.ai.PlayerControllerAi;
import forge.ai.SpellApiToAi;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class ChangeZoneAiTest extends AITest {

    @Test
    public void testXTargetCountIgnoresTheAisOwnPermanents() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);

        addCards("Island", 12, ai);
        // Distorting Wake targets any nonland permanent, so everything here is a legal target, but
        // the AI only wants the opponent's. Its own used to inflate X past the number it would
        // actually target, leaving it unable to cast the spell at all.
        addCard("Ornithopter", ai);
        addCard("Sol Ring", ai);
        addCard("Runeclaw Bear", ai);

        addCard("Colossal Dreadmaw", opponent);
        addCard("Ancient Brontodon", opponent);

        Card wake = addCardToZone("Distorting Wake", ai, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = null;
        for (SpellAbility s : wake.getSpellAbilities()) {
            if (s.getApi() == ApiType.ChangeZone) {
                sa = s;
                break;
            }
        }
        AssertJUnit.assertNotNull("Distorting Wake should have a ChangeZone spell ability", sa);
        sa.setActivatingPlayer(ai);

        AssertJUnit.assertTrue("AI should still cast an X-targeting bounce while it controls permanents",
                SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay());
        AssertJUnit.assertEquals("X should match the permanents the AI actually wants to target",
                Integer.valueOf(2), sa.getXManaCostPaid());
        for (Card t : sa.getTargets().getTargetCards()) {
            AssertJUnit.assertFalse("AI should never target its own permanent with this",
                    t.getController().equals(ai));
        }
    }

    @Test
    public void testExhumeWithEmptyOpponentGraveyard() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);

        addCards("Swamp", 2, ai);
        addCardToZone("Akroma, Angel of Wrath", ai, ZoneType.Graveyard);
        Card exhume = addCardToZone("Exhume", ai, ZoneType.Hand);
        SpellAbility sa = exhume.getSpellAbilities().get(0);
        sa.setActivatingPlayer(ai);

        AssertJUnit.assertTrue("AI should cast Exhume when only its graveyard has a creature",
                SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay());
    }

    @Test
    public void testExhumeRequiresAnOwnCreature() {
        for (String ownCard : new String[] {null, "Swamp"}) {
            Game game = initAndCreateGame();
            Player ai = game.getPlayers().get(1);
            Player opponent = game.getPlayers().get(0);

            addCards("Swamp", 2, ai);
            if (ownCard != null) {
                addCardToZone(ownCard, ai, ZoneType.Graveyard);
            }
            addCardToZone("Grizzly Bears", opponent, ZoneType.Graveyard);
            Card exhume = addCardToZone("Exhume", ai, ZoneType.Hand);
            SpellAbility sa = exhume.getSpellAbilities().get(0);
            sa.setActivatingPlayer(ai);

            AssertJUnit.assertFalse("AI should not cast Exhume without an own creature",
                    ((PlayerControllerAi) ai.getController()).getAi().canPlaySa(sa) == AiPlayDecision.WillPlay);
        }
    }

    @Test
    public void testMizzixsMasteryCopiesAndCastsSurgeToVictory() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);

        addCards("Mountain", 4, ai);
        Card bear = addCard("Grizzly Bears", ai);
        Card surge = addCardToZone("Surge to Victory", ai, ZoneType.Graveyard);
        Card extraTurn = addCardToZone("Temporal Manipulation", ai, ZoneType.Graveyard);
        Card mastery = addCardToZone("Mizzix's Mastery", ai, ZoneType.Hand);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility masterySa = mastery.getFirstSpellAbility();
        masterySa.setActivatingPlayer(ai);
        masterySa.getTargets().add(surge);

        AssertJUnit.assertTrue("Mizzix's Mastery should be castable targeting Surge to Victory",
                ComputerUtil.playStack(masterySa, ai, game));

        // Resolve Mizzix's Mastery (exiles Surge to Victory, copies it, and casts the copy)
        game.getStack().resolveStack();
        AssertJUnit.assertEquals("Surge to Victory should have been exiled by Mizzix's Mastery",
                ZoneType.Exile, game.getCardState(surge).getZone().getZoneType());
        AssertJUnit.assertFalse("Mizzix's Mastery should have put the copy of Surge to Victory on the stack",
                game.getStack().isEmpty());
        AssertJUnit.assertEquals("Copy of Surge to Victory should be on the stack",
                "Surge to Victory", game.getStack().peekAbility().getHostCard().getName());

        // Resolve the copy of Surge to Victory
        game.getStack().resolveStack();
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertEquals("Surge to Victory copy should exile Temporal Manipulation from graveyard",
                ZoneType.Exile, game.getCardState(extraTurn).getZone().getZoneType());
        AssertJUnit.assertEquals("Grizzly Bears should get +5/+0 from Surge to Victory",
                7, game.getCardState(bear).getNetPower());
    }

    @Test
    public void testSurgeToVictoryCastFromHandInMain1() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);

        addCards("Mountain", 6, ai);
        addCard("Grizzly Bears", ai);
        Card extraTurn = addCardToZone("Temporal Manipulation", ai, ZoneType.Graveyard);
        Card surge = addCardToZone("Surge to Victory", ai, ZoneType.Hand);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = surge.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);

        AssertJUnit.assertTrue("AI should cast Surge to Victory in Main 1 targeting own graveyard spell",
                SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay());
        AssertJUnit.assertTrue("Surge to Victory should target Temporal Manipulation in AI's graveyard",
                sa.getTargets().contains(extraTurn));
    }

    @Test
    public void testOwnGraveyardExileWithYouCtrlTargetsOwnCreature() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);

        addCards("Swamp", 4, ai);
        Card dreadmaw = addCardToZone("Colossal Dreadmaw", ai, ZoneType.Graveyard);
        Card ritual = addCardToZone("Ritual of the Returned", ai, ZoneType.Hand);

        game.getPhaseHandler().devModeSet(PhaseType.END_OF_TURN, opponent);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = ritual.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);

        AssertJUnit.assertTrue("AI should cast Ritual of the Returned targeting own graveyard creature",
                SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay());
        AssertJUnit.assertTrue("Ritual of the Returned should target Colossal Dreadmaw in AI's graveyard",
                sa.getTargets().contains(dreadmaw));
    }

    @Test
    public void testPurifyTheGraveDoesNotTargetOwnGraveyard() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);

        addCards("Plains", 1, ai);
        addCardToZone("Lightning Bolt", ai, ZoneType.Graveyard);
        Card purify = addCardToZone("Purify the Grave", ai, ZoneType.Hand);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = purify.getFirstSpellAbility();
        sa.setActivatingPlayer(ai);

        AssertJUnit.assertFalse("AI should not exile its own graveyard card with a generic graveyard-hate spell",
                SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay());
    }

    @Test
    public void testSynodSanctumDoesNotExileOwnPermanent() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);

        addCards("Mountain", 2, ai);
        addCard("Grizzly Bears", ai);
        Card sanctum = addCard("Synod Sanctum", ai);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN2, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = sanctum.getAllSpellAbilities().stream()
                .filter(a -> a.getApi() == ApiType.ChangeZone)
                .findFirst().orElse(null);
        AssertJUnit.assertNotNull("Synod Sanctum should have a ChangeZone activated ability", sa);
        sa.setActivatingPlayer(ai);

        AssertJUnit.assertFalse("AI should not exile its own battlefield permanent with Synod Sanctum",
                SpellApiToAi.Converter.get(sa).canPlayWithSubs(ai, sa).willingToPlay());
    }

}
