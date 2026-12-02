package forge.game.player;

import com.google.common.collect.Iterables;
import com.google.common.collect.Lists;
import forge.LobbyPlayer;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.item.IPaperCard;
import forge.item.PaperCard;

import java.util.Collections;
import java.util.List;
import java.util.Set;

public class RegisteredPlayer {
    private final Deck originalDeck; // never return or modify this instance (it's a reference to game resources)
    private Deck currentDeck;

    private static final Iterable<PaperCard> EmptyList = Collections.emptyList();

    private LobbyPlayer player = null;

    private int startingLife = 20;
    private int startingHand = 7;
    private int manaShards = 0;
    private Iterable<IPaperCard> extraCardsOnBattlefield = null;
    private Iterable<IPaperCard> extraCardsInCommandZone = null;
    private Iterable<? extends IPaperCard> schemes = null;
    private Iterable<PaperCard> planes = null;
    private Iterable<PaperCard> conspiracies = null;
    private Iterable<PaperCard> attractions = null;
    private Iterable<PaperCard> contraptions = null;
    private Iterable<PaperCard> stickerSheets = null;
    private List<PaperCard> commanders = Lists.newArrayList();
    private List<PaperCard> vanguardAvatars = null;
    private PaperCard planeswalker = null;
    private int teamNumber = -1; // members of teams with negative id will play FFA.
    private Integer id = null;
    private boolean randomFoil = false;
    private boolean enableETBCountersEffect = false;
    private final List<List<String>> startGameScripts = Lists.newArrayList();

    public RegisteredPlayer(Deck deck0) {
        originalDeck = deck0;
        restoreDeck();
    }

    public final Integer getId() {
        return id;
    }
    public final void setId(Integer id0) {
        id = id0;
    }

    public final Deck getDeck() {
        return currentDeck;
    }

    public final int getStartingLife() {
        return startingLife;
    }
    public final void setStartingLife(int startingLife) {
        this.startingLife = startingLife;
    }

    public final int getManaShards() {
        return manaShards;
    }
    public final void setManaShards(int manaShards) {
        this.manaShards = manaShards;
    }

    public boolean hasEnableETBCountersEffect() {
        return enableETBCountersEffect;
    }
    public void setEnableETBCountersEffect(boolean value) {
        enableETBCountersEffect = value;
    }

    public final Iterable<? extends IPaperCard> getCardsOnBattlefield() {
        return extraCardsOnBattlefield == null ? EmptyList : extraCardsOnBattlefield;
    }
    public final Iterable<? extends IPaperCard> getExtraCardsInCommandZone() {
        return extraCardsInCommandZone == null ? EmptyList : extraCardsInCommandZone;
    }

    public final void addExtraCardsOnBattlefield(Iterable<IPaperCard> extraCardsonTable) {
        if (this.extraCardsOnBattlefield == null)
            this.extraCardsOnBattlefield = extraCardsonTable;
        else
            this.extraCardsOnBattlefield = Iterables.concat(this.extraCardsOnBattlefield, extraCardsonTable);
    }
    public final void addExtraCardsInCommandZone(Iterable<IPaperCard> extraCardsInCommandZone) {
        if (this.extraCardsInCommandZone == null)
            this.extraCardsInCommandZone = extraCardsInCommandZone;
        else
            this.extraCardsInCommandZone = Iterables.concat(this.extraCardsInCommandZone, extraCardsInCommandZone);
    }
    public final List<List<String>> getStartGameScripts() {
        return startGameScripts;
    }
    /** Card-script lines run after mulligans. A line {@code SVar:Name:Value} sets an SVar the other lines can use, every other line is an ability. */
    public final void addStartGameScript(List<String> script) {
        startGameScripts.add(script);
    }

    public int getStartingHand() {
        return startingHand;
    }
    public void setStartingHand(int startingHand0) {
        this.startingHand = startingHand0;
    }

    public Iterable<? extends IPaperCard> getSchemes() {
        return schemes == null ? EmptyList : schemes;
    }

    public Iterable<PaperCard> getPlanes() {
        return planes == null ? EmptyList : planes;
    }
    public void setPlanes(Iterable<PaperCard> planes0) {
        planes = planes0;
    }

    public Iterable<PaperCard> getConspiracies() {
        return conspiracies == null ? EmptyList : conspiracies;
    }
    public void assignConspiracies() {
        if (currentDeck.has(DeckSection.Conspiracy)) {
            conspiracies = currentDeck.get(DeckSection.Conspiracy).toFlatList();
        }
    }

    public int getTeamNumber() {
        return teamNumber;
    }
    public void setTeamNumber(int teamNumber0) {
        this.teamNumber = teamNumber0;
    }

    public static RegisteredPlayer forCommander(final Deck deck) {
        RegisteredPlayer start = new RegisteredPlayer(deck);
        start.commanders = deck.getCommanders();
        start.setStartingLife(40);
        return start;
    }

