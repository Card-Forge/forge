package forge.adventure.util;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Json;
import com.badlogic.gdx.utils.JsonWriter;
import com.badlogic.gdx.utils.ObjectMap;
import forge.CardStorageReader;
import forge.Forge;
import forge.ImageKeys;
import forge.adventure.data.*;
import forge.card.*;
import forge.deck.Deck;
import forge.deck.DeckProxy;
import forge.deck.DeckgenUtil;
import forge.game.GameType;
import forge.gui.GuiBase;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgeProfileProperties;
import forge.model.FModel;
import forge.util.Aggregates;
import forge.util.FileUtil;

import java.io.*;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.*;
import java.util.function.Supplier;

/**
 * Main resource class to access files from the selected adventure
 */
public class Config {
    private static Config currentConfig;
    private final String commonDirectoryName = "common";
    private final String prefix;
    private final String commonPrefix;
    private final HashMap<String, FileHandle> Cache = new HashMap<>();
    private ConfigData configData;
    private String[] planeRestrictedEditions, planeAllowedEditions;
    private boolean excludedSetsNoticePending, placeIgnoresExcludedSets, resourcesLoaded;
    private Set<String> excludedEditionCodes = Collections.emptySet();
    private Set<String> partlyExcludedEditionCodes = Collections.emptySet();
    private final String[] adventures;
    private SettingData settingsData;
    private String Lang = "en-us";
    private final String plane;
    private ObjectMap<String, ObjectMap<String, Sprite>> atlasSprites = new ObjectMap<>();
    private ObjectMap<PointOfInterestData, Array<Sprite>> poiSprites = new ObjectMap<>();
    private ObjectMap<String, ObjectMap<String, Array<Sprite>>> animatedSprites = new ObjectMap<>();

    private final FolderDeckCatalog preconDeckCatalog = new FolderDeckCatalog("decks/starter/precon/", false);
    private final FolderDeckCatalog commanderPreconDeckCatalog = new FolderDeckCatalog("decks/starter/commanderprecon/", true);
    private static final StringBuilder stringBuilder = new StringBuilder(256);
    private static final HashMap<String, String> langPathsMap = new HashMap<>(512);


    static public Config instance() {
        if (currentConfig == null)
            currentConfig = new Config();
        return currentConfig;
    }

    private Config() {
        String path = resPath();
        FilenameFilter planesFilter = (file, s) -> !s.contains(".") && !s.equals(commonDirectoryName);

        adventures = new File(GuiBase.isMobile() ? ForgeConstants.ADVENTURE_DIR : path + "/res/adventure").list(planesFilter);
        try {
            settingsData = new Json().fromJson(SettingData.class, new FileHandle(ForgeConstants.USER_ADVENTURE_DIR + "settings.json"));
        } catch (Exception e) {
            settingsData = new SettingData();
        }
        if (settingsData.plane == null || settingsData.plane.isEmpty()) {
            if (adventures != null && adventures.length >= 1) {
                //init Shandalar as default plane if found...
                for (String plane : adventures) {
                    if (plane.equalsIgnoreCase("Shandalar"))
                        settingsData.plane = plane;
                }
                //if can't find shandalar, just get any random plane available
                if (settingsData.plane == null || settingsData.plane.isEmpty())
                    settingsData.plane = Aggregates.random(adventures);
            }
        }
        plane = settingsData.plane;

        if (settingsData.width == 0 || settingsData.height == 0) {
            settingsData.width = 1280;
            settingsData.height = 720;
        }
        if (settingsData.videomode == null || settingsData.videomode.isEmpty())
            settingsData.videomode = "720p";

        //prefix = "forge-gui/res/adventure/Shandalar/";
        prefix = getPlanePath(settingsData.plane);
        commonPrefix = resPath() + "/res/adventure/" + commonDirectoryName + "/";

        currentConfig = this;
        if (FModel.getPreferences() != null)
            Lang = FModel.getPreferences().getPref(ForgePreferences.FPref.UI_LANGUAGE);
        FileHandle file = new FileHandle(prefix + "config.json");
        //TODO: Plane's config file should be merged with the common config file.
        if(!file.exists())
            file = new FileHandle(commonPrefix + "config.json");
        try {
            configData = new Json().fromJson(ConfigData.class, file);
        } catch (Exception e) {
            e.printStackTrace();
            configData = new ConfigData();
        }
    }

