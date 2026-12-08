package forge.ai;

import org.testng.AssertJUnit;
import org.testng.annotations.Test;

import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.ai.ability.EffectAi;
import forge.game.ability.ApiType;
import forge.ai.simulation.ActivationGuard;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;

/**
 * "CARDNAME can't be blocked this turn" (Aetherling, Gearseeker Serpent) has no AILogic: EffectAi used to skip it
 * entirely, so the AI attacked into blockers instead of making Aetherling unblockable for lethal.
 */
public class EffectAiUnblockableTest extends AITest {

    private boolean willPlay(Player p, SpellAbility sa) {
        sa.setActivatingPlayer(p);
        return SpellApiToAi.Converter.get(sa).canPlayWithSubs(p, sa).willingToPlay();
    }

    /** The card's activated Effect ability (Aetherling has exactly one: "can't be blocked this turn"). */
    private static SpellAbility effectAbility(Card c) {
        for (SpellAbility sa : c.getSpellAbilities()) {
            if (sa.getApi() == ApiType.Effect && sa.isActivatedAbility()) {
                return sa;
            }
        }
        return null;
    }

    private static final class Board {
        Game game;
        Player ai;
        Player opp;
        Card aetherling;
        SpellAbility unblockable;
    }

    /** Aetherling (4/5) ready to attack, two blockers on the other side, the opponent at {@code oppLife}. */
    private Board aetherlingBoard(int oppLife, PhaseType phase) {
        Board b = new Board();
        b.game = initAndCreateGame();
        b.ai = b.game.getPlayers().get(1);
        b.ai.setTeam(0);
        b.opp = b.game.getPlayers().get(0);
        b.opp.setTeam(1);
        b.opp.setLife(oppLife, null);
        addCards("Island", 3, b.ai);
        b.aetherling = addCard("Aetherling", b.ai);
        b.aetherling.setSickness(false);
        addCards("Grizzly Bears", 2, b.opp);
        b.game.getPhaseHandler().devModeSet(phase, b.ai);
        b.game.getAction().checkStateEffects(true);
        b.unblockable = effectAbility(b.aetherling);
        AssertJUnit.assertNotNull("Aetherling's unblockable ability", b.unblockable);
        return b;
    }

    /** Aetherling facing a Mutavault that can pay to animate and block. */
    private Board aetherlingVsMutavaultBoard() {
        Board b = new Board();
        b.game = initAndCreateGame();
        b.ai = b.game.getPlayers().get(1);
        b.ai.setTeam(0);
        b.opp = b.game.getPlayers().get(0);
        b.opp.setTeam(1);
        b.opp.setLife(4, null);
        addCards("Island", 3, b.ai);
        b.aetherling = addCard("Aetherling", b.ai);
        b.aetherling.setSickness(false);
        addCard("Mutavault", b.opp);
        addCard("Mountain", b.opp); // mana to animate Mutavault before blockers
        b.game.getPhaseHandler().devModeSet(PhaseType.MAIN1, b.ai);
        b.game.getAction().checkStateEffects(true);
        b.unblockable = effectAbility(b.aetherling);
        AssertJUnit.assertNotNull("Aetherling's unblockable ability", b.unblockable);
        AssertJUnit.assertTrue("the attack planner sees the animated Mutavault as a potential blocker",
                AiAttackController.getOpponentCreatures(b.opp).stream().anyMatch(c -> c.isCreature() && "Mutavault".equals(c.getName())));
        return b;
    }

    /** Aetherling facing an Incubator token that can pay to transform into a creature. */
    private Board aetherlingVsIncubatorBoard() {
        Board b = new Board();
        b.game = initAndCreateGame();
        b.ai = b.game.getPlayers().get(1);
        b.ai.setTeam(0);
        b.opp = b.game.getPlayers().get(0);
        b.opp.setTeam(1);
        b.opp.setLife(4, null);
        addCards("Island", 3, b.ai);
        b.aetherling = addCard("Aetherling", b.ai);
        b.aetherling.setSickness(false);
        // addToken expects the registered token-script key, not the display name from the token script.
        Card incubator = addToken("incubator_c_0_0_a_phyrexian", b.opp);
        AssertJUnit.assertNotNull("Incubator token script must be registered", incubator);
        incubator.setCounters(CounterEnumType.P1P1, 2);
        addCards("Mountain", 2, b.opp); // mana to transform the Incubator token before blockers
        b.game.getPhaseHandler().devModeSet(PhaseType.MAIN1, b.ai);
        b.game.getAction().checkStateEffects(true);
        b.unblockable = effectAbility(b.aetherling);
        AssertJUnit.assertNotNull("Aetherling's unblockable ability", b.unblockable);
        AssertJUnit.assertTrue("the attack planner sees the transformed Incubator as a potential blocker",
                AiAttackController.getOpponentCreatures(b.opp).stream().anyMatch(c -> c.isCreature() && "Phyrexian Token".equals(c.getName())));
        return b;
    }

