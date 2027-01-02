package forge.launcher;

import org.testng.annotations.Test;

import java.util.List;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertFalse;
import static org.testng.Assert.assertTrue;

public class WhatsNewTest {
    private static String entry(String title, String hash, String time, String... body) {
        StringBuilder text = new StringBuilder("**" + title + "**\n\n");
        for (String line : body) {
            text.append(" * ").append(line).append('\n');
        }
        return text.append("\n[").append(hash).append("](https://github.com/Card-Forge/forge/commit/").append(hash)
                .append(") Some Author *").append(time).append("*\n\n").toString();
    }

    private static final String OLDEST = entry("Add a card (#3)", "aaa111", "2026-12-19 09:00:00");
    private static final String MIDDLE = entry("Fix a crash (#4)", "bbb222", "2026-12-20 10:00:00");
    private static final String NEWEST = entry("Random color decks follow the lobby's format (#5)", "ccc333", "2026-12-21 17:07:51",
            "**not a title** inside a body line");

    /** Each commit gives its title, hash and date; body lines, bold or not, are not commits. */
    @Test
    public void parsesTitlesHashesAndDates() {
        assertEquals(WhatsNew.parse(NEWEST + OLDEST), List.of(
                new WhatsNew.Change("Random color decks follow the lobby's format (#5)", "ccc333", "2026-12-21", "**not a title** inside a body line"),
                new WhatsNew.Change("Add a card (#3)", "aaa111", "2026-12-19", "")));
    }

    /** The build escapes body text for HTML, including = and backticks; the text is restored once, line by line. */
    @Test
    public void restoresEscapedText() {
        String text = entry("AI: fix a crash (#6)", "ddd444", "2026-12-22 08:00:00",
                "if (deck !&#x3D; null) uses &#x60;getEdition&#x60;",
                "",
                "&#x27;Protection:Player&#x27; &amp;lt; &quot;x&quot; &#39;");

        assertEquals(WhatsNew.parse(text).get(0).details(), "if (deck != null) uses `getEdition`\n'Protection:Player' &lt; \"x\" '");
    }

    /** A merged branch's commit sorts below the installed build's newest but is still new. */
    @Test
    public void listsCommitsTheInstalledChangelogLacks() {
        WhatsNew.Result result = WhatsNew.between(MIDDLE, NEWEST + MIDDLE + OLDEST);

        assertTrue(result.sinceInstalled());
        assertEquals(result.changes().stream().map(WhatsNew.Change::hash).toList(), List.of("ccc333", "aaa111"));
    }

    /** With no installed changelog, or one from another release, every commit is listed. */
    @Test
    public void listsEverythingWithoutACommonCommit() {
        WhatsNew.Result missing = WhatsNew.between(null, NEWEST + MIDDLE);
        WhatsNew.Result foreign = WhatsNew.between(entry("Old release", "fff999", "2026-01-01 00:00:00"), NEWEST + MIDDLE);

        assertFalse(missing.sinceInstalled());
        assertEquals(missing.changes().size(), 2);
        assertFalse(foreign.sinceInstalled());
        assertEquals(foreign.changes().size(), 2);
    }
}
