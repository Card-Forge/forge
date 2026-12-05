package forge.assets;

import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.utils.Align;

import forge.Forge;
import forge.Graphics;
import forge.card.CardFaceSymbols;
import forge.gui.card.CardDetailUtil;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.TextBounds;
import forge.util.Utils;

//Encodes text for drawing with symbols and reminder text
public class TextRenderer {

    public static String startColor(Color color) {
        return "<clr " + Color.rgba8888(color) + ">";
    }
    public static String endColor() {
        return "</clr>";
    }

    private final boolean parseReminderText;
    private final boolean italicReminderText; //draws reminder text, parentheses included, in the italic of the font
    private String fullText = "";
    private float width, height, totalHeight;
    private FSkinFont baseFont, font, reminderFont;
    private boolean wrap, needClip;
    private float bottomRightInsetWidth, bottomRightInsetHeight, layoutVerticalOffset;
    private boolean centerVertically, insetLayoutInProgress;
    private List<Piece> pieces = new ArrayList<>();
    private List<Float> lineWidths = new ArrayList<>();
    private static final TextBounds bounds = new TextBounds();
    private static final TextBounds textBounds = new TextBounds();
    // iOS-compatible: BreakIterator may not be available (missing ICU resources in RoboVM)
    private BreakIterator boundary;

    {
        try {
            boundary = BreakIterator.getLineInstance(new Locale(Forge.locale));
        } catch (Exception e) {
            // RoboVM on iOS doesn't have ICU resources - use simple space-based breaking instead
            boundary = null;
        }
    }

    public TextRenderer() {
        this(false);
    }
    public TextRenderer(boolean parseReminderText0) {
        this(parseReminderText0, false);
    }
    public TextRenderer(boolean parseReminderText0, boolean italicReminderText0) {
        parseReminderText = parseReminderText0;
        italicReminderText = italicReminderText0;
    }

    //text is measured and drawn with the same font, or the width of a piece would not match its drawing
    private FSkinFont fontFor(boolean inReminderText) {
        return inReminderText ? reminderFont : font;
    }

    /**
     * iOS-compatible: Enhanced word breaking fallback for when BreakIterator is unavailable.
     * Breaks at spaces, punctuation, and MTG-specific characters for proper card text wrapping.
     */
    private int findNextSpace(String text, int startIndex) {
        if (startIndex >= text.length()) {
            return BreakIterator.DONE;
        }
        for (int i = startIndex; i < text.length(); i++) {
            char c = text.charAt(i);
            // Break at whitespace
            if (c == ' ' || c == '\n' || c == '\t') {
                return i + 1; // Return position after the whitespace
            }
            // Break after punctuation (for card text like "Draw a card, then...")
            if (c == '.' || c == ',' || c == ';' || c == ':' || c == '!' || c == '?') {
                return i + 1; // Break after punctuation
            }
            // Break after closing symbols (for mana costs like "{2}{U}{U}")
            if (c == '}' || c == ')' || c == ']') {
                return i + 1; // Break after closing brace/paren
            }
            // Break after hyphens and slashes (for "creature/token" or compound words)
            if (c == '-' || c == '/') {
                return i + 1; // Break after hyphen or slash
            }
        }
        return BreakIterator.DONE;
    }

