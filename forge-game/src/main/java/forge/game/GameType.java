package forge.game;

import java.util.EnumSet;
import java.util.Set;
import java.util.function.Function;

import com.google.common.base.Enums;

import forge.StaticData;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.deck.DeckSection;
import forge.game.player.RegisteredPlayer;
import forge.util.Aggregates;
import forge.util.Localizer;

public enum GameType {

    Sealed              (DeckFormat.Limited, true, true, true, "lblSealed", ""),
    Draft               (DeckFormat.Limited, true, true, true, "lblDraft", ""),
    CommanderDraft      (DeckFormat.CommanderDraft, true, true, true, "lblCommanderDraft", "lblCommanderDraftDesc"),
    Winston             (DeckFormat.Limited, true, true, true, "lblWinston", ""),
    Gauntlet            (DeckFormat.Constructed, false, true, true, "lblGauntlet", ""),
    Tournament          (DeckFormat.Constructed, false, true, true, "lblTournament", ""),
    CommanderGauntlet   (DeckFormat.Commander, false, false, false, "lblCommanderGauntlet", "lblCommanderDesc"),
    RogueCommander      (DeckFormat.RogueCommander, true, false, false, "lblRogueCommander", "lblRogueCommanderDesc"),
    Quest               (DeckFormat.QuestDeck, true, true, false, "lblQuest", ""),
    QuestCommander      (DeckFormat.Commander, true, true, false, "lblQuestCommander", ""),
    QuestDraft          (DeckFormat.Limited, true, true, true, "lblQuestDraft", ""),
    PlanarConquest      (DeckFormat.PlanarConquest, true, false, false, "lblPlanarConquest", ""),
    Adventure           (DeckFormat.Adventure, true, false, false, "lblAdventure", ""),
    AdventureEvent      (DeckFormat.Limited, true, true, true, "lblAdventure", ""),
    Puzzle              (DeckFormat.Puzzle, false, false, false, "lblPuzzle", "lblPuzzleDesc"),
    Constructed         (DeckFormat.Constructed, false, true, true, "lblConstructed", ""),
    DeckManager         (DeckFormat.Constructed, false, true, true, "lblDeckManager", ""),
    Vanguard            (DeckFormat.Vanguard, true, true, true, "lblVanguard", "lblVanguardDesc"),
    Commander           (DeckFormat.Commander, false, false, false, "lblCommander", "lblCommanderDesc"),
    Oathbreaker         (DeckFormat.Oathbreaker, false, false, false, "lblOathbreaker", "lblOathbreakerDesc"),
    TinyLeaders         (DeckFormat.TinyLeaders, false, false, false, "lblTinyLeaders", "lblTinyLeadersDesc"),
    Brawl               (DeckFormat.Brawl, false, false, false, "lblBrawl", "lblBrawlDesc"),
    TinyLeadersReborn   (DeckFormat.TinyLeadersReborn, false, false, false, "lblTinyLeadersReborn", "lblTinyLeadersRebornDesc"),
    DuelCommander       (DeckFormat.DuelCommander, false, false, false, "lblDuelCommander", "lblDuelCommanderDesc"),
    Planeswalker        (DeckFormat.PlanarConquest, false, false, true, "lblPlaneswalker", "lblPlaneswalkerDesc"),
    Planechase          (DeckFormat.Planechase, false, false, true, "lblPlanechase", "lblPlanechaseDesc"),
    Archenemy           (DeckFormat.Archenemy, false, false, true, "lblArchenemy", "lblArchenemyDesc"),
    ArchenemyRumble     (DeckFormat.Archenemy, false, false, true, "lblArchenemyRumble", "lblArchenemyRumbleDesc"),
    TwoHeadedGiant      (DeckFormat.Constructed, false, true, true, "lblTwoHeadedGiant", "lblTwoHeadedGiantDesc"),
    MomirBasic          (DeckFormat.Constructed, false, false, false, "lblMomirBasic", "lblMomirBasicDesc", player -> {
        Deck deck = new Deck();
        CardPool mainDeck = deck.getMain();
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Plains"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Island"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Swamp"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Mountain"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Forest"), 12));
        deck.getOrCreate(DeckSection.Avatar).add(StaticData.instance().getVariantCards()
                .getCard("Momir Vig, Simic Visionary Avatar"), 1);
        return deck;
    }),
    MoJhoSto      (DeckFormat.Constructed, false, false, false, "lblMoJhoSto", "lblMoJhoStoDesc", player -> {
        Deck deck = new Deck();
        CardPool mainDeck = deck.getMain();
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Plains"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Island"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Swamp"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Mountain"), 12));
        mainDeck.add(Aggregates.random(StaticData.instance().getCommonCards().getAllCards("Forest"), 12));
        deck.getOrCreate(DeckSection.Avatar).add(StaticData.instance().getVariantCards()
                .getCard("Momir Vig, Simic Visionary Avatar"), 1);
        deck.getOrCreate(DeckSection.Avatar).add(StaticData.instance().getVariantCards()
                .getCard("Jhoira of the Ghitu Avatar"), 1);
        deck.getOrCreate(DeckSection.Avatar).add(StaticData.instance().getVariantCards()
                .getCard("Stonehewer Giant Avatar"), 1);
        return deck;
    });

    private static final EnumSet<GameType> DRAFT_FORMATS = EnumSet.of(Draft, CommanderDraft, QuestDraft, AdventureEvent);

    private final DeckFormat deckFormat;
    private final boolean isCardPoolLimited, canSideboard, addWonCardsMidGame;
    private final String name, englishName, description;
    private final Function<RegisteredPlayer, Deck> deckAutoGenerator;

    GameType(DeckFormat deckFormat0, boolean isCardPoolLimited0, boolean canSideboard0, boolean addWonCardsMidgame0, String name0, String description0) {
        this(deckFormat0, isCardPoolLimited0, canSideboard0, addWonCardsMidgame0, name0, description0, null);
    }
    GameType(DeckFormat deckFormat0, boolean isCardPoolLimited0, boolean canSideboard0, boolean addWonCardsMidgame0, String name0, String description0, Function<RegisteredPlayer, Deck> deckAutoGenerator0) {
        final Localizer localizer = forge.util.Localizer.getInstance();
        deckFormat = deckFormat0;
        isCardPoolLimited = isCardPoolLimited0;
        canSideboard = canSideboard0;
        addWonCardsMidGame = addWonCardsMidgame0;
        name = localizer.getMessage(name0);
        englishName = localizer.getEnglishMessage(name0);
        if (!description0.isEmpty()) {
            description0 = localizer.getMessage(description0);
        }
        description = description0;
        deckAutoGenerator = deckAutoGenerator0;
    }

    /**
     * @return the decksFormat
     */
    public DeckFormat getDeckFormat() {
        return deckFormat;
    }

    public boolean isAutoGenerated() {
        return deckAutoGenerator != null;
    }

    public Deck autoGenerateDeck(RegisteredPlayer player) {
        return deckAutoGenerator.apply(player);
    }

    /**
     * @return the isCardpoolLimited
     */
    public boolean isCardPoolLimited() {
        return isCardPoolLimited;
    }

    /**
     * @return the canSideboard
     */
    public boolean isSideboardingAllowed() {
        return canSideboard;
    }

    public boolean canAddWonCardsMidGame() {
        return addWonCardsMidGame;
    }

    public boolean isDraft() {
        return DRAFT_FORMATS.contains(this);
    }

    public String toString() {
        return name;
    }
    public String getEnglishName() {
        return englishName;
    }

    public String getDescription() {
        return description;
    }

    /**
     * @return the deck sections used by most decks in this game type.
     */
    public EnumSet<DeckSection> getPrimaryDeckSections() {
        return deckFormat.getPrimaryDeckSections();
    }

    /**
     * @return the set of variant card sections that decks for this game type can include.
     */
    public EnumSet<DeckSection> getSupplimentalDeckSections() {
        if(!deckFormat.getPrimaryDeckSections().contains(DeckSection.Main))
            return EnumSet.noneOf(DeckSection.class); //Already an extra deck, like a dedicated Scheme or Planar deck.
        if(deckFormat == DeckFormat.Limited)
            return EnumSet.of(DeckSection.Conspiracy, DeckSection.Contraptions, DeckSection.Attractions,
                    DeckSection.Stickers);
        if(this == Constructed || this == Commander)
            return EnumSet.of(DeckSection.Avatar, DeckSection.Schemes, DeckSection.Planes, DeckSection.Conspiracy,
                    DeckSection.Attractions, DeckSection.Contraptions, DeckSection.Stickers);
        return EnumSet.of(DeckSection.Attractions, DeckSection.Contraptions, DeckSection.Stickers);
    }

    public static GameType smartValueOf(String name) {
        return Enums.getIfPresent(GameType.class, name).orNull();
    }

    public static Set<GameType> listValueOf(final String values) {
        final Set<GameType> result = EnumSet.noneOf(GameType.class);
        for (final String s : values.split(",")) {
            GameType g = GameType.smartValueOf(s);
            if (g != null) {
                result.add(g);
            }
        }
        return result;
    }
}
