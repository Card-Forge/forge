package forge.adventure.pointofintrest;

import com.badlogic.gdx.maps.MapLayer;
import com.badlogic.gdx.maps.MapObject;
import com.badlogic.gdx.maps.MapProperties;
import com.badlogic.gdx.maps.tiled.TiledMap;
import com.badlogic.gdx.maps.tiled.TiledMapTileLayer;
import forge.adventure.util.Config;
import forge.adventure.util.Current;
import forge.adventure.util.SaveFileContent;
import forge.adventure.util.SaveFileData;
import forge.adventure.util.TemplateTmxMapLoader;
import forge.adventure.world.WorldSave;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Random;

/**
 * Class to save point of interest changes, like sold cards and dead enemies
 */
public class PointOfInterestChanges implements SaveFileContent  {
    private final HashSet<Integer> deletedObjects=new HashSet<>();
    private final HashSet<Integer> talkedTo = new HashSet<>();
    private final HashMap<Integer, HashSet<Integer>> cardsBought = new HashMap<>();
    private final java.util.Map<String, Byte> mapFlags = new HashMap<>();
    private final java.util.Map<Integer, Long> shopSeeds = new HashMap<>();
    //private final java.util.Map<Integer, Float> shopModifiers = new HashMap<>();
    private final java.util.Map<Integer, Integer> reputation = new HashMap<>();
    // Kept on the root map's changes: each floor's changes key -> nothing left to fight or loot there; unvisited floors are false
    private final HashMap<String, Boolean> floorsCleared = new HashMap<>();
    private boolean hadEnemiesOrRewards;
    private Boolean isBookmarked;
    private Boolean isVisited;
    private String note;

    public static class Map extends HashMap<String,PointOfInterestChanges> implements SaveFileContent {
        @Override
        public void load(SaveFileData data) {
            this.clear();
            if(data==null || !data.containsKey("keys")) return;

            String[] keys= (String[]) data.readObject("keys");
            for(int i=0;i<keys.length;i++) {
                SaveFileData elementData = data.readSubData("value_"+i);
                PointOfInterestChanges newChanges=new PointOfInterestChanges();
                newChanges.load(elementData);
                this.put(keys[i],newChanges);
            }
        }

        @Override
        public SaveFileData save() {
            SaveFileData data=new SaveFileData();
            ArrayList<String> keys=new ArrayList<>();
            ArrayList<PointOfInterestChanges> items=new ArrayList<>();
            for (Map.Entry<String,PointOfInterestChanges> entry : this.entrySet()) {
                keys.add(entry.getKey());
                items.add(entry.getValue());
            }
            data.storeObject("keys",keys.toArray(new String[0]));
            for(int i=0;i<items.size();i++)
                data.store("value_"+i,items.get(i).save());
            return data;
        }
    }

    @Override
    public void load(SaveFileData data) {
        deletedObjects.clear();
        deletedObjects.addAll((HashSet<Integer>) data.readObject("deletedObjects"));
        talkedTo.clear();
        if (data.containsKey("talkedTo")) {
            talkedTo.addAll((HashSet<Integer>) data.readObject("talkedTo"));
        }
        cardsBought.clear();
        cardsBought.putAll((HashMap<Integer, HashSet<Integer>>) data.readObject("cardsBought"));
        shopSeeds.clear();
        shopSeeds.putAll((java.util.Map<Integer, Long>) data.readObject("shopSeeds"));
        mapFlags.clear();
        mapFlags.putAll((java.util.Map<String, Byte>) data.readObject("mapFlags"));
        reputation.clear();
        if (data.containsKey("reputation")) {
            reputation.putAll((java.util.Map<Integer, Integer>) data.readObject("reputation"));
        }
        floorsCleared.clear();
        if (data.containsKey("floorsCleared")) {
            floorsCleared.putAll((HashMap<String, Boolean>) data.readObject("floorsCleared"));
        }
        hadEnemiesOrRewards = data.readBool("hadEnemiesOrRewards");
        isBookmarked = (Boolean) data.readObject("isBookmarked");
        isVisited = (Boolean) data.readObject("isVisited");
        note = data.readString("note");
    }

    @Override
    public SaveFileData save() {
        SaveFileData data=new SaveFileData();
        data.storeObject("deletedObjects",deletedObjects);
        data.storeObject("talkedTo", talkedTo);
        data.storeObject("cardsBought",cardsBought);
        data.storeObject("mapFlags", mapFlags);
        data.storeObject("shopSeeds", shopSeeds);
        data.storeObject("reputation", reputation);
        data.storeObject("floorsCleared", floorsCleared);
        data.store("hadEnemiesOrRewards", hadEnemiesOrRewards);
        data.storeObject("isBookmarked", isBookmarked);
        data.storeObject("isVisited", isVisited);
        if (note != null)
            data.store("note", note);
        return data;
    }

    public boolean isObjectDeleted(int objectID) { return deletedObjects.contains(objectID); }
    public boolean deleteObject(int objectID)    { return deletedObjects.add(objectID); }
    public void markTalkedTo(int objectID)       { talkedTo.add(objectID); }
    public boolean wasTalkedTo(int objectID)     { return talkedTo.contains(objectID); }

    public java.util.Map<String, Byte> getMapFlags() {
        return mapFlags;
    }

    /** Recorded on the root location, including victories in its connected submaps. */
    public void recordEnemyDefeat(String enemyName) {
        mapFlags.put("enemyDefeated:" + enemyName, (byte) 1);
    }

    public boolean isEnemyDefeated(String enemyName) {
        return mapFlags.containsKey("enemyDefeated:" + enemyName);
    }