    private String resPath() {
        // Android/iOS: resources live at ASSETS_DIR (extracted storage / app bundle);
        // the desktop-relative "./res" probes below never match there
        if (GuiBase.isMobile()) {
            return ForgeConstants.ASSETS_DIR;
        }
        return Files.exists(Paths.get("./res")) ? "./" : Files.exists(Paths.get("./forge-gui/")) ? "./forge-gui/" : "../forge-gui";
    }

    public String getPlanePath(String plane) {
        if (plane.startsWith("<user>")) {
            return ForgeConstants.USER_ADVENTURE_DIR + "/userplanes/" + plane.substring("<user>".length()) + "/";
        } else {
            return resPath() + "/res/adventure/" + plane + "/";
        }
    }

    public ConfigData getConfigData() {
        return configData;
    }

    /** False where the content's author ignores excluded sets, which keeps every card. */
    public boolean appliesUserExclusions() {
        return !CardDb.areExclusionsLifted() && FModel.getMagicDb().getCommonCards().hasPrintExclusion();
    }

    /** The editions the player excludes as a whole, kept from the last change so card choices need not scan every edition. */
    public Set<String> getExcludedEditionCodes() {
        return CardDb.areExclusionsLifted() ? Collections.emptySet() : excludedEditionCodes;
    }

    /** The editions with only some prints excluded, kept from the last change as the whole ones are. */
    public Set<String> getPartlyExcludedEditionCodes() {
        return CardDb.areExclusionsLifted() ? Collections.emptySet() : partlyExcludedEditionCodes;
    }

    /** Whether a dungeon, town or enemy lifts the player's exclusions here, rather than the whole plane. */
    public boolean liftsExclusionsLocally() {
        return CardDb.areExclusionsLifted() && !configData.ignoreExcludedSets;
    }

    /** Lifts the player's exclusions while the player is in a dungeon or town whose author ignores them. */
    public void setPlaceIgnoresExcludedSets(boolean ignores) {
        if (placeIgnoresExcludedSets == ignores || !resourcesLoaded)
            return;
        placeIgnoresExcludedSets = ignores;
        if (configData.ignoreExcludedSets)
            return;  // the whole plane already lifts them
        applyUserExclusions();
        applyTokenEditionFilter();
    }

    /** Runs the body with the player's exclusions lifted, for an enemy whose author ignores them. */
    public <T> T withExclusionsLifted(Supplier<T> body) {
        if (CardDb.areExclusionsLifted())
            return body.get();
        // the edition lists hold the player's whole-set exclusions, so the plane's own lists stand in while the body runs
        String[] restricted = configData.restrictedEditions, allowed = configData.allowedEditions;
        configData.restrictedEditions = planeRestrictedEditions;
        configData.allowedEditions = planeAllowedEditions;
        try {
            return CardDb.withExclusionsLifted(body);
        } finally {
            configData.restrictedEditions = restricted;
            configData.allowedEditions = allowed;
        }
    }

    /** Whether the plane's own edition lists allow the edition, leaving the player's exclusions aside. */
    public boolean isPlaneEdition(String code) {
        if (planeAllowedEditions != null && planeAllowedEditions.length > 0)
            return Arrays.asList(planeAllowedEditions).contains(code);
        return planeRestrictedEditions == null || !Arrays.asList(planeRestrictedEditions).contains(code);
    }

