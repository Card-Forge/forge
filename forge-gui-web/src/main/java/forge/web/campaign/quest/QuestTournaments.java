package forge.web.campaign.quest;

import forge.card.CardEdition;
import forge.deck.DeckGroup;
import forge.game.GameType;
import forge.gamemodes.limited.BoosterDraft;
import forge.gamemodes.quest.QuestDraftUtils;
import forge.gamemodes.quest.QuestEventDraft;
import forge.gamemodes.quest.QuestEventDraft.QuestDraftFormat;
import forge.gamemodes.quest.QuestEventDraft.QuestDraftPrizes;
import forge.gamemodes.quest.QuestUtil;
import forge.gamemodes.quest.data.QuestAchievements;
import forge.gui.GuiBase;
import forge.gui.util.SGuiChoose;
import forge.gui.util.SOptionPane;
import forge.item.BoosterPack;
import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.WebGuiBase;
import forge.web.campaign.Campaign;
import forge.web.limited.DraftOwner;
import forge.web.protocol.BrowserChannel;
import forge.web.protocol.CampaignProtocol.RewardStep;
import forge.web.protocol.QuestProtocol;
import forge.web.protocol.QuestProtocol.*;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Quest's draft tournaments: the page that lists them, entering one and drafting its deck, its bracket and its prizes. Each match is a QuestTournamentMatch. */
final class QuestTournaments {
    private QuestTournaments() {
    }

    /** The tournaments on offer, or the entered one with its bracket. Expired offers are replaced, as on desktop's screen. */
    static QuestProtocol.QuestTournaments page() {
        final QuestAchievements record = FModel.getQuest().getAchievements();
        if (record.getCurrentDraft() == null) {
            record.generateDrafts();
        }
        final QuestEventDraft entered = record.getCurrentDraft();
        final List<QuestTournamentRow> offered = new ArrayList<>();
        if (entered == null) {
            for (final QuestEventDraft d : record.getDraftEvents()) {
                final List<CardEdition> sets = Arrays.stream(d.getBoosterConfiguration()).map(FModel.getMagicDb().getEditions()::get).toList();
                offered.add(new QuestTournamentRow(d.getTitle(), sets.stream().map(CardEdition::getName).toList(),
                        sets.stream().map(WebGuiBase::boosterImage).toList(), d.getEntryFee()));
            }
        }
        return new QuestProtocol.QuestTournaments(offered, record.getDraftTokens(), QuestPages.placings(), entered == null ? null : bracket(entered));
    }

    /** The standings as rounds. Places 0-7 are the first round's seats, 8-11 the second round's, 12-13 the final's, and 14 the winner's. The winner at place p moves to place 8 + p / 2. */
    private static QuestBracket bracket(final QuestEventDraft draft) {
        final String[] standings = draft.getStandings();
        final List<List<QuestSeat>> rounds = new ArrayList<>();
        for (final int[] round : new int[][] {{0, 8}, {8, 12}, {12, 14}, {14, 15}}) {
            final List<QuestSeat> seats = new ArrayList<>();
            for (int p = round[0]; p < round[1]; p++) {
                seats.add(seat(draft, standings, p));
            }
            rounds.add(seats);
        }
        String next = null;
        final int you = Arrays.asList(standings).lastIndexOf(QuestEventDraft.HUMAN);
        if (draft.isStarted() && draft.playerHasMatchesLeft() && you >= 0) {
            // An AI match may still decide who holds the seat paired with the player's
            next = Objects.requireNonNullElse(seat(draft, standings, you ^ 1).name(), "");
        }
        return new QuestBracket(draft.getTitle(), rounds, next, QuestPages.place(draft.getPlayerPlacement()), draft.isStarted(),
                drafted());
    }

    private static QuestSeat seat(final QuestEventDraft draft, final String[] standings, final int place) {
        final String held = standings[place];
        if (QuestEventDraft.UNDETERMINED.equals(held)) {
            return new QuestSeat(null, false, SeatState.open);
        }
        final boolean you = QuestEventDraft.HUMAN.equals(held);
        final String name = you ? null : draft.getAINames()[Integer.parseInt(held) - 1];
        final String after = place == 14 ? held : standings[8 + place / 2];
        return new QuestSeat(name, you, QuestEventDraft.UNDETERMINED.equals(after) ? SeatState.open : after.equals(held) ? SeatState.won : SeatState.out);
    }

