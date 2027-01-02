package forge.ai.ability;

import forge.ai.AITest;
import forge.ai.SpellApiToAi;
import forge.game.Game;
import forge.game.ability.ApiType;
import forge.game.card.Card;
import forge.game.player.Player;
import forge.game.spellability.SpellAbility;
import forge.game.trigger.Trigger;
import org.testng.AssertJUnit;
import org.testng.annotations.Test;

public class AttachAiTest extends AITest {

    @Test
    public void optionalTriggerAttachesToAChosenPlayer() {
        AssertJUnit.assertTrue("AI should move the Curse to an opponent and draw two cards", acceptsLyndeTrigger(20));
    }

    @Test
    public void optionalTriggerDoesNotDrawTheAiOutOfItsLibrary() {
        AssertJUnit.assertFalse("AI should not draw two cards from a library of one", acceptsLyndeTrigger(1));
    }

    private boolean acceptsLyndeTrigger(int librarySize) {
        Game game = initAndCreateGame();
        Player ai = game.getPlayers().get(1);
        fillLibrary(ai, librarySize);
        Card lynde = addCard("Lynde, Cheerful Tormentor", ai);
        addCard("Curse of Exhaustion", ai).attachToEntity(ai, null, true);

        for (Trigger t : lynde.getTriggers()) {
            SpellAbility sa = t.ensureAbility();
            if (sa.getApi() == ApiType.ChooseCard) {
                sa.setActivatingPlayer(ai);
                sa.setOptionalTrigger(true); // as TriggerHandler does for OptionalDecider$
                return SpellApiToAi.Converter.get(sa).doTrigger(ai, sa, false);
            }
        }
        throw new AssertionError("no upkeep trigger on Lynde");
    }
}
