package forge.web.campaign.quest;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.game.GameType;
import forge.game.GameView;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestEvent;
import forge.gamemodes.quest.QuestEventDraft;
import forge.gamemodes.quest.QuestEventDuel;
import forge.gamemodes.quest.QuestDraftUtils;
import forge.gamemodes.quest.QuestMode;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.data.DeckConstructionRules;
import forge.gamemodes.quest.data.QuestData;
import forge.gamemodes.quest.data.QuestPreferences.QPref;
import forge.gamemodes.quest.io.QuestDataIO;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.util.IHasForgeLog;
import forge.util.Localizer;
import forge.util.storage.IStorage;
import forge.web.WebSession;
import forge.web.campaign.Campaign;
import forge.web.campaign.CampaignCall;
import forge.web.campaign.CampaignSaves;
import forge.web.deck.DeckCatalog;
import forge.web.deck.DeckEditor;
import forge.web.deck.DeckFacts;
import forge.web.deck.DeckStore;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.CampaignProtocol.*;
import forge.web.protocol.Commands;
import forge.web.protocol.Commands.Handler;
import forge.web.protocol.FromBrowser.CatalogueQuery;
import forge.web.protocol.QuestProtocol.*;
import forge.web.protocol.ToBrowser.*;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static forge.web.campaign.CampaignCall.inSave;
import static forge.web.campaign.CampaignCall.onShelf;

/** Quest mode as one session plays it: its saves and its commands. The quest itself is Forge's, with one per process, so this holds only what the session knows that the save does not. */
public final class QuestGame implements Campaign, IHasForgeLog {
    public static final String MODE = "quest";

    /** The duels on offer, or null when they have to be drawn. Kept so that an index the browser sends back names the duel it was shown. */
    private List<QuestEventDuel> duels;
    /** What matches, prizes and purchases gave that the browser has not shown yet. */
    private final List<RewardStep> rewards = new ArrayList<>();
    private volatile QuestMatch match;
    /** The result of the game just ended, while its match is still open. */
    private volatile CampaignResult result;

    @Override
    public QuestSaves saves() {
        final List<QuestSave> rows = new ArrayList<>();
        FModel.getQuest().readSaves().forEach((file, data) -> rows.add(row(data, new File(ForgeConstants.QUEST_SAVE_DIR, file))));
        rows.sort(Comparator.comparing(QuestSave::name, String.CASE_INSENSITIVE_ORDER));
        return new QuestSaves(rows, current());
    }

    private static QuestSave row(final QuestData data, final File file) {
        final Localizer text = Localizer.getInstance();
        final int difficulty = data.getAchievements().getDifficulty();
        return new QuestSave(data.getName(), data.getMode(),
                difficulty >= 0 && difficulty < NewQuest.DIFFICULTIES.length ? text.getMessage(NewQuest.DIFFICULTIES[difficulty]) : "",
                FModel.getQuest().getRank(data.getAchievements().getLevel()), data.getAchievements().getWin(), data.getAchievements().getLost(),
                data.getAssets().getCardPool().countAll(), data.getAssets().getCredits(),
                data.getWorldId() == null ? text.getMessage("lblNone") : data.getWorldId(),
                data.getWorldId() == null ? null : QuestWorlds.art(FModel.getWorlds().get(data.getWorldId())), CampaignSaves.savedOn(file));
    }

    /** The quest played last, if its file is still there. */
    private static String current() {
        final String file = FModel.getQuestPreferences().getPref(QPref.CURRENT_QUEST);
        final String name = file.endsWith(".dat") ? file.substring(0, file.length() - ".dat".length()) : null;
        return file(name) == null ? null : name;
    }

    private static File file(final String name) {
        final File file = new File(ForgeConstants.QUEST_SAVE_DIR, name + ".dat");
        return name != null && file.isFile() && CampaignSaves.isSaveNamed(ForgeConstants.QUEST_SAVE_DIR, file, name + ".dat") ? file : null;
    }

    /** The save with this name, or null when there is none or it cannot be read. */
    public static QuestData find(final String name) {
        final File file = file(name);
        if (file == null) {
            return null;
        }
        // The quest Forge has open is changed through its own model
        if (name.equals(FModel.getQuest().getName())) {
            return FModel.getQuest().getLoadedQuest();
        }
        try {
            return QuestDataIO.loadData(file);
        } catch (final IOException e) {
            netLog.warn("Could not read the quest {}: {}", file, e.getMessage());
            return null;
        }
    }

    @Override
    public void cardsShown(final String title, final List<PaperCard> cards) {
        rewards.add(QuestShop.reveal(title, cards));
    }

