package forge.game.card;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

import org.testng.annotations.Test;

import forge.ai.AITest;
import forge.game.keyword.Keyword;

/** Issue #13586: a stray space in NonStackingKWList.txt made split second count as a stacking keyword. */
public class CardUtilStackingKeywordTest extends AITest {

    @Test
    public void splitSecondDoesNotStack() {
        assertFalse(CardUtil.isStackingKeyword("Split Second"));
        // the spelling used by the card scripts
        assertFalse(CardUtil.isStackingKeyword(Keyword.SPLIT_SECOND.toString()));
        assertFalse(CardUtil.isStackingKeyword("HIDDEN Split second"));
    }

    @Test
    public void otherKeywordsKeepTheirClassification() {
        assertFalse(CardUtil.isStackingKeyword("Flying"));
        assertFalse(CardUtil.isStackingKeyword("Protection from red"));
        assertTrue(CardUtil.isStackingKeyword("Exalted"));
    }

    @Test
    public void loadedEntriesAreTrimmedAndNotBlank() {
        assertFalse(CardUtil.NON_STACKING_LIST.isEmpty());
        for (String entry : CardUtil.NON_STACKING_LIST) {
            assertEquals(entry, entry.trim());
            assertFalse(entry.isEmpty());
        }
    }
}
