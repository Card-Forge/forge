package forge.gui.util;

import java.util.BitSet;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntPredicate;

import forge.localinstance.properties.ForgeConstants;
import forge.util.Localizer;

/** The characters a font needs to show Forge in a language. */
public final class FontCharacters {
    //bullet, dashes, Polish/Croatian/Czech letters, macron vowels and the Windows-1252 symbols (euro, curly quotes, ellipsis, ...)
    private static final String EXTRA_CHARS = "\u2022\u2014\u0105\u0107\u0119\u0142\u0144\u00F3\u015B\u017A\u017C\u0104\u0106\u0118\u0141\u0143\u00D3\u015A\u0179\u017B\u010D\u010C\u0161\u0160\u0111\u0110\u017E\u017D\u2013\u20AC\u201A\u0192\u201E\u2026\u2020\u2021\u02C6\u2030\u2039\u0152\u2018\u2019\u201C\u201D\u02DC\u2122\u203A\u0153\u0178\u0101\u0113\u012B\u014D\u016B\u0100\u0112\u012A\u014C\u016A";
    /** The letters, digits and punctuation of names, type lines and P/T, measured to match a chosen card font to the default one. */
    public static final String WIDTH_SAMPLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789/+-*,.'";
    private static final int MISSING_PER_LINE = 5;
    private static final int MISSING_SHOWN = 40; //the list of a font from another CJK region would not fit the dialog
    private static final Map<String, String> BY_LANGUAGE = new ConcurrentHashMap<>();

    private FontCharacters() {
    }

    /**
     * Printable ASCII and Latin-1, the extra symbols and letters, and every character of the language's translation files.
     * readLines gives the lines of a file, none when it does not exist; mobile reads them through its assets.
     */
    public static String get(final String langCode, final Function<String, Collection<String>> readLines) {
        return BY_LANGUAGE.computeIfAbsent(langCode, code -> {
            final StringBuilder characters = new StringBuilder();
            final BitSet added = new BitSet();
            final IntConsumer add = c -> {
                if (isDrawn(c) && !added.get(c)) {
                    added.set(c);
                    characters.appendCodePoint(c);
                }
            };
            for (int c = ' '; c <= 0xFF; c++) {
                add.accept(c);
            }
            EXTRA_CHARS.codePoints().forEach(add);
            for (String path : new String[] { ForgeConstants.LANG_DIR + "cardnames-" + code + ".txt", ForgeConstants.LANG_DIR + code + ".properties" }) {
                for (String line : readLines.apply(path)) {
                    line.codePoints().forEach(add);
                }
            }
            return characters.toString();
        });
    }

    //control, format and separator characters have no glyph to draw, and translation files hold stray ones
    private static boolean isDrawn(final int c) {
        switch (Character.getType(c)) {
            case Character.CONTROL:
            case Character.FORMAT:
            case Character.LINE_SEPARATOR:
            case Character.PARAGRAPH_SEPARATOR:
                return false;
            default:
                return true;
        }
    }

    /** The warning to show before using a font that lacks characters of the language, null when it has them all. */
    public static String getMissingWarning(final String langCode, final Function<String, Collection<String>> readLines, final IntPredicate canShow) {
        final int[] missing = get(langCode, readLines).codePoints().filter(c -> !canShow.test(c)).toArray();
        if (missing.length == 0) {
            return null;
        }
        final StringBuilder warning = new StringBuilder(Localizer.getInstance().getMessage("lblFontMissingCharacters")).append('\n');
        for (int i = 0; i < Math.min(missing.length, MISSING_SHOWN); i++) {
            warning.append(i % MISSING_PER_LINE == 0 ? "\n" : ", ").appendCodePoint(missing[i]).append(String.format(" (U+%04X)", missing[i]));
        }
        if (missing.length > MISSING_SHOWN) {
            warning.append('\n').append(Localizer.getInstance().getMessage("lblFontMissingMore", missing.length - MISSING_SHOWN));
        }
        return warning.toString();
    }
}