    @Override
    public String open(final String save) {
        final QuestData data = find(save);
        if (data == null) {
            return null;
        }
        FModel.getQuest().load(data);
        data.setAsCurrent();
        reset();
        return data.getName();
    }

    /** Forgets what belongs to the quest that was open before. Its rewards are already saved. */
    private void reset() {
        duels = null;
        rewards.clear();
        QuestUtil.setEvent(null);
    }

    @Override
    public String rename(final String name, final String to) {
        final QuestData data = find(name);
        if (data == null) {
            return null;
        }
        final String clean = CampaignSaves.cleanName(to);
        final String problem = QuestUtil.getNameProblem(clean);
        if (problem == null) {
            data.rename(clean);
        }
        return problem;
    }

    @Override
    public void delete(final String name) {
        final QuestData data = find(name);
        if (data == null) {
            return;
        }
        if (data == FModel.getQuest().getLoadedQuest()) {
            FModel.getQuest().load(null);
        }
        data.delete();
    }

    @Override
    public List<Record> page() {
        return List.of(QuestPages.bar(), duelsPage(), QuestPages.decks());
    }

    private QuestDuels duelsPage() {
        return QuestPages.duels(duels());
    }

    private List<QuestEventDuel> duels() {
        if (duels == null) {
            final List<QuestEventDuel> made = FModel.getQuest().getDuelsManager().generateDuels();
            duels = made == null ? List.of() : made;
        }
        return duels;
    }

    @Override
    public Reward reward() {
        return rewards.isEmpty() ? null : new Reward(List.copyOf(rewards));
    }

    private void sendReward(final BrowserChannel channel) {
        if (!rewards.isEmpty()) {
            channel.send(reward());
        }
    }

    @Override
    public void claim(final Host host) {
        rewards.clear();
    }

    private void fight(final QuestEvent event, final Host host) {
        QuestUtil.setEvent(event);
        if (QuestUtil.canStartGame()) {
            play(new QuestBattle(event, rewards), host);
        } else {
            QuestUtil.setEvent(null);
        }
    }

    /** Starts the player's next tournament match. Returns why it cannot, or null. */
    private String nextMatch(final Host host) {
        final QuestEventDraft draft = FModel.getQuest().getAchievements().getCurrentDraft();
        if (draft == null || !draft.isStarted() || !draft.playerHasMatchesLeft()) {
            return null;
        }
        final String illegal = QuestDraftUtils.getDeckLegality();
        if (illegal == null) {
            play(new QuestTournamentMatch(draft), host);
        }
        return illegal;
    }

    private void play(final QuestMatch next, final Host host) {
        match = next;
        next.start(host, () -> match = null);
    }

    @Override
    public CampaignResult gameOver(final GameView hostGame) {
        result = match == null || hostGame == null ? null : match.gameOver(hostGame);
        return result;
    }

    @Override
    public void resultSent() {
        match.resultSent();
    }

    @Override
    public CampaignResult result() {
        return result;
    }

    @Override
    public void left(final String choice) {
        if (match != null) {
            match.left();
        }
        match = null;
        result = null;
        duels = null;
    }

    @Override
    public CataloguePage cards(final CatalogueQuery q) {
        return QuestShop.cards(q);
    }

    @Override
    public Trading trading() {
        return QuestShop.trading();
    }

    @Override
    public String trade(final String source, final List<TradePick> picks) {
        return QuestShop.trade(source, picks);
    }

    @Override
    public CampaignStats stats(final String scope) {
        return QuestPages.stats();
    }

    @Override
    public CampaignPrefs prefs(final String problem) {
        return QuestPrefs.PREFS.page(FModel.getQuestPreferences(), "lblQuestPreferences", "lblWebQuestPrefsShared", problem);
    }

    @Override
    public String setPref(final String key, final String value) {
        return QuestPrefs.PREFS.set(FModel.getQuestPreferences(), key, value);
    }

    /** What the deck editor builds a quest deck from: the quest's cards, with every printing counted, and a sideboard of its own. */
    private static DeckEditor.Collection collection() {
        return new DeckEditor.Collection(FModel.getQuest().getName(), () -> {
            final CardPool owned = new CardPool();
            owned.addAll(FModel.getQuest().getCards().getCardpool());
            return owned;
        }, card -> FModel.getQuest().getCards().isNew(card), () -> {
            FModel.getQuest().getCards().resetNewList();
            FModel.getQuest().save();
        }, deck -> FModel.getQuest().getAvailableLandSets(), () -> FModel.getQuest().save(), false, null);
    }

    private static GameType deckType() {
        return FModel.getQuest().getDeckConstructionRules() == DeckConstructionRules.Commander ? GameType.Commander : GameType.Quest;
    }

