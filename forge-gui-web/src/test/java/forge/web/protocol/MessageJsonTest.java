package forge.web.protocol;

import com.google.gson.JsonObject;
import forge.game.GameLogEntry;
import forge.game.GameLogEntryType;
import forge.game.card.CardView;
import forge.game.player.PlayerView;
import forge.gamemodes.net.DeltaPacket;
import forge.trackable.Tracker;
import forge.web.protocol.ToBrowser.Attack;
import forge.web.protocol.ToBrowser.ErrorMessage;
import forge.web.protocol.ToBrowser.LogEntry;
import org.testng.Assert;
import org.testng.annotations.Test;

/** Tests the rules used to write and read every protocol record. The tests run with assertions on, as surefire does. */
public class MessageJsonTest {

    // Fails if a record with a null in a field not marked nullable is written without an error
    @Test
    public void aNullInAFieldNotMarkedNullableIsCaught() {
        Assert.expectThrows(AssertionError.class, () -> MessageJson.encode(new ErrorMessage(null)));
    }

    // Fails if an engine record, which cannot mark a field nullable, cannot be written without the card it names
    @Test
    public void anEngineRecordMayLeaveOutItsCard() {
        final JsonObject entry = MessageJson.encode(new LogEntry(new GameLogEntry(GameLogEntryType.TURN, "Turn 1", null), null)).getAsJsonObject("entry");
        Assert.assertEquals(entry.get("message").getAsString(), "Turn 1");
        Assert.assertFalse(entry.has("sourceCard"));
    }

    // Fails if a card or player in a record is not written as a ref to its key in the browser's table
    @Test
    public void aViewIsWrittenAsARef() {
        final Tracker tracker = new Tracker();
        final JsonObject attack = MessageJson.encode(new Attack(new CardView(51, tracker, "Grizzly Bears"), new PlayerView(7, tracker)));
        Assert.assertEquals(attack.getAsJsonObject("attacker").get("ref").getAsInt(), DeltaPacket.makeDeltaKey(DeltaPacket.TYPE_CARD_VIEW, 51));
        Assert.assertEquals(attack.getAsJsonObject("defender").get("ref").getAsInt(), DeltaPacket.makeDeltaKey(DeltaPacket.TYPE_PLAYER_VIEW, 7));
    }
}