    //break text in pieces
    private void updatePieces(FSkinFont font0) {
        if (insetLayoutInProgress) {
            updatePiecesInternal(font0);
            return;
        }
        if (bottomRightInsetWidth <= 0f || bottomRightInsetHeight <= 0f || fullText == null || fullText.isEmpty()) {
            layoutVerticalOffset = 0f;
            updatePiecesInternal(font0);
            return;
        }

        // First lay out normally to find the centered text block's actual vertical position. Then reflow only the
        // lines that intersect the badge. A second pass accounts for any extra line introduced by that reflow.
        final float insetWidth = bottomRightInsetWidth;
        final float insetHeight = bottomRightInsetHeight;
        insetLayoutInProgress = true;
        try {
            bottomRightInsetWidth = 0f;
            bottomRightInsetHeight = 0f;
            layoutVerticalOffset = 0f;
            updatePiecesInternal(font0);

            bottomRightInsetWidth = insetWidth;
            bottomRightInsetHeight = insetHeight;
            float verticalOffset = centerVertically && height > totalHeight ? (height - totalHeight) / 2f : 0f;
            for (int pass = 0; pass < 2; pass++) {
                layoutVerticalOffset = verticalOffset;
                updatePiecesInternal(font0);
                final float nextOffset = centerVertically && height > totalHeight ? (height - totalHeight) / 2f : 0f;
                if (Math.abs(nextOffset - verticalOffset) < 0.5f) {
                    break;
                }
                verticalOffset = nextOffset;
            }
        } finally {
            bottomRightInsetWidth = insetWidth;
            bottomRightInsetHeight = insetHeight;
            insetLayoutInProgress = false;
        }
    }

    private float getAvailableLineWidth(float lineY, float lineHeight) {
        if (bottomRightInsetWidth <= 0f || bottomRightInsetHeight <= 0f
                || lineY + layoutVerticalOffset + lineHeight <= height - bottomRightInsetHeight) {
            return width;
        }
        return Math.max(1f, width - bottomRightInsetWidth);
    }