    // The player's whole-edition exclusions join the plane's own lists, which every Adventure source already honours
    private void applyUserExclusions() {
        if (planeRestrictedEditions == null) {
            planeRestrictedEditions = configData.restrictedEditions == null ? new String[0] : configData.restrictedEditions;
            planeAllowedEditions = configData.allowedEditions;
        }
        boolean hasWhitelist = planeAllowedEditions != null && planeAllowedEditions.length > 0;
        Set<String> playerExcluded = FModel.getExcludedEditionCodes();
        Set<String> playerPartlyExcluded = FModel.getPartlyExcludedEditionCodes();
        boolean ignore = configData.ignoreExcludedSets || placeIgnoresExcludedSets;
        CardDb.setExclusionsSuspended(ignore);
        if (configData.ignoreExcludedSets) {
            excludedSetsNoticePending = hasWhitelist
                    ? Arrays.stream(planeAllowedEditions).anyMatch(code -> playerExcluded.contains(code) || playerPartlyExcluded.contains(code))
                    : !playerExcluded.isEmpty() || !playerPartlyExcluded.isEmpty();
        }
        excludedEditionCodes = ignore ? Collections.emptySet() : playerExcluded;
        partlyExcludedEditionCodes = ignore ? Collections.emptySet() : playerPartlyExcluded;
        Set<String> excluded = excludedEditionCodes;
        Set<String> restricted = new LinkedHashSet<>(Arrays.asList(planeRestrictedEditions));
        restricted.addAll(excluded);
        configData.restrictedEditions = restricted.toArray(new String[0]);
        if (hasWhitelist)
            configData.allowedEditions = Arrays.stream(planeAllowedEditions).filter(code -> !excluded.contains(code)).toArray(String[]::new);
    }

    /** True once after the player's exclusions would change a plane that ignores them, so the player can be told. */
    public boolean takeExcludedSetsNotice() {
        boolean pending = excludedSetsNoticePending;
        excludedSetsNoticePending = false;
        return pending;
    }

    public static void onExclusionChanged() {
        // outside Adventure the lift must stay off, and loadResources applies the change on return
        if (currentConfig == null || !currentConfig.resourcesLoaded || !Forge.isMobileAdventureMode)
            return;
        currentConfig.applyUserExclusions();
        currentConfig.applyTokenEditionFilter();
        RewardData.invalidateCardPool();
    }

    // Push the plane's allowed/restricted editions and restricted token pairs into TokenDb.
    private void applyTokenEditionFilter() {
        if (configData == null) return;
        String[] allowedArr = configData.allowedEditions;
        String[] restrictedArr = configData.restrictedEditions;
        String[] restrictedTokensArr = configData.restrictedTokens;
        Set<String> allowed = (allowedArr == null || allowedArr.length == 0)
                ? null : new HashSet<>(Arrays.asList(allowedArr));
        Set<String> restricted = (restrictedArr == null || restrictedArr.length == 0)
                ? Collections.emptySet() : new HashSet<>(Arrays.asList(restrictedArr));
        Set<String> restrictedTokens = (restrictedTokensArr == null || restrictedTokensArr.length == 0)
                ? Collections.emptySet() : new HashSet<>(Arrays.asList(restrictedTokensArr));
        FModel.getMagicDb().getAllTokens().setRestrictedTokenEntries(restrictedTokens);
        FModel.getMagicDb().getAllTokens().setPreferEraMatchedArt(
            settingsData != null && settingsData.preferEraMatchedTokenArt);
        if (allowed == null && restricted.isEmpty()) {
            FModel.getMagicDb().getAllTokens().setDefaultEditionFilter(null);
            return;
        }
        FModel.getMagicDb().getAllTokens().setDefaultEditionFilter(edition -> {
            String code = edition.getCode();
            if (restricted.contains(code)) return false;
            return allowed == null || allowed.contains(code);
        });
    }

    public int getBlurDivisor() {
        int val = 1;
        try {
            switch(settingsData.videomode) {
                case "720p":
                case "768p":
                    val = 8;
                    break;
                case "900p":
                case "1080p":
                    val = 16;
                    break;
                case "1440p":
                case "2160p":
                    val = 32;
                    break;
                default:
                    break;
            }
        } catch (Exception e) {
            return val;
        }
        return val;
    }
    public String getPrefix() {
        return prefix;
    }

    public String getLang() {
        return Lang;
    }

    public boolean isExtraBattleBackgroundsEnabled() {
        Boolean enabled = settingsData.extraBattleBackgroundsByPlane == null ? null
                : settingsData.extraBattleBackgroundsByPlane.get(plane);
        if (enabled != null) {
            return enabled;
        }
        if (settingsData.enableExtraBattleBackgrounds != null) {
            return settingsData.enableExtraBattleBackgrounds;
        }
        return !GuiBase.isMobile() && configData.enableExtraBattleBackgroundsByDefault;
    }