    /** Whether the entered tournament's draft was finished, so it has a deck. */
    private static boolean drafted() {
        return FModel.getQuest().getDraftDecks().get(QuestEventDraft.DECK_NAME) != null;
    }

    /** Pays a tournament's fee, deals its packs and opens the draft. Returns why it cannot, or null. */
    static String enter(final String title, final Campaign.Host host) {
        final QuestAchievements record = FModel.getQuest().getAchievements();
        if (record.getCurrentDraft() != null || record.getDraftEvents() == null) {
            return null;
        }
        for (final QuestEventDraft offered : record.getDraftEvents()) {
            if (offered.getTitle().equals(title)) {
                // canEnter is true when the credits are short of the fee
                if (offered.canEnter()) {
                    return Localizer.getInstance().getMessage("lblWebQuestCreditsShort", offered.getEntryFee() - FModel.getQuest().getAssets().getCredits());
                }
                final BoosterDraft draft = offered.enter();
                FModel.getQuest().save();
                if (!host.startDraft(draft, new DraftOwner(QuestEventDraft.DECK_NAME, group -> finishDraft(offered, group, host), () -> cancelDraft(offered, host)))) {
                    offered.cancel();
                    return Localizer.getInstance().getMessage("lblCurrentlyInDraft");
                }
                return null;
            }
        }
        return null;
    }

    /** Whether the player is still in this tournament. A draft may end after another quest was opened. */
    private static boolean entered(final QuestEventDraft draft) {
        final QuestAchievements record = FModel.getQuest().getAchievements();
        return record != null && record.getCurrentDraft() == draft;
    }

    private static void finishDraft(final QuestEventDraft draft, final DeckGroup group, final Campaign.Host host) {
        if (!entered(draft)) {
            return;
        }
        QuestDraftUtils.completeDraft(group);
        host.session().tell(page());
        openDeck(host, host.session().browser());
    }

    private static void cancelDraft(final QuestEventDraft draft, final Campaign.Host host) {
        if (entered(draft)) {
            draft.cancel();
            host.show();
            host.session().tell(page());
        }
    }

    /** Opens the tournament's deck in the editor. channel is null when no browser is attached to show it yet. */
    static void openDeck(final Campaign.Host host, final BrowserChannel channel) {
        final DeckGroup decks = FModel.getQuest().getDraftDecks().get(QuestEventDraft.DECK_NAME);
        if (decks != null) {
            host.decks().openPool(decks.getHumanDeck(), FModel.getQuest().getDraftDecks(), FModel.getQuest()::save, GameType.QuestDraft, channel);
        }
    }

    /** Spends a token on a tournament of a format the player chooses, as desktop's Spend Token does. */
    static void spendToken() {
        final QuestAchievements record = FModel.getQuest().getAchievements();
        if (record.getDraftTokens() <= 0) {
            return;
        }
        final Localizer text = Localizer.getInstance();
        final List<QuestDraftFormat> formats = QuestEventDraft.getAvailableFormats(FModel.getQuest());
        if (formats.isEmpty()) {
            SOptionPane.showErrorDialog(text.getMessage("lblNoAvailableDraftsMessage"), text.getMessage("lblNoAvailableDrafts"));
            return;
        }
        final QuestDraftFormat format = SGuiChoose.oneOrNone(text.getMessage("lblChooseDraftFormat"), formats);
        if (format == null) {
            return;
        }
        // Created only to show its fee, as desktop does. The token creates the tournament itself
        final QuestEventDraft shown = QuestEventDraft.getDraftOrNull(FModel.getQuest(), format);
        if (shown == null) {
            SOptionPane.showErrorDialog(text.getMessage("lblUnexpectedCreatingDraftTournament") + format.getName() + text.getMessage("lblPleaseReportBug"));
            return;
        }
        if (SOptionPane.showConfirmDialog(text.getMessage("lblEntryFeeOfDraftTournament") + shown.getEntryFee()
                + text.getMessage("lblWouldLikeCreateTournament"), text.getMessage("lblCreatingDraftTournament"), false)) {
            record.spendDraftToken(format);
        }
    }