    private void updatePiecesInternal(FSkinFont font0) {
        pieces.clear();
        lineWidths.clear();
        font = font0;
        reminderFont = italicReminderText ? font.italic() : font;
        needClip = false;
        if (fullText == null || fullText.isEmpty()) { return; }

        totalHeight = font.getCapHeight();
        if (totalHeight > height) {
            //immediately try one font size smaller if no room for anything
            if (font.canShrink()) {
                updatePieces(font.shrink());
                return;
            }
            needClip = true;
        }

        // iOS-compatible: Use simple space-based breaking if BreakIterator unavailable
        if (boundary != null) {
            boundary.setText(fullText);
        }
        ForgePreferences prefs = FModel.getPreferences();
        boolean hideReminderText = prefs != null && prefs.getPrefBoolean(FPref.UI_HIDE_REMINDER_TEXT);

        char ch;
        float x = 0;
        float y = 0;
        float pieceWidth = 0;
        float lineHeight = font.getLineHeight();
        int nextSpaceIdx = boundary != null ? boundary.first() : findNextSpace(fullText, 0);
        int lastSpaceIdx = -1;
        int lineNum = 0;
        StringBuilder text = new StringBuilder();
        int inSymbolCount = 0;
        int consecutiveSymbols = 0;
        int inKeywordCount = 0;
        boolean atReminderTextEnd = false;
        int inReminderTextCount = 0;
        Color colorOverride = null;
        Matcher abilityWord = italicReminderText ? CardDetailUtil.ABILITY_WORD.matcher(fullText) : null;
        int abilityWordEnd = -1;

        for (int i = 0; i < fullText.length(); i++) {
            atReminderTextEnd = false;
            if (abilityWord != null && (i == 0 || fullText.charAt(i - 1) == '\n')
                    && abilityWord.region(i, fullText.length()).lookingAt()) {
                abilityWordEnd = abilityWord.end();
            }
            if (i == abilityWordEnd && text.length() > 0) {
                pieceWidth = reminderFont.getBounds(text).width;
                TextPiece abilityWordPiece = new TextPiece(text.toString(), colorOverride, false);
                abilityWordPiece.italic = true;
                addPiece(abilityWordPiece, lineNum, x, y, pieceWidth, lineHeight);
                x += pieceWidth;
                pieceWidth = 0;
                text.setLength(0);
                lastSpaceIdx = -1;
                consecutiveSymbols = 0;
            }
            if (i == nextSpaceIdx) {
                lastSpaceIdx = text.length();
                nextSpaceIdx = boundary != null ? boundary.next() : findNextSpace(fullText, i + 1);
            }
            try {
                ch = fullText.charAt(i);
            } catch (StringIndexOutOfBoundsException e) {
                ch = Character.MIN_VALUE;
            }
            switch (ch) {
            case '\r':
                continue; //skip '\r' character
            case '\n':
                if (inSymbolCount > 0) {
                    inSymbolCount = 0;
                    text.insert(0, '{'); //if not a symbol, render as text
                }
                lineWidths.add(x + pieceWidth);
                if (text.length() > 0) {
                    addPiece(new TextPiece(text.toString(), colorOverride, inReminderTextCount > 0), lineNum, x, y, pieceWidth, lineHeight);
                    pieceWidth = 0;
                    text.setLength(0);
                    consecutiveSymbols = 0;
                }
                lastSpaceIdx = -1;
                x = 0;
                y += lineHeight;
                totalHeight += lineHeight;
                lineNum++;
                if (totalHeight > height) {
                    //try next font size down if out of space
                    if (font.canShrink()) {
                        updatePieces(font.shrink());
                        return;
                    }
                    needClip = true;
                }
                continue; //skip new line character
            case '{':
                if (inSymbolCount == 0 && text.length() > 0) { //add current text if just entering symbol
                    addPiece(new TextPiece(text.toString(), colorOverride,inReminderTextCount > 0), lineNum, x, y, pieceWidth, lineHeight);
                    x += pieceWidth;
                    pieceWidth = 0;
                    text.setLength(0);
                    lastSpaceIdx = -1;
                    consecutiveSymbols = 0;
                }
                inSymbolCount++;
                continue; //skip '{' character
            case '}':
                if (inSymbolCount > 0) {
                    inSymbolCount--;
                    if (text.length() > 0) {
                        FSkinImageInterface symbol = Forge.getAssets().symbolLookup().get(text.toString().replace("/", ""));
                        if (symbol != null) {
                            pieceWidth = lineHeight * CardFaceSymbols.FONT_SIZE_FACTOR;
                            final float lineWidth = getAvailableLineWidth(y, lineHeight);
                            if (x + pieceWidth > lineWidth) {
                                if (wrap) {
                                    y += lineHeight;
                                    totalHeight += lineHeight;
                                    lineNum++;
                                    if (totalHeight > height) {
                                        //try next font size down if out of space
                                        if (font.canShrink()) {
                                            updatePieces(font.shrink());
                                            return;
                                        }
                                        needClip = true;
                                    }
                                    if (consecutiveSymbols == 0) {
                                        lineWidths.add(x);
                                        x = 0;
                                    }
                                    else { //make previous consecutive symbols wrap too if needed
                                        x = 0;
                                        int startSymbolIdx = pieces.size() - consecutiveSymbols;
                                        lineWidths.add(pieces.get(startSymbolIdx).x);
                                        for (int j = startSymbolIdx; j < pieces.size(); j++) {
                                            Piece piece = pieces.get(j);
                                            piece.x = x;
                                            piece.y += lineHeight;
                                            piece.lineNum++;
                                            x += piece.w;
                                        }
                                    }
                                }
                                else if (font.canShrink()) {
                                    //try next font size down if out of space
                                    updatePieces(font.shrink());
                                    return;
                                }
                                else {
                                    needClip = true;
                                }
                            }
                            //The text is drawn with y at the top of its capitals, so the symbol is centered on them.
                            //(a fixed fraction of the line height is too high for fonts with a lot of room below the baseline)
                            addPiece(new SymbolPiece(symbol, inReminderTextCount > 0), lineNum, x, y + (font.getCapHeight() - pieceWidth) / 2, pieceWidth, pieceWidth);
                            x += pieceWidth;
                            pieceWidth = 0;
                            text.setLength(0);
                            lastSpaceIdx = -1;
                            consecutiveSymbols++;
                            continue; //skip '}' character
                        }
                    }
                    if (!hideReminderText || inReminderTextCount == 0) {
                        text.insert(0, '{'); //if not a symbol, render as text
                        if (lastSpaceIdx >= 0) {
                            lastSpaceIdx++;
                        }
                    }
                }
                break;
            case '<':
                if (inSymbolCount > 0) {
                    inSymbolCount = 0;
                    text.insert(0, '{'); //if not a symbol, render as text
                    if (lastSpaceIdx >= 0) {
                        lastSpaceIdx++;
                    }
                }
                if (inKeywordCount == 0 && text.length() > 0) { //add current text if starting a keyword
                    addPiece(new TextPiece(text.toString(), colorOverride,false), lineNum, x, y, pieceWidth, lineHeight);
                    x += pieceWidth;
                    pieceWidth = 0;
                    text.setLength(0);
                    lastSpaceIdx = -1;
                    consecutiveSymbols = 0;
                }
                inKeywordCount++;
                break;
            case '>':
                if (inSymbolCount > 0) {
                    inSymbolCount = 0;
                    text.insert(0, '{'); //if not a symbol, render as text
                    if (lastSpaceIdx >= 0) {
                        lastSpaceIdx++;
                    }
                }
                if (inKeywordCount > 0) {
                    try {
                        inKeywordCount--;
                        if (inKeywordCount == 0 && text.length() > 0) {
                            String keyword, value;
                            text.deleteCharAt(0); //trim leading '<'
                            if (text.charAt(0) == '/') {
                                keyword = text.substring(1);
                                value = null;
                            } else {
                                int idx = text.indexOf(" ");
                                if (idx != -1) {
                                    keyword = text.substring(0, idx);
                                    value = text.substring(idx + 1);
                                } else {
                                    keyword = text.toString();
                                    value = null;
                                }
                            }
                            boolean validKeyword = true;
                            switch (keyword) {
                                case "clr":
                                    colorOverride = value != null ? new Color(Integer.parseInt(value)) : null;
                                    break;
                                case "span":
                                    // <span style="color:gray;">
                                    if (value != null && value.contains("color:")) {
                                        int startIdx = value.indexOf(':') + 1;
                                        int endIdx = value.indexOf(';');
                                        String colorName = value.substring(startIdx, endIdx);
                                        if (colorName.equals("gray")) {
                                            colorOverride = Color.GRAY;
                                        }
                                    } else {
                                        colorOverride = null;
                                    }
                                    break;
                                default:
                                    validKeyword = false;
                                    break;
                            }
                            if (validKeyword) {
                                text.setLength(0);
                                lastSpaceIdx = -1;
                                continue; //skip '>' character
                            }
                        }
                    } catch (Exception e) {}
                }
                break;
            case '(':
                if (inSymbolCount > 0) {
                    inSymbolCount = 0;
                    text.insert(0, '{'); //if not a symbol, render as text
                    if (lastSpaceIdx >= 0) {
                        lastSpaceIdx++;
                    }
                }
                if (parseReminderText) {
                    if (inReminderTextCount == 0 && text.length() > 0) { //add current text if just entering reminder text
                        addPiece(new TextPiece(text.toString(), colorOverride,false), lineNum, x, y, pieceWidth, lineHeight);
                        x += pieceWidth;
                        pieceWidth = 0;
                        text.setLength(0);
                        lastSpaceIdx = -1;
                        consecutiveSymbols = 0;
                    }
                    inReminderTextCount++;
                }
                break;
            case ')':
                if (inSymbolCount > 0) {
                    inSymbolCount = 0;
                    text.insert(0, '{'); //if not a symbol, render as text
                    if (lastSpaceIdx >= 0) {
                        lastSpaceIdx++;
                    }
                }
                if (inReminderTextCount > 0) {
                    inReminderTextCount--;
                    if (inReminderTextCount == 0) {
                        atReminderTextEnd = true;
                    }
                }
                break;
            case ' ':
                if (inKeywordCount == 0 && inSymbolCount > 0) {
                    inSymbolCount = 0;
                    text.insert(0, '{'); //if not a symbol, render as text
                    if (lastSpaceIdx >= 0) {
                        lastSpaceIdx++;
                    }
                }
                break;
            }
            if (hideReminderText && (inReminderTextCount > 0 || atReminderTextEnd)) {
                continue;
            }
            text.append(ch);
            if (inSymbolCount == 0 && inKeywordCount == 0) {
                pieceWidth = fontFor(inReminderTextCount > 0 || atReminderTextEnd).getBounds(text).width;
                final float lineWidth = getAvailableLineWidth(y, lineHeight);
                if (x + pieceWidth > lineWidth) { //wrap or shrink if needed
                    if (wrap && (lastSpaceIdx >= 0 || consecutiveSymbols > 0)) {
                        if (lastSpaceIdx < 0) {
                            //no space between symbols and end of line, wrap those symbols along with text
                            x = 0;
                            int startSymbolIdx = pieces.size() - consecutiveSymbols;
                            lineWidths.add(pieces.get(startSymbolIdx).x);
                            for (int j = startSymbolIdx; j < pieces.size(); j++) {
                                Piece piece = pieces.get(j);
                                piece.x = x;
                                piece.y += lineHeight;
                                piece.lineNum++;
                                x += piece.w;
                            }
                        }
                        else {
                            int endIdx = lastSpaceIdx;
                            if (lastSpaceIdx > 0 && text.charAt(lastSpaceIdx - 1) == ' ') {
                                endIdx = lastSpaceIdx - 1;
                            }
                            String currentLineText = text.substring(0, endIdx);
                            if (!currentLineText.isEmpty()) {
                                pieceWidth = fontFor(inReminderTextCount > 0 || atReminderTextEnd).getBounds(currentLineText).width;
                                addPiece(new TextPiece(currentLineText, colorOverride,inReminderTextCount > 0 || atReminderTextEnd), lineNum, x, y, pieceWidth, lineHeight);
                                consecutiveSymbols = 0;
                            }
                            else {
                                pieceWidth = 0;
                            }
                            lineWidths.add(x + pieceWidth);
                            text.delete(0, lastSpaceIdx);
                            x = 0;
                        }
                        lastSpaceIdx = -1;
                        pieceWidth = text.length() == 0 ? 0 : fontFor(inReminderTextCount > 0 || atReminderTextEnd).getBounds(text).width;
                        y += lineHeight;
                        totalHeight += lineHeight;
                        lineNum++;
                        if (totalHeight > height) {
                            //try next font size down if out of space
                            if (font.canShrink()) {
                                updatePieces(font.shrink());
                                return;
                            }
                            needClip = true;
                        }
                    }
                    else if (x > 0 && pieceWidth <= lineWidth) {
                        //if current piece starting past beginning of line and no spaces found,
                        //wrap current piece being built up along with part of previous pieces as needed
                        int lastPieceIdx;
                        for (lastPieceIdx = pieces.size() - 1; lastPieceIdx >= 0; lastPieceIdx--) {
                            Piece lastPiece = pieces.get(lastPieceIdx);
                            if (lastPiece.lineNum < lineNum) {
                                lastPieceIdx = pieces.size() - 1; //don't re-wrap anything if reached previous line
                                break;
                            }
                            if (lastPiece instanceof TextPiece textPiece) {
                                int index = textPiece.text.lastIndexOf(' ');
                                if (index != -1) {
                                    if (index == 0) {
                                        textPiece.text = textPiece.text.substring(1);
                                        textPiece.w = textPiece.font().getBounds(textPiece.text).width;
                                        lastPieceIdx--;
                                    }
                                    else if (index == textPiece.text.length() - 1) {
                                        textPiece.text = textPiece.text.substring(0, textPiece.text.length() - 1);
                                        textPiece.w = textPiece.font().getBounds(textPiece.text).width;
                                    }
                                    else {
                                        TextPiece splitPiece = new TextPiece(textPiece.text.substring(index + 1), textPiece.colorOverride, textPiece.inReminderText);
                                        splitPiece.italic = textPiece.italic;
                                        textPiece.text = textPiece.text.substring(0, index);
                                        textPiece.w = textPiece.font().getBounds(textPiece.text).width;
                                        splitPiece.x = textPiece.x + textPiece.w;
                                        splitPiece.y = textPiece.y;
                                        splitPiece.w = splitPiece.font().getBounds(splitPiece.text).width;
                                        splitPiece.h = textPiece.h;
                                    }
                                    break;
                                }
                            }
                        }
                        if (lastPieceIdx >= 0) {
                            try {
                                Piece lastPiece = pieces.get(lastPieceIdx);
                                lineWidths.add(lastPiece.x + lastPiece.w);
                                x = 0;
                                int size = pieces.size();
                                for (int j = lastPieceIdx + 1; j < size; j++) {
                                    Piece piece = pieces.get(j);
                                    piece.x = x;
                                    piece.y += lineHeight;
                                    piece.lineNum++;
                                    x += piece.w;
                                }
                                y += lineHeight;
                                totalHeight += lineHeight;
                                lineNum++;
                                if (totalHeight > height) {
                                    //try next font size down if out of space
                                    if (font.canShrink()) {
                                        updatePieces(font.shrink());
                                        return;
                                    }
                                    needClip = true;
                                }
                            } catch (Exception e) {
                                //e.printStackTrace();
                            }
                        } else {
                            if (font.canShrink()) {
                                //try next font size down if out of space
                                updatePieces(font.shrink());
                                return;
                            }
                            needClip = true;
                        }
                    }
                    else {
                        if (font.canShrink()) {
                            //try next font size down if out of space
                            updatePieces(font.shrink());
                            return;
                        }
                        needClip = true;
                    }
                }
                if (atReminderTextEnd && text.length() > 0) { //ensure final piece of reminder text added right away
                    addPiece(new TextPiece(text.toString(), colorOverride, true), lineNum, x, y, pieceWidth, lineHeight);
                    x += pieceWidth;
                    pieceWidth = 0;
                    text.setLength(0);
                    lastSpaceIdx = -1;
                    consecutiveSymbols = 0;
                }
            }
        }

        lineWidths.add(x + pieceWidth);
        if (text.length() > 0) {
            addPiece(new TextPiece(text.toString(), colorOverride, inReminderTextCount > 0), lineNum, x, y, pieceWidth, lineHeight);
            consecutiveSymbols = 0;
        }
    }