    @Test
    public void aetherlingBecomesUnblockableForLethal() {
        Board b = aetherlingBoard(4, PhaseType.MAIN1);
        AssertJUnit.assertTrue("4 power unblockable into 4 life is lethal", willPlay(b.ai, b.unblockable));
    }

    @Test
    public void aetherlingNotMadeUnblockableAfterCombat() {
        Board b = aetherlingBoard(4, PhaseType.MAIN2);
        AssertJUnit.assertFalse("no attack left this turn", willPlay(b.ai, b.unblockable));
    }

    @Test
    public void aetherlingNotMadeUnblockableTwice() {
        Board b = aetherlingBoard(4, PhaseType.MAIN1);
        b.unblockable.setActivatingPlayer(b.ai);
        AbilityUtils.resolve(b.unblockable);
        AssertJUnit.assertFalse("already can't be blocked", willPlay(b.ai, b.unblockable));
    }

    @Test
    public void activationGuardOffersItOnlyOnce() {
        Board b = aetherlingBoard(4, PhaseType.MAIN1);
        b.unblockable.setActivatingPlayer(b.ai);
        AssertJUnit.assertNull("not unblockable yet: worth offering", ActivationGuard.problem(b.ai, b.unblockable));

        AbilityUtils.resolve(b.unblockable);
        AssertJUnit.assertNotNull("already can't be blocked: a second activation wastes the mana",
                ActivationGuard.problem(b.ai, b.unblockable));
    }