    private static String deckNameProblem(final String name) {
        final String problem = DeckStore.nameProblem(name);
        if (problem != null) {
            return problem;
        }
        return FModel.getQuest().getMyDecks().contains(name.trim()) ? Localizer.getInstance().getMessage("lblWebEditorNameTaken", name.trim()) : null;
    }

    /** A tournament step. The bar and the tournaments page are sent again after it. The step returns why it failed, or null. */
    private interface Step<T> {
        String run(CampaignCall<QuestGame> call, T command);
    }

    private static <T extends Record> Handler<CampaignCall<QuestGame>, T> tournament(final Step<T> step) {
        return inSave((c, ch, command) -> {
            final String problem = step.run(c, command);
            if (problem != null) {
                ch.send(new Notice(problem, null, true));
            }
            ch.send(QuestPages.bar());
            ch.send(QuestTournaments.page());
            c.game().sendReward(ch);
        });
    }

    /** A change to the world. It brings new opponents, and may change the shop, the bar and every list. */
    private static <T extends Record> Handler<CampaignCall<QuestGame>, T> newWorld(final Runnable change) {
        return inSave((c, ch, command) -> {
            change.run();
            c.game().duels = null;
            c.game().page().forEach(ch::send);
            ch.send(QuestPages.challenges());
            c.game().sendReward(ch);
        });
    }

    public static final Commands<CampaignCall<QuestGame>> COMMANDS = new Commands<CampaignCall<QuestGame>>()
            .on(QuestPlain.questOptions, onShelf((c, ch, q) -> ch.send(NewQuest.options())))
            .on(QuestCreate.class, onShelf((c, ch, create) -> {
                final Localizer text = Localizer.getInstance();
                final String problem = NewQuest.create(create, () -> ch.send(new Notice(text.getMessage("lblExcludedSets"),
                        text.getMessage("lblStarterDeckChangedByExclusions"), false)));
                if (problem != null) {
                    ch.send(WebSession.error(problem));
                    return;
                }
                c.game().reset();
                c.host().opened(FModel.getQuest().getName());
            }))
            .on(QuestDeckNew.class, inSave((c, ch, n) -> {
                final String name = n.name();
                final String problem = name == null ? DeckStore.nameProblem("") : deckNameProblem(name);
                if (problem != null) {
                    ch.send(WebSession.error(problem));
                    return;
                }
                // Stored at once, so the deck appears on the Decks page even if no card is added
                final Deck deck = new Deck(name.trim());
                FModel.getQuest().getMyDecks().add(deck);
                FModel.getQuest().save();
                c.host().decks().openCollectionDeck(deck, new DeckEditor.Stored(FModel.getQuest().getMyDecks()), deckType(), collection(), true, ch);
                ch.send(c.game().duelsPage());
                ch.send(QuestPages.decks());
            }))
            .on(QuestDeckRename.class, inSave((c, ch, rename) -> {
                final IStorage<Deck> decks = FModel.getQuest().getMyDecks();
                final Deck deck = rename.deck() == null ? null : decks.get(rename.deck());
                final String problem = deck == null || rename.to() == null ? DeckStore.nameProblem("") : deckNameProblem(rename.to());
                if (problem != null) {
                    ch.send(WebSession.error(problem));
                    return;
                }
                final boolean wasCurrent = deck.getName().equals(FModel.getQuest().getCurrentDeck());
                decks.delete(deck.getName());
                deck.setName(rename.to().trim());
                decks.add(deck);
                if (wasCurrent) {
                    FModel.getQuest().setCurrentDeck(deck.getName());
                }
                FModel.getQuest().save();
                ch.send(c.game().duelsPage());
                ch.send(QuestPages.decks());
            }))
            .on(QuestDeckCommand.class, inSave(QuestGame::deckCommand))
            .on(QuestDuel.class, inSave((c, ch, d) -> {
                final List<QuestEventDuel> offered = c.game().duels();
                if (d.index() >= 0 && d.index() < offered.size()) {
                    c.game().fight(offered.get(d.index()), c.host());
                }
            }))
            .on(QuestChallenge.class, inSave((c, ch, challenge) -> {
                if (FModel.getQuest().getAchievements().getCurrentChallenges().contains(challenge.id())) {
                    c.game().fight(FModel.getQuest().getChallenges().get(challenge.id()), c.host());
                }
            }))
            .on(QuestEnter.class, tournament((c, e) -> QuestTournaments.enter(e.title(), c.host())))
            .on(QuestPlain.questTournamentStart, tournament((c, s) -> QuestTournaments.start()))
            .on(QuestPlain.questTournamentNext, tournament((c, n) -> c.game().nextMatch(c.host())))
            .on(QuestPlain.questToken, tournament((c, t) -> {
                QuestTournaments.spendToken();
                return null;
            }))
            .on(QuestPlain.questTournamentLeave, tournament((c, l) -> {
                QuestTournaments.leave(c.game().rewards);
                return null;
            }))
            .on(QuestPlain.questTravel, newWorld(QuestUtil::travelWorld))
            .on(QuestPlain.questUnlock, newWorld(() -> {
                if (FModel.getQuest().canUnlockSets()) {
                    QuestUtil.chooseAndUnlockEdition();
                }
            }))
            .on(QuestPlain.questTournamentDeck, inSave((c, ch, d) -> QuestTournaments.openDeck(c.host(), ch)))
            .on(QuestPlain.questTournaments, inSave((c, ch, q) -> ch.send(QuestTournaments.page())))
            .on(QuestPlain.questChallenges, inSave((c, ch, q) -> ch.send(QuestPages.challenges())))
            .on(QuestStall.class, inSave((c, ch, stall) -> ch.send(QuestShop.bazaar(stall.name()))))
            .on(QuestBuy.class, inSave((c, ch, buy) -> {
                final String problem = QuestShop.buy(buy.stall(), buy.item());
                if (problem != null) {
                    ch.send(new Notice(problem, null, false));
                }
                // A pet or a charm changes what the Duels page offers
                ch.send(QuestPages.bar());
                ch.send(c.game().duelsPage());
                ch.send(QuestShop.bazaar(buy.stall()));
            }))
            .on(QuestPlain.questZeppelin, inSave((c, ch, z) -> {
                FModel.getQuest().launchZeppelin();
                ch.send(QuestPages.challenges());
            }))
            // The Duels page is sent after a refusal too, so the page's control shows the current choice
            .on(QuestPet.class, inSave((c, ch, pet) -> {
                // The plant's slot takes only the plant, as desktop's switch sets it. A pet must be one the quest owns
                final boolean owned = pet.name() == null || FModel.getQuest().getPetsStorage().getAvaliablePets(pet.slot(), FModel.getQuest().getAssets())
                        .stream().anyMatch(p -> p.getName().equals(pet.name()));
                if (pet.slot() >= 0 && pet.slot() < QuestController.MAX_PET_SLOTS && owned) {
                    FModel.getQuest().selectPet(pet.slot(), pet.name());
                    FModel.getQuest().save();
                }
                ch.send(c.game().duelsPage());
            }))
            .on(QuestMatchLength.class, inSave((c, ch, length) -> {
                if (FModel.getQuest().getMode() == QuestMode.Fantasy && FModel.getQuest().getMatchLengths().contains(length.games())) {
                    FModel.getQuest().setMatchLength(String.valueOf(length.games()));
                    FModel.getQuest().save();
                }
                ch.send(c.game().duelsPage());
            }));