    private void addPiece(Piece piece, int lineNum, float x, float y, float w, float h) {
        piece.lineNum = lineNum;
        piece.x = x;
        piece.y = y;
        piece.w = w;
        piece.h = h;
        pieces.add(piece);
    }

    private void setProps(String text, FSkinFont skinFont, float w, float h, boolean wrap0) {
        setProps(text, skinFont, w, h, wrap0, 0f, 0f, false);
    }

    private void setProps(String text, FSkinFont skinFont, float w, float h, boolean wrap0,
                          float bottomRightInsetWidth0, float bottomRightInsetHeight0, boolean centerVertically0) {
        boolean needUpdate = false;
        if (fullText == null) {
            fullText = text;
            needUpdate = true;
        } else if (!fullText.equals(text)) {
            fullText = text;
            needUpdate = true;
        }
        if (skinFont != baseFont) {
            baseFont = skinFont;
            needUpdate = true;
        }
        if (width != w) {
            width = w;
            needUpdate = true;
        }
        if (height != h) {
            height = h;
            needUpdate = true;
        }
        if (wrap != wrap0) {
            wrap = wrap0;
            needUpdate = true;
        }
        if (bottomRightInsetWidth != bottomRightInsetWidth0) {
            bottomRightInsetWidth = bottomRightInsetWidth0;
            needUpdate = true;
        }
        if (bottomRightInsetHeight != bottomRightInsetHeight0) {
            bottomRightInsetHeight = bottomRightInsetHeight0;
            needUpdate = true;
        }
        if (centerVertically != centerVertically0) {
            centerVertically = centerVertically0;
            needUpdate = true;
        }
        if (needUpdate) {
            updatePieces(baseFont);
        }
    }

