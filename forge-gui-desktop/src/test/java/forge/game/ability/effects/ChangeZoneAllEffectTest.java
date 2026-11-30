package forge.game.ability.effects;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.GameEntity;
import forge.game.ability.AbilityFactory;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CardCollection;
import forge.game.card.CardCollectionView;
import forge.game.player.Player;
import forge.game.replacement.ReplacementEffect;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class ChangeZoneAllEffectTest extends AITest {

    /** CR 800.4a: cards of a player who leaves while the effect is resolving must not be moved. */
    @Test
    public void cardsOfPlayerWhoLeftMidResolutionAreNotMoved() {
        Game game = initAndCreateThreePlayerGame();
        Player opponent = game.getPlayers().get(0);
        Player ai = game.getPlayers().get(1);
        Card host = addCard("Swamp", ai);
        addCard("Memnite", ai);
        Card clone = addCardToZone("Clone", ai, ZoneType.Graveyard);
        Card bears = addCardToZone("Grizzly Bears", opponent, ZoneType.Graveyard);

        // Clone moves first; opponent concedes while its replacement prompt is open
        for (Player p : game.getPlayers()) {
            p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
                @Override
                public CardCollectionView orderMoveToZoneList(CardCollectionView cards, ZoneType destinationZone, SpellAbility source) {
                    CardCollection ordered = new CardCollection(cards);
                    ordered.remove(clone);
                    ordered.add(0, clone);
                    return ordered;
                }

                @Override
                public boolean confirmReplacementEffect(ReplacementEffect replacementEffect, SpellAbility effectSA, GameEntity affected, String question) {
                    opponent.concede();
                    game.getAction().checkGameOverCondition();
                    return false;
                }
            });
        }

        SpellAbility sa = AbilityFactory.getAbility("DB$ ChangeZoneAll | ChangeType$ Creature | Origin$ Graveyard | Destination$ Battlefield | GainControl$ True", host);
        sa.setActivatingPlayer(ai);
        AbilityUtils.resolve(sa);

        AssertJUnit.assertTrue(opponent.hasLost());
        AssertJUnit.assertTrue(game.getCardState(clone).isInPlay());
        AssertJUnit.assertFalse(ai.getCardsIn(ZoneType.Battlefield).contains(bears));
        AssertJUnit.assertTrue(game.getCardState(bears).isInZone(ZoneType.None));
    }

    /** CR 800.4a: no zone change brings back a card of a player who left; their stolen cards are still exiled. */
    @Test
    public void cardsOfPlayerWhoLeftCannotBeMovedBack() {
        Game game = initAndCreateThreePlayerGame();
        Player opponent = game.getPlayers().get(0);
        Player ai = game.getPlayers().get(1);
        Card bears = addCardToZone("Grizzly Bears", opponent, ZoneType.Graveyard);
        Card stolen = addCard("Memnite", ai);
        stolen.setController(opponent, game.getNextTimestamp());

        opponent.concede();
        game.getAction().checkGameOverCondition();

        AssertJUnit.assertTrue(game.getCardState(stolen).isInZone(ZoneType.Exile));
        AssertJUnit.assertTrue(bears.isInZone(ZoneType.None));
        game.getAction().moveToPlay(bears, ai, null, null);
        AssertJUnit.assertTrue(bears.isInZone(ZoneType.None));
        AssertJUnit.assertFalse(ai.getCardsIn(ZoneType.Battlefield).contains(bears));
    }
}