    public static RegisteredPlayer forVariants(final int playerCount,
    		final Set<GameType> appliedVariants, final Deck deck,	              //General vars
    		final Iterable<PaperCard> schemes, final boolean playerIsArchenemy,   //Archenemy specific vars
    		final Iterable<PaperCard> planes, final CardPool vanguardAvatar) {   //Planechase and Vanguard
    	RegisteredPlayer start = new RegisteredPlayer(deck);
    	if (appliedVariants.contains(GameType.Archenemy) && playerIsArchenemy) {
    		start.setStartingLife(40); // 904.5: The Archenemy has 40 life.
    		start.schemes = schemes;
    	}
    	if (appliedVariants.contains(GameType.ArchenemyRumble)) {
    		start.setStartingLife(40);
    		start.schemes = schemes;
    	}
        if (appliedVariants.contains(GameType.TwoHeadedGiant)) {
            // with Commander, 40 and the +20 below give the 60 that the format page sets, which the CR does not
            start.setStartingLife(appliedVariants.contains(GameType.Commander) ? 40 : 30); // 810.4: each team has a shared life total, which starts at 30 life
        }
    	if (appliedVariants.contains(GameType.Commander)) {
            start.commanders = deck.getCommanders();
            start.setStartingLife(start.getStartingLife() + 20); // 903.7: ...each player sets his or her life total to 40
		                                                         // Modified for layering of variants to life +20
    	}
        if (appliedVariants.contains(GameType.Oathbreaker)) {
            start.commanders = deck.getCommanders();
        }
    	if (appliedVariants.contains(GameType.TinyLeaders)) {
            start.commanders = deck.getCommanders();
            start.setStartingLife(start.getStartingLife() + 5);
        }
        if (appliedVariants.contains(GameType.TinyLeadersReborn)) {
            start.commanders = deck.getCommanders();
            start.setStartingLife(20); // TLR 906.6
        }
        if (appliedVariants.contains(GameType.DuelCommander)) {
            start.commanders = deck.getCommanders();
            // Duel Commander 401.1: each player begins with 20 life, the base total, so nothing is added
            // (unlike Commander's +20 above); other variants still layer on top of it.
        }
        if (appliedVariants.contains(GameType.Brawl)) {
            start.commanders = deck.getCommanders();
            if (playerCount == 2) {
                start.setStartingLife(start.getStartingLife() + 5);
            } else {
                start.setStartingLife(start.getStartingLife() + 10);
            }
        }
    	if (appliedVariants.contains(GameType.Planechase)) {
            start.planes = planes;
    	}
        if (appliedVariants.contains(GameType.Vanguard) || appliedVariants.contains(GameType.MomirBasic)
                || appliedVariants.contains(GameType.MoJhoSto)) { //fix the crash, if somehow the avatar is null, get it directly from the deck
            start.setVanguardAvatars(vanguardAvatar == null ? deck.get(DeckSection.Avatar).toFlatList() : vanguardAvatar.toFlatList());
        }
    	return start;
    }

    public LobbyPlayer getPlayer() {
        return player;
    }
    public RegisteredPlayer setPlayer(LobbyPlayer player0) {
        this.player = player0;
        return this;
    }

    public List<PaperCard> getCommanders() {
        return commanders;
    }
    public void assignCommander() {
    	commanders = currentDeck.getCommanders();
    }

    public List<PaperCard> getVanguardAvatars() {
        return vanguardAvatars;
    }
    public void assignVanguardAvatar() {
        CardPool section = currentDeck.get(DeckSection.Avatar);
        setVanguardAvatars(section == null ? null : section.toFlatList());
    }
    private void setVanguardAvatars(List<PaperCard> vanguardAvatars0) {
        vanguardAvatars = vanguardAvatars0;
        if (vanguardAvatars == null) { return; }
        for (PaperCard avatar: vanguardAvatars) {
            setStartingLife(getStartingLife() + avatar.getRules().getLife());
            setStartingHand(getStartingHand() + avatar.getRules().getHand());
        }
    }

    public PaperCard getPlaneswalker() {
        return planeswalker;
    }
    public void setPlaneswalker(PaperCard planeswalker0) {
        planeswalker = planeswalker0;
        if (planeswalker != null) {
            currentDeck.getMain().remove(planeswalker); //ensure planeswalker removed from main deck
        }
    }

    public Iterable<PaperCard> getAttractions() {
        return attractions;
    }
    private void assignAttractions() {
        attractions = currentDeck.has(DeckSection.Attractions)
                ? currentDeck.get(DeckSection.Attractions).toFlatList()
                : EmptyList;
    }

    public Iterable<PaperCard> getContraptions() {
        return contraptions;
    }
    private void assignContraptions() {
        contraptions = currentDeck.has(DeckSection.Contraptions)
                ? currentDeck.get(DeckSection.Contraptions).toFlatList()
                : EmptyList;
    }

    public Iterable<PaperCard> getStickerSheets() {
        return stickerSheets;
    }
    private void assignStickerSheets() {
        stickerSheets = currentDeck.has(DeckSection.Stickers)
                ? currentDeck.get(DeckSection.Stickers).toFlatList()
                : EmptyList;
    }

    public void restoreDeck() {
        currentDeck = (Deck) originalDeck.copyTo(originalDeck.getName());
        assignAttractions();
        assignContraptions();
        assignStickerSheets();
    }

    public boolean useRandomFoil() {
        return randomFoil;
    }
    public void setRandomFoil(boolean useRandomFoil) {
        randomFoil = useRandomFoil;
    }
}