    private void getCurrentBounds(TextBounds outBounds) {
        float maxWidth = 0;
        int size = lineWidths.size();
        for (int i = 0; i < size; i++) {
            float lineWidth = lineWidths.get(i);
            if (lineWidth > maxWidth) {
                maxWidth = lineWidth;
            }
        }
        outBounds.set(maxWidth, totalHeight);
    }

    public TextBounds getBounds(String text, FSkinFont skinFont) {
        setProps(text, skinFont, Float.MAX_VALUE, Float.MAX_VALUE, false);
        getCurrentBounds(textBounds);
        return textBounds;
    }

    public TextBounds getWrappedBounds(String text, FSkinFont skinFont, float maxWidth) {
        setProps(text, skinFont, maxWidth, Float.MAX_VALUE, true);
        getCurrentBounds(textBounds);
        return textBounds;
    }

    private static final Color SHADOW_COLOR = new Color(150 / 255f, 150 / 255f, 150 / 255f, 0.6f); //libGDX colours are 0..1, 50f overflows into the other channels
    private boolean shadow; //draws a thin dark outline behind the text, for text over translucent backgrounds
    private int shadowLimit; //only the first this many characters get the outline
    private boolean shadowNow; //the piece being drawn is inside that limit

    public void drawTextShadowed(Graphics g, String text, int shadowChars, FSkinFont skinFont, Color color, float x, float y, float w, float h, float visibleStartY, float visibleHeight, boolean wrap0, int horzAlignment, boolean centerVertically) {
        shadow = true;
        shadowLimit = shadowChars;
        try {
            drawText(g, text, skinFont, color, x, y, w, h, visibleStartY, visibleHeight, wrap0, horzAlignment, centerVertically);
        } finally {
            shadow = false;
        }
    }

