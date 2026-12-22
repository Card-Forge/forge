package forge.game.card;

import com.google.common.collect.Iterables;
import com.google.common.collect.Maps;
import com.google.common.collect.Sets;
import forge.game.card.sticker.StickerSheet;
import forge.ImageKeys;
import forge.StaticData;
import forge.card.*;
import forge.card.mana.ManaCost;
import forge.game.*;
import forge.game.ability.ApiType;
import forge.game.combat.Combat;
import forge.game.keyword.Keyword;
import forge.game.keyword.KeywordCollectionView;
import forge.game.player.Player;
import forge.game.player.PlayerView;
import forge.game.spellability.AbilityManaPart;
import forge.game.spellability.SpellAbility;
import forge.game.staticability.StaticAbility;
import forge.game.zone.ZoneType;
import forge.item.IPaperCard;
import forge.trackable.TrackableCollection;
import forge.trackable.TrackableObject;
import forge.trackable.TrackableProperty;
import forge.trackable.Tracker;
import forge.util.*;
import forge.util.collect.FCollection;
import forge.util.collect.FCollectionView;

import org.apache.commons.lang3.StringUtils;

import java.util.*;
import java.util.stream.Collectors;

public class CardView extends GameEntityView {
    private static final long serialVersionUID = -3624090829028979255L;

    public static CardView get(Card c) {
        return c == null ? null : c.getView();
    }
    public static CardStateView getState(Card c, CardStateName state) {
        if (c == null) { return null; }
        CardState s = c.getState(state);
        return s == null ? null : s.getView();
    }

    public static Map<CardStateView, CardState> getStateMap(Iterable<CardState> states) {
        Map<CardStateView, CardState> stateViewCache = Maps.newLinkedHashMap();
        for (CardState state : states) {
            stateViewCache.put(state.getView(), state);
        }
        return stateViewCache;
    }

    @Override
    public final boolean equals(final Object o) {
        if (o == null) { return false; }
        return o.hashCode() == hashCode() && o instanceof CardView;
    }

    public CardView getBackup() {
        if (get(TrackableProperty.PaperCardBackup) == null)
            return null;
        return getCardForUi(get(TrackableProperty.PaperCardBackup));
    }

    public static CardView getCardForUi(IPaperCard pc) {
        return Card.getCardForUi(pc).getView();
    }

    public Object getObject() {
        return get(TrackableProperty.Object);
    }
    public void clearObject() {
        set(TrackableProperty.Object, null);
    }

    public static TrackableCollection<CardView> getCollection(Iterable<Card> cards) {
        TrackableCollection<CardView> collection = new TrackableCollection<>();
        if (cards != null) {
            for (Card c : cards) {
                if (c != null && c.getRenderForUI()) { //only add cards that match their card for UI
                    collection.add(c.getView());
                }
            }
        }
        return collection;
    }

    public static boolean mayViewAny(Iterable<CardView> cards, Iterable<PlayerView> viewers) {
        if (cards == null) { return false; }

        for (CardView cv : cards) {
            if (cv.canBeShownToAny(viewers)) {
                return true;
            }
        }
        return false;
    }

    public CardView(final int id0, final Tracker tracker) {
        super(id0, tracker);
        set(TrackableProperty.CurrentState, createAlternateState(CardStateName.Original));
    }
    public CardView(final int id0, final Tracker tracker, final String name0, final String description, final Object object) {
        super(id0, tracker);
        set(TrackableProperty.CurrentState, createAlternateState(CardStateName.Original));
        getCurrentState().setName(name0);
        getCurrentState().setOracleText(description);
        set(TrackableProperty.Name, name0);
        set(TrackableProperty.Object, object);
    }
    public CardView(final int id0, final Tracker tracker, final String name0) {
        this(id0, tracker);
        getCurrentState().setName(name0);
        set(TrackableProperty.Name, name0);
        set(TrackableProperty.ChangedColorWords, new HashMap<String, String>());
        set(TrackableProperty.ChangedTypes, new HashMap<String, String>());
        set(TrackableProperty.Sickness, true);
    }
    public CardView(final int id0, final Tracker tracker, final String name0, final String imageKey) {
        this(id0, tracker, name0);
        set(TrackableProperty.ImageKey, imageKey);
    }

    @Override
    protected void updateName(GameEntity e) {
        //Name reflects the current display name, as modified by any flavor names.
        //OracleName can be used to find the true name of a card.
        if (e instanceof Card c) {
            set(TrackableProperty.Name, c.getDisplayName());
            set(TrackableProperty.OracleName, c.getName());
        }
        else {
            super.updateName(e);
            set(TrackableProperty.OracleName, e.getName());
        }
    }

    public String getOracleName() {
        return get(TrackableProperty.OracleName);
    }

    public PlayerView getOwner() {
        return get(TrackableProperty.Owner);
    }
    void updateOwner(Card c) {
        set(TrackableProperty.Owner, PlayerView.get(c.getOwner()));
    }

    public PlayerView getController() {
        return get(TrackableProperty.Controller);
    }
    void updateController(Card c) {
        set(TrackableProperty.Controller, PlayerView.get(c.getController()));
    }

    public ZoneType getZone() {
        return get(TrackableProperty.Zone);
    }
    void updateZone(Card c) {
        set(TrackableProperty.Zone, c.getZone() == null ? null : c.getZone().getZoneType());
    }
    public boolean isInZone(final Iterable<ZoneType> zones) {
        return Iterables.contains(zones, getZone());
    }

    public boolean isCloned() {
        return get(TrackableProperty.Cloned);
    }

    public boolean isFaceDown() {
        return get(TrackableProperty.Facedown);//  getCurrentState().getState() == CardStateName.FaceDown;
    }

    public boolean isForeTold() {
        return get(TrackableProperty.Foretold);
    }

    public boolean isFlipCard() {
        return get(TrackableProperty.FlipCard);
    }

    public boolean isFlipped() {
        return get(TrackableProperty.Flipped);
    }
    public boolean isSplitCard() {
        return get(TrackableProperty.SplitCard);
    }

    public boolean isDoubleFacedCard() {
        return get(TrackableProperty.DoubleFaced);
    }

    public boolean hasSecondaryState() {
        return get(TrackableProperty.Secondary);
    }

    public boolean hasPreparedSpell() {
        return hasAlternateState() && getAlternateState().getState() == CardStateName.PreparedSpell;
    }

    public boolean isModalCard() {
        return get(TrackableProperty.Modal);
    }

    public boolean isRoom() {
        return get(TrackableProperty.Room);
    }

    public String getFacedownImageKey() {
        return get(TrackableProperty.FacedownImageKey);
    }

    /*
    public boolean isTransformed() {
        return getCurrentState().getState() == CardStateName.Transformed;
    }
    //*/

    public boolean isAttacking() {
        return get(TrackableProperty.Attacking);
    }
    void updateAttacking(Card c) {
        Combat combat = c.getGame().getCombat();
        set(TrackableProperty.Attacking, combat != null && combat.isAttacking(c));
    }

    public boolean isExertedThisTurn() {
        return get(TrackableProperty.ExertedThisTurn);
    }
    void updateExertedThisTurn(Card c, boolean exerted) {
        set(TrackableProperty.ExertedThisTurn, exerted);
    }

    public boolean isDetained() {
        return get(TrackableProperty.Detained);
    }
    void updateDetained(Card c) {
        set(TrackableProperty.Detained, c.isDetained());
    }

    public boolean isBlocking() {
        return get(TrackableProperty.Blocking);
    }
    void updateBlocking(Card c) {
        Combat combat = c.getGame().getCombat();
        set(TrackableProperty.Blocking, combat != null && combat.isBlocking(c));
    }

    public boolean isPhasedOut() {
        return get(TrackableProperty.PhasedOut);
    }
    void updatePhasedOut(Card c) {
        set(TrackableProperty.PhasedOut, c.isPhasedOut());
    }

    public boolean isFirstTurnControlled() {
        return get(TrackableProperty.Sickness);
    }
    public boolean hasSickness() {
        return isFirstTurnControlled() && !getCurrentState().hasHaste();
    }
    public boolean isSick() {
        return getZone() == ZoneType.Battlefield && getCurrentState().isCreature() && hasSickness();
    }
    void updateSickness(Card c) {
        set(TrackableProperty.Sickness, c.isFirstTurnControlled());
    }

