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
        ability = GameActionUtil.addExtraKeywordCost(HarmonizeAiPayment.prepare(ability, ai));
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
        ability = GameActionUtil.addExtraKeywordCost(HarmonizeAiPayment.prepare(ability, ai));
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
        ability = GameActionUtil.addExtraKeywordCost(HarmonizeAiPayment.prepare(ability, ai));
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

    private static long harmonizeTaps(SpellAbility sa) {
        return sa.getPayCosts().getCostParts().stream().filter(c -> c instanceof forge.game.cost.CostTapType
                && "creature for Harmonize".equals(c.getTypeDescription())).count();
    }

    @Test
    public void directAiPlayPreparesBeforeAffordabilityAndChargesExactlyOnce() {
        Game game = initAndCreateGame(); Player ai = game.getPlayers().get(1), other = game.getPlayers().get(0);
        ai.setTeam(0); other.setTeam(1); ai.setLife(20, null); other.setLife(20, null);
        List<Card> lands = new ArrayList<>(addCards("Mountain", 2, ai)); lands.addAll(addCards("Plains", 2, ai));
        Card creature = addCard("Furious Forebear", ai); Card spell = addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard);
        game.getAction().checkStateEffects(true); SpellAbility raw = harmonize(spell, ai); raw.setActivatingPlayer(ai); raw.getTargets().add(other);
        assertFalse(ComputerUtilCost.canPayCost(raw, ai, false));
        assertTrue(ComputerUtil.playStack(raw, ai, game));
        assertEquals(harmonizeTaps(game.getStack().peekAbility()), 1L);
        assertTrue(creature.isTapped()); assertTrue(lands.stream().allMatch(Card::isTapped));
        GameSimulator.resolveStack(game, ai); assertEquals(other.getLife(), 18);
        assertTrue(ai.getCardsIn(ZoneType.Exile).stream().anyMatch(c -> c.getName().equals("Channeled Dragonfire")));
    }

    @Test
    public void optionalTapIsIdempotentAcrossAiCoreAndCopy() {
        Game game = initAndCreateGame(); Player ai = game.getPlayers().get(1);
        addCards("Mountain", 2, ai); addCards("Plains", 2, ai); addCard("Furious Forebear", ai);
        Card card = addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard); game.getAction().checkStateEffects(true);
        SpellAbility raw = harmonize(card, ai); raw.setActivatingPlayer(ai);
        SpellAbility chosen = HarmonizeAiPayment.prepare(raw, ai);
        assertEquals(harmonizeTaps(raw), 0L); assertEquals(harmonizeTaps(chosen), 1L);
        assertSame(HarmonizeAiPayment.prepare(chosen, ai), chosen);
        assertEquals(harmonizeTaps(GameActionUtil.addExtraKeywordCost(chosen)), 1L);
        SpellAbility dest = harmonize(card, ai).copy();
        assertTrue(HarmonizeAiPayment.copySelectedPayment(chosen, dest));
        assertTrue(HarmonizeAiPayment.copySelectedPayment(chosen, dest));
        assertEquals(harmonizeTaps(dest), 1L); assertEquals(dest.getOptionalKeywordAmount(Keyword.HARMONIZE), 3);
    }

    @Test
    public void aiDeclineDoesNotCreateZeroPowerTapAndStillCastsForFullMana() {
        Game game = initAndCreateGame(); Player ai = game.getPlayers().get(1), other = game.getPlayers().get(0);
        ai.setTeam(0); other.setTeam(1); other.setLife(20, null); addCards("Mountain", 7, ai);
        Card creature = addCard("Furious Forebear", ai); creature.setTapped(true);
        Card card = addCardToZone("Channeled Dragonfire", ai, ZoneType.Graveyard); game.getAction().checkStateEffects(true);
        SpellAbility raw = harmonize(card, ai); raw.setActivatingPlayer(ai); raw.getTargets().add(other);
        SpellAbility declined = HarmonizeAiPayment.prepare(raw, ai);
        assertTrue(declined.hasOptionalKeywordAmount(declined.getKeyword()));
        assertEquals(declined.getOptionalKeywordAmount(Keyword.HARMONIZE), 0); assertEquals(harmonizeTaps(declined), 0L);
        assertEquals(harmonizeTaps(GameActionUtil.addExtraKeywordCost(declined)), 0L);
        SpellAbility dest = harmonize(card, ai).copy(); assertTrue(HarmonizeAiPayment.copySelectedPayment(declined, dest));
        assertEquals(harmonizeTaps(dest), 0L);
        GameSimulator sim = GameSimulator.forRollout(game, ai, false); assertTrue(sim.applySpellAbility(declined));
        assertEquals(sim.getSimulatedAiPlayer().getWeakestOpponent().getLife(), 18);
    }

    private static final class HumanChoice extends forge.gamesimulationtests.util.PlayerControllerForTests {
        private final int power;
        private final boolean accept;
        int powerPrompts;
        int paymentPrompts;
        HumanChoice(Game game, Player player, int power, boolean accept) {
            super(game, player, player.getLobbyPlayer()); this.power = power; this.accept = accept;
        }
        @Override public int chooseNumber(SpellAbility sa, String title, int min, int max) {
            powerPrompts++; assertTrue(power >= min && power <= max); return power;
        }
        @Override public int chooseNumberForKeywordCost(SpellAbility sa, forge.game.cost.Cost cost,
                forge.game.keyword.KeywordInterface keyword, String prompt, int max) {
            paymentPrompts++; assertEquals(keyword.getKeyword(), Keyword.HARMONIZE); return accept ? 1 : 0;
        }
    }

    @Test
    public void nonAiControllerOwnsOptionalChoiceIncludingAnActualZeroPowerTap() {
        Game game = initAndCreateGame(); Player p = game.getPlayers().get(1);
        addCards("Mountain", 7, p); addCard("Furious Forebear", p); addCard("Ornithopter", p);
        Card card = addCardToZone("Channeled Dragonfire", p, ZoneType.Graveyard); game.getAction().checkStateEffects(true);
        SpellAbility raw = harmonize(card, p); raw.setActivatingPlayer(p);
        HumanChoice decline = new HumanChoice(game, p, 3, false); p.dangerouslySetController(decline); assertFalse(decline.isAI());
        assertSame(HarmonizeAiPayment.prepare(raw, p), raw); assertEquals(decline.powerPrompts, 0);
        SpellAbility declined = GameActionUtil.addExtraKeywordCost(raw);
        assertEquals(decline.powerPrompts, 1); assertEquals(decline.paymentPrompts, 1); assertEquals(harmonizeTaps(declined), 0L);
        HumanChoice accept = new HumanChoice(game, p, 0, true); p.dangerouslySetController(accept);
        SpellAbility selected = GameActionUtil.addExtraKeywordCost(raw);
        assertEquals(accept.powerPrompts, 1); assertEquals(accept.paymentPrompts, 1);
        assertEquals(selected.getOptionalKeywordAmount(Keyword.HARMONIZE), 0); assertEquals(harmonizeTaps(selected), 1L);
        SpellAbility dest = raw.copy(); assertTrue(HarmonizeAiPayment.copySelectedPayment(selected, dest));
        assertEquals(harmonizeTaps(dest), 1L); assertTrue(dest.hasOptionalKeywordAmount(dest.getKeyword()));
        assertEquals(harmonizeTaps(GameActionUtil.addExtraKeywordCost(dest)), 1L);
    }
}