    public void setExtraBattleBackgroundsEnabled(boolean enabled) {
        if (settingsData.extraBattleBackgroundsByPlane == null) {
            settingsData.extraBattleBackgroundsByPlane = new HashMap<>();
        }
        settingsData.extraBattleBackgroundsByPlane.put(plane, enabled);
    }

    public String getCachePrefix() {
        String safePlane = getPlane().replaceAll("[^A-Za-z0-9._-]", "_");
        String planeKey = safePlane + "-" + UUID.nameUUIDFromBytes(
                plane.getBytes(StandardCharsets.UTF_8));
        String source = getBattleBackgroundSource();
        String sourceKey = source == null ? "plane-default" : source;
        return ForgeConstants.CACHE_DIR + "adventure" + ForgeConstants.PATH_SEPARATOR
                + planeKey + ForgeConstants.PATH_SEPARATOR
                + UUID.nameUUIDFromBytes(sourceKey.getBytes(StandardCharsets.UTF_8))
                + ForgeConstants.PATH_SEPARATOR;
    }

    public String getBattleBackgroundSource() {
        if (!isUsingCustomBattleBackgroundSource()) {
            return null;
        }
        String source = getCustomBattleBackgroundSource();
        return source == null ? "" : source;
    }

    public String getCustomBattleBackgroundSource() {
        return settingsData.battleBackgroundSources == null ? null
                : settingsData.battleBackgroundSources.get(plane);
    }

    public void setBattleBackgroundSource(String source) {
        if (settingsData.battleBackgroundSources == null) {
            settingsData.battleBackgroundSources = new HashMap<>();
        }
        settingsData.battleBackgroundSources.put(plane, source == null ? "" : source.trim());
    }

    public boolean isUsingCustomBattleBackgroundSource() {
        return settingsData.useCustomBattleBackgroundSources != null
                && Boolean.TRUE.equals(settingsData.useCustomBattleBackgroundSources.get(plane));
    }

    public void setUseCustomBattleBackgroundSource(boolean useCustomSource) {
        if (settingsData.useCustomBattleBackgroundSources == null) {
            settingsData.useCustomBattleBackgroundSources = new HashMap<>();
        }
        settingsData.useCustomBattleBackgroundSources.put(plane, useCustomSource);
    }

    public String getFilePath(String path) {
        return prefix + path;
    }

    public String getCommonFilePath(String path) {
        return commonPrefix + path;
    }

    private String langFilePath(String fullPath, String rootPrefix) {
        if (fullPath == null || rootPrefix == null) return "";

        // return compiled path locations if available
        stringBuilder.setLength(0);
        String cacheKey = stringBuilder.append(rootPrefix).append("|").append(fullPath).toString();

        String cachedPath = langPathsMap.get(cacheKey);
        if (cachedPath != null) {
            return cachedPath;
        }

        // before it uses regex parsing that continually allocate short-lived character arrays so we use this and cache the result
        int lastSlash = fullPath.lastIndexOf('/');
        String baseName = lastSlash != -1 ? fullPath.substring(lastSlash + 1) : fullPath;

        int lastDot = baseName.lastIndexOf('.');
        String nameNoExt = lastDot != -1 ? baseName.substring(0, lastDot) : baseName;
        String ext = lastDot != -1 ? baseName.substring(lastDot) : "";

        stringBuilder.setLength(0);
        String compiledPath = stringBuilder.append(rootPrefix)
            .append("languages/")
            .append(nameNoExt)
            .append("-")
            .append(Lang)
            .append(ext)
            .toString()
            .replace("//", "/");

        langPathsMap.put(cacheKey, compiledPath);
        return compiledPath;
    }