    public boolean isTapped() {
        return get(TrackableProperty.Tapped);
    }
    void updateTapped(Card c) {
        set(TrackableProperty.Tapped, c.isTapped());
    }

    public GamePieceType getGamePieceType() {
        return get(TrackableProperty.GamePieceType);
    }
    void updateGamePieceType(Card c) {
        set(TrackableProperty.GamePieceType, c.getGamePieceType());
    }

    //Tracked separately from GamePieceType; a token card or a merged permanent with a token as the top is also considered a "token"
    public boolean isToken() {
        return get(TrackableProperty.Token);
    }
    void updateToken(Card c) {
        set(TrackableProperty.Token, c.isToken());
    }

    public boolean isImmutable() {
        return get(TrackableProperty.GamePieceType) == GamePieceType.EFFECT;
    }

    public boolean isEmblem() {
        return get(TrackableProperty.IsEmblem);
    }
    public void updateEmblem(Card c) {
        set(TrackableProperty.IsEmblem, c.isEmblem());
    }

    public boolean isBoon() {
        return get(TrackableProperty.IsBoon);
    }
    public void updateBoon(Card c) {
        set(TrackableProperty.IsBoon, c.isBoon());
    }

    public boolean canSpecialize() {
        return get(TrackableProperty.CanSpecialize);
    }
    public void updateSpecialize(Card c) {
        set(TrackableProperty.CanSpecialize, c.canSpecialize());
    }

    public boolean isTokenCard() { return get(TrackableProperty.TokenCard); }
    void updateTokenCard(Card c) { set(TrackableProperty.TokenCard, c.isTokenCard()); }

    public boolean isCommander() {
        return get(TrackableProperty.IsCommander);
    }
    void updateCommander(Card c) {
        boolean isCommander = c.isCommander();
        set(TrackableProperty.IsCommander, isCommander);
        if (isCommander) {
            if (c.getGame().getRules().hasAppliedVariant(GameType.Oathbreaker)) {
                //store alternate type for oathbreaker or signature spell for display in card text
                if (c.getPaperCard().getRules().canBeSignatureSpell()) {
                    set(TrackableProperty.CommanderAltType, "Signature Spell");
                } else {
                    set(TrackableProperty.CommanderAltType, "Oathbreaker");
                }
            } else {
                set(TrackableProperty.CommanderAltType, "Commander");
            }
        }
        // Duel Commander 404: worked out on the host from the real commander, since a merged permanent has no cast count of its own
        final Card real = isCommander ? c.getRealCommander() : null;
        set(TrackableProperty.LockedInCommandZone, real != null && c.getGame().getRules().hasAppliedVariant(GameType.DuelCommander)
                && real.getOwner().isCommanderLockedInCommandZone(real));
    }
    public String getCommanderType() {
        return get(TrackableProperty.CommanderAltType);
    }

    /** Duel Commander 404: another of its owner's commanders was cast from the command zone first. */
    public boolean isLockedInCommandZone() {
        return get(TrackableProperty.LockedInCommandZone);
    }

    public boolean hasSamePT(CardView otherCard) {
        if (getCurrentState().getPower() != otherCard.getCurrentState().getPower())
            return false;
        if (getCurrentState().getToughness() != otherCard.getCurrentState().getToughness())
            return false;
        return true;
    }
    void updateCounters(Card c) {
        super.updateCounters(c);
        CardStateView state = getCurrentState();
        state.updatePower(c);
        state.updateToughness(c);
        state.updateLoyalty(c);
        state.updateDefense(c);
    }

    public int getDamage() {
        return get(TrackableProperty.Damage);
    }
    void updateDamage(Card c) {
        set(TrackableProperty.Damage, c.getDamage());
        updateLethalDamage(c);
    }

    public int getAssignedDamage() {
        return get(TrackableProperty.AssignedDamage);
    }
    void updateAssignedDamage(Card c) {
        set(TrackableProperty.AssignedDamage, c.getTotalAssignedDamage());
        updateLethalDamage(c);
    }

    public int getLethalDamage() {
        return get(TrackableProperty.LethalDamage);
    }
    void updateLethalDamage(Card c) {
        set(TrackableProperty.LethalDamage, c.getLethalDamage());
    }

    public int getShieldCount() {
        return get(TrackableProperty.ShieldCount);
    }
    void updateShieldCount(Card c) {
        set(TrackableProperty.ShieldCount, c.getShieldCount());
    }

    public String getChosenType() {
        return get(TrackableProperty.ChosenType);
    }
    void updateChosenType(Card c) {
        set(TrackableProperty.ChosenType, c.getChosenType());
    }

    public String getChosenType2() {
        return get(TrackableProperty.ChosenType2);
    }
    void updateChosenType2(Card c) {
        set(TrackableProperty.ChosenType2, c.getChosenType2());
    }

    public List<String> getNotedTypes() {
        return get(TrackableProperty.NotedTypes);
    }
    void updateNotedTypes(Card c) {
        set(TrackableProperty.NotedTypes, c.getNotedTypes());
        flagAsChanged(TrackableProperty.NotedTypes);
    }

    public String getChosenNumber() {
        return get(TrackableProperty.ChosenNumber);
    }
    void updateChosenNumber(Card c) {
        set(TrackableProperty.ChosenNumber, c.getChosenNumber().toString());
    }
    void clearChosenNumber() {
        set(TrackableProperty.ChosenNumber, "");
    }

    public List<String> getStoredRolls() {
        return get(TrackableProperty.StoredRolls);
    }
    void updateStoredRolls(Card c) {
        set(TrackableProperty.StoredRolls, c.getStoredRollsForView());
    }

    public List<String> getChosenColors() {
        return get(TrackableProperty.ChosenColors);
    }
    void updateChosenColors(Card c) {
        set(TrackableProperty.ChosenColors, c.getChosenColors());
        flagAsChanged(TrackableProperty.ChosenColors);
    }

    public boolean hasPaperFoil() {
        return get(TrackableProperty.PaperFoil);
    }
    void updatePaperFoil(boolean v) {
        set(TrackableProperty.PaperFoil, v);
    }

    public ColorSet getMarkedColors() {
        return get(TrackableProperty.MarkedColors);
    }
    void updateMarkedColors(Card c) {
        set(TrackableProperty.MarkedColors, c.getMarkedColors());
    }
    public FCollectionView<CardView> getMergedCardsCollection() {
        return Objects.requireNonNullElse(get(TrackableProperty.MergedCardsCollection), FCollection.getEmpty());
    }

    public FCollectionView<CardView> getChosenCards() {
        return Objects.requireNonNullElse(get(TrackableProperty.ChosenCards), FCollection.getEmpty());
    }

    public PlayerView getChosenPlayer() {
        return get(TrackableProperty.ChosenPlayer);
    }
    void updateChosenPlayer(Card c) {
        set(TrackableProperty.ChosenPlayer, PlayerView.get(c.getChosenPlayer()));
    }
    public PlayerView getPromisedGift() {
        return get(TrackableProperty.PromisedGift);
    }
    void updatePromisedGift(Card c) {
        set(TrackableProperty.PromisedGift, PlayerView.get(c.getPromisedGift()));
    }
    public PlayerView getProtectingPlayer() {
        return get(TrackableProperty.ProtectingPlayer);
    }
    void updateProtectingPlayer(Card c) {
        set(TrackableProperty.ProtectingPlayer, PlayerView.get(c.getProtectingPlayer()));
    }

    public Direction getChosenDirection() {
        return get(TrackableProperty.ChosenDirection);
    }
    void updateChosenDirection(Card c) {
        set(TrackableProperty.ChosenDirection, c.getChosenDirection());
    }
    public EvenOdd getChosenEvenOdd() {
        return get(TrackableProperty.ChosenEvenOdd);
    }
    void updateChosenEvenOdd(Card c) {
        set(TrackableProperty.ChosenEvenOdd, c.getChosenEvenOdd());
    }

    public String getChosenMode() {
        return get(TrackableProperty.ChosenMode);
    }
    void updateChosenMode(Card c) {
        set(TrackableProperty.ChosenMode, c.getChosenMode());
    }

