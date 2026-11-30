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
package forge.localinstance.properties;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeSet;

import forge.MulliganDefs;
import forge.card.CardEdition;
import forge.card.SetExclusions;
import forge.game.GameLogEntryType;
import forge.game.GameLogVerbosity;
import forge.util.FileUtil;

public class ForgePreferences extends AbstractPreferences<ForgePreferences.FPref> {

    /**
     * Preference identifiers and their default values.
     */
    public enum FPref implements AbstractPreferences.IPref {
        PLAYER_NAME (""),

        // Desktop only
        UI_COMPACT_MAIN_MENU ("false"),
        UI_SCREENREADER_OPTIMIZE("false"),
        UI_TOUCHSCREEN_OPTIMIZE("false"),
        UI_DOCK_LAYOUT (""),
        UI_IMAGE_CACHE_MAXIMUM("400"),

        // Mobile only
        UI_LANDSCAPE_MODE ("false"),
        UI_FULLSCREEN_MODE ("false"),
        UI_BORDERLESS_FULLSCREEN ("false"),
        UI_KEEP_MOUSE_IN_FULLSCREEN ("false"),
        UI_VIDEO_MODE ("720p"),
        UI_SELECTOR_MODE ("Default"),
        UI_ANDROID_MINIMIZE_ON_SCRLOCK("false"),
        UI_ANIMATED_CARD_TAPUNTAP("true"),
        UI_DISABLE_IMAGES_EFFECT_CARDS("false"),
        UI_ENABLE_PRELOAD_EXTENDED_ART("false"),
        UI_ENABLE_BORDER_MASKING("Crop"),
        UI_ENABLE_MATCH_SCROLL_INDICATOR("false"),
        UI_ENABLE_MAGNIFIER("true"),
        UI_SHOW_FPS("false"),
        UI_ENABLE_DISPOSE_TEXTURES("false"),
        UI_AUTO_CACHE_SIZE("false"),
        UI_ANDROID_ORIGINAL_TEXTURE_QUALITY("false"),
        UI_ARROW_OPTION("Default"),
        UI_LOAD_UNKNOWN_CARDS("true"),
        UI_SINGLE_CARD_ZOOM("false"),
        UI_LIBGDX_TEXTURE_FILTERING("true"),
        MATCH_HOT_SEAT_MODE("false"),

