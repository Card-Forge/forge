package forge.player;

import forge.game.GameType;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.mulligan.MulliganService;
import forge.game.zone.ZoneType;
import org.testng.annotations.Test;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class TinyLeadersRebornGameShould {
    @Test
    public void bottomsOneBeforeOfferingTheFirstKeepDecision() {
        HumanControlledGame fixture = new HumanControlledGame();
        fixture.game.getRules().addAppliedVariant(GameType.TinyLeadersReborn);
        fixture.game.setStartingPlayer(fixture.human);
        PlayerControllerHuman human = spy(fixture.controller);
        fixture.human.dangerouslySetController(human);
        doReturn(false).when(human).isOrderedZone();

        PlayerControllerHuman opponent = spy((PlayerControllerHuman) fixture.opponent.getController());
        fixture.opponent.dangerouslySetController(opponent);
        doReturn(false).when(opponent).isOrderedZone();

        for (int i = 0; i < 7; i++) {
            fixture.human.getZone(ZoneType.Hand).add(fixture.card(fixture.human, "Opening card " + i, "Types:Sorcery"));
            fixture.opponent.getZone(ZoneType.Hand).add(fixture.card(fixture.opponent, "Opponent card " + i, "Types:Sorcery"));
        }
        fixture.human.addCommander(fixture.card(fixture.human, "First Commander", "Types:Legendary Creature Elf", "PT:1/1"));
        fixture.human.addCommander(fixture.card(fixture.human, "Second Commander", "Types:Legendary Creature Elf", "PT:1/1"));

        doAnswer(call -> {
            assertEquals(fixture.human.getCardsIn(ZoneType.Hand).size(), 7);
            return new CardCollection(fixture.human.getCardsIn(ZoneType.Hand).get(0));
        }).when(human).tuckCardsViaMulligan(any(), eq(1));
        doAnswer(call -> {
            assertEquals(fixture.human.getCardsIn(ZoneType.Hand).size(), 6);
            return true;
        }).when(human).mulliganKeepHand(fixture.human, 0);

        doReturn(true).when(opponent).mulliganKeepHand(fixture.human, 0);

        new MulliganService(fixture.human).perform();

        verify(human).tuckCardsViaMulligan(any(), eq(1));
        assertEquals(fixture.human.getCardsIn(ZoneType.Library).size(), 1);
        assertEquals(fixture.opponent.getCardsIn(ZoneType.Hand).size(), 7);
    }

    @Test
    public void ignoresCommanderDamageOnlyForTinyLeadersReborn() {
        HumanControlledGame fixture = new HumanControlledGame();
        fixture.game.getRules().addAppliedVariant(GameType.Commander);
        fixture.game.getRules().addAppliedVariant(GameType.TinyLeadersReborn);
        Card commander = fixture.card(fixture.opponent, "Commander", "Types:Legendary Creature Elf", "PT:1/1");
        fixture.human.addCommanderDamage(commander, 21);
        assertFalse(fixture.human.checkLoseCondition());

        HumanControlledGame commanderGame = new HumanControlledGame();
        commanderGame.game.getRules().addAppliedVariant(GameType.Commander);
        Card otherCommander = commanderGame.card(commanderGame.opponent, "Commander", "Types:Legendary Creature Elf", "PT:1/1");
        commanderGame.human.addCommanderDamage(otherCommander, 21);
        assertTrue(commanderGame.human.checkLoseCondition());
    }
}