    public String getCurrentRoom() {
        return get(TrackableProperty.CurrentRoom);
    }
    void updateCurrentRoom(Card c) {
        set(TrackableProperty.CurrentRoom, c.getCurrentRoom());
        updateMarkerText(c);
    }

    public int getIntensity() {
        return get(TrackableProperty.Intensity);
    }
    void updateIntensity(Card c) {
        set(TrackableProperty.Intensity, c.getIntensity(true));
    }

    public int getClassLevel() {
        return get(TrackableProperty.ClassLevel);
    }
    void updateClassLevel(Card c) {
        set(TrackableProperty.ClassLevel, c.getClassLevel());
        updateMarkerText(c);
    }

    public int getRingLevel() {
        return get(TrackableProperty.RingLevel);
    }
    void updateRingLevel(Card c) {
        Player p = c.getController();
        if (p != null && p.getTheRing() == c)
            set(TrackableProperty.RingLevel, p.getNumRingTemptedYou());
    }

    public String getOverlayText() {
        return get(TrackableProperty.OverlayText);
    }
    public List<String> getMarkerText() {
        return get(TrackableProperty.MarkerText);
    }
    void updateMarkerText(Card c) {
        List<String> markerItems = new ArrayList<>();
        if(c.getCurrentRoom() != null && !c.getCurrentRoom().isEmpty()) {
            markerItems.add("In Room:");
            markerItems.add(c.getCurrentRoom());
        }
        if(c.isClassCard() && c.isInZone(ZoneType.Battlefield)) {
            markerItems.add("CL:" + c.getClassLevel());
        }
        if(getRingLevel() > 0) {
            markerItems.add("RL:" + getRingLevel());
        }

        if(StringUtils.isNotEmpty(c.getOverlayText())) {
            set(TrackableProperty.OverlayText, c.getOverlayText());
            markerItems.add(c.getOverlayText());
        }
        else {
            //Overlay text is any custom string. It gets mixed in with the other marker lines, but it also needs its
            //own property so that it can display in the card detail text.
            set(TrackableProperty.OverlayText, null);
        }

        if(markerItems.isEmpty())
            set(TrackableProperty.MarkerText, null);
        else
            set(TrackableProperty.MarkerText, markerItems);
    }