    @Test
    public void aetherlingThatStaysHomeAttacksOnceUnblockable() {
        // not lethal: the opponent is at 20, and a Colossal Dreadmaw (6/6) would kill a blocked Aetherling (4/5) and
        // survive, so Aetherling stays home; unblockable it hits for 4 at no risk, which the attack simulation takes
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        ai.setTeam(0);
        Player opp = game.getPlayers().get(0);
        opp.setTeam(1);
        addCards("Island", 3, ai);
        Card aetherling = addCard("Aetherling", ai);
        aetherling.setSickness(false);
        addCard("Colossal Dreadmaw", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertFalse("premise: Aetherling stays home while the Dreadmaw can block it",
                ComputerUtilCard.doesCreatureAttackAI(ai, aetherling));
        AssertJUnit.assertTrue("unblockable makes the attack worthwhile", willPlay(ai, effectAbility(aetherling)));
    }

    @Test
    public void aetherlingBecomesUnblockableAgainstAnimatedBlocker() {
        Board b = aetherlingVsMutavaultBoard();
        AssertJUnit.assertTrue("Mutavault can animate and block the lethal attack", willPlay(b.ai, b.unblockable));
    }

    @Test
    public void activationGuardRecognizesAnimatedPotentialBlocker() {
        Board b = aetherlingVsMutavaultBoard();
        b.unblockable.setActivatingPlayer(b.ai);
        AssertJUnit.assertNull("the animation means the first activation is useful", ActivationGuard.problem(b.ai, b.unblockable));

        AbilityUtils.resolve(b.unblockable);
        AssertJUnit.assertNotNull("after activation, even the animated blocker cannot block", ActivationGuard.problem(b.ai, b.unblockable));
    }

    @Test
    public void aetherlingBecomesUnblockableAgainstTransformableBlocker() {
        Board b = aetherlingVsIncubatorBoard();
        AssertJUnit.assertTrue("the Incubator can transform and block the lethal attack", willPlay(b.ai, b.unblockable));
    }

    @Test
    public void attackingPlaneswalkerIsNotMistakenForLethalDamageToPlayer() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        ai.setTeam(0);
        Player opp = game.getPlayers().get(0);
        opp.setTeam(1);
        opp.setLife(4, null);
        addCards("Island", 3, ai);
        Card aetherling = addCard("Aetherling", ai);
        aetherling.setSickness(false);
        Card jace = addCard("Jace Beleren", opp);
        jace.setCounters(CounterEnumType.LOYALTY, 3);
        // An available Fog ability makes the attack planner prefer the planeswalker over an all-out attack at the player.
        addCard("Spore Frog", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        AssertJUnit.assertTrue("Aetherling already attacks Jace", ComputerUtilCard.doesCreatureAttackAI(ai, aetherling));
        SpellAbility sa = effectAbility(aetherling);
        AssertJUnit.assertNotNull(sa);
        AssertJUnit.assertFalse("damage to Jace is not lethal to its controller", willPlay(ai, sa));
    }

    // ===================================================================================== multiplayer

    /** Free-for-all: player 0 at {@code lifeA} with {@code bearsA} Grizzly Bears, player 2 at 20 with {@code bearsB}. */
    private Board threePlayerBoard(int lifeA, int bearsA, int bearsB) {
        Board b = new Board();
        b.game = initAndCreateThreePlayerGame();
        b.ai = b.game.getPlayers().get(1);
        b.opp = b.game.getPlayers().get(0);
        Player oppB = b.game.getPlayers().get(2);
        b.ai.setTeam(0);
        b.opp.setTeam(1);
        oppB.setTeam(2);
        b.opp.setLife(lifeA, null);
        addCards("Island", 3, b.ai);
        b.aetherling = addCard("Aetherling", b.ai);
        b.aetherling.setSickness(false);
        if (bearsA > 0) {
            addCards("Grizzly Bears", bearsA, b.opp);
        }
        if (bearsB > 0) {
            addCards("Grizzly Bears", bearsB, oppB);
        }
        b.game.getPhaseHandler().devModeSet(PhaseType.MAIN1, b.ai);
        b.game.getAction().checkStateEffects(true);
        b.unblockable = effectAbility(b.aetherling);
        return b;
    }

    @Test
    public void otherOpponentsBlockersDontCountForLethal() {
        // the lethal opponent has no creatures; only the other opponent's Bears could block, and they can't block an
        // attack on him: Aetherling just attacks, no mana spent
        Board b = threePlayerBoard(4, 0, 2);
        AssertJUnit.assertFalse(willPlay(b.ai, b.unblockable));
    }

    @Test
    public void lethalOpponentsOwnBlockersCountInMultiplayer() {
        Board b = threePlayerBoard(4, 2, 0);
        AssertJUnit.assertTrue("the lethal opponent's own Bears would block", willPlay(b.ai, b.unblockable));
    }

    @Test
    public void activationGuardChecksAllOpponentsForPotentialBlockers() {
        // The first opponent has no blockers; the other opponent does. The guard must not depend on which one
        // a separate random preferred-defender selection would choose.
        Board b = threePlayerBoard(4, 0, 2);
        b.unblockable.setActivatingPlayer(b.ai);
        AssertJUnit.assertTrue("at least one opponent can block", EffectAi.canBeBlockedByAnyOpponent(b.aetherling));
        AssertJUnit.assertNull("a potential blocker on any opponent's side keeps the activation useful",
                ActivationGuard.problem(b.ai, b.unblockable));

        AbilityUtils.resolve(b.unblockable);
        AssertJUnit.assertFalse("once unblockable is applied, no opponent can block",
                EffectAi.canBeBlockedByAnyOpponent(b.aetherling));
        AssertJUnit.assertNotNull("a second activation is redundant", ActivationGuard.problem(b.ai, b.unblockable));
    }

    @Test
    public void targetedMakeUnblockableStillWorks() {
        // Wormhole Serpent: "{3}{U}: Target creature can't be blocked this turn." (AILogic$ MakeUnblockable)
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        ai.setTeam(0);
        Player opp = game.getPlayers().get(0);
        opp.setTeam(1);
        opp.setLife(2, null);
        addCards("Island", 4, ai);
        Card serpent = addCard("Wormhole Serpent", ai);
        serpent.setSickness(false);
        addCard("Grizzly Bears", opp);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = effectAbility(serpent);
        AssertJUnit.assertNotNull(sa);
        AssertJUnit.assertTrue("a lethal attacker is made unblockable", willPlay(ai, sa));
        AssertJUnit.assertEquals(1, sa.getTargets().size());
    }
}
