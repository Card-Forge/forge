package forge.gamemodes.net.server;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.game.player.RegisteredPlayer;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.limited.LimitedPoolType;
import forge.gamemodes.limited.SealedCardPoolGenerator;
import forge.gamemodes.limited.SealedDeckBuilder;
import forge.gamemodes.match.GameLobby;
import forge.gamemodes.match.HostedMatch;
import forge.gamemodes.match.LobbySlot;
import forge.gamemodes.match.LobbySlotType;
import forge.gamemodes.match.PreparedMatch;
import forge.gamemodes.net.draft.BoosterDraftHost;
import forge.gamemodes.net.EventFormat;
import forge.gamemodes.net.EventParticipant;
import forge.gamemodes.net.EventPhase;
import forge.gamemodes.net.NetworkEvent;
import forge.gamemodes.net.event.DraftPickEvent;
import forge.gamemodes.net.event.ReceiveEventPoolEvent;
import forge.gui.interfaces.IGuiGame;
import forge.util.IHasForgeLog;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class ServerGameLobby extends GameLobby implements IHasForgeLog {
    /** Returned by {@link #startDraftEvent} with the info the UI needs for overlay/log setup. */
    public record DraftStartResult(String[] names, boolean[] aiFlags, int hostSeatIndex, int totalPacks) {}

    private BoosterDraftHost draftHost;
    private NetworkEvent currentEvent;

    public NetworkEvent getCurrentEvent() { return currentEvent; }
    public void setCurrentEvent(NetworkEvent event) { this.currentEvent = event; }

    @Override
    protected void updateView(boolean fullUpdate) {
        if (currentEvent != null) {
            getData().setEventView(currentEvent.toView());
        } else {
            getData().setEventView(null);
        }
        super.updateView(fullUpdate);
    }

    /**
     * A configured event caps the lobby at its pod size, so the seats can never
     * outnumber the pod. The cap lifts once the draft is over or the sealed pools
     * are out, and the lobby is only being used to set up the match.
     */
    @Override
    public int getSlotLimit() {
        NetworkEvent event = currentEvent;
        if (event == null || event.getPodSize() <= 0) {
            return super.getSlotLimit();
        }
        boolean podInUse = event.getDraft() != null
                ? draftHost == null || !draftHost.isFinished()
                : event.getPhase() == EventPhase.LOBBY_GATHER;
        return podInUse ? Math.min(super.getSlotLimit(), event.getPodSize()) : super.getSlotLimit();
    }

    /** Set the game type a Limited match starts with, or null for Constructed, and broadcast to clients. */
    public void setLimitedType(GameType type) {
        getData().setLimitedType(type);
        updateView(true);
    }

    public ServerGameLobby() {
        final int[] avatarIndices = localAvatarIndices();
        final int[] sleeveIndices = localSleeveIndices();

        addSlot(new LobbySlot(LobbySlotType.LOCAL, localName(), avatarIndices[0], sleeveIndices[0], 0, true, false, Collections.emptySet()));
        // Seeded while open so the seat has art the moment it is taken; a connecting client replaces both
        addSlot(new LobbySlot(LobbySlotType.OPEN, null, avatarIndices[1], sleeveIndices[1], 1, false, false, Collections.emptySet()));
    }

    /**
     * Connect a player to the first available open slot.
     * This method is synchronized to prevent race conditions when multiple
     * clients connect simultaneously (which could assign the same slot to
     * multiple clients).
     *
     * @param name the player's name
     * @param avatarIndex the avatar index
     * @param sleeveIndex the sleeve index
     * @return the assigned slot index, or -1 if no slots available
     */
    public synchronized int connectPlayer(final String name, final int avatarIndex, final int sleeveIndex) {
        final int nSlots = getNumberOfSlots();
        for (int index = 0; index < nSlots; index++) {
            final LobbySlot slot = getSlot(index);
            if (slot.getType() == LobbySlotType.OPEN) {
                connectPlayer(name, avatarIndex, sleeveIndex, slot);
                return index;
            }
        }
        return -1;
    }
    private void connectPlayer(final String name, final int avatarIndex, final int sleeveIndex, final LobbySlot slot) {
        slot.setType(LobbySlotType.REMOTE);
        slot.setName(name);
        slot.setAvatarIndex(avatarIndex);
        slot.setSleeveIndex(sleeveIndex);
        updateView(false);
    }
    public void disconnectPlayer(final int index) {
        final LobbySlot slot = getSlot(index);
        if (slot == null) {
            return;
        }
        slot.setType(LobbySlotType.OPEN);
        slot.setName(StringUtils.EMPTY);
        slot.setIsReady(false);
        updateView(false);
    }

    @Override
    public void removeSlot(final int index) {
        if (getSlot(index) != null) {
            // Before the lobby is sent out again, which tells each client the slot it holds
            FServerManager.getInstance().slotRemoved(index);
        }
        super.removeSlot(index);
    }

    @Override
    public boolean hasControl() {
        return true;
    }

    @Override
    public boolean mayEdit(final int index) {
        final LobbySlotType type = getSlot(index).getType();
        return type != LobbySlotType.REMOTE && type != LobbySlotType.OPEN;
    }

    @Override
    public boolean mayControl(final int index) {
        return getSlot(index).getType() != LobbySlotType.REMOTE;
    }

    @Override
    public boolean mayRemove(final int index) {
        return index >= 2;
    }

    @Override
    protected IGuiGame getGui(final int index) {
        return FServerManager.getInstance().getGui(index);
    }

    @Override
    public HostedMatch startPrepared(final PreparedMatch match, final Map<RegisteredPlayer, Integer> seats, final Consumer<HostedMatch> beforeStart) {
        for (final int seat : seats.values()) {
            // A dropped player's seat stays taken while it waits for a reconnect
            if (getSlot(seat).getType() == LobbySlotType.REMOTE && FServerManager.getInstance().findClientByIndex(seat) == null) {
                throw new IllegalStateException("Seat " + seat + " has no connected player");
            }
        }
        return super.startPrepared(match, seats, beforeStart);
    }

    @Override
    protected void onGameStarted() {
    }

    @Override
    protected void onMatchOver(final HostedMatch match) {
        for (final LobbySlot seat : match.getSeats()) {
            seat.setIsReady(false);
        }
        super.onMatchOver(match);
        FServerManager.getInstance().clearPlayerGuis(index -> match.getSeats().contains(getSlot(index)));
        FServerManager.getInstance().updateLobbyState();
    }

    /**
     * Create the in-memory event. Does not broadcast — clients see the event
     * only after {@link #configureEvent} completes successfully. If the user
     * cancels a sub-dialog during configure, the event is discarded without
     * ever being visible to remote clients.
     */
    public synchronized void createEvent(EventFormat format) {
        netLog.info("Event created — format={}", format);
        NetworkEvent event = new NetworkEvent(format);
        setCurrentEvent(event);
    }

    /**
     * Configure the current event with the user's chosen pool type, pick timer, and
     * pre-built draft or sealed product. The caller is responsible for popping any
     * product sub-dialogs (block/set/cube/theme) before calling this — mirrors how
     * the offline flow builds a {@link BoosterDraft} right after pool selection.
     * On success, broadcasts the fully-configured event to clients.
     *
     * @param draft pre-built draft for {@link EventFormat#BOOSTER_DRAFT} events; ignored for sealed
     * @return false if no current event exists or sealed pool generation failed, true otherwise
     */
    public synchronized boolean configureEvent(LimitedPoolType poolType, BoosterDraft draft,
            int pickTimerSeconds, int disconnectGraceSeconds) {
        NetworkEvent event = getCurrentEvent();
        if (event == null) return false;
        final SealedCardPoolGenerator sealed = event.getFormat() == EventFormat.SEALED ? new SealedCardPoolGenerator(poolType) : null;
        return configure(event, poolType, draft, sealed, pickTimerSeconds, disconnectGraceSeconds);
    }

    /** Configures a sealed event with a pool generator the caller already built, so no dialog opens. */
    public synchronized boolean configureEvent(LimitedPoolType poolType, SealedCardPoolGenerator sealed,
            int pickTimerSeconds, int disconnectGraceSeconds) {
        NetworkEvent event = getCurrentEvent();
        if (event == null) return false;
        return configure(event, poolType, null, sealed, pickTimerSeconds, disconnectGraceSeconds);
    }

    private boolean configure(NetworkEvent event, LimitedPoolType poolType, BoosterDraft draft, SealedCardPoolGenerator sealed,
            int pickTimerSeconds, int disconnectGraceSeconds) {
        event.setPoolType(poolType);
        event.setProductDescription(poolType.toString());
        event.setPickTimerSeconds(pickTimerSeconds);
        event.setDisconnectGraceSeconds(disconnectGraceSeconds);

        if (event.getFormat() == EventFormat.SEALED) {
            if (sealed == null || sealed.isEmpty()) return false;
            event.setSealedGenerator(sealed);
            if (sealed.getProductName() != null) {
                event.setProductDescription(poolType + ": " + sealed.getProductName());
            }
        } else {
            event.setDraft(draft);
            if (draft != null && draft.getProductName() != null) {
                event.setProductDescription(poolType + ": " + draft.getProductName());
            }
        }

        updateView(true);
        return true;
    }

    /**
     * Clear the current event and notify clients. Used when the host dismisses an
     * in-progress new event via the panel's close control, or when switching lobby modes.
     */
    public synchronized void clearCurrentEvent() {
        if (getCurrentEvent() == null) return;
        netLog.info("Event cleared by host");
        if (draftHost != null) {
            draftHost.shutdown();
            draftHost = null;
        }
        setCurrentEvent(null);
        getData().setActiveEventId(null);
        updateView(true);
    }

    /**
     * Populate event participants from current lobby slots.
     * Each non-OPEN slot becomes a participant: LOCAL and REMOTE are HUMAN, AI is AI.
     */
    public synchronized void populateParticipants() {
        NetworkEvent event = getCurrentEvent();
        if (event.getPhase() != EventPhase.LOBBY_GATHER) {
            throw new IllegalStateException("populateParticipants only valid in LOBBY_GATHER, not " + event.getPhase());
        }
        event.getParticipants().clear();
        int seatIndex = 0;
        for (int i = 0; i < getNumberOfSlots(); i++) {
            LobbySlot slot = getSlot(i);
            if (slot.getType() == LobbySlotType.OPEN) {
                continue;
            }
            EventParticipant.Type pType = (slot.getType() == LobbySlotType.AI)
                    ? EventParticipant.Type.AI : EventParticipant.Type.HUMAN;
            event.addParticipant(new EventParticipant(slot.getName(), pType, seatIndex, i));
            seatIndex++;
        }
    }

    /** Fill remaining seats up to targetSize with AI participants. */
    public synchronized void fillRemainingWithAI(int targetSize) {
        NetworkEvent event = getCurrentEvent();
        int currentSize = event.getParticipants().size();
        for (int i = currentSize; i < targetSize; i++) {
            String aiName = "Seat " + (i + 1);
            event.addParticipant(new EventParticipant(aiName, EventParticipant.Type.AI, i, -1));
        }
    }

    /**
     * Shuffle draft seat positions randomly. Lobby slots and names stay the same —
     * only the seat index (which determines pack-passing neighbors) is randomized.
     */
    public synchronized void shuffleSeatPositions() {
        NetworkEvent event = getCurrentEvent();
        List<EventParticipant> participants = event.getParticipants();
        List<Integer> seats = new ArrayList<>();
        for (EventParticipant p : participants) {
            seats.add(p.getSeatIndex());
        }
        Collections.shuffle(seats);
        List<EventParticipant> reshuffled = new ArrayList<>(participants.size());
        for (int i = 0; i < participants.size(); i++) {
            EventParticipant p = participants.get(i);
            reshuffled.add(new EventParticipant(p.getName(), p.getType(), seats.get(i), p.getLobbySlotIndex()));
        }
        participants.clear();
        participants.addAll(reshuffled);
    }

    /**
     * Orchestrate the full draft startup: populate participants, create the BoosterDraft,
     * configure the pod, and start. Returns UI-facing result for overlay/log setup,
     * or null if draft creation fails or is cancelled.
     */
    public synchronized DraftStartResult startDraftEvent() {
        NetworkEvent event = getCurrentEvent();
        if (event == null) return null;

        BoosterDraft draft = event.getDraft();
        if (draft == null) return null;

        populateParticipants();
        fillRemainingWithAI(draft.getPodSize());
        shuffleSeatPositions();

        List<EventParticipant> participants = event.getParticipants();
        int podSize = participants.size();

        if (podSize != draft.getPodSize()) {
            draft.setPodSize(podSize);
        }
        Set<Integer> humanSeats = new HashSet<>();
        for (EventParticipant p : participants) {
            if (p.isHuman()) {
                humanSeats.add(p.getSeatIndex());
            }
        }
        draft.setHumanSeats(humanSeats);
        draft.initializeBoosters();

        int totalPacks = draft.getNumRounds();
        event.setNumRounds(totalPacks);

        // Build pod info for the UI
        int hostSeatIndex = 0;
        String[] names = new String[podSize];
        boolean[] aiFlags = new boolean[podSize];
        for (EventParticipant p : participants) {
            int seat = p.getSeatIndex();
            if (seat >= 0 && seat < podSize) {
                names[seat] = p.getName();
                aiFlags[seat] = p.isAI();
                if (p.getLobbySlotIndex() == 0) {
                    hostSeatIndex = seat;
                }
            }
        }

        netLog.info("Starting draft — pod={}, humans={}, packs={}, product={}, timer={}s",
                podSize, humanSeats.size(), totalPacks,
                event.getProductDescription(), event.getPickTimerSeconds());

        draftHost = new BoosterDraftHost(draft, event);
        // Broadcast the fully-populated event (with participants and numRounds) so
        // clients can initialize their overlay with pod names before the first pack.
        event.setPhase(EventPhase.DRAFTING);
        updateView(true);
        draftHost.start();

        return new DraftStartResult(names, aiFlags, hostSeatIndex, totalPacks);
    }

    /**
     * Orchestrate sealed pool generation: populate participants and distribute pools.
     */
    public synchronized void startSealedEvent() {
        NetworkEvent event = getCurrentEvent();
        if (event == null) return;
        netLog.info("Starting sealed — product={}", event.getProductDescription());
        populateParticipants();
        fillRemainingWithAI(event.getPodSize());
        event.setPhase(EventPhase.POOL_DISTRIBUTION);
        // Broadcast the now-populated event so clients see the phase change.
        updateView(true);
        generateAndDistributeSealedPools();
    }

    /**
     * Generate sealed pools, send one to each human participant and save a deck
     * built from one for each AI participant. Each pool is 6 boosters opened into
     * a CardPool, wrapped in a Deck.
     */
    public synchronized void generateAndDistributeSealedPools() {
        NetworkEvent event = getCurrentEvent();
        if (event == null) {
            netLog.warn("Cannot generate sealed pools: no event configured");
            return;
        }
        if (event.getFormat() != EventFormat.SEALED) {
            netLog.warn("Event is not sealed format");
            return;
        }

        SealedCardPoolGenerator gen = event.getSealedGenerator();
        if (gen == null || gen.isEmpty()) {
            netLog.warn("No sealed generator configured");
            return;
        }

        String eventId = event.getEventId();
        FServerManager server = FServerManager.getInstance();
        List<EventParticipant> participants = event.getParticipants();

        // Humans draw their pools first, so a product that runs out of cards only costs AI decks
        Map<EventParticipant, Deck> humanPools = new LinkedHashMap<>();
        for (EventParticipant participant : participants) {
            if (participant.isAI()) {
                continue;
            }

            CardPool pool = gen.getCardPool(false);
            if (pool == null) {
                netLog.warn("Failed to generate pool for {}", participant.getName());
                continue;
            }

            Deck deck = new Deck(NetworkEvent.poolNameFor(event));
            deck.getOrCreate(DeckSection.Sideboard).addAll(pool);
            NetworkEvent.setEventTags(deck, event);
            humanPools.put(participant, deck);
        }

        Map<Integer, Supplier<Deck>> botDecks = new LinkedHashMap<>();
        for (EventParticipant participant : participants) {
            if (!participant.isAI()) {
                continue;
            }
            CardPool pool;
            try {
                pool = gen.getCardPool(false);
            } catch (IllegalStateException e) {
                netLog.warn(e, "Product ran out of cards; no more AI pools");
                break;
            }
            if (pool == null) {
                continue;
            }
            botDecks.put(participant.getSeatIndex(),
                    () -> new SealedDeckBuilder(pool.toFlatList()).buildDeck(gen.getLandSetCode()));
        }
        NetworkEvent.saveBotDecks(event, participants, botDecks);

        for (Map.Entry<EventParticipant, Deck> entry : humanPools.entrySet()) {
            EventParticipant participant = entry.getKey();
            server.sendToSlot(participant.getLobbySlotIndex(), new ReceiveEventPoolEvent(eventId, entry.getValue()));
            netLog.info("Sent sealed pool to {} ({} cards)", participant.getName(),
                    entry.getValue().get(DeckSection.Sideboard).countAll());
        }
    }

    /**
     * Route an incoming draft pick from a client to the draft host. When the
     * pick came over the wire, {@code expectedLobbySlot} identifies the
     * submitting client's lobby slot so we can verify it owns the seat —
     * otherwise any client could submit picks for anyone. Host-local picks
     * (where the host is the picker) pass -1 to skip the slot check.
     */
    public synchronized void handleDraftPick(DraftPickEvent pickEvent, int expectedLobbySlot) {
        if (draftHost == null) {
            netLog.warn("Draft pick received but no draft in progress");
            return;
        }
        int seat = pickEvent.getSeatIndex();
        if (expectedLobbySlot >= 0) {
            int ownerSlot = findLobbySlotForSeat(seat);
            if (ownerSlot != expectedLobbySlot) {
                netLog.warn("Rejecting pick from lobby slot {} for seat {} (owner slot {})",
                        expectedLobbySlot, seat, ownerSlot);
                return;
            }
        }
        draftHost.handlePick(seat, pickEvent.getCard());
    }

    /** Lobby slot of the participant occupying the given seat, or -1 if none. */
    public synchronized int findLobbySlotForSeat(int seatIndex) {
        NetworkEvent event = getCurrentEvent();
        if (event == null) return -1;
        for (EventParticipant p : event.getParticipants()) {
            if (p.getSeatIndex() == seatIndex) return p.getLobbySlotIndex();
        }
        return -1;
    }

    /** Seat index of the participant occupying the given lobby slot, or -1 if none. */
    public synchronized int findSeatForLobbySlot(int slotIndex) {
        NetworkEvent event = getCurrentEvent();
        if (event == null) return -1;
        for (EventParticipant p : event.getParticipants()) {
            if (p.getLobbySlotIndex() == slotIndex) return p.getSeatIndex();
        }
        return -1;
    }

    /** Persist event selection on the lobby data and broadcast via LobbyUpdateEvent. */
    public void selectEventForMatch(String eventId, boolean deckConformance) {
        getData().setActiveEventId(eventId);
        getData().setActiveConformance(deckConformance);
        netLog.info("Selected event for match — eventId={}, conformance={}", eventId, deckConformance);
        updateView(true);
    }

    public BoosterDraftHost getDraftHost() {
        return draftHost;
    }
}
