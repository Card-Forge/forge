package forge.gamemodes.quest;

import forge.deck.Deck;
import forge.deck.DeckGroup;
import forge.deck.DeckSection;
import forge.game.GameType;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.storage.IStorage;

import java.util.ArrayList;
import java.util.List;

public class QuestDraftUtils {
    public enum Mode {
        EMPTY,
        SELECT_TOURNAMENT,
        PREPARE_DECK,
        TOURNAMENT_ACTIVE
    }

    public static void completeDraft(final DeckGroup finishedDraft) {
        final List<Deck> aiDecks = new ArrayList<>(finishedDraft.getAiDecks());
        finishedDraft.getAiDecks().clear();

        for (int i = 0; i < aiDecks.size(); i++) {
            final Deck oldDeck = aiDecks.get(i);
            final Deck namedDeck = new Deck("AI Deck " + i);
            namedDeck.putSection(DeckSection.Main, oldDeck.get(DeckSection.Main));
            namedDeck.putSection(DeckSection.Sideboard, oldDeck.get(DeckSection.Sideboard));
            finishedDraft.getAiDecks().add(namedDeck);
        }

        final IStorage<DeckGroup> draft = FModel.getQuest().getDraftDecks();
        draft.add(finishedDraft);

        FModel.getQuest().save();
    }

    public static String getDeckLegality() {
        if (!FModel.getPreferences().getPrefBoolean(FPref.ENFORCE_DECK_LEGALITY)) {
            return null;
        }

        return GameType.QuestDraft.getDeckFormat().getDeckConformanceProblem(FModel.getQuest().getAssets().getDraftDeckStorage().get(QuestEventDraft.DECK_NAME).getHumanDeck());
    }
}
