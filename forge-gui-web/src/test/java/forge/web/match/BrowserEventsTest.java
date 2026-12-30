package forge.web.match;

import com.google.common.collect.ArrayListMultimap;
import com.google.common.collect.Multimap;
import forge.game.GameEntityView;
import forge.game.card.CardView;
import forge.game.event.GameEventBlockersDeclared;
import forge.game.player.PlayerView;
import forge.trackable.Tracker;
import forge.web.protocol.ToBrowser.Block;
import forge.web.protocol.ToBrowser.BlockersDeclared;
import org.testng.Assert;
import org.testng.annotations.Test;

import java.util.List;
import java.util.Map;

public class BrowserEventsTest {
    // Fails if an unblocked attacker, which the engine lists as blocked by itself, is sent as a block
    @Test
    public void blocksLeaveOutAnUnblockedAttacker() {
        final Tracker tracker = new Tracker();
        final PlayerView defender = new PlayerView(7, tracker);
        final CardView blocked = new CardView(51, tracker, "Grizzly Bears");
        final CardView unblocked = new CardView(52, tracker, "Hill Giant");
        final CardView blocker = new CardView(53, tracker, "Wall of Wood");
        final Multimap<CardView, CardView> blockers = ArrayListMultimap.create();
        blockers.put(blocked, blocker);
        blockers.put(unblocked, unblocked);

        final Object declared = BrowserEvents.forwarded(new GameEventBlockersDeclared(defender, Map.<GameEntityView, Multimap<CardView, CardView>>of(defender, blockers)));

        Assert.assertEquals(((BlockersDeclared) declared).blocks(), List.of(new Block(blocker, blocked)));
    }
}
