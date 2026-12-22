package forge.game.ability.effects;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

import java.util.List;
import java.util.Map;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.ai.PlayerControllerAi;
import forge.game.Game;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.player.PlaySpellAbility;
import forge.game.player.Player;
import forge.game.player.PlayerActionConfirmMode;
import forge.game.spellability.SpellAbility;
import forge.game.zone.ZoneType;

public class DiscoverEffectTest extends AITest {

    @Test
    public void discoveredCardThatIsNotCastGoesToHand() {
        // no creature to target, so the cast fails
        assertGoesToHand("Murder");
    }

    @Test
    public void discoveredCardThatCannotBeCastGoesToHand() {
        // no creature to sacrifice, so there is nothing to offer
        assertGoesToHand("Bone Splinters");
    }

    @Test
    public void splitCardTheAiFailsToCastGoesToHand() {
        // the AI picks Wear with no artifact to target, yet reports that it played it
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        addCard("Glorious Anthem", game.getPlayers().get(0));

        Card found = discover(game, p, "Wear // Tear", false);

        assertTrue(game.getCardState(found).isInZone(ZoneType.Hand));
    }

    @Test
    public void castCardStaysOnTheStack() {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);
        addCard("Runeclaw Bear", game.getPlayers().get(0));

        Card found = discover(game, p, "Murder", false);

        assertTrue(game.getCardState(found).isInZone(ZoneType.Stack));
        assertEquals(game.getStack().size(), 1);
    }

    private void assertGoesToHand(String cardName) {
        Game game = initAndCreateGame();
        Player p = game.getPlayers().get(1);

        Card found = discover(game, p, cardName, true);

        assertTrue(game.getCardState(found).isInZone(ZoneType.Hand));
    }

    private Card discover(Game game, Player p, String cardName, boolean castAsHuman) {
        // choose to cast the discovered card
        p.dangerouslySetController(new PlayerControllerAi(game, p, p.getLobbyPlayer()) {
            @Override
            public boolean confirmAction(SpellAbility sa, PlayerActionConfirmMode mode, String message, List<String> options, Card cardToShow, Map<String, Object> params) {
                return true;
            }
            @Override
            public boolean playSaFromPlayEffect(SpellAbility tgtSA) {
                return castAsHuman ? PlaySpellAbility.playSpellAbility(this, player, tgtSA)
                        : super.playSaFromPlayEffect(tgtSA);
            }
        });
        Card found = addCardToZone(cardName, p, ZoneType.Library);

        Card lode = addCardToZone("Hit the Mother Lode", p, ZoneType.Hand);
        SpellAbility sa = lode.getFirstSpellAbility();
        sa.setActivatingPlayer(p);
        AbilityUtils.resolve(sa);
        return found;
    }
}
