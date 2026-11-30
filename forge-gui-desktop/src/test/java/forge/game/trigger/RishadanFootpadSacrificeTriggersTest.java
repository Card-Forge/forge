package forge.game.trigger;

import com.google.common.collect.Lists;
import forge.ai.AITest;
import forge.ai.LobbyPlayerAi;
import forge.deck.Deck;
import forge.game.Game;
import forge.game.GameRules;
import forge.game.GameStage;
import forge.game.GameType;
import forge.game.Match;
import forge.game.ability.AbilityUtils;
import forge.game.card.Card;
import forge.game.card.CounterEnumType;
import forge.game.phase.PhaseType;
import forge.game.player.Player;
import forge.game.player.RegisteredPlayer;
import forge.game.spellability.SpellAbility;
import forge.game.spellability.SpellAbilityStackInstance;
import org.testng.AssertJUnit;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import java.util.List;

/**
 * Rishadan Footpad makes each opponent sacrifice inside a RepeatEach: the sacrificed card's own
 * dies / "whenever you sacrifice" triggers must survive the later iterations.
 */
public class RishadanFootpadSacrificeTriggersTest extends AITest {

    private Game createFourPlayerGame() {
        initAndCreateGame(); // ensures the model is initialized
        List<RegisteredPlayer> players = Lists.newArrayList();
        for (int i = 0; i < 4; i++) {
            players.add(new RegisteredPlayer(new Deck()).setPlayer(new LobbyPlayerAi("p" + i, null)));
        }
        GameRules rules = new GameRules(GameType.Constructed);
        Game game = new Game(players, rules, new Match(rules, players, "Test"));
        game.setAge(GameStage.Play);
        game.getPhaseHandler().devModeSet(PhaseType.MAIN1, game.getPlayers().get(0));
        game.getPhaseHandler().onStackResolved();
        return game;
    }

    @DataProvider
    public Object[][] victimPositions() {
        return new Object[][] { {1}, {2}, {3} };
    }

    /** Resolves Footpad's ETB trigger with nobody able to pay {2}; the victim controls only {@code victimCard}. */
    private Card footpadSacrifices(Game game, int victimIndex, String victimCard, boolean withCounter) {
        Player caster = game.getPlayers().get(0);
        Card victim = null;
        for (int i = 1; i < 4; i++) {
            Player opp = game.getPlayers().get(i);
            if (i == victimIndex) {
                victim = addCard(victimCard, opp);
                if (withCounter) {
                    victim.addCounterInternal(CounterEnumType.P1P1, 1, opp, false, null, null);
                }
            } else {
                addCard("Grizzly Bears", opp);
            }
        }
        Card footpad = addCard("Rishadan Footpad", caster);
        game.getAction().checkStateEffects(true);

        SpellAbility sa = footpad.getTriggers().getFirst().ensureAbility();
        sa.setActivatingPlayer(caster);
        AbilityUtils.resolve(sa);

        AssertJUnit.assertFalse(game.getCardState(victim).isInPlay());
        game.getAction().checkStateEffects(true);
        game.getStack().addAllTriggeredAbilitiesToStack();
        return victim;
    }

    private int countStackFrom(Game game, String hostName) {
        int n = 0;
        for (SpellAbilityStackInstance si : game.getStack()) {
            if (si.getSourceCard().getName().equals(hostName)) {
                n++;
            }
        }
        return n;
    }

    @Test(dataProvider = "victimPositions")
    public void juriTriggersWhenSacrificedToFootpad(int victimIndex) {
        Game game = createFourPlayerGame();
        footpadSacrifices(game, victimIndex, "Juri, Master of the Revue", false);

        // dies trigger and "whenever you sacrifice a permanent" (looks back at itself)
        AssertJUnit.assertEquals(2, countStackFrom(game, "Juri, Master of the Revue"));
    }

    @Test(dataProvider = "victimPositions")
    public void marchesaReturnsItselfWhenSacrificedToFootpad(int victimIndex) {
        Game game = createFourPlayerGame();
        footpadSacrifices(game, victimIndex, "Marchesa, the Black Rose", true);

        AssertJUnit.assertEquals(1, countStackFrom(game, "Marchesa, the Black Rose"));
    }
}