        UI_MATCHES_PER_GAME("3"),
        UI_LOBBY_SETUP(""),
        UI_RANDOM_FOIL ("false"),
        UI_AVATARS ("0,1"),
        UI_SLEEVES ("0,1"),
        UI_SLEEVE_ART_LIBRARY (""),
        UI_SHOW_CARD_OVERLAYS ("true"),
        UI_OVERLAY_CARD_NAME ("true"),
        UI_OVERLAY_CARD_POWER ("true"),
        UI_OVERLAY_CARD_MANA_COST ("true"),
        UI_OVERLAY_CARD_PERPETUAL_MANA_COST ("true"),
        UI_OVERLAY_CARD_ID ("true"),
        UI_OVERLAY_ABILITY_ICONS("true"),
        UI_OVERLAY_DRAFT_RANKING("true"),
        UI_ENABLE_ONLINE_IMAGE_FETCHER ("true"),
        UI_CACHE_CARD_FRAMES ("true"),
        UI_CARD_DOWNLOAD_LANG ("en"),
        UI_PREFER_LANG_FOR_UNIQUE_CARDS ("false"),
        UI_PREFERRED_ART("LATEST_ART_ALL_EDITIONS"),
        UI_SMART_CARD_ART("true"),
        UI_EXCLUDED_SETS(""), // entries read by SetExclusions
        UI_AUTO_AIDECK_SELECTION("true"),
        UI_DISABLE_CARD_IMAGES ("false"),
        UI_REVERSE_PROMPT_BUTTON ("false"),
        UI_OVERLAY_FOIL_EFFECT ("true"),
        UI_HIDE_REMINDER_TEXT ("false"),
        UI_HIDE_PHASESTOP("false"),
        UI_CARD_IMAGE_RENDER_USE_SANS_SERIF_FONT ("true"),
        UI_CARD_IMAGE_RENDER_HIDE_REMINDER_TEXT ("true"),
        UI_OPEN_PACKS_INDIV ("false"),
        UI_STACK_CREATURES ("false"),
        UI_SEPARATE_COMBAT_STACKS("false"),
        UI_GROUP_PERMANENTS ("default"),
        UI_MAX_STACK_DEPTH ("4"),
        UI_TOKENS_IN_SEPARATE_ROW("false"),
        UI_SCALE_LARGER ("true"),
        UI_RENDER_BLACK_BORDERS ("true"),
        UI_SHOW_TARGET_BOX ("false"),
        UI_SHOW_ACTIONABLE_HIGHLIGHTS ("false"),
        UI_SHOW_AUTOTAP_PREVIEW ("false"),
        UI_RECORD_REPLAYS ("true"),
        UI_ACTIONABLE_HIGHLIGHT_COLOR ("66CCFF"),
        UI_SHOW_LINKED_EXILE_CARDS ("true"),
        UI_LARGE_CARD_VIEWERS ("false"),
        UI_RANDOM_ART_IN_POOLS ("true"),
        UI_COMPACT_PROMPT ("false"),
        UI_COMPACT_TABS ("false"),
        UI_COMPACT_LIST_ITEMS ("false"),
        UI_SMALL_DECK_VIEWER ("false"),
        UI_DETAILED_SPELLDESC_IN_PROMPT ("true"),
        UI_GRAY_INACTIVE_TEXT ("true"),
        UI_SKIN ("Default"),
        UI_CJK_FONT (""),
        UI_TARGETING_OVERLAY ("2"),
        UI_TIMED_TARGETING_OVERLAY_UPDATES ("true"),
        UI_CLONE_MODE_SOURCE ("false"),
        UI_MATCH_IMAGE_VISIBLE ("true"),
        UI_LOCK_TITLE_BAR ("false"),
        UI_HIDE_GAME_TABS ("false"),
        UI_MULTIPLAYER_FIELD_LAYOUT ("OFF"),
        UI_MULTIPLAYER_FIELD_PANELS ("SPLIT"),
        UI_CLOSE_ACTION ("NONE"),
        UI_MANA_LOST_PROMPT ("false"),
        UI_STACK_EFFECT_NOTIFICATION_POLICY ("Never"),
        UI_LAND_PLAYED_NOTIFICATION_POLICY ("Never"),
        UI_PAUSE_WHILE_MINIMIZED("false"),
        UI_DISPLAY_CURRENT_COLORS(ForgeConstants.DISP_CURRENT_COLORS_NEVER),
        UI_FILTER_LANDS_BY_COLOR_IDENTITY("true"),
        UI_ALLOW_ESC_TO_END_TURN ("false"),
        UI_ALT_PLAYERINFOLAYOUT ("false"),
        UI_ALT_PLAYERZONETABS ("false"),
        UI_COMPACT_LANDSCAPE_LAYOUT ("Left"),
        UI_FROSTED_STYLE ("true"),
        UI_COMPACT_ZONE_TABS ("true"),
        UI_COMPACT_HIDE_MENU ("false"),
        UI_UNIFIED_PHASE_LABEL ("true"),
        UI_COMPACT_DOUBLE_TABS ("true"),
        YIELD_INTERRUPT_ON_ATTACKERS ("true"),
        YIELD_INTERRUPT_ON_OPPONENT_SPELL ("true"),
        YIELD_INTERRUPT_ON_TARGETING ("false"),
        YIELD_INTERRUPT_ON_TRIGGERS ("false"),
        YIELD_INTERRUPT_ON_REVEAL ("false"),
        YIELD_INTERRUPT_ON_MASS_REMOVAL ("false"),
        YIELD_AUTO_PASS_NO_ACTIONS ("false"),
        YIELD_AUTO_PASS_RESPECTS_INTERRUPTS ("false"),
        YIELD_AVAILABLE_ACTIONS_BUDGET_MS ("0"),
        YIELD_SKIP_PHASE_DELAY ("false"),
        YIELD_SKIP_RESOLVE_DELAY ("false"),
        YIELD_SUPPRESS_ON_OWN_TURN ("true"),
        YIELD_SUPPRESS_AFTER_END ("true"),
        YIELD_DECLINE_SCOPE_STACK_YIELD ("NEVER"),
        YIELD_DECLINE_SCOPE_NO_ACTIONS ("NEVER"),
        UI_AUTO_DECISION_MODE (ForgeConstants.AUTO_DECISION_PER_ABILITY),
        UI_SHOW_STORM_COUNT_IN_PROMPT ("false"),
        UI_REMIND_ON_PRIORITY ("false"),
        UI_CARD_COUNTER_DISPLAY_TYPE(ForgeConstants.CounterDisplayType.TEXT.getName()),
        UI_CARD_COUNTER_DISPLAY_LOCATION(ForgeConstants.CounterDisplayLocation.TOP.getName()),
        ALLOW_CUSTOM_CARDS_IN_DECKS_CONFORMANCE("false"),
        UI_ALLOW_ORDER_GRAVEYARD_WHEN_NEEDED ("Never"),
        UI_UNDO_MODE (ForgeConstants.UNDO_MODE_FREE),
        UI_SEPARATE_UNDO_BUTTON ("true"),
        UI_DEFAULT_FONT_SIZE("12"),
        UI_CARD_ART_FORMAT("Full"),
        UI_SELECT_FROM_CARD_DISPLAYS("true"),
        UI_SWITCH_STATES_DECKVIEW("Switch back on hover"),
        UI_ORDER_HAND("false"),
        UI_HAND_MAX_CARDS_PER_ROW("0"),
        UI_HAND_NO_OVERLAP("false"),
        UI_ZONE_TAB_NEW_COUNT("true"),
        UI_ENABLE_AI_PICKER("false"),
        UI_GROUP_IDENTICAL_CARDS("false"),
        UI_CARD_PLAY_ANIMATION_STYLE("Rotate"),
        UI_COIN_DICE_ANIMATION("true"),
        UI_ENABLE_SOUNDS ("true"),
        UI_ENABLE_MUSIC ("true"),
        UI_VOL_SOUNDS ("100"),
        UI_VOL_MUSIC ("100"),
        UI_PAUSE_MUSIC_ON_FOCUS_LOSS ("true"),
        UI_ALT_SOUND_SYSTEM ("false"),
        UI_CURRENT_SOUND_SET("Default"),
        UI_CURRENT_MUSIC_SET("Default"),