    public void drawText(Graphics g, String text, FSkinFont skinFont, FSkinColor skinColor, float x, float y, float w, float h, float visibleStartY, float visibleHeight, boolean wrap0, int horzAlignment, boolean centerVertically) {
        drawText(g, text, skinFont, skinColor.getColor(), x, y, w, h, visibleStartY, visibleHeight, wrap0, horzAlignment, centerVertically);
    }
    public void drawText(Graphics g, String text, FSkinFont skinFont, Color color, float x, float y, float w, float h, float visibleStartY, float visibleHeight, boolean wrap0, int horzAlignment, boolean centerVertically) {
        drawText(g, text, skinFont, color, x, y, w, h, visibleStartY, visibleHeight, wrap0, horzAlignment, centerVertically, 0f, 0f);
    }

    public void drawTextWithBottomRightInset(Graphics g, String text, FSkinFont skinFont, Color color,
                                             float x, float y, float w, float h, float visibleStartY, float visibleHeight,
                                             boolean wrap0, int horzAlignment, boolean centerVertically,
                                             float insetWidth, float insetHeight) {
        drawText(g, text, skinFont, color, x, y, w, h, visibleStartY, visibleHeight,
                wrap0, horzAlignment, centerVertically, insetWidth, insetHeight);
    }

    private void drawText(Graphics g, String text, FSkinFont skinFont, Color color, float x, float y, float w, float h,
                          float visibleStartY, float visibleHeight, boolean wrap0, int horzAlignment, boolean centerVertically,
                          float insetWidth, float insetHeight) {
        setProps(text, skinFont, w, h, wrap0, insetWidth, insetHeight, centerVertically);
        if (needClip) { //prevent text flowing outside region if couldn't shrink it to fit
            g.startClip(x, y, w, h);
        }
        try {
            if (height > totalHeight && centerVertically) {
                y += (height - totalHeight) / 2;
            }
            float[] alignmentOffsets = new float[lineWidths.size()];
            int size = lineWidths.size();
            for (int i = 0; i < size; i++) {
                switch (horzAlignment) {
                    case Align.left:
                        alignmentOffsets[i] = 0;
                        break;
                    case Align.center:
                        alignmentOffsets[i] = Math.max((width - lineWidths.get(i)) / 2, 0);
                        break;
                    case Align.right:
                        alignmentOffsets[i] = Math.max(width - lineWidths.get(i), 0);
                        break;
                }
            }

            visibleStartY -= y; //subtract y to make calculation quicker
            float visibleEndY = visibleStartY + visibleHeight;

            int consumed = 0;
            for (Piece piece : pieces) {
                final int start = consumed;
                if (piece instanceof TextPiece) {
                    consumed += ((TextPiece) piece).text.length();
                }
                if (piece.y + piece.h < visibleStartY) {
                    continue;
                }
                if (piece.y >= visibleEndY) {
                    break;
                }
                shadowNow = shadow && start < shadowLimit;
                piece.draw(g, color, x + alignmentOffsets[piece.lineNum], y);
            }
        } catch (Exception e) {
            //e.printStackTrace();
        }
        if (needClip) {
            g.endClip();
        }
    }

