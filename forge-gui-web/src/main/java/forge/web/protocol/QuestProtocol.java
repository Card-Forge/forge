package forge.web.protocol;

import forge.gamemodes.quest.QuestMode;
import forge.gamemodes.quest.StartingPoolPreferences.PoolType;
import forge.gamemodes.quest.StartingPoolType;
import forge.web.protocol.MessageJson.Command;
import forge.web.protocol.MessageJson.Message;
import forge.web.protocol.MessageJson.Nullable;

import java.util.List;

/** Quest's messages in both directions. */
public final class QuestProtocol {
    private QuestProtocol() {
    }

    /**
     * Quest commands that are only their name. questOptions asks what a new quest may start with, and questChallenges and questTournaments
     * ask for those pages. questZeppelin draws the challenges again, once between two matches. questToken spends a draft token,
     * questTravel moves to another world and questUnlock unlocks a set, and for each of these the host asks which one.
     * The rest are about the entered tournament: start it, play the player's next match, open its deck, or leave it, which collects its prizes once it has started.
     */
    public enum QuestPlain {
        questOptions, questChallenges, questTournaments, questZeppelin, questToken, questTravel, questUnlock,
        questTournamentStart, questTournamentNext, questTournamentDeck, questTournamentLeave
    }

    @Command
    public record QuestBare(QuestPlain t) {
    }

    /** Chooses a quest pet for a slot. The plant uses slot 0. A null name chooses no pet. */
    @Command("questPet")
    public record QuestPet(int slot, @Nullable String name) {
    }

    @Command("questMatchLength")
    public record QuestMatchLength(int games) {
    }

    public enum QuestDeckAction { questDeckCurrent, questDeckView, questDeckEdit, questDeckDelete }

    /** An action on a quest deck, by name: make it the deck duels use, ask for its list, open it in the editor, or delete it. */
    @Command
    public record QuestDeckCommand(QuestDeckAction t, String deck) {
    }

    /** Makes an empty quest deck with the given name and opens it in the editor. */
    @Command("questDeckNew")
    public record QuestDeckNew(String name) {
    }

    @Command("questDeckRename")
    public record QuestDeckRename(String deck, String to) {
    }

    /**
     * A new quest. Its formats and its deck are given by name, and deck is a precon's name when the pool is Precon. colors are the starting pool's colours as WUBRGC letters.
     * Without prizes, the cards won come from the starting pool's sets.
     */
    @Command("questCreate")
    public record QuestCreate(String name, int difficulty, QuestMode mode, boolean commander, String world, StartingPoolType pool, @Nullable String format,
            @Nullable String deck, PoolType poolType, String colors, boolean artifacts, boolean completeSet,
            boolean duplicates, int boosters, @Nullable StartingPoolType prizes, @Nullable String prizeFormat, boolean allowUnlocks) {
    }

    /** Opens a stall of the bazaar. With no name, it opens the first stall. */
    @Command("questStall")
    public record QuestStall(@Nullable String name) {
    }

    @Command("questBuy")
    public record QuestBuy(String stall, String item) {
    }

    @Command("questChallenge")
    public record QuestChallenge(String id) {
    }

    /** Enters a tournament on offer, by its title. This pays its fee and opens its draft. */
    @Command("questEnter")
    public record QuestEnter(String title) {
    }

    /** Fights a duel from the Duels page, by its index in the list sent to that page. */
    @Command("questDuel")
    public record QuestDuel(int index) {
    }

    /** A saved quest: its mode, difficulty and rank, its record, cards and credits, its world and the world's picture, and when it was saved. */
    public record QuestSave(String name, @Nullable QuestMode mode, String difficulty, String rank, int wins, int losses, int cards, long credits,
            String world, @Nullable String art, @Nullable String saved) {
    }

    /** The saved quests, and the one played last. */
    @Message("questSaves")
    public record QuestSaves(List<QuestSave> saves, @Nullable String current) {
    }

    /** A duel on offer: its index in the list, which the browser sends back, and a card from the opponent's deck to show as its picture. */
    public record QuestDuelRow(int index, String title, int difficulty, String description, String colors, @Nullable String face, boolean random) {
    }

    /** A pet slot's choice: the owned pets by name, and the one chosen, or null for none. */
    public record QuestPetChoice(int slot, List<String> pets, @Nullable String chosen) {
    }