        UI_VIBRATE_INTENSITY("100"),
        UI_VIBRATE_ON_LIFE_LOSS("true"),
        UI_VIBRATE_ON_LONG_PRESS("true"),
        UI_VIBRATE_ON_ENEMY_ENCOUNTER("true"),
        UI_VIBRATE_ON_ADVENTURE_REWARD("true"),
        UI_VIBRATE_ON_SHOP_ACTION("true"),

        UI_LANGUAGE("en-US"),

        AUTO_UPDATE("none"),
        USE_SENTRY("false"), // this controls whether automated bug reporting is done or not
        CHECK_SNAPSHOT_AT_STARTUP("true"),
        MAX_LOG_FILES("10"), // applied per category: up to N forge.*.log backups AND N network log entries

        NEW_GAME_SCREEN("Constructed"),
        LOAD_GAME_SCREEN("BoosterDraft"),
        PLAY_ONLINE_SCREEN("Lobby"),

        SUBMENU_CURRENTMENU ("CONSTRUCTED"),
        SUBMENU_SANCTIONED ("true"),
        SUBMENU_ONLINE ("false"),
        SUBMENU_GAUNTLET ("false"),
        SUBMENU_ROGUE ("true"),
        SUBMENU_QUEST ("false"),
        SUBMENU_PUZZLE("false"),
        SUBMENU_SETTINGS ("false"),
        SUBMENU_UTILITIES ("false"),