    private abstract class Piece {
        protected static final float ALPHA_COMPOSITE = 0.5f;

        protected final boolean inReminderText;
        protected float x, y, w, h;
        protected int lineNum;

        protected Piece(boolean inReminderText0) {
            inReminderText = inReminderText0;
        }

        public abstract void draw(Graphics g, Color color, float offsetX, float offsetY);
    }

    private class TextPiece extends Piece {
        private String text;
        private Color colorOverride;
        private boolean italic; //an ability word, in the italic of reminder text but not faded like it

        private TextPiece(String text0, Color colorOverride0, boolean inReminderText0) {
            super(inReminderText0);
            text = text0;
            colorOverride = colorOverride0;
        }

        private FSkinFont font() {
            return fontFor(inReminderText || italic);
        }

        @Override
        public void draw(Graphics g, Color color, float offsetX, float offsetY) {
            if (colorOverride != null) {
                color = colorOverride;
            }
            else if (inReminderText) {
                color = FSkinColor.alphaColor(color, ALPHA_COMPOSITE);
            }
            final FSkinFont pieceFont = font();
            if (shadowNow) {
                final float d = Math.max(1f, Utils.scale(0.75f));
                g.drawText(text, pieceFont, SHADOW_COLOR, x + offsetX + d, y + offsetY + d, w, h, false, Align.left, false);
                g.drawText(text, pieceFont, SHADOW_COLOR, x + offsetX - d, y + offsetY + d, w, h, false, Align.left, false);
                g.drawText(text, pieceFont, SHADOW_COLOR, x + offsetX, y + offsetY - d, w, h, false, Align.left, false);
            }
            g.drawText(text, pieceFont, color, x + offsetX, y + offsetY, w, h, false, Align.left, false);
        }
    }

    private class SymbolPiece extends Piece {
        private FSkinImageInterface image;

        private SymbolPiece(FSkinImageInterface image0, boolean inReminderText0) {
            super(inReminderText0);
            image = image0;
        }

        @Override
        public void draw(Graphics g, Color color, float offsetX, float offsetY) {
            if (inReminderText) {
                g.setAlphaComposite(ALPHA_COMPOSITE);
            }
            g.drawImage(image, x + offsetX, y + offsetY, w, h);
            if (inReminderText) {
                g.resetAlphaComposite();
            }
        }
    }
}