    public FileHandle getFile(String path) {
        if (Cache.containsKey(path)) return Cache.get(path);

        //if (Cache.containsKey(commonPath)) return Cache.get(commonPath);

        //not cached, look for resource
        System.out.print("Looking for resource " + path + "... ");
        String fullPath = (prefix + path).replace("//", "/");
        String langFile = langFilePath(fullPath, prefix);
        boolean isUI = path.startsWith("ui/");

        for (int iter = 1; iter <= 2; iter++) {
            if (!isUI && Files.exists(Paths.get(langFile))) {
                System.out.println("Found!");
                Cache.put(path, new FileHandle(langFile));
                break;
            } else if (Files.exists(Paths.get(fullPath))) {
                System.out.println("Found!");
                Cache.put(path, new FileHandle(fullPath));
                break;
            }
            //no local resource, check common resources
            fullPath = (commonPrefix + path).replace("//", "/");
            langFile = langFilePath(fullPath, commonPrefix);
        }
        return Cache.get(path);
    }

    public String getPlane() {
        return plane.replace("<user>", "user_");
    }

    public String[] colorIdNames() {
        return configData.colorIdNames;
    }

    public String[] colorIds() {
        return configData.colorIds;
    }

    public String[] starterEditionNames() {
        return configData.starterEditionNames;
    }

    public String[] starterEditions() {
        return configData.starterEditions;
    }

    public Deck starterDeck(ColorSet color, DifficultyData difficultyData, AdventureModes mode, int index, CardEdition starterEdition) {
        switch (mode) {
            case Constructed:
                for (ObjectMap.Entry<String, String> entry : difficultyData.constructedStarterDecks) {
                    if (ColorSet.fromNames(entry.key.toCharArray()).getColor() == color.getColor()) {
                        return CardUtil.getDeck(entry.value, false, false, "", false, false);
                    }
                }
            case Standard:
                // Check for edition-specific starter decks first
                if (starterEdition != null && configData.starterDecksByEdition != null) {
                    ObjectMap<String, String> editionDecks = configData.starterDecksByEdition.get(starterEdition.getCode());
                    if (editionDecks != null) {
                        for (ObjectMap.Entry<String, String> entry : editionDecks) {
                            if (ColorSet.fromNames(entry.key.toCharArray()).getColor() == color.getColor()) {
                                return CardUtil.getDeck(entry.value, false, false, "", false, false);
                            }
                        }
                    }
                }
                // Fall back to default starter decks (JSON generation with edition filter)
                for (ObjectMap.Entry<String, String> entry : difficultyData.starterDecks) {
                    if (ColorSet.fromNames(entry.key.toCharArray()).getColor() == color.getColor()) {
                        return CardUtil.getDeck(entry.value, false, false, "", false, false, starterEdition, true);
                    }
                }
            case Chaos:
                if ("Commander".equalsIgnoreCase(configData.chaosDeckFormat)) {
                    return DeckgenUtil.generateCommanderDeck(false, GameType.Commander);
                }
                return DeckgenUtil.getRandomOrPreconOrThemeDeck("", false, false, false, configData.allowedEditions);
            case Custom:
                return DeckProxy.getAllCustomStarterDecks().get(index).getDeck();
            case Pile:
                for (ObjectMap.Entry<String, String> entry : difficultyData.pileDecks) {
                    if (ColorSet.fromNames(entry.key.toCharArray()).getColor() == color.getColor()) {
                        return CardUtil.getDeck(entry.value, false, false, "", false, false);
                    }
                }
            case Commander:
                for (ObjectMap.Entry<String, String> entry : difficultyData.commanderDecks) {
                    if (ColorSet.fromNames(entry.key.toCharArray()).getColor() == color.getColor()) {
                        return CardUtil.getDeck(entry.value, false, false, "", false, false);
                    }
                }
                return null;
            case Precon:
                return getPreconDeck(index);
            case CommanderPrecon:
                return getCommanderPreconDeck(index);
        }
        return null;
    }

    public TextureAtlas getAtlas(String spriteAtlas) {
        String fileName = getFile(spriteAtlas).path();
        TextureAtlas atlas = Forge.getAssets().manager().get(fileName, TextureAtlas.class, false);
        if (atlas == null) {
            Forge.getAssets().manager().load(fileName, TextureAtlas.class);
            Forge.getAssets().manager().finishLoadingAsset(fileName);
            atlas = Forge.getAssets().manager().get(fileName, TextureAtlas.class, false);
        }
        return atlas;
    }