        UI_CURRENT_AI_PROFILE ("Default"),
        MATCH_AI_SIDEBOARDING_MODE("AI"),
        MATCH_AI_TIMEOUT("5"),
        MATCH_AI_FLAT_MONTE_CARLO("true"),
        UI_ENABLE_AI_CHEATS ("false"),
        //MATCH_EXPERIMENTAL_RESTORE("false"),

        ENFORCE_DECK_LEGALITY ("true"),
        PERFORMANCE_MODE ("false"),
        FILTERED_HANDS ("false"),
        MULLIGAN_RULE(MulliganDefs.getDefaultRule().name()),

        UI_ANTE ("false"),
        UI_ANTE_MATCH_RARITY ("false"),
        UI_ANTE_INCLUDE_BASIC_LANDS ("false"),

        LEGACY_MANABURN("false"),
        LEGACY_ORDER_COMBATANTS("false"),

        DEV_MODE_ENABLED ("false"),
        DEV_WORKSHOP_SYNTAX ("false"),
        DEV_LOG_ENTRY_TYPE (GameLogVerbosity.MEDIUM.name()),
        DEV_LOG_CUSTOM_TYPES (defaultCustomLogTypes()),
        UI_LOG_SHOW_CARD_IMAGES ("true"),

        LOAD_CARD_SCRIPTS_LAZILY ("false"),
        LOAD_ARCHIVED_FORMATS ("false"),
        PRELOAD_CUSTOM_DRAFTS ("false"),

        DECK_DEFAULT_CARD_LIMIT ("4"),
        DECKGEN_CARDBASED ("true"),
        DECKGEN_SINGLETONS ("false"),
        DECKGEN_ARTIFACTS ("false"),
        DECKGEN_NOSMALL ("false"),
        DECKGEN_MAXIMUM_COMMANDER_BRACKET("5"),

        PROMPT_FOR_AUTOSELL ("true"),
        ADV_COMMANDER_AUTOSELL_VARIANT("true"),

        PHASE_AI_UPKEEP ("false"),
        PHASE_AI_DRAW ("false"),
        PHASE_AI_MAIN1 ("false"),
        PHASE_AI_BEGINCOMBAT ("true"),
        PHASE_AI_DECLAREATTACKERS ("true"),
        PHASE_AI_DECLAREBLOCKERS ("true"),
        PHASE_AI_FIRSTSTRIKE ("false"),
        PHASE_AI_COMBATDAMAGE ("false"),
        PHASE_AI_ENDCOMBAT ("false"),
        PHASE_AI_MAIN2 ("false"),
        PHASE_AI_EOT ("true"),
        PHASE_AI_CLEANUP ("false"),

        PHASE_HUMAN_UPKEEP ("false"),
        PHASE_HUMAN_DRAW ("false"),
        PHASE_HUMAN_MAIN1 ("true"),
        PHASE_HUMAN_BEGINCOMBAT ("false"),
        PHASE_HUMAN_DECLAREATTACKERS ("false"),
        PHASE_HUMAN_DECLAREBLOCKERS ("true"),
        PHASE_HUMAN_FIRSTSTRIKE ("false"),
        PHASE_HUMAN_COMBATDAMAGE ("false"),
        PHASE_HUMAN_ENDCOMBAT ("false"),
        PHASE_HUMAN_MAIN2 ("true"),
        PHASE_HUMAN_EOT ("false"),
        PHASE_HUMAN_CLEANUP ("false"),

        ZONE_LOC_HUMAN_HAND(""),
        ZONE_LOC_HUMAN_LIBRARY(""),
        ZONE_LOC_HUMAN_GRAVEYARD(""),
        ZONE_LOC_HUMAN_EXILE(""),
        ZONE_LOC_HUMAN_FLASHBACK(""),
        ZONE_LOC_HUMAN_COMMAND(""),
        ZONE_LOC_HUMAN_ANTE(""),
        ZONE_LOC_HUMAN_SIDEBOARD(""),

