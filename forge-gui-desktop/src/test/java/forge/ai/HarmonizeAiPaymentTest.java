package forge.ai;

import forge.ai.simulation.GameSimulator;
import forge.game.Game;
import forge.game.GameActionUtil;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.annotations.Test;

import java.util.ArrayList;
import java.util.List;

import static org.testng.Assert.*;

public class HarmonizeAiPaymentTest extends AITest {
    private SpellAbility harmonize(Card card, Player player) {
        return card.getAllPossibleAbilities(player, true).stream()
                .filter(SpellAbility::isHarmonize).findFirst().orElseThrow();
    }

    @Test
    public void harmonizePaysWithCreatureAndManaInRollout() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        Player opponent = game.getPlayers().get(0);
        ai.setLife(20, null);
        opponent.setLife(20, null);
        List<Card> lands = new ArrayList<>(addCards("Mountain", 2, ai));
        lands.addAll(addCards("Plains", 2, ai));
        Card creature = addCard("Furious Forebear", ai);
        creature.setSickness(true); // Harmonize is not a tap-symbol ability of this creature.
        Card spell = addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        SpellAbility ability = harmonize(spell, ai);
        ability.setActivatingPlayer(ai);
        ability = GameActionUtil.addExtraKeywordCost(ability);
        assertEquals(ability.getOptionalKeywordAmount(Keyword.HARMONIZE), 3,
                "the optional payment must be chosen before affordability is checked");
        ability.getTargets().add(opponent);
        assertTrue(ComputerUtilCost.canPayCost(ability, ai, false));

        GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        assertTrue(copy.applySpellAbility(ability));
        Player copiedAi = copy.getSimulatedAiPlayer();
        assertTrue(copy.getGameCopier().find(creature).isTapped());
        assertTrue(lands.stream().allMatch(c -> copy.getGameCopier().find(c).isTapped()));
        assertEquals(copiedAi.getWeakestOpponent().getLife(), 18);
        assertTrue(copiedAi.getCardsIn(ZoneType.Exile).stream()
                .anyMatch(c -> c.getName().equals("Channeled Dragonfire")));
        assertFalse(creature.isTapped());
        assertTrue(lands.stream().noneMatch(Card::isTapped));
        assertTrue(spell.isInZone(ZoneType.Graveyard));
        assertEquals(opponent.getLife(), 20);
    }

    @Test
    public void tappedCreatureCannotFundHarmonize() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Mountain", 2, ai);
        addCards("Plains", 2, ai);
        Card creature = addCard("Furious Forebear", ai);
        creature.setTapped(true);
        Card spell = addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        SpellAbility ability = harmonize(spell, ai);
        ability.setActivatingPlayer(ai);
        ability = GameActionUtil.addExtraKeywordCost(ability);
        assertEquals(ability.getOptionalKeywordAmount(Keyword.HARMONIZE), 0);
        assertFalse(ComputerUtilCost.canPayCost(ability, ai, false));
    }

    @Test
    public void harmonizeCannotReduceColoredMana() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Plains", 4, ai);
        addCard("Furious Forebear", ai);
        Card spell = addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        SpellAbility ability = harmonize(spell, ai);
        ability.setActivatingPlayer(ai);
        ability = GameActionUtil.addExtraKeywordCost(ability);
        assertFalse(ComputerUtilCost.canPayCost(ability, ai, false));
    }
    @Test
    public void aiCandidateListIncludesAffordableHarmonize() {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        addCards("Mountain", 2, ai);
        addCards("Plains", 2, ai);
        addCard("Furious Forebear", ai);
        addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true);
        SpellAbility candidate = ComputerUtilAbility.getSpellAbilities(ai.getCardsIn(ZoneType.Graveyard), ai)
                .stream().filter(SpellAbility::isHarmonize).findFirst().orElseThrow();
        assertTrue(ComputerUtilCost.canPayCost(candidate, ai, false),
                "the candidate must be affordable before the AI filters it");
    }
}
