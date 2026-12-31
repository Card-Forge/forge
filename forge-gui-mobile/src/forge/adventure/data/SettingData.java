package forge.adventure.data;

import java.util.HashMap;

/**
 * Data class that will be used to read Json configuration files
 * SettingData
 * contains settings outside of the chosen adventure
 */
public class SettingData {

	public int width;
    public int height;
    public String plane;
    public boolean fullScreen;
    public boolean borderlessFullScreen; //with fullScreen: fill the screen without minimizing when another app or monitor takes focus, see GameLauncher
    public String videomode;
    public String lastActiveSave;
    // Legacy ratio adjustments, no longer used (cards keep their ratio automatically). Kept so older settings.json files still parse.
    public Float rewardCardAdj;
    public Float cardTooltipAdj;
    public Float rewardCardAdjLandscape;
    public Float cardTooltipAdjLandscape;
    public int uiScaling; // percent of the default UI size, 0 for the default
    public float worldZoom; // world camera zoom, above 1 shows more of the map, 0 for the default
    public boolean dayNightBG;
    public boolean disableWinLose;
    public boolean disableNotForSale;
    public boolean showShopOverlay;
    public boolean useAllCardVariants;
    public boolean disableCrackedItems;
    // read only to move it to the excluded sets, since an unknown field would reset every setting
    public boolean excludeAlchemyVariants;
    public boolean generateLDADecks;
    public boolean bindEquipmentLoadoutsToDecks;
    public boolean drawChevronsToHiddenEnemiesInClearQuest;
    public boolean preferEraMatchedTokenArt;
    // Preserve explicitly stored global choices from the original background settings.
    public Boolean enableExtraBattleBackgrounds;
    public HashMap<String, Boolean> extraBattleBackgroundsByPlane = new HashMap<>();
    public HashMap<String, String> battleBackgroundSources = new HashMap<>();
    public HashMap<String, Boolean> useCustomBattleBackgroundSources = new HashMap<>();
}