        ZONE_LOC_AI_HAND(""),
        ZONE_LOC_AI_LIBRARY(""),
        ZONE_LOC_AI_GRAVEYARD(""),
        ZONE_LOC_AI_EXILE(""),
        ZONE_LOC_AI_FLASHBACK(""),
        ZONE_LOC_AI_COMMAND(""),
        ZONE_LOC_AI_ANTE(""),
        ZONE_LOC_AI_SIDEBOARD(""),

        UI_ZONE_DOCK_ZONES(""),
        UI_ZONE_DOCK_ZONES_OTHER(""),

        CHAT_WINDOW_LOC(""),

        CONSTRUCTED_P1_DECK_STATE(""),
        CONSTRUCTED_P2_DECK_STATE(""),
        CONSTRUCTED_P3_DECK_STATE(""),
        CONSTRUCTED_P4_DECK_STATE(""),
        CONSTRUCTED_P5_DECK_STATE(""),
        CONSTRUCTED_P6_DECK_STATE(""),
        CONSTRUCTED_P7_DECK_STATE(""),
        CONSTRUCTED_P8_DECK_STATE(""),
        COMMANDER_P1_DECK_STATE(""),
        COMMANDER_P2_DECK_STATE(""),
        COMMANDER_P3_DECK_STATE(""),
        COMMANDER_P4_DECK_STATE(""),
        COMMANDER_P5_DECK_STATE(""),
        COMMANDER_P6_DECK_STATE(""),
        COMMANDER_P7_DECK_STATE(""),
        COMMANDER_P8_DECK_STATE(""),
        OATHBREAKER_P1_DECK_STATE(""),
        OATHBREAKER_P2_DECK_STATE(""),
        OATHBREAKER_P3_DECK_STATE(""),
        OATHBREAKER_P4_DECK_STATE(""),
        OATHBREAKER_P5_DECK_STATE(""),
        OATHBREAKER_P6_DECK_STATE(""),
        OATHBREAKER_P7_DECK_STATE(""),
        OATHBREAKER_P8_DECK_STATE(""),
        TINY_LEADER_P1_DECK_STATE(""),
        TINY_LEADER_P2_DECK_STATE(""),
        TINY_LEADER_P3_DECK_STATE(""),
        TINY_LEADER_P4_DECK_STATE(""),
        TINY_LEADER_P5_DECK_STATE(""),
        TINY_LEADER_P6_DECK_STATE(""),
        TINY_LEADER_P7_DECK_STATE(""),
        TINY_LEADER_P8_DECK_STATE(""),
        DUEL_COMMANDER_P1_DECK_STATE(""),
        DUEL_COMMANDER_P2_DECK_STATE(""),
        DUEL_COMMANDER_P3_DECK_STATE(""),
        DUEL_COMMANDER_P4_DECK_STATE(""),
        DUEL_COMMANDER_P5_DECK_STATE(""),
        DUEL_COMMANDER_P6_DECK_STATE(""),
        DUEL_COMMANDER_P7_DECK_STATE(""),
        DUEL_COMMANDER_P8_DECK_STATE(""),
        BRAWL_P1_DECK_STATE(""),
        BRAWL_P2_DECK_STATE(""),
        BRAWL_P3_DECK_STATE(""),
        BRAWL_P4_DECK_STATE(""),
        BRAWL_P5_DECK_STATE(""),
        BRAWL_P6_DECK_STATE(""),
        BRAWL_P7_DECK_STATE(""),
        BRAWL_P8_DECK_STATE(""),