    /** The Duels page: whether the quest is in Fantasy mode, the duels, the player's record, the line about the next challenge, the pets, the match lengths the charms allow, and the world's name, picture and sets. worldGenerated is as in QuestWorldRow. */
    @Message("questDuels")
    public record QuestDuels(boolean fantasy, List<QuestDuelRow> duels, int wins, int losses, int streak, int bestStreak, @Nullable String nextChallenge,
            List<QuestPetChoice> pets, List<Integer> matchLengths, int matchLength, String deck, @Nullable String deckProblem, boolean canUnlock,
            String world, boolean worldGenerated, @Nullable String art, List<String> sets) {
    }

    /** A quest deck: its picture, colours and size, why it cannot be played if it cannot, and whether duels use it. */
    public record QuestDeckRow(String name, @Nullable String image, String colors, int size, int sideboard, @Nullable String problem, boolean current) {
    }

    @Message("questDecks")
    public record QuestDecks(List<QuestDeckRow> decks) {
    }

    /** A challenge on offer: its terms as set in its file, the cards each side starts with in play, whether the challenge supplies the player's deck, and whether pets and other bazaar items count in it. cardReward is how many cards it can pay. */
    public record QuestChallengeRow(String id, String title, int difficulty, String description, @Nullable String face, int aiLife, @Nullable Integer humanLife,
            int credits, int cardReward, boolean repeatable, List<String> humanCards, List<String> aiCards, boolean fixedDeck, boolean useBazaar) {
    }

    /** The Challenges page: the challenges, how many the wins allow at once, the line about the next one, and the zeppelin. */
    @Message("questChallenges")
    public record QuestChallenges(List<QuestChallengeRow> challenges, int max, @Nullable String nextIn, boolean zeppelin, boolean zeppelinUsed) {
    }

    /** A bazaar stall: its name, which the browser sends back, the merchant's name, a line of text about it, and its skin icon. */
    public record QuestStallRow(String name, String displayName, String fluff, String icon) {
    }

    /**
     * Something at a stall: a skin icon or a card to show it, its price, its level and highest level, and for a pet, what it does now, what the next level gives and how it changes.
     * pays is what the stall pays for it, or -1 for an item that is bought.
     */
    public record QuestItemRow(String name, String description, @Nullable String icon, @Nullable String card, int price, int level, int maxLevel,
            @Nullable String now, @Nullable String next, @Nullable String upgrade, int pays) {
    }

    /** The bazaar: its stalls, the one open, and what that stall sells. */
    @Message("questBazaar")
    public record QuestBazaar(List<QuestStallRow> stalls, @Nullable String stall, List<QuestItemRow> items) {
    }

    /** How often the player finished a tournament in a place, from first to fourth. */
    public record QuestPlacing(String place, int times) {
    }

    /** A tournament on offer: its title, which the browser sends back, the packs drafted by set name with a picture of each, and its fee. */
    public record QuestTournamentRow(String title, List<String> packs, List<String> packImages, int fee) {
    }

    /** Whether a seat's holder still has to play from it, went on to the next round, or lost there. */
    public enum SeatState { open, won, out }

    /** A place in the bracket. name is the AI player who holds it, or null for the player and while undecided. */
    public record QuestSeat(@Nullable String name, boolean you, SeatState state) {
    }

    /** The entered tournament. rounds go from the first eight seats to the winner. next is the player's next opponent while the player has a match left, or empty when not yet known. placing is the player's placing so far. drafted says whether its draft was finished into a pool. */
    public record QuestBracket(String title, List<List<QuestSeat>> rounds, @Nullable String next, String placing, boolean started, boolean drafted) {
    }

    /** The Tournaments page: the tournaments on offer while none is entered, the tokens to make one, the past placings, and the entered one. */
    @Message("questTournaments")
    public record QuestTournaments(List<QuestTournamentRow> offered, int tokens, List<QuestPlacing> placings, @Nullable QuestBracket bracket) {
    }

    /** A difficulty and what a quest started at it gets: credits, and the starting pool's commons, uncommons and rares. */
    public record QuestDifficultyRow(String name, int credits, int commons, int uncommons, int rares) {
    }

    /** A world a quest can start in. ownSets means its own sets make the starting pool. generated means its duels were generated from decks found online, not made by hand. */
    public record QuestWorldRow(String name, boolean ownSets, boolean generated) {
    }

    /** What the new-quest form offers. The lists of formats and decks are by name. */
    @Message("questOptions")
    public record QuestOptions(List<QuestWorldRow> worlds, String commanderWorld, List<String> sanctioned, List<String> casual, List<String> precons,
            List<String> sealedDecks, List<String> draftDecks, List<String> cubes, List<QuestDifficultyRow> difficulties) {
    }
}