    public Sprite getItemSprite(String itemName) {
        return getAtlasSprite(forge.adventure.util.Paths.ITEMS_ATLAS, itemName);
    }

    public Sprite getAtlasSprite(String atlasName, String itemName) {
        Sprite sprite;
        ObjectMap<String, Sprite> sprites = atlasSprites.get(atlasName);
        if (sprites == null) {
            sprites = new ObjectMap<>();
        }
        sprite = sprites.get(itemName);
        if (sprite == null) {
            sprite = getAtlas(atlasName).createSprite(itemName);
            if (sprite != null) {
                sprites.put(itemName, sprite);
                atlasSprites.put(atlasName, sprites);
            }
        }
        return sprite;
    }

    public Array<Sprite> getPOISprites(PointOfInterestData d) {
        Array<Sprite> sprites = poiSprites.get(d);
        if (sprites == null) {
            sprites = getAtlas(d.spriteAtlas).createSprites(d.sprite);
            poiSprites.put(d, sprites);
        }
        return sprites;
    }

    public Array<Sprite> getAnimatedSprites(String path, String animationName) {
        Array<Sprite> sprites;
        ObjectMap<String, Array<Sprite>> mapSprites = animatedSprites.get(path);
        if (mapSprites == null) {
            mapSprites = new ObjectMap<>();
        }
        sprites = mapSprites.get(animationName);
        if (sprites == null) {
            sprites = getAtlas(path).createSprites(animationName);
            if (sprites != null) {
                mapSprites.put(animationName, sprites);
                animatedSprites.put(path, mapSprites);
            }
        }
        return sprites;
    }

    public SettingData getSettingData() {
        return settingsData;
    }

    public Array<String> getAllAdventures() {
        String path = ForgeConstants.USER_ADVENTURE_DIR + "/userplanes/";
        Array<String> adventures = new Array<>();
        if (new File(path).exists())
            adventures.addAll(new File(path).list());
        for (int i = 0; i < adventures.size; i++) {
            adventures.set(i, "<user>" + adventures.get(i));
        }
        adventures.addAll(this.adventures);

        // A hard-coded list of planes that are currently not finished and are considered to be in development
        // (these planes will only appear in the choice box if Developer Mode is enabled in Forge)
        // TODO: migrate this to an externally configurable ini or json file
        if (!FModel.getPreferences().getPrefBoolean(ForgePreferences.FPref.DEV_MODE_ENABLED)) {
            adventures.removeValue("Amonkhet", false);
            adventures.removeValue("Innistrad", false);
            adventures.removeValue("Crystal_Kingdoms", false);
        }

        return adventures;
    }

    public void saveSettings() {
        Json json = new Json(JsonWriter.OutputType.json);
        FileHandle handle = new FileHandle(ForgeProfileProperties.getUserDir() + "/adventure/settings.json");
        handle.writeString(json.prettyPrint(json.toJson(settingsData, SettingData.class)), false);
    }

    // --- Folder-backed starter deck support ---

    private static final class FolderDeckCatalog {
        private final String folderPath;
        private final boolean addCommanderPrecons;
        private Array<String> setNames;
        private Array<Array<String>> deckNames;
        private Array<Array<Supplier<Deck>>> deckLoaders;
        private Array<Supplier<Deck>> currentLoaders;
        private boolean scanned = false;

        private FolderDeckCatalog(String folderPath, boolean addCommanderPrecons) {
            this.folderPath = folderPath;
            this.addCommanderPrecons = addCommanderPrecons;
        }

        private void ensureScanned(String prefix, String commonPrefix) {
            if (scanned) {
                return;
            }
            scanned = true;
            scan(prefix, commonPrefix);
        }

        private void scan(String prefix, String commonPrefix) {
            if (!scanRoot(prefix)) {
                scanRoot(commonPrefix);
            }
        }

        private boolean scanRoot(String rootPrefix) {
            String dirPath = rootPrefix + folderPath;
            File dir = new File(dirPath);
            if (!dir.exists() || !dir.isDirectory()) {
                return false;
            }

            File[] dckFiles = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".dck"));
            if (dckFiles == null) {
                return false;
            }