        SHORTCUT_SHOWSTACK ("83"),
        SHORTCUT_SHOWCOMBAT ("67"),
        SHORTCUT_SHOWCONSOLE ("76"),
        SHORTCUT_SHOWDEV ("68"),
        SHORTCUT_UNDO ("17 90"),
        SHORTCUT_CONCEDE ("17 81"),
        SHORTCUT_ENDTURN ("17 69"),
        SHORTCUT_ALPHASTRIKE ("17 65"),
        SHORTCUT_SHOWTARGETING ("84"),
        SHORTCUT_AUTOYIELD_ALWAYS_YES ("89"),
        SHORTCUT_AUTOYIELD_ALWAYS_NO ("78"),
        SHORTCUT_YIELD_OPTIONS ("17 89"),
        SHORTCUT_YIELD_AUTO_PASS ("80"),
        SHORTCUT_MACRO_RECORD ("16 82"),
        SHORTCUT_MACRO_NEXT_ACTION ("16 50"),
        SHORTCUT_MACRO_REPEAT_ACTIONS ("16 51"),
        SHORTCUT_CARD_ZOOM("90"),
        SHORTCUT_SHOWHOTKEYS("72"),
        SHORTCUT_PANELTABS("17 84"),
        SHORTCUT_CARDOVERLAYS("17 79"),

        LAST_IMPORTED_CUBE_ID(""),

        ADV_DISPLAY_PRICE_IN_REWARD_SCREEN("true"),

        WELCOME_SHOWN("true");

        private final String strDefaultVal;

        FPref(final String s0) {
            this.strDefaultVal = s0;
        }

        @Override
        public String getDefault() {
            return strDefaultVal;
        }

        private static String defaultCustomLogTypes() {
            StringJoiner sj = new StringJoiner(",");
            for (GameLogEntryType t : GameLogEntryType.values()) {
                sj.add(t.name());
            }
            return sj.toString();
        }

        public static FPref[] CONSTRUCTED_DECK_STATES = {
            CONSTRUCTED_P1_DECK_STATE, CONSTRUCTED_P2_DECK_STATE,
            CONSTRUCTED_P3_DECK_STATE, CONSTRUCTED_P4_DECK_STATE,
            CONSTRUCTED_P5_DECK_STATE, CONSTRUCTED_P6_DECK_STATE,
            CONSTRUCTED_P7_DECK_STATE, CONSTRUCTED_P8_DECK_STATE };

        public static FPref[] COMMANDER_DECK_STATES = {
                COMMANDER_P1_DECK_STATE, COMMANDER_P2_DECK_STATE,
                COMMANDER_P3_DECK_STATE, COMMANDER_P4_DECK_STATE,
                COMMANDER_P5_DECK_STATE, COMMANDER_P6_DECK_STATE,
                COMMANDER_P7_DECK_STATE, COMMANDER_P8_DECK_STATE };

        public static FPref[] OATHBREAKER_DECK_STATES = {
                OATHBREAKER_P1_DECK_STATE, OATHBREAKER_P2_DECK_STATE,
                OATHBREAKER_P3_DECK_STATE, OATHBREAKER_P4_DECK_STATE,
                OATHBREAKER_P5_DECK_STATE, OATHBREAKER_P6_DECK_STATE,
                OATHBREAKER_P7_DECK_STATE, OATHBREAKER_P8_DECK_STATE };

        public static FPref[] TINY_LEADER_DECK_STATES = {
                TINY_LEADER_P1_DECK_STATE, TINY_LEADER_P2_DECK_STATE,
                TINY_LEADER_P3_DECK_STATE, TINY_LEADER_P4_DECK_STATE,
                TINY_LEADER_P5_DECK_STATE, TINY_LEADER_P6_DECK_STATE,
                TINY_LEADER_P7_DECK_STATE, TINY_LEADER_P8_DECK_STATE };

        public static FPref[] DUEL_COMMANDER_DECK_STATES = {
                DUEL_COMMANDER_P1_DECK_STATE, DUEL_COMMANDER_P2_DECK_STATE,
                DUEL_COMMANDER_P3_DECK_STATE, DUEL_COMMANDER_P4_DECK_STATE,
                DUEL_COMMANDER_P5_DECK_STATE, DUEL_COMMANDER_P6_DECK_STATE,
                DUEL_COMMANDER_P7_DECK_STATE, DUEL_COMMANDER_P8_DECK_STATE };

        public static FPref[] BRAWL_DECK_STATES = {
                BRAWL_P1_DECK_STATE, BRAWL_P2_DECK_STATE,
                BRAWL_P3_DECK_STATE, BRAWL_P4_DECK_STATE,
                BRAWL_P5_DECK_STATE, BRAWL_P6_DECK_STATE,
                BRAWL_P7_DECK_STATE, BRAWL_P8_DECK_STATE };

