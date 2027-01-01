package forge.gamemodes.net;

import forge.StaticData;
import forge.card.CardRarity;
import forge.card.CardRules;
import forge.card.CardType;
import forge.game.card.CardView;
import forge.game.event.GameEvent;
import forge.game.event.GameEventCardTapped;
import forge.game.player.PlayerView;
import forge.game.zone.ZoneType;
import forge.gamemodes.net.event.GuiGameEvent;
import forge.item.PaperCard;
import forge.trackable.TrackableCollection;
import forge.trackable.TrackableProperty;
import forge.trackable.TrackableTypes;
import forge.trackable.Tracker;
import io.netty.buffer.ByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.serialization.ClassResolvers;
import org.mockito.Mockito;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * How the card and player references the host sends resolve on a network client, in protocol args, wrapped events
 * and game views. Each case pins one way a reference could resolve to the wrong view, or to none.
 */
public class NetworkReferenceResolutionShould {

    private static final int CONSUMER = 0;
    private static final int CARD_ID = 7;
    private static final int PLAYER_ID = 1;

    private Tracker host;
    private Tracker client;
    private CompatibleObjectEncoder encoder;
    private EmbeddedChannel channel;

    @BeforeMethod
    public void connect() {
        host = new Tracker();
        client = new Tracker();
        encoder = new CompatibleObjectEncoder(null);
        encoder.setTracker(host);
        encoder.setConsumerId(CONSUMER);
        CompatibleObjectDecoder decoder = new CompatibleObjectDecoder(1024 * 1024, ClassResolvers.cacheDisabled(null));
        decoder.setTracker(client);
        channel = new EmbeddedChannel(decoder);
    }

    @AfterMethod
    public void disconnect() {
        channel.finishAndReleaseAll();
    }

    @Test
    public void resolveAHostMessagesCardAfterTheDeltasSentBeforeIt() throws Exception {
        CardView onHost = new CardView(CARD_ID, host);
        onHost.registerConsumer(CONSUMER);
        client.putObj(TrackableTypes.CardViewType, CARD_ID, new CardView(CARD_ID, client));

        GuiGameEvent received = send(new GuiGameEvent(ProtocolMethod.setCard, onHost));
        // The delta ahead of the message replaces the client's view of the card before the message is handled
        CardView replacement = new CardView(CARD_ID, client);
        client.putObj(TrackableTypes.CardViewType, CARD_ID, replacement);

        assertThat(TrackableSerializer.decodeArgs(received.getEncodedObjects(), client)).containsExactly(replacement);
    }

    @Test
    @SuppressWarnings("unchecked")
    public void resolveACardInAListAfterEarlierDeltas() throws Exception {
        CardView onHost = new CardView(CARD_ID, host);
        onHost.registerConsumer(CONSUMER);
        client.putObj(TrackableTypes.CardViewType, CARD_ID, new CardView(CARD_ID, client));

        GuiGameEvent received = send(new GuiGameEvent(ProtocolMethod.showRevealedCards, List.of(onHost)));
        CardView replacement = new CardView(CARD_ID, client);
        client.putObj(TrackableTypes.CardViewType, CARD_ID, replacement);

        assertThat((List<Object>) TrackableSerializer.decodeArgs(received.getEncodedObjects(), client)[0]).containsExactly(replacement);
    }

    @Test
    public void resolveAHostMessageWithoutACardWhenTheClientReadsIt() throws Exception {
        PlayerView onClient = new PlayerView(PLAYER_ID, client);
        client.putObj(TrackableTypes.PlayerViewType, PLAYER_ID, onClient);

        GuiGameEvent received = send(new GuiGameEvent(ProtocolMethod.showManaPool, new PlayerView(PLAYER_ID, host)));

        assertThat(received.getEncodedObjects()).isNull();
        assertThat(received.getObjects()).containsExactly(onClient);
    }

    @Test
    public void sendACardTheClientWasNeverSentInFull() throws Exception {
        // The host's tracker holds the card, but no delta has carried it to this client
        CardView onHost = card(host, "Lightning Bolt");
        host.putObj(TrackableTypes.CardViewType, CARD_ID, onHost);

        GuiGameEvent received = send(new GuiGameEvent(ProtocolMethod.setCard, onHost));

        assertThat(((CardView) received.getObjects()[0]).getName()).isEqualTo("Lightning Bolt");
    }

    @Test
    @SuppressWarnings("unchecked")
    public void sendTheViewsThatFillTheClientTrackerInFull() throws Exception {
        PlayerView onHost = new PlayerView(PLAYER_ID, host);
        onHost.set(TrackableProperty.Name, "Alice");

        GuiGameEvent received = send(new GuiGameEvent(ProtocolMethod.openView, new TrackableCollection<>(onHost)));

        assertThat((TrackableCollection<PlayerView>) received.getObjects()[0]).extracting(PlayerView::getName).containsExactly("Alice");
    }

    @Test
    public void showAnEventsCardByNameWhenTheClientDoesNotHaveIt() {
        CardView onHost = card(host, "Lightning Bolt");
        host.putObj(TrackableTypes.CardViewType, CARD_ID, onHost);

        assertThat(sendInEvent(onHost).getName()).isEqualTo("Lightning Bolt");
    }

    @Test
    public void keepAnEventsOwnCardWhenTheHostHasSinceReplacedIt() {
        CardView inEvent = card(host, "Delver of Secrets");
        // The card has transformed since the event, which gives it a new view on both sides
        host.putObj(TrackableTypes.CardViewType, CARD_ID, card(host, "Insectile Aberration"));
        client.putObj(TrackableTypes.CardViewType, CARD_ID, card(client, "Insectile Aberration"));

        assertThat(sendInEvent(inEvent).getName()).isEqualTo("Delver of Secrets");
    }

