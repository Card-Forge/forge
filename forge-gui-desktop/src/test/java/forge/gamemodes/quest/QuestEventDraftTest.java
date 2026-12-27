package forge.gamemodes.quest;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotEquals;

import forge.ai.AITest;
import org.testng.annotations.Test;

public class QuestEventDraftTest extends AITest {
    private static final String H = QuestEventDraft.HUMAN;
    private static final String U = QuestEventDraft.UNDETERMINED;

    private static QuestEventDraft draft(final String... standings) {
        final QuestEventDraft draft = new QuestEventDraft("Test");
        draft.setAINames(new String[] {"A1", "A2", "A3", "A4", "A5", "A6", "A7"});
        draft.setStandings(standings);
        return draft;
    }

    @Test
    public void resultAfterAnUndecidedMatchIsKept() {
        final String[] standings = {"1", "2", H, "3", "4", "5", "6", "7", U, H, U, "7", U, U, U};
        final QuestEventDraft draft = draft(standings);
        assertEquals(draft.getStandings(), standings);
        assertEquals(draft.getPlayerPlacement(), 3);
    }

    @Test
    public void resultThatDoesNotFitTheBracketIsDropped() {
        // AI 5 is in the final without having won its first match
        assertEquals(draft("1", "2", H, "3", "4", "5", "6", "7", "1", H, "4", "6", H, "5", H).getStandings(),
                new String[] {"1", "2", H, "3", "4", "5", "6", "7", "1", H, "4", "6", H, U, U});
    }

    @Test
    public void eachLoadDrawsItsOwnWeightedResults() {
        final String[] standings = {"1", "2", H, "3", "4", "5", "6", "7", U, U, U, U, U, U, U};
        assertNotEquals(draft(standings).getTournament().save().seed(), draft(standings).getTournament().save().seed());
    }
}