            TreeMap<String, List<Map.Entry<String, Supplier<Deck>>>> setMap = new TreeMap<>();
            for (File file : dckFiles) {
                String filename = file.getName();
                String nameNoExt = filename.substring(0, filename.length() - 4);
                int dash = nameNoExt.indexOf(" - ");
                String setDisplayName = "";
                String deckName;
                if (dash >= 0) {
                    CardEdition edition = FModel.getMagicDb().getEditions().get(nameNoExt.substring(0, dash));
                    if (edition != null) {
                        setDisplayName = edition.getName();
                    }
                    deckName = nameNoExt.substring(dash + 3);
                } else {
                    deckName = nameNoExt;
                }
                stringBuilder.setLength(0);
                String deckValuePath = stringBuilder.append(folderPath).append(filename).toString();
                setMap.computeIfAbsent(setDisplayName, k -> new ArrayList<>())
                    .add(new AbstractMap.SimpleImmutableEntry<>(deckName, () -> CardUtil.getDeck(deckValuePath, false, false, "", false, false)));
            }
            if (addCommanderPrecons) {
                // official precons come from quest/commanderprecons, the plane folder only adds its own lists
                for (Deck precon : FModel.getDecks().getCommanderPrecons()) {
                    String set = precon.getReleaseSet();
                    if (!Config.instance().isPlaneEdition(set)) {
                        continue;
                    }
                    CardEdition edition = set == null ? null : FModel.getMagicDb().getEditions().get(set);
                    List<Map.Entry<String, Supplier<Deck>>> decks = setMap.computeIfAbsent(edition == null ? "" : edition.getName(), k -> new ArrayList<>());
                    String baseName = precon.getName().split(" \\[", 2)[0];
                    // a plane's own version of a precon replaces the official one
                    if (decks.stream().noneMatch(d -> d.getKey().equals(baseName))) {
                        // Textra reads square brackets as markup, and the name carries set and year in brackets
                        decks.add(new AbstractMap.SimpleImmutableEntry<>(precon.getName().replace("[", "[["), () -> new Deck(precon)));
                    }
                }
            }
            // a plane folder may hold no files of its own and still offer the shared precons
            if (setMap.isEmpty()) {
                return false;
            }
            for (List<Map.Entry<String, Supplier<Deck>>> decks : setMap.values()) {
                decks.sort(Map.Entry.comparingByKey());
            }

            setNames = new Array<>();
            deckNames = new Array<>();
            deckLoaders = new Array<>();

            setNames.add("All Editions");
            Array<String> allNames = new Array<>();
            Array<Supplier<Deck>> allLoaders = new Array<>();
            for (List<Map.Entry<String, Supplier<Deck>>> decks : setMap.values()) {
                for (Map.Entry<String, Supplier<Deck>> deck : decks) {
                    allNames.add(deck.getKey());
                    allLoaders.add(deck.getValue());
                }
            }
            deckNames.add(allNames);
            deckLoaders.add(allLoaders);