    /** Starts the entered tournament once its deck is legal, as desktop's Start Tournament does. Returns why it cannot, or null. */
    static String start() {
        final QuestEventDraft draft = FModel.getQuest().getAchievements().getCurrentDraft();
        if (draft == null || draft.isStarted()) {
            return null;
        }
        if (!drafted()) {
            return Localizer.getInstance().getMessage("lblWebQuestDraftLost");
        }
        final String problem = QuestDraftUtils.getDeckLegality();
        if (problem != null) {
            return Localizer.getInstance().getMessage("lblDeck") + " " + problem;
        }
        draft.start();
        return null;
    }

    /** Leaves the entered tournament. It gives the prizes if the tournament has started, and adds the drafted cards to the quest. */
    static void leave(final List<RewardStep> rewards) {
        final QuestEventDraft draft = FModel.getQuest().getAchievements().getCurrentDraft();
        if (draft == null) {
            return;
        }
        if (!drafted()) {
            draft.cancel();
            return;
        }
        // Asked before the prizes are given, because the quest is not saved until the tournament is ended below
        final Localizer text = Localizer.getInstance();
        if (SOptionPane.showOptionDialog(text.getMessage("lblWouldLikeSaveDraft"), text.getMessage("lblSaveDraft") + "?", SOptionPane.QUESTION_ICON,
                List.of(text.getMessage("lblYes"), text.getMessage("lblNo")), 0) == 0) {
            draft.saveToRegularDraft();
        }
        if (draft.isStarted()) {
            givePrizes(draft, rewards);
        }
        draft.addToQuestDecks();
    }

    /** Gives and shows what QuestTournamentController.endTournamentAndAwardPrizes does, with every pack opened on its own. */
    private static void givePrizes(final QuestEventDraft draft, final List<RewardStep> rewards) {
        final Localizer text = Localizer.getInstance();
        final String placing = text.getMessage("lblForPlacing") + draft.getPlacementString();
        final QuestDraftPrizes prizes = draft.collectPrizes();
        if (prizes.hasCredits()) {
            rewards.add(QuestRewards.message(text.getMessage("lblCreditsAwarded"), placing + text.getMessage("lblHaveBeAward")
                    + QuestUtil.formatCredits(prizes.credits) + " " + text.getMessage("lblCredits") + "!", FSkinProp.ICO_QUEST_GOLD, prizes.credits));
        }
        if (prizes.hasIndividualCards()) {
            rewards.add(QuestRewards.cards(text.getMessage("lblTournamentReward"), prizes.individualCards));
        }
        if (prizes.hasBoosterPacks()) {
            final String packs = text.getMessage("lblBoosterPack") + (prizes.boosterPacks.size() == 1 ? "" : "s");
            rewards.add(QuestRewards.message(packs + " " + text.getMessage("lblAwarded"), placing + text.getMessage("lblHaveBeAward")
                    + prizes.boosterPacks.size() + " " + packs + "!", FSkinProp.ICO_QUEST_BOX, 0));
            for (final BoosterPack pack : prizes.boosterPacks) {
                rewards.add(QuestRewards.pack(pack.getName(), pack.getCards(), pack.getImageKey(false)));
            }
        }
        if (prizes.selectRareFromSets()) {
            final PaperCard card = GuiBase.getInterface().chooseCard(text.getMessage("lblRareAwarded"), placing + text.getMessage("lblSelectRareAwarded"),
                    prizes.selectRareCards);
            prizes.addSelectedCard(card);
            rewards.add(QuestRewards.cards(text.getMessage("lblCardAdded"), List.of(card)));
        }
        if (draft.getPlayerPlacement() == 1) {
            rewards.add(QuestRewards.message(text.getMessage("lblBonusToken"), placing + text.getMessage("lblHaveBeAwardToken"), FSkinProp.ICO_QUEST_NOTES, 0));
        }
    }
}