    /** A deck's own commands, from the Decks page. */
    private static void deckCommand(final CampaignCall<QuestGame> c, final BrowserChannel channel, final QuestDeckCommand command) {
        final IStorage<Deck> decks = FModel.getQuest().getMyDecks();
        final Deck deck = command.deck() == null ? null : decks.get(command.deck());
        if (deck == null) {
            return;
        }
        switch (command.t()) {
            case questDeckCurrent -> FModel.getQuest().setCurrentDeck(deck.getName());
            case questDeckView -> {
                channel.send(new DeckDetailsMessage(DeckCatalog.campaignDeck("quest:" + deck.getName(), deck.getName(),
                        QuestUtil.getDeckConformanceProblemsBeforeGame(deck), DeckFacts.colors(deck), deck)));
                return;
            }
            case questDeckEdit -> {
                c.host().decks().openCollectionDeck(deck, new DeckEditor.Stored(decks), deckType(), collection(), true, channel);
                return;
            }
            case questDeckDelete -> {
                decks.delete(deck.getName());
                if (deck.getName().equals(FModel.getQuest().getCurrentDeck())) {
                    FModel.getQuest().setCurrentDeck(QPref.CURRENT_DECK.getDefault());
                }
            }
        }
        FModel.getQuest().save();
        // The Duels page names the deck duels use
        channel.send(c.game().duelsPage());
        channel.send(QuestPages.decks());
    }

    @Override
    public boolean handles(final Record command) {
        return COMMANDS.handles(command);
    }

    @Override
    public void handle(final BrowserChannel channel, final Record command, final String save, final Host host) {
        COMMANDS.run(new CampaignCall<>(this, save, host), channel, command);
    }
}
