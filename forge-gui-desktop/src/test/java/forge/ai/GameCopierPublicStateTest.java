package forge.ai;

import forge.ai.simulation.GameSimulator;
import forge.game.Game;
import forge.game.ability.AbilityFactory;
import forge.game.ability.SpellAbilityEffect;
import forge.game.card.Card;
import forge.game.keyword.Keyword;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.annotations.Test;

import java.util.List;

import static org.testng.Assert.*;

public class GameCopierPublicStateTest extends AITest {
    @Test
    public void copyPreservesTurnInZoneForAuraHexproof() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, ai, 4);
        final Card recent = addCard("Grizzly Bears", ai);
        final Card old = addCard("Grizzly Bears", ai);
        final Card recentAura = addCard("Shardmage's Rescue", ai);
        final Card oldAura = addCard("Shardmage's Rescue", ai);
        recentAura.attachToEntity(recent, null);
        oldAura.attachToEntity(old, null);
        recentAura.setTurnInZone(4);
        oldAura.setTurnInZone(3);
        game.getAction().checkStateEffects(true);
        assertTrue(recent.hasKeyword(Keyword.HEXPROOF));
        assertFalse(old.hasKeyword(Keyword.HEXPROOF));
        final GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        final Card copiedRecent = copy.getGameCopier().find(recent);
        final Card copiedOld = copy.getGameCopier().find(old);
        assertEquals(copy.getGameCopier().find(recentAura).getTurnInZone(), 4);
        assertEquals(copy.getGameCopier().find(oldAura).getTurnInZone(), 3);
        assertTrue(copiedRecent.hasKeyword(Keyword.HEXPROOF));
        assertFalse(copiedOld.hasKeyword(Keyword.HEXPROOF));
        Game copiedGame = copy.getSimulatedGameState();
        copiedGame.getPhaseHandler().devModeSet(PhaseType.MAIN1, copy.getSimulatedAiPlayer(), 5);
        copiedGame.getAction().checkStateEffects(true);
        assertFalse(copiedRecent.hasKeyword(Keyword.HEXPROOF));
        assertEquals(copiedRecent.getNetPower(), 3);
        assertTrue(recent.hasKeyword(Keyword.HEXPROOF));
    }

    @Test
    public void copyPreservesPermanentExileLinkOnlyForOriginalHost() {
        final Game game = initAndCreateGame();
        final Player ai = game.getPlayers().get(1);
        final Player opponent = game.getPlayers().get(0);
        final Card host = addCard("Veteran Survivor", ai);
        final Card other = addCard("Veteran Survivor", ai);
        final List<Card> exiled = List.of(addCardToZone("Stock Up", opponent, ZoneType.Exile),
                addCardToZone("Bitter Triumph", opponent, ZoneType.Exile),
                addCardToZone("Demolition Field", opponent, ZoneType.Exile));
        for (Card card : exiled) {
            final SpellAbility cause = AbilityFactory.getAbility(host, "TrigChangeZone");
            cause.setActivatingPlayer(ai);
            cause.getTargets().add(card);
            SpellAbilityEffect.handleExiledWith(card, cause);
        }
        game.getAction().checkStateEffects(true);
        assertEquals(host.getNetPower(), 5);
        assertTrue(host.hasKeyword(Keyword.HEXPROOF));
        assertEquals(other.getNetPower(), 2);
        final GameSimulator copy = GameSimulator.forRollout(game, ai, false);
        final Card copiedHost = copy.getGameCopier().find(host);
        final Card copiedOther = copy.getGameCopier().find(other);
        for (Card card : exiled) {
            final Card copiedExiled = copy.getGameCopier().find(card);
            assertSame(copiedExiled.getExiledWith(), copiedHost);
            assertSame(copiedExiled.getExiledBy(), copy.getSimulatedAiPlayer());
            assertSame(copiedExiled.getExiledSA().getHostCard(), copiedHost);
            assertTrue(copiedExiled.getExiledSA().getTargets().getTargetCards().contains(copiedExiled));
        }
        assertEquals(copiedHost.getNetPower(), 5);
        assertTrue(copiedHost.hasKeyword(Keyword.HEXPROOF));
        assertEquals(copiedOther.getNetPower(), 2);
        final Game copiedGame = copy.getSimulatedGameState();
        copiedGame.getAction().moveToGraveyard(copiedHost, null);
        copiedGame.getAction().checkStateEffects(true);
        for (Card card : exiled) {
            assertTrue(copy.getGameCopier().find(card).isInZone(ZoneType.Exile));
            assertTrue(card.isInZone(ZoneType.Exile));
        }
        assertTrue(host.isInPlay());
    }
}