    @Test
    public void keepAnEventsOwnPictureWhenTheClientsCardHasTheSameNameButAnother() {
        CardView inEvent = card(host, "Grizzly Bears");
        inEvent.getCurrentState().set(TrackableProperty.ImageKey, "c:Grizzly Bears|M10");
        // A clone that copied the card has been flickered and copied it again from another printing
        CardView afterTheFlicker = card(client, "Grizzly Bears");
        afterTheFlicker.getCurrentState().set(TrackableProperty.ImageKey, "c:Grizzly Bears|DOM");
        client.putObj(TrackableTypes.CardViewType, CARD_ID, afterTheFlicker);

        assertThat(sendInEvent(inEvent).getCurrentState().getImageKey()).isEqualTo("c:Grizzly Bears|M10");
    }

    @Test
    public void showAnEventsMovedCardAsTheClientHasItWhenAnEarlierPacketMovedIt() {
        CardView inEvent = card(host, "Grizzly Bears");
        CardView onClient = card(client, "Grizzly Bears");
        client.putObj(TrackableTypes.CardViewType, CARD_ID, onClient);

        assertThat(sendInEvent(inEvent)).isSameAs(onClient);
    }

    @Test
    public void showAMovedCloneAsTheClientLastHadItWhenHostAndClientShowClonesDifferently() throws Exception {
        CardView inEvent = clone(host);
        CardView beforeTheMove = clone(client);
        StaticData settings = Mockito.mock(StaticData.class);
        // This module's Mockito cannot mock static methods, and a real StaticData loads the card database
        Field instance = StaticData.class.getDeclaredField("lastInstance");
        instance.setAccessible(true);
        Object previous = instance.get(null);
        instance.set(null, settings);
        try {
            // The clone setting is each machine's own: the host shows a clone with the picture of the card it copies, the client does not
            Mockito.when(settings.useSourceImageForClone()).thenReturn(true);
            List<Object> wrapped = TrackableSerializer.wrapEvents(List.of(new GameEventCardTapped(inEvent, true)), host, CONSUMER);
            Mockito.when(settings.useSourceImageForClone()).thenReturn(false);
            List<GameEvent> received = TrackableSerializer.unwrapEvents(wrapped, client, Map.of(CARD_ID, beforeTheMove));

            assertThat(((GameEventCardTapped) received.get(0)).card()).isSameAs(beforeTheMove);
        } finally {
            instance.set(null, previous);
        }
    }

    @Test
    public void resolveAnEventsCardToTheCardTheClientHolds() {
        CardView onHost = card(host, "Grizzly Bears");
        onHost.registerConsumer(CONSUMER);
        CardView onClient = card(client, "Grizzly Bears");
        client.putObj(TrackableTypes.CardViewType, CARD_ID, onClient);

        assertThat(sendInEvent(onHost, Map.of(CARD_ID, card(client, "Grizzly Bears")))).isSameAs(onClient);
    }

    @Test
    public void showAnEventsMovedCardAsTheClientLastHadIt() {
        CardView inEvent = card(host, "Grizzly Bears");
        // The client's own copy of the card has the state delta sync gave it, which the event's reference does not carry
        CardView beforeTheMove = card(client, "Grizzly Bears");
        beforeTheMove.getCurrentState().set(TrackableProperty.Type, CardType.parse("Creature - Bear", false));
        beforeTheMove.set(TrackableProperty.Zone, ZoneType.Battlefield);
        // The card has moved zones, so the packet carrying the event gave the client a new view of it
        CardView inHand = card(client, "Grizzly Bears");
        inHand.set(TrackableProperty.Zone, ZoneType.Hand);
        client.putObj(TrackableTypes.CardViewType, CARD_ID, inHand);

        assertThat(sendInEvent(inEvent, Map.of(CARD_ID, beforeTheMove))).isSameAs(beforeTheMove);
        // Taking the new zone would hide a card everyone saw on the battlefield
        assertThat(beforeTheMove.getZone()).isEqualTo(ZoneType.Battlefield);
    }

    private GuiGameEvent send(GuiGameEvent event) throws Exception {
        channel.writeInbound(encoder.encodeToBuf(event, ByteBufAllocator.DEFAULT));
        return channel.readInbound();
    }

    private CardView sendInEvent(CardView card) {
        return sendInEvent(card, Map.of());
    }

    private CardView sendInEvent(CardView card, Map<Integer, CardView> replacedCards) {
        List<Object> wrapped = TrackableSerializer.wrapEvents(List.of(new GameEventCardTapped(card, true)), host, CONSUMER);
        return ((GameEventCardTapped) TrackableSerializer.unwrapEvents(wrapped, client, replacedCards).get(0)).card();
    }

    /** A Clone that copied Grizzly Bears, so the card it was printed as is Clone. */
    private static CardView clone(Tracker tracker) {
        CardView card = card(tracker, "Grizzly Bears");
        card.set(TrackableProperty.Cloned, true);
        card.set(TrackableProperty.PaperCardBackup, new PaperCard(CardRules.fromScript(List.of("Name:Clone", "ManaCost:3 U", "Types:Creature Shapeshifter", "PT:0/0")), "", CardRarity.Rare));
        card.getCurrentState().set(TrackableProperty.ImageKey, "c:Grizzly Bears");
        return card;
    }

    private static CardView card(Tracker tracker, String name) {
        CardView card = new CardView(CARD_ID, tracker);
        card.set(TrackableProperty.Name, name);
        card.getCurrentState().set(TrackableProperty.Name, name);
        return card;
    }
}
