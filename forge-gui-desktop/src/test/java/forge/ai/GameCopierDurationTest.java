package forge.ai;

import forge.ai.simulation.GameSimulator;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.annotations.Test;

import static org.testng.Assert.*;

/** A simulating game must preserve durations of already-resolved effects. */
public class GameCopierDurationTest extends AITest {
    private static void resolve(final SpellAbility sa, final Player player, final Card target) {
        sa.setActivatingPlayer(player);
        assertTrue(sa.getTargets().add(target));
        AbilityUtils.resolve(sa);
        player.getGame().getAction().checkStateEffects(true);
    }

    @Test
    public void copyReturnsExiledPermanentWhenAuraLeaves() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player enemy = game.getPlayers().get(0);
        final Card body = addCard("Grizzly Bears", ai);
        final Card aura = addCard("Sheltered by Ghosts", ai);
        aura.attachToEntity(body, null);
        final Card victim = addCard("Hill Giant", enemy);
        resolve(AbilityFactory.getAbility(aura, "TrigExile"), ai, victim);
        final Card exiled = aura.getExiledCards().getFirst();
        assertTrue(exiled.isInZone(ZoneType.Exile));
        assertTrue(aura.getUntilLeavesBattlefield().contains(exiled));
        final GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        final Game copied = copy.getSimulatedGameState();
        final Card copiedAura = copy.getGameCopier().find(aura);
        final Card copiedVictim = copy.getGameCopier().find(exiled);
        assertTrue(copiedVictim.isInZone(ZoneType.Exile));
        assertSame(copiedVictim.getExiledWith(), copiedAura);
        assertSame(copiedVictim.getExiledBy(), copy.getSimulatedAiPlayer());
        assertSame(copiedVictim.getExiledSA().getHostCard(), copiedAura);
        assertTrue(copiedVictim.getExiledSA().getTargets().getTargetCards().contains(copiedVictim));
        copied.getAction().moveToGraveyard(copiedAura, null);
        copied.getAction().checkStateEffects(true);
        assertEquals(copied.getCardsIn(ZoneType.Battlefield).stream().filter(c -> c.getId() == victim.getId()).count(), 1L);
        assertTrue(aura.isInPlay());
        assertTrue(exiled.isInZone(ZoneType.Exile));
    }

    @Test
    public void copyExpiresNativePowerToughnessPumpAtEndOfTurn() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card body = addCard("Grizzly Bears", ai);
        final Card pump = addCardToZone("Giant Growth", ai, ZoneType.Hand);
        resolve(pump.getFirstSpellAbility(), ai, body);
        assertEquals(body.getNetPower(), 5);
        assertEquals(body.getNetToughness(), 5);
        final GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        final Card copiedBody = copy.getGameCopier().find(body);
        assertEquals(copiedBody.getNetPower(), 5);
        assertEquals(copiedBody.getNetToughness(), 5);
        copy.getSimulatedGameState().getEndOfTurn().executeUntil();
        assertEquals(copiedBody.getNetPower(), 2);
        assertEquals(copiedBody.getNetToughness(), 2);
        assertEquals(body.getNetPower(), 5);
    }

    @Test
    public void copyExpiresNativeDoubleStrikeAtEndOfTurn() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card body = addCard("Grizzly Bears", ai);
        final Card pump = addCardToZone("Double Cleave", ai, ZoneType.Hand);
        resolve(pump.getFirstSpellAbility(), ai, body);
        assertTrue(body.hasKeyword(Keyword.DOUBLE_STRIKE));
        final GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        final Card copiedBody = copy.getGameCopier().find(body);
        assertTrue(copiedBody.hasKeyword(Keyword.DOUBLE_STRIKE));
        copy.getSimulatedGameState().getEndOfTurn().executeUntil();
        assertFalse(copiedBody.hasKeyword(Keyword.DOUBLE_STRIKE));
        assertTrue(body.hasKeyword(Keyword.DOUBLE_STRIKE));
    }

    @Test
    public void copyOfCopyExpiresOnlyTemporaryPump() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Card body = addCard("Grizzly Bears", ai);
        final SpellAbility permanent = AbilityFactory.getAbility(
                "DB$ Pump | ValidTgts$ Creature | NumAtt$ 1 | NumDef$ 1 | Duration$ Permanent", body);
        resolve(permanent, ai, body);
        final Card pump = addCardToZone("Mighty Leap", ai, ZoneType.Hand);
        resolve(pump.getFirstSpellAbility(), ai, body);
        assertEquals(body.getNetPower(), 5);
        assertTrue(body.hasKeyword(Keyword.FLYING));
        final GameSimulator first = GameSimulator.forRollout(game, ai, false);
        final Card firstBody = first.getGameCopier().find(body);
        final GameSimulator second = GameSimulator.forRollout(first.getSimulatedGameState(), first.getSimulatedAiPlayer(), false);
        final Card secondBody = second.getGameCopier().find(firstBody);
        assertEquals(secondBody.getNetPower(), 5);
        assertTrue(secondBody.hasKeyword(Keyword.FLYING));
        second.getSimulatedGameState().getEndOfTurn().executeUntil();
        assertEquals(secondBody.getNetPower(), 3);
        assertEquals(secondBody.getNetToughness(), 3);
        assertFalse(secondBody.hasKeyword(Keyword.FLYING));
        assertEquals(firstBody.getNetPower(), 5);
        first.getSimulatedGameState().getEndOfTurn().executeUntil();
        assertEquals(firstBody.getNetPower(), 3);
        assertFalse(firstBody.hasKeyword(Keyword.FLYING));
        assertEquals(body.getNetPower(), 5);
        game.getEndOfTurn().executeUntil();
        assertEquals(body.getNetPower(), 3);
        assertFalse(body.hasKeyword(Keyword.FLYING));
    }

    @Test
    public void copyTracksOnlyEachExileSourceAndDoesNotReturnMovedCard() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player enemy = game.getPlayers().get(0);
        final Card first = addCard("Seam Rip", ai);
        final Card second = addCard("Seam Rip", ai);
        final Card firstVictim = addCard("Grizzly Bears", enemy);
        final Card secondVictim = addCard("Grizzly Bears", enemy);
        resolve(AbilityFactory.getAbility(first, "TrigExile"), ai, firstVictim);
        resolve(AbilityFactory.getAbility(second, "TrigExile"), ai, secondVictim);
        final Card firstExiled = first.getExiledCards().getFirst();
        final Card secondExiled = second.getExiledCards().getFirst();
        final GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        final Game copied = copy.getSimulatedGameState();
        final Card firstSource = copy.getGameCopier().find(first);
        final Card secondSource = copy.getGameCopier().find(second);
        final Card firstTarget = copy.getGameCopier().find(firstExiled);
        final Card secondTarget = copy.getGameCopier().find(secondExiled);
        assertSame(firstTarget.getExiledWith(), firstSource);
        assertSame(secondTarget.getExiledWith(), secondSource);
        copied.getAction().moveToHand(firstTarget, null);
        copied.getAction().moveToGraveyard(firstSource, null);
        copied.getAction().checkStateEffects(true);
        assertTrue(copied.findById(firstTarget.getId()).isInZone(ZoneType.Hand));
        assertTrue(secondTarget.isInZone(ZoneType.Exile));
        copied.getAction().moveToGraveyard(secondSource, null);
        copied.getAction().checkStateEffects(true);
        assertTrue(copied.findById(secondTarget.getId()).isInPlay());
        assertTrue(firstExiled.isInZone(ZoneType.Exile));
        assertTrue(secondExiled.isInZone(ZoneType.Exile));
    }
}