    public void buyCard(int objectID, int cardIndex) {
        if( !cardsBought.containsKey(objectID)) {
            cardsBought.put(objectID,new HashSet<>());
        }
        cardsBought.get(objectID).add(cardIndex);
    }
    public boolean wasCardBought(int objectID, int cardIndex) {
        if( !cardsBought.containsKey(objectID)) {
            return false;
        }
        return cardsBought.get(objectID).contains(cardIndex);
    }

    public long getShopSeed(int objectID){
        if (!shopSeeds.containsKey(objectID))
        {
            generateNewShopSeed(objectID);
        }
        return shopSeeds.get(objectID);
    }

    public void initShopSeed(int objectID, long seed) {
        shopSeeds.putIfAbsent(objectID, seed);
    }

    public void generateNewShopSeed(int objectID){
        shopSeeds.put(objectID, shopSeeds.containsKey(objectID)? new Random(shopSeeds.get(objectID)).nextLong() : Current.world().getRandom().nextLong());
        cardsBought.put(objectID, new HashSet<>()); //Allows cards to appear in slots of previous purchases
    }

    public void setRotatingShopSeed(int objectID, long seed){
        if (shopSeeds.containsKey(objectID) && shopSeeds.get(objectID) != seed) {
            cardsBought.put(objectID, new HashSet<>()); //Allows cards to appear in slots of previous purchases
        }
        shopSeeds.put(objectID, seed);
    }

    public float getShopPriceModifier(int objectID){
        int shopRep = reputation.getOrDefault(objectID, 0);

        shopRep = Integer.min(maxRepToApply, (Integer.max(-maxRepToApply, shopRep)));

        return 1.0f + (shopRep * priceModifierPerRep);
    }

    int maxRepToApply = 20;
    float priceModifierPerRep = 0.005f;

    public float getTownPriceModifier(){
        int townRep = reputation.getOrDefault(0, 0);

        townRep = Integer.min(maxRepToApply, (Integer.max(-maxRepToApply, townRep)));

        return 1.0f - Math.round((priceModifierPerRep * townRep) * 1000)/1000f;
    }

    public void addMapReputation(int delta)
    {
        addObjectReputation(0, delta);
    }

    public void addObjectReputation(int id, int delta)
    {
        reputation.merge(id, delta, Integer::sum);
    }

    public int getMapReputation()
    {
        return getObjectReputation(0);
    }

    public int getObjectReputation(int id)
    {
        return reputation.getOrDefault(id, 0);
    }
    public boolean hasDeletedObjects() {
        return deletedObjects != null && !deletedObjects.isEmpty();
    }
    public boolean isBookmarked() {
        if (isBookmarked == null)
            return false;
        return isBookmarked;
    }
    public String getNote() {
        return note == null ? "" : note;
    }
    public void setNote(String val) {
        note = val.isEmpty() ? null : val;
    }
    public void setIsBookmarked(boolean val) {
        isBookmarked = val;
    }

    public void clearDeletedObjects() {
        // reset map, and its cleared state, when assigning as a quest target that needs enemies
        deletedObjects.clear();
        floorsCleared.clear();
        hadEnemiesOrRewards = false;
    }

    public void recordFloor(String floorKey, boolean cleared, boolean hadEnemiesOrRewards, List<String> exitKeys) {
        floorsCleared.put(floorKey, cleared);
        for (String exitKey : exitKeys) {
            floorsCleared.putIfAbsent(exitKey, false);
        }
        this.hadEnemiesOrRewards |= hadEnemiesOrRewards;
    }

    // Floors found so far: a deeper floor is unknown until the player sees an exit to it
    public int getFloorCount() {
        return floorsCleared.size();
    }

    public int getClearedFloorCount() {
        return (int) floorsCleared.values().stream().filter(cleared -> cleared).count();
    }

    public boolean isCleared() {
        return hadEnemiesOrRewards && !floorsCleared.containsValue(false);
    }

    public static String changesKey(String poiId, String map) {
        return poiId.endsWith(map) ? poiId : poiId + map;
    }

    /**
     * Clears deleted map objects for a dungeon POI and all connected floors.
     * Does not depend on the player currently being inside that POI (quest accept from town).
     */
    public static void resetDeletedObjectsRecursive(String poiRootId, String rootMapPath) {
        if (poiRootId == null || rootMapPath == null || rootMapPath.isEmpty()) {
            return;
        }
        resetDeletedObjectsRecursive(poiRootId, rootMapPath, new HashSet<>());
    }

    private static void resetDeletedObjectsRecursive(String poiRootId, String currentMap, HashSet<String> clearedMaps) {
        if (currentMap == null || currentMap.isEmpty() || !clearedMaps.add(currentMap)) {
            return;
        }

        WorldSave.getCurrentSave().getPointOfInterestChanges(changesKey(poiRootId, currentMap)).clearDeletedObjects();

        TiledMap currentTiledMap = new TemplateTmxMapLoader().load(Config.instance().getCommonFilePath(currentMap));
        for (MapLayer layer : currentTiledMap.getLayers()) {
            if (layer.getProperties().containsKey("spriteLayer") || layer instanceof TiledMapTileLayer) {
                continue;
            }

            // Find connected maps through "entry" type MapObjects and recursively clear them as well.
            for (MapObject obj : layer.getObjects()) {
                MapProperties prop = obj.getProperties();
                String type = prop.get("type", String.class);

                if (type != null && type.equals("entry")) {
                    String targetMap = prop.containsKey("teleport") ? prop.get("teleport").toString() : "";

                    if (targetMap != null && !targetMap.isEmpty()) {
                        resetDeletedObjectsRecursive(poiRootId, targetMap, clearedMaps);
                    }
                }
            }
        }
    }

    public boolean isVisited() {
        if (isVisited ==null)
            return false;
        return isVisited;
    }
    public void visit() {
        isVisited = true;
    }
}
