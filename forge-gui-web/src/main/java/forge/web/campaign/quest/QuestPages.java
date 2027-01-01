package forge.web.campaign.quest;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckProxy;
import forge.deck.DeckSection;
import forge.gamemodes.quest.QuestController;
import forge.gamemodes.quest.QuestEventChallenge;
import forge.gamemodes.quest.QuestEventDuel;
import forge.gamemodes.quest.QuestMode;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.QuestWorld;
import forge.gamemodes.quest.bazaar.QuestItemType;
import forge.gamemodes.quest.bazaar.QuestPetController;
import forge.gamemodes.quest.data.QuestAchievements;
import forge.gamemodes.quest.data.QuestAssets;
import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.deck.DeckFacts;
import forge.web.protocol.CampaignProtocol.*;
import forge.web.protocol.QuestProtocol.*;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** The open quest as its pages show it: the bar, the duels, the challenges, the decks and the statistics. */
final class QuestPages {
    private static final String[] PLACES = {"lbl1stPlace", "lbl2ndPlace", "lbl3rdPlace", "lbl4thPlace"};

    private QuestPages() {
    }

    private static int credits(final QuestAssets assets) {
        return (int) Math.min(Integer.MAX_VALUE, assets.getCredits());
    }

    private static String nextChallenge(final int wins) {
        final Localizer text = Localizer.getInstance();
        return wins == 0 ? text.getMessage("lblnextChallengeInWins0") : wins == 1 ? text.getMessage("lblnextChallengeInWins1")
                : text.getMessage("lblnextChallengeInWins2").replace("%n", String.valueOf(wins));
    }

    static QuestDecks decks() {
        final String current = FModel.getQuest().getCurrentDeck();
        final List<QuestDeckRow> rows = new ArrayList<>();
        for (final Deck deck : FModel.getQuest().getMyDecks()) {
            final CardPool side = deck.get(DeckSection.Sideboard);
            rows.add(new QuestDeckRow(deck.getName(), cover(deck), DeckFacts.colors(deck), deck.getMain().countAll(), side == null ? 0 : side.countAll(),
                    QuestUtil.getDeckConformanceProblemsBeforeGame(deck), deck.getName().equals(current)));
        }
        rows.sort(Comparator.comparing(QuestDeckRow::name, String.CASE_INSENSITIVE_ORDER));
        return new QuestDecks(rows);
    }

    static QuestDuels duels(final List<QuestEventDuel> offered) {
        final QuestController quest = FModel.getQuest();
        final Localizer text = Localizer.getInstance();
        final List<QuestDuelRow> rows = new ArrayList<>();
        for (int i = 0; i < offered.size(); i++) {
            final QuestEventDuel duel = offered.get(i);
            // The random opponent is a surprise, so none of its deck is shown
            final boolean random = !duel.showDifficulty();
            rows.add(new QuestDuelRow(i, duel.getTitle(), random ? 0 : duel.getDifficulty().ordinal() + 1, description(duel.getDescription()),
                    random ? "" : DeckFacts.colors(duel.getEventDeck()), random ? null : cover(duel.getEventDeck()), random));
        }
        final QuestAchievements record = quest.getAchievements();
        final boolean fantasy = quest.getMode() == QuestMode.Fantasy;
        final List<QuestPetChoice> pets = new ArrayList<>();
        final List<Integer> lengths = new ArrayList<>();
        String next = null;
        // Pets, the plant, charms and the next-challenge line are shown only in Fantasy mode, as on desktop
        if (fantasy) {
            for (int slot = 0; slot < QuestController.MAX_PET_SLOTS; slot++) {
                final List<String> owned = quest.getPetsStorage().getAvaliablePets(slot, quest.getAssets()).stream().map(QuestPetController::getName).toList();
                if (!owned.isEmpty()) {
                    pets.add(new QuestPetChoice(slot, owned, quest.getSelectedPet(slot)));
                }
            }
            lengths.addAll(quest.getMatchLengths());
            next = nextChallenge(QuestUtil.nextChallengeInWins());
        }
        final Deck deck = QuestUtil.getCurrentDeck();
        final String problem = deck == null ? text.getMessage("lblWebQuestNoDeckLine") : QuestUtil.getDeckLegality(deck);
        final QuestWorld world = quest.getWorld();
        return new QuestDuels(fantasy, rows, record.getWin(), record.getLost(), record.getWinStreakCurrent(), record.getWinStreakBest(), next,
                pets, lengths, quest.getMatchLength(), deck == null ? "" : deck.getName(), problem, quest.canUnlockSets(),
                world == null ? "" : world.getName(), world != null && QuestWorlds.isGenerated(world), QuestWorlds.art(world), QuestWorlds.setNames(world));
    }

    /** Many generated world duels name their source deck file as the description. A player has no use for a path, so it is not shown. */
    private static String description(final String text) {
        return text == null || text.endsWith(".dck") ? "" : text;
    }

