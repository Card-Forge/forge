package forge.ai;

import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class EmpowerAiTest extends AITest {
    private static AiPlayDecision decision(Player player, SpellAbility sa) {
        sa.setActivatingPlayer(player);
        return ((PlayerControllerAi) player.getController()).getAi().canPlaySa(sa);
    }

    @Test
    public void castsEmpowerSpellWithDraw() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Island", 4, ai);
        for (int i = 0; i < 10; i++) {
            addCardToZone("Island", ai, ZoneType.Library);
        }
        Card spell = addCardToZone("Protege's Awakening", ai, ZoneType.Hand);
        SpellAbility sa = spell.getFirstSpellAbility();
        AssertJUnit.assertEquals(ApiType.Empower, sa.getApi());
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, decision(ai, sa));
    }

    @Test
    public void countersculptPaysAdditionalManaCountersSpellAndEmpowers() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        ai.setTeam(0);
        opponent.setTeam(1);
        final java.util.List<Card> islands = addCards("Island", 3, ai);
        addCards("Swamp", 6, opponent);
        final Card counter = addCardToZone("Countersculpt", ai, ZoneType.Hand);
        final Card threat = addCardToZone("Grave Titan", opponent, ZoneType.Hand);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, opponent);
        game.getAction().checkStateEffects(true);
        final SpellAbility threatSpell = threat.getFirstSpellAbility();
        threatSpell.setActivatingPlayer(opponent);
        AssertJUnit.assertTrue("opponent casts a valuable legal target", ComputerUtil.playStack(threatSpell, opponent, game));
        final SpellAbility target = game.getStack().peekAbility();
        game.getPhaseHandler().setPriority(ai);

        // There is no Jace to behold, so the real additional-cost option must cost {1}{U}{U}.
        final SpellAbility sa = ComputerUtilAbility.getOriginalAndAltCostAbilities(
                ComputerUtilAbility.getSpellAbilities(ComputerUtilAbility.getAvailableCards(game, ai), ai), ai)
                .stream().filter(a -> a.getHostCard() == counter && a.getPayCosts().getTotalMana().getCMC() == 3)
                .findFirst().orElseThrow();
        AssertJUnit.assertEquals(ApiType.Empower, sa.getSubAbility().getApi());
        AssertJUnit.assertEquals(AiPlayDecision.WillPlay, decision(ai, sa));
        AssertJUnit.assertEquals(target, sa.getTargets().getFirstTargetedSpell());
        AssertJUnit.assertTrue("AI actually casts Countersculpt", ComputerUtil.playStack(sa, ai, game));
        AssertJUnit.assertTrue("the additional mana was paid", islands.stream().allMatch(Card::isTapped));
        game.getStack().resolveStack();
        game.getAction().checkStateEffects(true);
        AssertJUnit.assertEquals("countered threat entered graveyard", 1, countCardsWithName(game, "Grave Titan", ZoneType.Graveyard));
        AssertJUnit.assertTrue("countered threat is no longer on stack", game.getStack().isEmpty());
        final Card jace = findCardWithName(game, "Jace Token");
        AssertJUnit.assertNotNull("Empower produced a Jace token", jace);
        AssertJUnit.assertTrue(jace.isToken() && jace.isPlaneswalker() && jace.getController() == ai);
        AssertJUnit.assertEquals(1, jace.getCounters(CounterEnumType.LOYALTY));
    }
}