        /** Phase stop prefs in PhaseType order (UPKEEP through CLEANUP, skipping UNTAP). */
        public static FPref[] PHASES_AI = {
                PHASE_AI_UPKEEP, PHASE_AI_DRAW, PHASE_AI_MAIN1,
                PHASE_AI_BEGINCOMBAT, PHASE_AI_DECLAREATTACKERS,
                PHASE_AI_DECLAREBLOCKERS, PHASE_AI_FIRSTSTRIKE,
                PHASE_AI_COMBATDAMAGE, PHASE_AI_ENDCOMBAT,
                PHASE_AI_MAIN2, PHASE_AI_EOT, PHASE_AI_CLEANUP };
        public static FPref[] PHASES_HUMAN = {
                PHASE_HUMAN_UPKEEP, PHASE_HUMAN_DRAW, PHASE_HUMAN_MAIN1,
                PHASE_HUMAN_BEGINCOMBAT, PHASE_HUMAN_DECLAREATTACKERS,
                PHASE_HUMAN_DECLAREBLOCKERS, PHASE_HUMAN_FIRSTSTRIKE,
                PHASE_HUMAN_COMBATDAMAGE, PHASE_HUMAN_ENDCOMBAT,
                PHASE_HUMAN_MAIN2, PHASE_HUMAN_EOT, PHASE_HUMAN_CLEANUP };

    }

    /** Instantiates a ForgePreferences object. */
    public ForgePreferences() {
        super(ForgeConstants.MAIN_PREFS_FILE, FPref.class);
        // the removed Un-card setting became an exclusion of the Funny tag; saving drops the old line
        if (FileUtil.readFile(ForgeConstants.MAIN_PREFS_FILE).contains("UI_LOAD_NONLEGAL_CARDS=false")) {
            Set<String> excluded = getPrefSet(FPref.UI_EXCLUDED_SETS);
            excluded.add(SetExclusions.tagEntry(CardEdition.FUNNY_TAG));
            setPrefSet(FPref.UI_EXCLUDED_SETS, excluded);
        }
    }

    /** Parse the custom log types preference into a Set. */
    public Set<GameLogEntryType> getCustomLogTypes() {
        final String stored = getPref(FPref.DEV_LOG_CUSTOM_TYPES);
        if (stored == null || stored.isEmpty()) {
            return EnumSet.allOf(GameLogEntryType.class);
        }
        final EnumSet<GameLogEntryType> types = EnumSet.noneOf(GameLogEntryType.class);
        for (String name : stored.split(",")) {
            try {
                types.add(GameLogEntryType.valueOf(name.trim()));
            } catch (IllegalArgumentException ignored) {}
        }
        return types;
    }

    /** Serialize and save the custom log types preference. */
    public void setCustomLogTypes(final Set<GameLogEntryType> types) {
        final StringJoiner sj = new StringJoiner(",");
        for (GameLogEntryType t : GameLogEntryType.values()) {
            if (types.contains(t)) {
                sj.add(t.name());
            }
        }
        setPref(FPref.DEV_LOG_CUSTOM_TYPES, sj.toString());
        save();
    }

    public Set<String> getPrefSet(final FPref pref) {
        final Set<String> entries = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (String entry : getPref(pref).split(",")) {
            if (!entry.isBlank()) {
                entries.add(entry.trim());
            }
        }
        return entries;
    }

    public void setPrefSet(final FPref pref, final Collection<String> entries) {
        setPref(pref, String.join(",", entries));
        save();
    }

    @Override
    protected FPref[] getEnumValues() {
        return FPref.values();
    }

    @Override
    protected FPref valueOf(final String name) {
        try {
            return FPref.valueOf(name);
        }
        catch (final Exception e) {
            return null;
        }
    }

    // one for normal mode, one for quest mode
    public static boolean DEV_MODE;
    public static boolean UPLOAD_DRAFT;
}