            for (Map.Entry<String, List<Map.Entry<String, Supplier<Deck>>>> entry : setMap.entrySet()) {
                if (entry.getKey().isEmpty()) {
                    continue;
                }
                setNames.add(entry.getKey());
                Array<String> names = new Array<>();
                Array<Supplier<Deck>> loaders = new Array<>();
                for (Map.Entry<String, Supplier<Deck>> deck : entry.getValue()) {
                    names.add(deck.getKey());
                    loaders.add(deck.getValue());
                }
                deckNames.add(names);
                deckLoaders.add(loaders);
            }
            currentLoaders = allLoaders;
            return true;
        }

        private boolean hasDecks(String prefix, String commonPrefix) {
            ensureScanned(prefix, commonPrefix);
            return setNames != null && setNames.size > 0;
        }

        private Array<String> getSetNames(String prefix, String commonPrefix) {
            ensureScanned(prefix, commonPrefix);
            return setNames;
        }

        private Array<String> filterDecks(String prefix, String commonPrefix, int setIndex) {
            ensureScanned(prefix, commonPrefix);
            Array<String> result = new Array<>();
            result.add(Forge.getLocalizer().getMessage("lblRandomDeck"));
            if (deckLoaders == null || deckLoaders.size == 0) {
                return result;
            }
            if (setIndex < 0 || setIndex >= deckLoaders.size) {
                setIndex = 0;
            }
            currentLoaders = deckLoaders.get(setIndex);
            result.addAll(deckNames.get(setIndex));
            return result;
        }

        private Deck getDeck(String prefix, String commonPrefix, int deckIndex) {
            ensureScanned(prefix, commonPrefix);
            if (currentLoaders == null || currentLoaders.size == 0) {
                return null;
            }
            if (deckIndex <= 0) {
                return currentLoaders.get(new Random().nextInt(currentLoaders.size)).get();
            }
            int idx = deckIndex - 1;
            return idx < currentLoaders.size ? currentLoaders.get(idx).get() : null;
        }
    }

    public boolean hasPreconDecks() {
        return preconDeckCatalog.hasDecks(prefix, commonPrefix);
    }

    public Array<String> getPreconSetNames() {
        return preconDeckCatalog.getSetNames(prefix, commonPrefix);
    }

    /** Filters deck list by set index. Returns deck names with "Random" prepended for colorId. */
    public Array<String> filterPreconDecks(int setIndex) {
        return preconDeckCatalog.filterDecks(prefix, commonPrefix, setIndex);
    }

    /** Loads the deck at the colorId index. Index 0 = random from current filter. */
    public Deck getPreconDeck(int deckIndex) {
        return preconDeckCatalog.getDeck(prefix, commonPrefix, deckIndex);
    }

    public boolean hasCommanderPreconDecks() {
        return commanderPreconDeckCatalog.hasDecks(prefix, commonPrefix);
    }

    public Array<String> getCommanderPreconSetNames() {
        return commanderPreconDeckCatalog.getSetNames(prefix, commonPrefix);
    }

    public Array<String> filterCommanderPreconDecks(int setIndex) {
        return commanderPreconDeckCatalog.filterDecks(prefix, commonPrefix, setIndex);
    }

    public Deck getCommanderPreconDeck(int deckIndex) {
        return commanderPreconDeckCatalog.getDeck(prefix, commonPrefix, deckIndex);
    }

    public void loadResources() {
        if (settingsData.excludeAlchemyVariants) {
            FModel.excludeTag(CardEdition.REBALANCED_TAG);
            settingsData.excludeAlchemyVariants = false;
            saveSettings();
        }
        AdventureOverrides.instance().load(prefix, FModel.getMagicDb().getEditions(), configData);
        placeIgnoresExcludedSets = false;
        applyUserExclusions();
        applyTokenEditionFilter();
        resourcesLoaded = true;
        RewardData.getAllCards();//initialize before loading custom cards
        final CardRules.Reader rulesReader = new CardRules.Reader();
        ImageKeys.ADVENTURE_CARD_PICS_DIR = Config.currentConfig.getCommonFilePath(forge.adventure.util.Paths.CUSTOM_CARDS_PICS);// not the cleanest solution
        File[] customCards = new File(getCommonFilePath(forge.adventure.util.Paths.CUSTOM_CARDS)).listFiles();
        if (customCards == null)
            return;
        for (File cardFile : customCards) {
            FileInputStream fileInputStream;
            try {
                fileInputStream = new FileInputStream(cardFile);
                rulesReader.reset();
                final List<String> lines = FileUtil.readAllLines(new InputStreamReader(fileInputStream, Charset.forName(CardStorageReader.DEFAULT_CHARSET_NAME)), true);
                CardRules rules = rulesReader.readCard(lines, com.google.common.io.Files.getNameWithoutExtension(cardFile.getName()));
                rules.setCustom();
                PaperCard card = new PaperCard(rules, CardEdition.UNKNOWN_CODE, CardRarity.Special) {
                    @Override
                    public String getImageKey(boolean altState) {
                        return ImageKeys.ADVENTURECARD_PREFIX + getName();
                    }
                };
                CardDb db = rules.isVariant() ? FModel.getMagicDb().getVariantCards() : FModel.getMagicDb().getCommonCards();
                db.addCard(card);
            } catch (FileNotFoundException e) {
                throw new RuntimeException(e);
            }
        }
    }
}