    private String getRemembered() {
        return get(TrackableProperty.Remembered);
    }
    void updateRemembered(Card c) {
        if (c.getRemembered() == null || Iterables.isEmpty(c.getRemembered())) {
            set(TrackableProperty.Remembered, null);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("\r\nRemembered: \r\n");
        for (final Object o : c.getRemembered()) {
            if (o != null) {
                sb.append(o);
                sb.append("\r\n");
            }
        }
        set(TrackableProperty.Remembered, sb.toString());
    }

    public String getSector() {
       return get(TrackableProperty.Sector);
    }
    void updateSector(Card c) {
        set(TrackableProperty.Sector, c.getSector());
    }

    public int getSprocket() {
        return get(TrackableProperty.Sprocket);
    }
    void updateSprocket(Card c) {
        set(TrackableProperty.Sprocket, c.getSprocket());
    }

    public List<String> getDraftAction() { return get(TrackableProperty.DraftAction); }
    void updateDraftAction(Card c) {
        set(TrackableProperty.DraftAction, c.getDraftActions());
        flagAsChanged(TrackableProperty.DraftAction);
    }

    public List<String> getNamedCard() {
        return get(TrackableProperty.NamedCard);
    }
    void updateNamedCard(Card c) {
        set(TrackableProperty.NamedCard, c.getNamedCards());
        flagAsChanged(TrackableProperty.NamedCard);
    }

    public boolean mayPlayerLook(PlayerView pv) {
        TrackableCollection<PlayerView> col = get(TrackableProperty.PlayerMayLook);
        // TODO don't use contains as it only queries the backing HashSet which is problematic for netplay because of unsynchronized player ids
        return col != null && col.indexOf(pv) != -1;
    }
    void setPlayerMayLook(Iterable<Player> list) {
        if (Iterables.isEmpty(list)) {
            set(TrackableProperty.PlayerMayLook, null);
        } else {
            set(TrackableProperty.PlayerMayLook, PlayerView.getCollection(list));
        }
    }

    public boolean canBeShownToAny(final Iterable<PlayerView> viewers) {
        if (viewers == null || Iterables.isEmpty(viewers)) { return true; }

        return IterableUtil.any(viewers, this::canBeShownTo);
    }

    public boolean canBeShownTo(final PlayerView viewer) {
        if (viewer == null) { return false; }

        ZoneType zone = getZone();
        if (zone == null) { return true; } //cards outside any zone are visible to all

        final PlayerView controller = getController();
        switch (zone) {
        case Ante:
        case Command:
        case Battlefield:
        case Graveyard:
        case Flashback:
        case Stack:
        case Junkyard:
            //cards in these zones are visible to all
            return true;
        case Exile:
        case Merged:
            //in exile, only face up cards and face down cards you can look at should be shown (since "exile face down" is a thing)
            if (!isFaceDown()) {
                return true;
            }
            break;
        case Hand:
            // CR 810.5: Two-Headed Giant teammates may review each other's hands
            if (controller.sharesTeamWith(viewer)) {
                return true;
            }
            break;
        case Sideboard:
            //face-up cards in these zones are hidden to opponents unless they specify otherwise
            if (controller.isOpponentOf(viewer) && !mayPlayerLook(viewer)) {
                break;
            }
            return true;
        case Library:
        case PlanarDeck:
        case AttractionDeck:
        case ContraptionDeck:
            //cards in these zones are hidden to all unless they specify otherwise
            break;
        case SchemeDeck:
            // true for now, to actually see the Scheme cards (can't see deck anyway)
            return true;
        case StickerSheets:
            // CR 123.2c
            return true;
        default:
            break;
        }

        // special viewing permissions for viewer
        if (mayPlayerLook(viewer)) {
            return true;
        }

        //if viewer is controlled by another player, also check if card can be shown to that player
        PlayerView mindSlaveMaster = controller.getMindSlaveMaster();
        if (mindSlaveMaster != null && mindSlaveMaster != controller && mindSlaveMaster == viewer) {
            return canBeShownTo(controller);
        }
        return false;
    }

    public boolean canFaceDownBeShownToAny(final Iterable<PlayerView> viewers) {
        if (viewers == null || Iterables.isEmpty(viewers)) { return true; }
        return IterableUtil.any(viewers, this::canFaceDownBeShownTo);
    }

    public boolean canFaceDownBeShownTo(final PlayerView viewer) {
        if (!isFaceDown()) {
            return true;
        }

        // special viewing permissions for viewer
        if (mayPlayerLook(viewer)) {
            return true;
        }
        //if viewer is controlled by another player, also check if face can be shown to that player
        final PlayerView mindSlaveMaster = getController().getMindSlaveMaster();
        if (mindSlaveMaster != null && mindSlaveMaster != getController() && mindSlaveMaster == viewer) {
            return canFaceDownBeShownTo(getController());
        }

        return isInZone(EnumSet.of(ZoneType.Battlefield, ZoneType.Stack, ZoneType.Sideboard)) && getController().equals(viewer);
    }

    public FCollectionView<CardView> getEncodedCards() {
        return Objects.requireNonNullElse(get(TrackableProperty.EncodedCards), FCollection.getEmpty());
    }

    public FCollectionView<CardView> getUntilLeavesBattlefield() {
        return Objects.requireNonNullElse(get(TrackableProperty.UntilLeavesBattlefield), FCollection.getEmpty());
    }

    public GameEntityView getEntityAttachedTo() {
        return get(TrackableProperty.EntityAttachedTo);
    }
    void updateAttachedTo(Card c) {
        set(TrackableProperty.EntityAttachedTo, GameEntityView.get(c.getEntityAttachedTo()));
    }

    public CardView getAttachedTo() {
        GameEntityView enchanting = getEntityAttachedTo();
        if (enchanting instanceof CardView) {
            return (CardView) enchanting;
        }
        return null;
    }
    public PlayerView getEnchantedPlayer() {
        GameEntityView enchanting = getEntityAttachedTo();
        if (enchanting instanceof PlayerView) {
            return (PlayerView) enchanting;
        }
        return null;
    }

    public FCollectionView<CardView> getGainControlTargets() {
        return Objects.requireNonNullElse(get(TrackableProperty.GainControlTargets), FCollection.getEmpty());
    }

    public CardView getCloneOrigin() {
        return get(TrackableProperty.CloneOrigin);
    }

    public CardView getExiledWith() {
        return get(TrackableProperty.ExiledWith);
    }

    public CardView getPreparedSpell() {
        return get(TrackableProperty.PreparedSpell);
    }
    void updatePreparedSpell(Card c) {
        set(TrackableProperty.PreparedSpell, CardView.get(c.getPreparedSpell()));
    }

    public CardView getAugment() {
        return get(TrackableProperty.Augment);
    }
    void updateAugment(Card c) {
        set(TrackableProperty.Augment, CardView.get(c.getAugmentedWith()));
    }

    public FCollectionView<CardView> getImprintedCards() {
        return Objects.requireNonNullElse(get(TrackableProperty.ImprintedCards), FCollection.getEmpty());
    }

    public FCollectionView<CardView> getExiledCards() {
        return Objects.requireNonNullElse(get(TrackableProperty.ExiledCards), FCollection.getEmpty());
    }

    public FCollectionView<CardView> getHauntedBy() {
        return Objects.requireNonNullElse(get(TrackableProperty.HauntedBy), FCollection.getEmpty());
    }

    public CardView getHaunting() {
        return get(TrackableProperty.Haunting);
    }

    public FCollectionView<CardView> getMustBlockCards() {
        return Objects.requireNonNullElse(get(TrackableProperty.MustBlockCards), FCollection.getEmpty());
    }
    void updateMustBlockCards(Card c) {
        setCards(null, c.getMustBlockCards(), TrackableProperty.MustBlockCards);
    }

    public CardView getPairedWith() {
        return get(TrackableProperty.PairedWith);
    }

    public Map<String, String> getChangedColorWords() {
        return get(TrackableProperty.ChangedColorWords);
    }
    void updateChangedColorWords(Card c) {
        set(TrackableProperty.ChangedColorWords, c.getChangedTextColorWords());
    }
    public Map<String, String> getChangedTypes() {
        return get(TrackableProperty.ChangedTypes);
    }
    void updateChangedTypes(Card c) {
        set(TrackableProperty.ChangedTypes, c.getChangedTextTypeWords());
    }

    void updateNonAbilityText(Card c) {
        set(TrackableProperty.NonAbilityText, c.getNonAbilityText());
    }

    void updateStickers(Card c) {
        set(TrackableProperty.Stickers, StickerSheet.describe(c));
    }

    public String getText() {
        return getText(getCurrentState(), null);
    }
    public String getText(CardStateView state, HashMap<String, String> translationsText) {
        final StringBuilder sb = new StringBuilder();
        String tname = "", toracle = "", taltname = "", taltoracle = "";

        // If we have translations, use them
        if (translationsText != null) {
            tname = translationsText.get("name");
            taltname = translationsText.get("altname");
            toracle = translationsText.get("oracle");
            taltoracle = translationsText.get("altoracle");
        }

        if (isSplitCard()) {
            tname = tname.isEmpty() ? getLeftSplitState().getName() : tname;
            taltname = taltname.isEmpty() ? getRightSplitState().getName() : taltname;
            if (getId() < 0) {
                toracle = toracle.isEmpty() ? getLeftSplitState().getOracleText() : toracle;
                taltoracle = taltoracle.isEmpty() ? getRightSplitState().getOracleText() : taltoracle;
            }
        } else {
            tname = tname.isEmpty() ? state.getName() : tname;
            if (getId() < 0) {
                toracle = toracle.isEmpty() ? state.getOracleText() : toracle;
            }
        }

        if (getId() < 0) {
            if (isSplitCard() && !toracle.isEmpty()) {
                sb.append("(").append(tname).append(") ");
                sb.append(toracle);
                sb.append("\r\n\r\n");
                sb.append("(").append(taltname).append(") ");
                sb.append(taltoracle);
            } else {
                sb.append(toracle);
            }
            return sb.toString();
        }

        final String rulesText = state.getRulesText();
        if (!rulesText.isEmpty()) {
            sb.append(rulesText).append("\r\n\r\n");
        }
        if (isCommander()) {
            sb.append(getOwner()).append("'s ").append(getCommanderType()).append("\r\n");
            sb.append(getOwner().getCommanderInfo(this)).append("\r\n");
        }

        if (isSplitCard() && !isFaceDown() && getZone() != ZoneType.Stack && getZone() != ZoneType.Battlefield) {
            sb.append("(").append(getLeftSplitState().getName()).append(") ");
            sb.append(getLeftSplitState().getAbilityText());
            sb.append("\r\n\r\n").append("(").append(getRightSplitState().getName()).append(") ");
            sb.append(getRightSplitState().getAbilityText());
        } else {
            sb.append(state.getAbilityText());
        }

        String nonAbilityText = get(TrackableProperty.NonAbilityText);
        if (!nonAbilityText.isEmpty()) {
            sb.append("\r\n \r\nNon ability features: \r\n");
            sb.append(nonAbilityText.replaceAll("CARDNAME", getName()));
        }

        String stickers = get(TrackableProperty.Stickers);
        if (StringUtils.isNotEmpty(stickers)) {
            sb.append("\r\n\r\n").append(stickers);
        }

        Set<Integer> attractionLights = get(TrackableProperty.AttractionLights);
        if (attractionLights != null && !attractionLights.isEmpty()) {
            sb.append("\r\n\r\nLights: ");
            sb.append(StringUtils.join(attractionLights, ", "));
        }

        sb.append(getRemembered());

        Direction chosenDirection = getChosenDirection();
        if (chosenDirection != null) {
            sb.append("\r\n[Chosen direction: ");
            sb.append(chosenDirection);
            sb.append("]\r\n");
        }

        EvenOdd chosenEvenOdd = getChosenEvenOdd();
        if (chosenEvenOdd != null) {
            sb.append("\r\n[Chosen value: ");
            sb.append(chosenEvenOdd);
            sb.append("]\r\n");
        }

        CardView pairedWith = getPairedWith();
        if (pairedWith != null) {
            sb.append("\r\n \r\nPaired With: ").append(pairedWith);
            sb.append("\r\n");
        }

        if (getCanBlockAny()) {
            sb.append("\r\n\r\n");
            sb.append("CARDNAME can block any number of creatures.".replaceAll("CARDNAME", getName()));
            sb.append("\r\n");
        } else {
            int i = getBlockAdditional();
            if (i > 0) {
                sb.append("\r\n\r\n");
                sb.append("CARDNAME can block an additional ".replaceAll("CARDNAME", getName()));
                sb.append(i == 1 ? "creature" : Lang.nounWithNumeral(i, "creature"));
                sb.append(" each combat.");
                sb.append("\r\n");
            }
        }

        Set<String> cantHaveKeyword = this.getCantHaveKeyword();
        if (cantHaveKeyword != null && !cantHaveKeyword.isEmpty()) {
            sb.append("\r\n\r\n");
            for (String k : cantHaveKeyword) {
                sb.append("CARDNAME can't have or gain ".replaceAll("CARDNAME", getName()));
                sb.append(k);
                sb.append(".");
                sb.append("\r\n");
            }
        }

        String cloner = get(TrackableProperty.Cloner);
        if (!cloner.isEmpty()) {
            sb.append("\r\nCloned by: ").append(cloner);
        }

        String mergedCards = get(TrackableProperty.MergedCards);
        if (!mergedCards.isEmpty()) {
            sb.append("\r\n\r\nMerged Cards: ").append(mergedCards);
        }

        CardView augmentedWith = getAugment();
        if (augmentedWith != null) {
            sb.append("\r\n\r\nAugmented With: ").append(augmentedWith);
        }

        return sb.toString().trim()
            .replace("\\r", "\r")
            .replace("\\n", "\n");
    }

    public CardStateView getCurrentState() {
        return get(TrackableProperty.CurrentState);
    }

    public boolean hasAlternateState() {
        return getAlternateState() != null;
    }
    public CardStateView getAlternateState() {
        return get(TrackableProperty.AlternateState);
    }

    public boolean hasLeftSplitState() {
        return getLeftSplitState() != null;
    }
    public CardStateView getLeftSplitState() {
        return get(TrackableProperty.LeftSplitState);
    }

    public boolean hasRightSplitState() {
        return getRightSplitState() != null;
    }
    public CardStateView getRightSplitState() {
        return get(TrackableProperty.RightSplitState);
    }

    public CardStateView createAlternateState(final CardStateName state0) {
        return new CardStateView(getId(), state0, tracker);
    }

    public CardStateView getState(final boolean alternate0) {
        return alternate0 ? getAlternateState() : getCurrentState();
    }

    public boolean useCardArt() {
        // prevent NPE
        if (getCurrentState() == null)
            return false;
        // Use card art for prepared spell
        return CardStateName.PreparedSpell.equals(getCurrentState().state);
    }

    void updateState(Card c) {
        updateName(c);
        updateZoneText(c);
        updateDamage(c);
        updateSpecialize(c);
        updateRingLevel(c);
        updateMarkerText(c);

        if (c.getIntensity(false) > 0) {
            updateIntensity(c);
        }

        if (getBackup() == null && !c.isFaceDown() && (c.isDoubleFaced() || c.isFlipCard() || c.isAdventureCard() || c.isCloned())) {
            set(TrackableProperty.PaperCardBackup, c.getPaperCard());
        }

        boolean isSplitCard = c.isSplitCard();
        set(TrackableProperty.Cloned, c.isCloned());
        set(TrackableProperty.SplitCard, isSplitCard);
        set(TrackableProperty.FlipCard, c.isFlipCard());
        set(TrackableProperty.Flipped, c.getCurrentStateName() == CardStateName.Flipped);
        set(TrackableProperty.Facedown, c.isFaceDown());
        set(TrackableProperty.Foretold, c.isForetold());
        set(TrackableProperty.Secondary, c.hasState(CardStateName.Secondary));
        set(TrackableProperty.DoubleFaced, c.isDoubleFaced());
        set(TrackableProperty.Modal, c.isModal());
        set(TrackableProperty.Room, c.isRoom());
        set(TrackableProperty.FacedownImageKey, c.getFacedownImageKey());

        final Card cloner = c.getCloner();
        // Use the cloner's printed name; for self-clones (e.g. Sculpting Steel) its current
        // name is the copied card's name, which would be misleading here.
        set(TrackableProperty.Cloner, cloner == null ? null
                : cloner.getOriginalState(CardStateName.Original).getName() + " (" + cloner.getId() + ")");

        CardCollection mergedCollection = new CardCollection();
        if (c.hasMergedCard()) {
            StringBuilder sb = new StringBuilder();
            CardCollectionView mergedCards = c.getMergedCards();
            for (int i = 1; i < mergedCards.size(); i++) {
                final Card card = mergedCards.get(i);
                if (i > 1) sb.append(", ");
                sb.append(card.getOriginalState(card.getCurrentStateName()).getName());
                sb.append(" (").append(card.getId()).append(")");
            }
            set(TrackableProperty.MergedCards, sb.toString());
            for (int i = 0; i < mergedCards.size(); i++) {
                final Card card = mergedCards.get(i);
                if (i == 0) { //get the original view of the top card
                    if (!card.isFaceDown())
                        mergedCollection.add(Card.getCardForUi(c.getPaperCard()));
                    else
                        mergedCollection.add(card);
                } else {
                    mergedCollection.add(card);
                }
            }
        } else {
            set(TrackableProperty.MergedCards, null);
        }
        updateMergeCollections(mergedCollection);

        if (isSplitCard) {
            set(TrackableProperty.LeftSplitState, c.getState(CardStateName.LeftSplit).getView());
            set(TrackableProperty.RightSplitState, c.getState(CardStateName.RightSplit).getView());

            // need to update ability text
            getLeftSplitState().updateAbilityText(c, c.getState(CardStateName.LeftSplit));
            getRightSplitState().updateAbilityText(c, c.getState(CardStateName.RightSplit));
        }

        CardState currentState = c.getCurrentState();
        CardStateView currentStateView = currentState.getView();
        if (getCurrentState() != currentStateView || c.hasPerpetual()) {
            set(TrackableProperty.CurrentState, currentStateView);
            currentStateView.updateName(currentState);
            currentStateView.updatePower(c); //ensure power, toughness, and loyalty updated when current state changes
            currentStateView.updateToughness(c);
            currentStateView.updateLoyalty(c);
            currentStateView.updateDefense(c);

            // update the color only while in Game
            if (c.getGame() != null) {
                if (c.hasPerpetual()) currentStateView.updateColors(c);
                else currentStateView.updateColors(currentState);
                currentStateView.updateHasChangeColors(c.hasChangedCardColors());
            }
        } else {
            currentStateView.updateLoyalty(currentState);
            currentStateView.updateDefense(currentState);
        }
        currentState.getView().updateKeywords(c, currentState); //update keywords even if state doesn't change
        currentState.getView().setOriginalColors(c); //set original Colors

        currentStateView.updateAttractionLights(currentState);
        currentStateView.updateHasPrintedPT((currentStateView.isVehicle() || currentStateView.isSpaceCraft()) && currentState.hasPrintedPT());
        currentStateView.updateStationLevels(currentState);

        CardState alternateState = isSplitCard && isFaceDown() ? c.getState(CardStateName.RightSplit) : c.getAlternateState();

        if ((isSplitCard || c.isDoubleFaced()) && isFaceDown()) {
            // face-down (e.g. manifested) split cards should show the original face on their flip side
            alternateState = c.getState(CardStateName.Original);
        }

        // When a card is cloned as an Adventure creature, getAlternateState() returns null
        // because it only checks original states. Fall back to the Secondary clone state.
        if (alternateState == null && c.hasState(CardStateName.Secondary)) {
            alternateState = c.getState(CardStateName.Secondary);
        }

        if (alternateState == null) {
            set(TrackableProperty.AlternateState, null);
        } else {
            CardStateView alternateStateView = alternateState.getView();
            if (getAlternateState() != alternateStateView) {
                set(TrackableProperty.AlternateState, alternateStateView);
                alternateStateView.updateName(alternateState);
                alternateStateView.updatePower(c); //ensure power, toughness, and loyalty updated when current state changes
                alternateStateView.updateToughness(c);
                alternateStateView.updateLoyalty(alternateState);
                alternateStateView.updateDefense(c);

                // update the color only while in Game
                if (c.getGame() != null) {
                    alternateStateView.updateColors(alternateState);
                }
            } else {
                alternateStateView.updateLoyalty(alternateState);
                alternateStateView.updateDefense(alternateState);
            }
            alternateState.getView().updateKeywords(c, alternateState);
        }
    }

    public int getHiddenId() {
        final Integer hiddenId = get(TrackableProperty.HiddenId);
        if (hiddenId == null) {
            return getId();
        }
        return hiddenId;
    }
    void updateHiddenId(final int hiddenId) {
        set(TrackableProperty.HiddenId, hiddenId);
    }

    int getBlockAdditional() {
        return get(TrackableProperty.BlockAdditional);
    }

    boolean getCanBlockAny() {
        return get(TrackableProperty.BlockAny);
    }

    void updateBlockAdditional(Card c) {
        set(TrackableProperty.BlockAdditional, c.canBlockAdditional());
        set(TrackableProperty.BlockAny, c.canBlockAny());
    }

    public boolean isRingBearer() {
        return get(TrackableProperty.IsRingBearer);
    }
    void updateRingBearer(Card c) {
        set(TrackableProperty.IsRingBearer, c.isRingBearer());
    }

    Set<String> getCantHaveKeyword() {
        return get(TrackableProperty.CantHaveKeyword);
    }

    void updateCantHaveKeyword(Card c) {
        Set<String> keywords = Sets.newTreeSet();
        for (Keyword k : c.getCantHaveKeyword()) {
            keywords.add(k.toString());
        }
        set(TrackableProperty.CantHaveKeyword, keywords);
    }

    private String zoneText = "";
    private String getZoneText() {
        return zoneText;
    }

    void updateZoneText(Card c) {
        if (c.getZone() != null && c.getZone().is(ZoneType.Sideboard) && c.getGame().getMaingame() != null) {
            Card parentCard = c.getOwner().getMappingMaingameCard(c);
            StringBuilder sb = new StringBuilder();
            int parentLevel = 0;
            while (parentCard != null) {
                parentLevel++;
                if (!parentCard.getZone().is(ZoneType.Sideboard)) {
                    sb.append('[');
                    if (parentCard.getGame().getMaingame() == null) {
                        sb.append(Localizer.getInstance().getMessage("lblMainGame"));
                    } else {
                        sb.append(Localizer.getInstance().getMessage("lblSubgame", parentLevel));
                    }
                    sb.append(": ");
                    sb.append(TextUtil.capitalize(parentCard.getZone().getZoneType().getTranslatedName()));
                    sb.append(']');
                    break;
                }
                parentCard = parentCard.getOwner().getMappingMaingameCard(parentCard);
            }
            zoneText = sb.toString();
        }
    }

    @Override
    public String toString() {
        String name = getName();
        String zone = getZoneText();
        if (getId() <= 0) { //if fake card, just return name
            return name;
        }

        if (name.isEmpty()) {
            CardStateView alternate = getAlternateState();
            if (alternate != null) {
                if (isFaceDown()) {
                    return "Face-down card (H" + getHiddenId() + ")";
                } else {
                    return getAlternateState().getName() + " (" + getId() + ")";
                }
            }
        }
        return (zone + ' ' + CardTranslation.getTranslatedName(name) + " (" + getId() + ")").trim();
    }

    public class CardStateView extends TrackableObject implements ITranslatable {
        private static final long serialVersionUID = 6673944200513430607L;

        private final CardStateName state;

        public CardStateView(final int id0, final CardStateName state0, final Tracker tracker) {
            super(id0, tracker);
            state = state0;
        }

        public String getDisplayId() {
            if (getState().equals(CardStateName.FaceDown)) {
                return "H" + getHiddenId();
            }
            final int id = getId();
            if (id > 0) {
                return String.valueOf(getId());
            }
            return StringUtils.EMPTY;
        }

        @Override
        public final boolean equals(final Object o) {
            if (o == null) { return false; }
            return o.hashCode() == hashCode() && o instanceof CardStateView;
        }

        @Override
        public int hashCode() {
            return Objects.hash(getId(), state);
        }

        @Override
        public String toString() {
            return (getName() + " (" + getDisplayId() + ")").trim();
        }

        public CardView getCard() {
            return CardView.this;
        }

        public CardStateName getState() {
            return state;
        }

        public String getName() {
            return get(TrackableProperty.Name);
        }
        void updateName(CardState c) {
            Card card = c.getCard();
            setName(card.getDisplayName(c));
            setOracleName(card.getName(c));

            if (CardView.this.getCurrentState() == this) {
                CardView.this.updateName(card);
            }
        }
        private void setName(String name) {
            set(TrackableProperty.Name, name);
        }

        /**
         * @return The name of the card, unaltered by flavor names.
         */
        public String getOracleName() {
            return get(TrackableProperty.OracleName);
        }
        private void setOracleName(String name) {
            set(TrackableProperty.OracleName, name);
        }

        public ColorSet getColors() {
            return get(TrackableProperty.Colors);
        }
        public ColorSet getOriginalColors() {
            return get(TrackableProperty.OriginalColors);
        }
        void updateColors(Card c) {
            set(TrackableProperty.Colors, c.getColor());
        }
        void updateColors(CardState c) {
            set(TrackableProperty.Colors, c.getColor());
        }
        void setOriginalColors(Card c) {
            set(TrackableProperty.OriginalColors, c.getColor());
        }
        void updateHasChangeColors(boolean hasChangeColor) {
            set(TrackableProperty.HasChangedColors, hasChangeColor);
        }
        public boolean hasChangeColors() { return get(TrackableProperty.HasChangedColors); }

        public String getImageKey() {
            return getImageKey(null);
        }
        public String getImageKey(Iterable<PlayerView> viewers) {
            if (getState() == CardStateName.FaceDown) {
                return getCard().getFacedownImageKey();
            }
            if (canBeShownToAny(viewers)) {
                if (isCloned() && StaticData.instance().useSourceImageForClone()) {
                    return getBackup().getCurrentState().getImageKey(viewers);
                }
                return get(TrackableProperty.ImageKey);
            }
            return ImageKeys.getTokenKey(ImageKeys.HIDDEN_CARD);
        }
        /*
        * Use this for revealing purposes only
        * */
        public String getTrackableImageKey() {
            return get(TrackableProperty.ImageKey);
        }
        void updateImageKey(Card c) {
            set(TrackableProperty.ImageKey, c.getImageKey());
        }
        void updateImageKey(CardState c) {
            set(TrackableProperty.ImageKey, c.getImageKey());
        }

        public CardTypeView getType() {
            if (getState() != CardStateName.Original && isFaceDown() && !isInZone(EnumSet.of(ZoneType.Battlefield, ZoneType.Stack))) {
                return CardType.EMPTY;
            }
            return get(TrackableProperty.Type);
        }
        void updateType(CardState c) {
            set(TrackableProperty.Type, c.getTypeWithChanges());
        }

        public ManaCost getManaCost() {
            return get(TrackableProperty.ManaCost);
        }
        public ManaCost getOriginalManaCost() {
            return get(TrackableProperty.OriginalManaCost);
        }
        void updateManaCost(CardState c) {
            set(TrackableProperty.ManaCost, c.getPerpetualAdjustedManaCost());
            set(TrackableProperty.OriginalManaCost, c.getManaCost());
        }
        void updateManaCost(Card c) {
            set(TrackableProperty.ManaCost, c.getCurrentState().getPerpetualAdjustedManaCost());
            set(TrackableProperty.OriginalManaCost, c.getManaCost());
        }

        public String getOracleText() {
            return get(TrackableProperty.OracleText);
        }
        void setOracleText(String oracleText) {
            set(TrackableProperty.OracleText, oracleText.replace("\\n", "\r\n\r\n").trim());
        }

        public String getFunctionalVariantName() {
            return get(TrackableProperty.FunctionalVariant);
        }
        void setFunctionalVariantName(String functionalVariant) {
            set(TrackableProperty.FunctionalVariant, functionalVariant);
        }

        public String getRulesText() {
            return get(TrackableProperty.RulesText);
        }
        void updateRulesText(CardRules rules) {
            String rulesText = null;

            if (rules != null && rules.getType().isVanguard()) {
                boolean decHand = rules.getHand() < 0;
                boolean decLife = rules.getLife() < 0;
                String handSize = Localizer.getInstance().getMessageorUseDefault("lblHandSize", "Hand Size")
                        + (!decHand ? ": +" : ": ") + rules.getHand();
                String startingLife = Localizer.getInstance().getMessageorUseDefault("lblStartingLife", "Starting Life")
                        + (!decLife ? ": +" : ": ") + rules.getLife();
                rulesText = handSize + "\r\n" + startingLife;
            }
            set(TrackableProperty.RulesText, rulesText);
        }

        public int getPower() {
            return get(TrackableProperty.Power);
        }
        void updatePower(Card c) {
            int num;
            if (hasPrintedPT() && !isCreature()) {
                // use printed value so user can still see it
                num = c.getCurrentPower();
            } else {
                num = c.getNetPower();
            }
            int base = c.getBasePower();
            if (c.getCurrentState().getView() != this && c.getAlternateState() != null) {
                num = num - c.getBasePower() + c.getAlternateState().getBasePower();
                base = c.getAlternateState().getBasePower();
            }
            set(TrackableProperty.Power, num);
            set(TrackableProperty.BasePower, base);
            // isLethalDamageByPower() cards use power. so this needs update too for VAssignCombatDamage dialog -> auto
            CardView.this.updateLethalDamage(c);
        }
        void updatePower(CardState c) {
            Card card = c.getCard();
            if (card != null) {
                updatePower(card); //TODO: find a better way to do this
                return;
            }
            set(TrackableProperty.Power, c.getBasePower());
            set(TrackableProperty.BasePower, c.getBasePower());
        }

        public int getToughness() {
            return get(TrackableProperty.Toughness);
        }
        void updateToughness(Card c) {
            int num;
            if (hasPrintedPT() && !isCreature()) {
                // use printed value so user can still see it
                num = c.getCurrentToughness();
            } else {
                num = c.getNetToughness();
            }
            int base = c.getBaseToughness();
            if (c.getCurrentState().getView() != this && c.getAlternateState() != null) {
                num = num - c.getBaseToughness() + c.getAlternateState().getBaseToughness();
                base = c.getAlternateState().getBaseToughness();
            }
            set(TrackableProperty.Toughness, num);
            set(TrackableProperty.BaseToughness, base);
            CardView.this.updateLethalDamage(c);
        }
        void updateToughness(CardState c) {
            Card card = c.getCard();
            if (card != null) {
                updateToughness(card); //TODO: find a better way to do this
                return;
            }
            set(TrackableProperty.Toughness, c.getBaseToughness());
            set(TrackableProperty.BaseToughness, c.getBaseToughness());
        }

        public String getLoyalty() {
            return get(TrackableProperty.Loyalty);
        }
        void updateLoyalty(Card c) {
            if (c.isInZone(ZoneType.Battlefield)) {
                updateLoyalty(String.valueOf(c.getCurrentLoyalty()));
            } else {
                updateLoyalty(c.getCurrentState().getBaseLoyalty());
            }
        }
        void updateLoyalty(String loyalty) {
            set(TrackableProperty.Loyalty, loyalty);
        }
        void updateLoyalty(CardState c) {
            if (CardView.this.getCurrentState() == this) {
                Card card = c.getCard();
                if (card != null) {
                    if (card.isInZone(ZoneType.Battlefield)) {
                        updateLoyalty(card);
                    } else {
                        updateLoyalty(c.getBaseLoyalty());
                    }

                    return;
                }
            }
            final String loyalty = c.getBaseLoyalty();
            updateLoyalty(loyalty == null || loyalty.isEmpty() ? "0" : loyalty);
        }

        public String getDefense() {
            return get(TrackableProperty.Defense);
        }
        void updateDefense(Card c) {
            if (c.isInZone(ZoneType.Battlefield)) {
                updateDefense(String.valueOf(c.getCurrentDefense()));
            } else {
                updateDefense(c.getCurrentState().getBaseDefense());
            }
        }
        void updateDefense(String defense) {
            set(TrackableProperty.Defense, defense);
        }
        void updateDefense(CardState c) {
            if (CardView.this.getCurrentState() == this) {
                Card card = c.getCard();
                if (card != null) {
                    if (card.isInZone(ZoneType.Battlefield)) {
                        updateDefense(card);
                    } else {
                        updateDefense(c.getBaseDefense());
                    }

                    return;
                }
            }
            updateDefense("0");
        }

        public Set<Integer> getAttractionLights() {
            return get(TrackableProperty.AttractionLights);
        }
        void updateAttractionLights(CardState c) {
            set(TrackableProperty.AttractionLights, c.getAttractionLights());
        }

        public String getPowerModifier() { return get(TrackableProperty.PowerModifier); }
        void updatePowerModifier(CardState c) {
            set(TrackableProperty.PowerModifier, c.getPowerModifier());
        }
        public String getToughnessModifier() { return get(TrackableProperty.ToughnessModifier); }
        void updateToughnessModifier(CardState c) {
            set(TrackableProperty.ToughnessModifier, c.getToughnessModifier());
        }

        public boolean hasPrintedPT() {
            return get(TrackableProperty.HasPrintedPT);
        }
        void updateHasPrintedPT(boolean v) {
            set(TrackableProperty.HasPrintedPT, v);
        }

        /**
         * The Station levels of a Spacecraft or Planet as "threshold:power:toughness" entries separated by ';',
         * sorted by threshold. Power and toughness are empty for a level without a P/T box,
         * e.g. "3::;8:3:3". Empty if the card has no Station levels.
         */
        public String getStationLevels() {
            return get(TrackableProperty.StationLevels);
        }
        void updateStationLevels(CardState c) {
            final TreeMap<Integer, String> levels = new TreeMap<>();
            for (final StaticAbility st : c.getStaticAbilities()) {
                if (!st.isIntrinsic() || !st.hasParam("Station")) {
                    continue;
                }
                putStationLevel(levels, st.getParam("Station"), st.getParamOrDefault("SetPower", ""), st.getParamOrDefault("SetToughness", ""));
            }
            if (levels.isEmpty()) {
                // UI cards (deck editor, id -1) get no StaticAbility objects from CardFactory: read the script lines instead
                final forge.card.CardRules rules = c.getCard() == null ? null : c.getCard().getRules();
                final forge.card.ICardFace face = rules == null ? null
                        : c.getStateName() == CardStateName.Original ? rules.getMainPart() : rules.getOtherPart();
                if (face != null && face.getStaticAbilities() != null) {
                    for (final String script : face.getStaticAbilities()) {
                        final Map<String, String> params = parseScriptParams(script);
                        if (params.containsKey("Station")) {
                            putStationLevel(levels, params.get("Station"), params.getOrDefault("SetPower", ""), params.getOrDefault("SetToughness", ""));
                        }
                    }
                }
            }
            final StringBuilder sb = new StringBuilder();
            for (final Map.Entry<Integer, String> e : levels.entrySet()) {
                if (sb.length() > 0) {
                    sb.append(';');
                }
                sb.append(e.getKey()).append(':').append(e.getValue());
            }
            set(TrackableProperty.StationLevels, sb.toString());
        }

        private void putStationLevel(TreeMap<Integer, String> levels, String station, String power, String toughness) {
            try {
                levels.put(Integer.parseInt(station.trim()), power + ":" + toughness);
            } catch (NumberFormatException e) {
                // not a numeric threshold, nothing to show
            }
        }

        /** The "Key$ Value" parameters of a script line such as "Mode$ Continuous | Station$ 12 | SetPower$ 7". */
        private Map<String, String> parseScriptParams(String script) {
            final Map<String, String> params = new java.util.HashMap<>();
            for (final String part : script.split("\\|")) {
                final int i = part.indexOf('$');
                if (i > 0) {
                    params.put(part.substring(0, i).trim(), part.substring(i + 1).trim());
                }
            }
            return params;
        }

        public String getSetCode() {
            return get(TrackableProperty.SetCode);
        }
        public String getAdditionalSetCodes() {
            List<String> allSetCode = get(TrackableProperty.AdditionalSetCodes);
            if (allSetCode != null) {
                return String.join(", ", allSetCode);
            }
            return null;
        }
        public boolean hasAdditionalSetCodes() {
            List<String> allSetCodes = get(TrackableProperty.AdditionalSetCodes);
            return allSetCodes != null && !allSetCodes.isEmpty();
        }
        void updateSetCode(CardState c) {
            set(TrackableProperty.SetCode, c.getSetCode());
            if (c.getAdditionalSetCodes() != null) {
                set(TrackableProperty.AdditionalSetCodes, c.getAdditionalSetCodes());
            }
        }

        public CardRarity getRarity() {
            return get(TrackableProperty.Rarity);
        }
        public String getAdditionalRarities() {
            List<CardRarity> allRarities = get(TrackableProperty.AdditionalRarities);
            if (allRarities != null) {
                List<String> stringList = allRarities.stream().map(CardRarity::getLongName).collect(Collectors.toList());
                return String.join(", ", stringList);
            }
            return null;
        }
        public boolean hasAdditionalRarities() {
            List<CardRarity> allRarities = get(TrackableProperty.AdditionalRarities);
            return allRarities != null && !allRarities.isEmpty();
        }
        void updateRarity(CardState c) {
            set(TrackableProperty.Rarity, c.getRarity());
            if (c.getAdditionalRarities() != null) {
                set(TrackableProperty.AdditionalRarities, c.getAdditionalRarities());
            }
        }

        private int foilIndexOverride = -1;
        public int getFoilIndex() {
            if (foilIndexOverride >= 0) {
                return foilIndexOverride;
            }
            return get(TrackableProperty.FoilIndex);
        }
        void updateFoilIndex(Card c) {
            updateFoilIndex(c.getCurrentState());
        }
        void updateFoilIndex(CardState c) {
            set(TrackableProperty.FoilIndex, c.getFoil());
        }
        public void setFoilIndexOverride(int index0) {
            if (index0 == -2) { // 0 turns off the shader foil switch
                foilIndexOverride = MyRandom.getRandom().nextInt(50) + 1;
                return;
            }
            if (index0 < 0) {
                index0 = CardEdition.getRandomFoil(getSetCode());
            }
            foilIndexOverride = index0;
        }

        public KeywordCollectionView getKeywords()  { return get(TrackableProperty.Keywords); }
        public boolean hasKeyword(Keyword keyword) { return getKeywords().contains(keyword); }

        public boolean hasAnnihilator() { return get(TrackableProperty.HasAnnihilator); }
        public boolean hasWard() { return get(TrackableProperty.HasWard); }

        public boolean hasDeathtouch() { return hasKeyword(Keyword.DEATHTOUCH); }
        public boolean hasDevoid() { return hasKeyword(Keyword.DEVOID); }
        public boolean hasTrample() { return hasKeyword(Keyword.TRAMPLE); }
        public boolean hasHaste() { return hasKeyword(Keyword.HASTE); }
        public boolean hasInfect() { return hasKeyword(Keyword.INFECT); }
        public boolean hasStorm() { return hasKeyword(Keyword.STORM); }
        public boolean hasAftermath() { return hasKeyword(Keyword.AFTERMATH); }

        public boolean hasDivideDamage() { return get(TrackableProperty.HasDivideDamage); }

        public boolean origProduceAnyMana() {
            return get(TrackableProperty.OrigProduceAnyMana);
        }
        public ColorSet origProduceMana() {
            return get(TrackableProperty.OrigProduceMana);
        }

        public String getAbilityText() {
            return get(TrackableProperty.AbilityText);
        }
        void updateAbilityText(Card c, CardState state) {
            set(TrackableProperty.AbilityText, c.getAbilityText(state));
        }
        void updateKeywords(Card c, CardState state) {
            c.updateKeywordsCache(state);
            set(TrackableProperty.Keywords, state.getCachedKeywords().getView());
            // deeper check for Idris
            set(TrackableProperty.HasAnnihilator, c.hasKeyword(Keyword.ANNIHILATOR, state) || state.getTriggers().anyMatch(t -> t.isKeyword(Keyword.ANNIHILATOR)));
            set(TrackableProperty.HasWard, c.hasKeyword(Keyword.WARD, state) || state.getTriggers().anyMatch(t -> t.isKeyword(Keyword.WARD)));
            updateAbilityText(c, state);
            //update Trackable Mana Color for BG Colors
            updateManaColorBG(state);

            set(TrackableProperty.HasDivideDamage, c.hasKeyword("You may assign CARDNAME's combat damage divided as " +
                    "you choose among defending player and/or any number of creatures they control."));
        }
        void updateManaColorBG(CardState state) {
            final ManaScan scan = new ManaScan();
            for (SpellAbility sa : state.getManaAbilities()) {
                if (sa == null)
                    continue;
                //Command Tower or Exotic Orchard have the frame of an any color land,
                //whatever they can produce right now
                if (sa.getApi() == ApiType.ManaReflected) {
                    scan.any = true;
                }
                for (AbilityManaPart mp : sa.getAllManaParts()) {
                    scan.add(mp.getOrigProduced());
                }
            }
            //A card made only to be shown (negative id) doesn't get the abilities of its script
            //(see CardFactory.readCardFace), so read the produced mana from the script itself
            final ICardFace face = getScriptFace(state);
            if (face != null) {
                if (state.getCard().getId() < 0 && face.getAbilities() != null) {
                    for (final String ability : face.getAbilities()) {
                        scan.addAbility(ability);
                    }
                }
                //a land that is given its mana ability later, like Jace's Saga, is framed by it from the start
                if (state.getType().isLand() && face.getVariables() != null) {
                    for (final Map.Entry<String, String> variable : face.getVariables()) {
                        if (variable.getValue().startsWith("AB$ Mana")) {
                            scan.addAbility(variable.getValue());
                        }
                    }
                }
            }
            //a color that is chosen, like Valgavoth's Lair has, can be any color
            final boolean any = scan.any || (scan.chosen && scan.colors == 0 && !scan.colorless);
            set(TrackableProperty.OrigProduceMana, scan.colors > 0 ? ColorSet.fromMask(scan.colors) : scan.colorless ? ColorSet.C : null);
            set(TrackableProperty.OrigProduceAnyMana, any);
        }

        /** The kinds of mana the abilities of a card are printed to produce. */
        private static final class ManaScan {
            byte colors;
            boolean colorless, any, chosen;

            void addAbility(final String ability) {
                final Map<String, String> params = FileSection.parseToMap(ability, FileSection.DOLLAR_SIGN_KV_SEPARATOR);
                final String api = params.get("AB");
                if ("ManaReflected".equals(api)) {
                    any = true;
                } else if ("Mana".equals(api)) {
                    add(params.getOrDefault("Produced", ""));
                }
            }

            void add(final String produced) {
                for (final String s : produced.split(" ")) {
                    if (s.startsWith("Any") || s.equals("ColorIdentity")) {
                        any = true;
                    } else if (s.startsWith("Chosen") || s.equals("Special") || s.equals("ColorID") || s.equals("NotedColors")) {
                        chosen = true;
                    }
                    colors |= producedColor(s);
                    colorless |= "C".equalsIgnoreCase(s);
                }
            }
        }

        private static byte producedColor(final String symbol) {
            return switch (symbol.toUpperCase()) {
                case "W" -> MagicColor.WHITE;
                case "U" -> MagicColor.BLUE;
                case "B" -> MagicColor.BLACK;
                case "R" -> MagicColor.RED;
                case "G" -> MagicColor.GREEN;
                default -> 0;
            };
        }

        /** @return the script face this state was read from, or null if there is none */
        private static ICardFace getScriptFace(final CardState state) {
            final CardRules rules = state.getCard().getRules();
            if (rules == null) {
                return null;
            }
            return switch (state.getStateName()) {
                case Original, LeftSplit -> rules.getMainPart();
                case FaceDown -> null;
                case SpecializeW, SpecializeU, SpecializeB, SpecializeR, SpecializeG ->
                        rules.getSpecializeParts().get(state.getStateName());
                default -> rules.getOtherPart();
            };
        }

        public boolean isBasicLand() {
            return getType().isBasicLand();
        }
        public boolean isCreature() {
            return getType().isCreature();
        }
        public boolean isLand() {
            return getType().isLand();
        }
        public boolean isPlane() {
            return getType().isPlane();
        }
        public boolean isPhenomenon() {
            return getType().isPhenomenon();
        }
        public boolean isPlaneswalker() {
            return getType().isPlaneswalker();
        }

        public boolean isBattle() {
            return getType().isBattle();
        }
        public boolean isVehicle() {
            return getType().hasSubtype("Vehicle");
        }
        public boolean isArtifact() {
            return getType().isArtifact();
        }
        public boolean isEnchantment() {
            return getType().isEnchantment();
        }
        public boolean isSpaceCraft() {
            return getType().hasSubtype("Spacecraft");
        }
        public boolean isAttraction() {
            return getType().isAttraction();
        }
        public boolean isContraption() {
            return getType().isContraption();
        }
        public boolean isInstant() {
            return getType().isInstant();
        }
        public boolean isSorcery() {
            return getType().isSorcery();
        }
        public boolean isAugment() {return hasKeyword(Keyword.AUGMENT) && !hasKeyword(Keyword.AUGMENT_HOST); }

        @Override
        public String getTranslationKey() {
            String key = getName();
            String variant = getFunctionalVariantName();
            if(StringUtils.isNotEmpty(variant))
                key = key + " $" + variant;
            return key;
        }

        @Override
        public String getUntranslatedType() {
            return getType().toString();
        }

        @Override
        public String getTranslatedName() {
            return CardTranslation.getTranslatedName(this);
        }
    }

    void updateMergeCollections(CardCollection cards) {
        TrackableCollection<CardView> views = get(TrackableProperty.MergedCardsCollection);
        boolean needFlagAsChanged = false;
        if (views == null) {
            views = new TrackableCollection<>();
            set(TrackableProperty.MergedCardsCollection, views);
        } else {
            if (!views.isEmpty())
                needFlagAsChanged = true;
            views.clear();
        }
        if (cards != null) {
            for (Card c : cards)
                if (views.add(c.getView()))
                    needFlagAsChanged = true;
        }
        if (needFlagAsChanged)
            flagAsChanged(TrackableProperty.MergedCardsCollection);
    }
}
