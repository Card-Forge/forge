/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.deck.io;

import forge.deck.Deck;
import forge.deck.DeckFormat;
import forge.util.FileSection;
import org.apache.commons.lang3.StringUtils;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * TODO: Write javadoc for this type.
 * 
 */
public class DeckFileHeader {

    /** The Constant NAME. */
    public static final String NAME = "Name";

    /** The Constant DECK_TYPE. */
    public static final String DECK_TYPE = "Deck Type";
    public static final String SOURCE_URL = "Source URL";
    public static final String SET = "Set";
    public static final String DATE = "Date";
    public static final String TAGS = "Tags";

    public static final String TAGS_SEPARATOR = ",";
    public static final String DRAFT_NOTES = "DraftNotes";
    public static final String KEY_CARDS = "KeyCards";
    public static final String ALT_COMMANDERS = "AltCommanders";
    public static final String SLEEVE_ART = "SleeveArt";
    public static final String SLEEVE_OFFSET = "SleeveOffset";

    /** The Constant COMMENT. */
    public static final String COMMENT = "Comment";
    private static final String PLAYER = "Player";
    private static final String CSTM_POOL = "Custom Pool";
    private static final String PLAYER_TYPE = "PlayerType";
    public static final String AI_HINTS = "AiHints";

    private final DeckFormat deckType;
    private final String sourceUrl;
    private final String releaseSet;
    private final LocalDate releaseDate;
    private final boolean customPool;

    private final String name;
    private final String comment;

    private final Set<String> tags;
    private final HashMap<String, String> draftNotes;
    private final List<String> keyCards;
    private final List<String> altCommanders;

    private final boolean intendedForAi;
    private final String aiHints;

    private final String sleeveArtKey;
    private final int sleeveArtOffset;

    public boolean isIntendedForAi() {
        return intendedForAi;
    }

    public String getAiHints() {
        return aiHints;
    }

    public DeckFileHeader(final FileSection kvPairs) {
        this.name = kvPairs.get(DeckFileHeader.NAME);
        this.comment = kvPairs.get(DeckFileHeader.COMMENT);
        this.deckType = DeckFormat.smartValueOf(kvPairs.get(DeckFileHeader.DECK_TYPE), DeckFormat.Constructed);
        this.sourceUrl = kvPairs.get(DeckFileHeader.SOURCE_URL);
        this.releaseSet = kvPairs.get(DeckFileHeader.SET);
        this.releaseDate = parseDate(kvPairs.get(DeckFileHeader.DATE));
        this.customPool = kvPairs.getBoolean(DeckFileHeader.CSTM_POOL);
        this.intendedForAi = "computer".equalsIgnoreCase(kvPairs.get(DeckFileHeader.PLAYER)) || "ai".equalsIgnoreCase(kvPairs.get(DeckFileHeader.PLAYER_TYPE));
        this.aiHints = kvPairs.get(DeckFileHeader.AI_HINTS);
        this.sleeveArtKey = kvPairs.get(DeckFileHeader.SLEEVE_ART);
        this.sleeveArtOffset = kvPairs.getInt(DeckFileHeader.SLEEVE_OFFSET, Deck.DEFAULT_SLEEVE_OFFSET);

        this.tags = new TreeSet<>();
        
        String rawTags = kvPairs.get(DeckFileHeader.TAGS);
        if( StringUtils.isNotBlank(rawTags) ) {
            for( String t: rawTags.split(TAGS_SEPARATOR))
                if ( StringUtils.isNotBlank(t))
                    tags.add(t.trim());
        }
        this.draftNotes = new HashMap<>();
        extractDraftNotes(kvPairs.get(DeckFileHeader.DRAFT_NOTES));

        this.keyCards = new ArrayList<>();
        String rawKeyCards = kvPairs.get(DeckFileHeader.KEY_CARDS);
        if (StringUtils.isNotBlank(rawKeyCards) ) {
            for (String k: rawKeyCards.split(";"))
                if (StringUtils.isNotBlank(k))
                    keyCards.add(k.trim());
        }

        this.altCommanders = new ArrayList<>();
        String rawAltCommanders = kvPairs.get(DeckFileHeader.ALT_COMMANDERS);
        if (StringUtils.isNotBlank(rawAltCommanders)) {
            for (String c : rawAltCommanders.split(";"))
                if (StringUtils.isNotBlank(c))
                    altCommanders.add(c.trim());
        }
    }

    private void extractDraftNotes(String rawNotes) {
        if (StringUtils.isBlank(rawNotes)) {
            return;
        }

        for (String t : rawNotes.split("\\|")) {
            if (StringUtils.isBlank(t)) {
                continue;
            }

            String[] notes = t.trim().split(":", 2);

            if (notes[0].trim().isEmpty() || notes[1].trim().isEmpty()) {
                continue;
            }

            draftNotes.put(notes[0].trim(), notes[1].trim());
        }
    }

    public final boolean isCustomPool() {
        return this.customPool;
    }

    public final String getName() {
        return this.name;
    }

    public final String getComment() {
        return this.comment;
    }

    public final DeckFormat getDeckType() {
        return this.deckType;
    }

    public String getSourceUrl() {
        return sourceUrl;
    }

    public String getReleaseSet() {
        return releaseSet;
    }

    public LocalDate getReleaseDate() {
        return releaseDate;
    }

    private static LocalDate parseDate(final String date) {
        if (StringUtils.isBlank(date)) {
            return null;
        }
        try {
            return LocalDate.parse(date.trim());
        } catch (final DateTimeParseException e) {
            return null;
        }
    }

    public final Set<String> getTags() {
        return tags;
    }

    public final HashMap<String, String> getDraftNotes() {
        return draftNotes;
    }

    public final List<String> getKeyCards() {
        return keyCards;
    }

    public final List<String> getAltCommanders() {
        return altCommanders;
    }

    public final String getSleeveArtKey() {
        return sleeveArtKey;
    }

    public final int getSleeveArtOffset() {
        return sleeveArtOffset;
    }
}
