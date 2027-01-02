package forge.ai.attacking;

import forge.ai.AiAttackController;
import forge.ai.PlayerControllerAi;
import forge.ai.simulation.SimulationTest;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.combat.Combat;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class BasicAttackTests extends SimulationTest {

    @Test
    public void assaultForLethal() {
        Game game = initAndCreateGame();
        Player attacker = game.getPlayers().get(1);
        Player defender = game.getPlayers().get(0);

        defender.setLife(10, null);

        String bears = "Grizzly Bears";

        // Add 5 bears and make sure they can attack
        Card bear1 = addCard(bears, attacker);
        Card bear2 = addCard(bears, attacker);
        Card bear3 = addCard(bears, attacker);
        Card bear4 = addCard(bears, attacker);
        Card bear5 = addCard(bears, attacker);

        // Make sure the bears can attack
        bear1.setSickness(false);
        bear2.setSickness(false);
        bear3.setSickness(false);
        bear4.setSickness(false);
        bear5.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        // Get the simulated game state after AI has declared attackers
        Combat combat = ((PlayerControllerAi)attacker.getController()).getAi().getPredictedCombat();

        // Check how many creatures are attacking
        int attackingCreatures = combat.getAttackers().size();
        AssertJUnit.assertEquals("AI should attack with all 5 bears for lethal", 5, attackingCreatures);
    }

    @Test
    public void assaultWhenAheadIncludesTrade() {
        Game game = initAndCreateGame();
        Player attacker = game.getPlayers().get(1);
        Player defender = game.getPlayers().get(0);

        defender.setLife(10, null);

        String bears = "Grizzly Bears";

        Card bear1 = addCard(bears, attacker);
        Card bear2 = addCard(bears, attacker);
        addCard(bears, defender);

        // Make sure the bears can attack
        bear1.setSickness(false);
        bear2.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        // Get the simulated game state after AI has declared attackers
        Combat combat = ((PlayerControllerAi)attacker.getController()).getAi().getPredictedCombat();

        // Check how many creatures are attacking
        int attackingCreatures = combat.getAttackers().size();
        AssertJUnit.assertEquals("AI should attack with all 2 bears", 2, attackingCreatures);
    }

    @Test
    public void assaultWhenAheadAgainstDeathtouch() {
        Game game = initAndCreateGame();
        Player attacker = game.getPlayers().get(1);
        Player defender = game.getPlayers().get(0);

        defender.setLife(10, null);

        String bears = "Grizzly Bears";
        String deathtouch = "Ankle Biter";

        Card bear1 = addCard(bears, attacker);
        Card bear2 = addCard(bears, attacker);
        Card bear3 = addCard(bears, attacker);
        addCard(deathtouch, defender);

        // Make sure the bears can attack
        bear1.setSickness(false);
        bear2.setSickness(false);
        bear3.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        // Get the simulated game state after AI has declared attackers
        Combat combat = ((PlayerControllerAi)attacker.getController()).getAi().getPredictedCombat();

        // Check how many creatures are attacking
        int attackingCreatures = combat.getAttackers().size();
        AssertJUnit.assertEquals("AI should attack with all 3 bears", 3, attackingCreatures);
    }

    @Test
    public void noAttackAgainstDeathtouchTrade() {
        Game game = initAndCreateGame();
        Player attacker = game.getPlayers().get(1);
        Player defender = game.getPlayers().get(0);

        defender.setLife(10, null);

        String bears = "Grizzly Bears";
        String deathtouch = "Ankle Biter";

        Card bear1 = addCard(bears, attacker);
        addCard(deathtouch, defender);

        // Make sure the bears can attack
        bear1.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        // Get the simulated game state after AI has declared attackers
        Combat combat = ((PlayerControllerAi)attacker.getController()).getAi().getPredictedCombat();

        // Check how many creatures are attacking
        int attackingCreatures = combat.getAttackers().size();
        AssertJUnit.assertEquals("AI should not attack", 0, attackingCreatures);
    }

    @Test
    public void attackOtherOpponentWhenPreferredOneBlocks() {
        Game game = initAndCreateThreePlayerGame();
        Player attacker = game.getPlayers().get(1);
        Player preferred = game.getPlayers().get(0);
        Player open = game.getPlayers().get(2);
        attacker.setTeam(0);
        preferred.setTeam(1);
        open.setTeam(2);

        // the low life makes this opponent the preferred target, and its deathtouch blocker stops the bear there
        preferred.setLife(10, null);
        addCard("Ankle Biter", preferred);
        Card bear = addCard("Grizzly Bears", attacker);
        bear.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        Combat combat = ((PlayerControllerAi) attacker.getController()).getAi().getPredictedCombat();
        AssertJUnit.assertEquals(open, combat.getDefenderPlayerByAttacker(bear));
    }

    @Test
    public void notProtectedFromOtherPlayers() {
        // Guardian Archon gives its controller protection from the chosen player only
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opp = game.getPlayers().get(0);
        Card archon = addCard("Guardian Archon", opp);
        Card bear = addCard("Grizzly Bears", ai);
        archon.setChosenPlayer(opp);
        SpellAbility pumpYou = null;
        for (SpellAbility sa : archon.getSpellAbilities()) {
            if (sa.getSubAbility() != null) {
                pumpYou = sa.getSubAbility();
            }
        }
        pumpYou.setActivatingPlayer(opp);
        AbilityUtils.resolve(pumpYou);
        AssertJUnit.assertFalse(AiAttackController.isDamageProtected(opp, bear));
    }

    @Test
    public void attackTheOpponentThatCanBeKilled() {
        Game game = initAndCreateThreePlayerGame();
        Player attacker = game.getPlayers().get(1);
        Player threat = game.getPlayers().get(0);
        Player open = game.getPlayers().get(2);
        attacker.setTeam(0);
        threat.setTeam(1);
        open.setTeam(2);

        // the big board makes this opponent the preferred target, but its blockers keep it alive
        addCards("Craw Wurm", 4, threat);
        // no blockers and less life than the attacker's power
        open.setLife(5, null);
        Card wurm = addCard("Craw Wurm", attacker);
        wurm.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        Combat combat = new Combat(attacker);
        new AiAttackController(attacker).declareAttackers(combat);
        AssertJUnit.assertEquals(open, combat.getDefenderPlayerByAttacker(wurm));
    }

    @Test
    public void singleAttackerCheckStaysSingle() {
        Game game = initAndCreateThreePlayerGame();
        Player attacker = game.getPlayers().get(1);
        Player threat = game.getPlayers().get(0);
        Player other = game.getPlayers().get(2);
        attacker.setTeam(0);
        threat.setTeam(1);
        other.setTeam(2);

        // nobody can be killed, so the preferred opponent stays
        addCards("Craw Wurm", 4, threat);
        Card bear = addCard("Grizzly Bears", attacker);
        bear.setSickness(false);
        Card wurm = addCard("Craw Wurm", attacker);
        wurm.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        // judging only the bear must not send the wurm too
        Combat combat = new Combat(attacker);
        new AiAttackController(attacker, bear).declareAttackers(combat);
        AssertJUnit.assertFalse(combat.isAttacking(wurm));
    }

    @Test
    public void removedBlockerStaysRemoved() {
        Game game = initAndCreateThreePlayerGame();
        Player attacker = game.getPlayers().get(1);
        Player threat = game.getPlayers().get(0);
        Player low = game.getPlayers().get(2);
        attacker.setTeam(0);
        threat.setTeam(1);
        low.setTeam(2);

        addCards("Craw Wurm", 4, threat);
        low.setLife(5, null);
        Card lowBlocker = addCard("Craw Wurm", low);
        Card wurm = addCard("Craw Wurm", attacker);
        wurm.setSickness(false);

        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, attacker);
        game.getAction().checkStateEffects(true);

        // planning as if the low-life opponent's only blocker were removed, that opponent can be killed
        AiAttackController aiAtk = new AiAttackController(attacker);
        aiAtk.removeBlocker(lowBlocker);
        Combat combat = new Combat(attacker);
        aiAtk.declareAttackers(combat);
        AssertJUnit.assertEquals(low, combat.getDefenderPlayerByAttacker(wurm));
    }
}