    /** The names of a challenge's starting cards. A token is stored as its properties, such as TOKEN;W;1;1;Citizen;Creature. */
    private static List<String> names(final List<String> extraCards) {
        return extraCards.stream().map(card -> QuestUtil.readExtraCard(card).getName()).toList();
    }

    /** The card the deck lists show for a deck. */
    static String cover(final Deck deck) {
        final PaperCard card = new DeckProxy(deck, null, null, null).getCoverCard();
        return card == null ? null : card.getImageKey(false);
    }

    static CampaignBar bar() {
        final QuestController quest = FModel.getQuest();
        final Localizer text = Localizer.getInstance();
        final List<Balance> balances = new ArrayList<>();
        balances.add(new Balance(QuestRewards.CREDITS, credits(quest.getAssets()), text.getMessage("lblCredits")));
        // Life is bought and lost only in Fantasy mode
        if (quest.getMode() == QuestMode.Fantasy) {
            balances.add(new Balance(FSkinProp.ICO_QUEST_LIFE.name(), quest.getAssets().getLife(quest.getMode()), text.getMessage("lblLife")));
        }
        return new CampaignBar(quest.getName(), quest.getRank(), balances, Map.of());
    }

    /** The challenges on offer. Asking for them draws new ones where there is room, and saves the quest. */
    static QuestChallenges challenges() {
        final QuestController quest = FModel.getQuest();
        final QuestAchievements record = quest.getAchievements();
        final List<QuestChallengeRow> rows = new ArrayList<>();
        quest.regenerateChallenges();
        for (final String id : record.getCurrentChallenges()) {
            final QuestEventChallenge c = quest.getChallenges().get(id);
            if (c == null) {
                continue;
            }
            rows.add(new QuestChallengeRow(c.getId(), c.getTitle(), c.getDifficulty() == null ? 0 : c.getDifficulty().ordinal() + 1,
                    description(c.getDescription()), cover(c.getEventDeck()), c.getAILife(), c.getHumanLife(), c.getCreditsReward(),
                    c.getCardRewardList() == null ? 0 : c.getCardRewardList().size(),
                    c.isRepeatable(), names(c.getHumanExtraCards()), names(c.getAiExtraCards()), c.getHumanDeck() != null, c.isUseBazaar()));
        }
        // Desktop hides the zeppelin and the next-challenge line in Classic mode, but still offers the challenges
        final boolean fantasy = quest.getMode() == QuestMode.Fantasy;
        final int max = Math.max(rows.size(), quest.getMaxChallenges());
        final int wins = QuestUtil.nextChallengeInWins();
        // With no wins to go and no challenge listed, the quest's world has none to offer
        final String next = fantasy && rows.isEmpty() && wins > 0 ? nextChallenge(wins) : null;
        return new QuestChallenges(rows, max, next, fantasy && quest.getAssets().hasItem(QuestItemType.ZEPPELIN),
                quest.isZeppelinLaunched());
    }

    /** A tournament place from 1 to 4, without the colon its language key ends in. */
    static String place(final int place) {
        return Localizer.getInstance().getMessage(PLACES[place - 1]).replaceFirst(":\\s*$", "");
    }

    static List<QuestPlacing> placings() {
        final QuestAchievements record = FModel.getQuest().getAchievements();
        return IntStream.rangeClosed(1, PLACES.length).mapToObj(p -> new QuestPlacing(place(p), record.getWinsForPlace(p))).toList();
    }

    /** The quest's record, credits and tournament placings, and in Fantasy mode its life. */
    static CampaignStats stats() {
        final QuestController quest = FModel.getQuest();
        final QuestAchievements record = quest.getAchievements();
        final QuestAssets assets = quest.getAssets();
        final Localizer l = Localizer.getInstance();
        final List<Figure> figures = new ArrayList<>(List.of(
                new Figure(l.getMessage("lblWins"), record.getWin(), null),
                new Figure(l.getMessage("lblLosses"), record.getLost(), null),
                new Figure(l.getMessage("lblWinStreak"), record.getWinStreakCurrent(), null),
                new Figure(l.getMessage("lblWebQuestBestStreak"), record.getWinStreakBest(), null),
                new Figure(l.getMessage("lblCredits"), credits(assets), null)));
        if (quest.getMode() == QuestMode.Fantasy) {
            figures.add(new Figure(l.getMessage("lblLife"), assets.getLife(quest.getMode()), null));
        }
        final List<List<String>> placings = placings().stream().map(p -> List.of(p.place(), String.valueOf(p.times()))).toList();
        return new CampaignStats(l.getMessage("lblQuestStatistics"), figures,
                List.of(new StatTable(List.of(l.getMessage("lblPastResults"), l.getMessage("lblWebQuestTimesHead")), placings)), List.of(), null, null);
    }
}
