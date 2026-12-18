package forge.adventure.world;

import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.TextureData;
import com.badlogic.gdx.graphics.g2d.TextureAtlas;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Disposable;
import com.badlogic.gdx.utils.Json;
import forge.Forge;
import forge.adventure.data.*;
import forge.adventure.pointofintrest.PointOfInterest;
import forge.adventure.pointofintrest.PointOfInterestMap;
import forge.adventure.scene.Scene;
import forge.adventure.stage.WorldStage;
import forge.adventure.util.Config;
import forge.adventure.util.Paths;
import forge.adventure.util.SaveFileContent;
import forge.adventure.util.SaveFileData;
import forge.gui.GuiBase;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Class that will create the world from the configuration
 */
public class World implements Disposable, SaveFileContent {
    private WorldData data;
    private Pixmap biomeImage;
    // PNG form of biomeImage, written to every save as is. Re-encoding the image on each
    // save would make a one-off memory error in it permanent. Null until first encoded.
    private byte[] biomeImagePng;
    private long[][] biomeMap;
    public int[][] terrainMap;
    private static final int collisionBit = 0b10000000000000000000000000000000;
    private static final int isStructureBit = 0b01000000000000000000000000000000;
    private static final int terrainMask = collisionBit | isStructureBit;
    private int width;
    private int height;
    private SpritesDataMap mapObjectIds;
    private PointOfInterestMap mapPoiIds;
    private BiomeTexture[] biomeTexture;
    private long seed;
    private final Random random = new Random();
    private boolean worldDataLoaded = false;
    private Texture globalTexture = null;
    private final ArrayList<DrawingInformation> drawingInfoCache = new ArrayList<>(32);
    private Pixmap globalTileDrawing = null;
    private Pixmap emptyTile = null;

    public Random getRandom() {
        return random;
    }

    static public int highestBiome(long biome) {
        return (int) (Math.log(Long.highestOneBit(biome)) / Math.log(2));
    }

    public boolean collidingTile(Rectangle boundingRect) {

        int xLeft = (int) boundingRect.getX() / getTileSize();
        int yTop = (int) boundingRect.getY() / getTileSize();
        int xRight = (int) ((boundingRect.getX() + boundingRect.getWidth()) / getTileSize());
        int yBottom = (int) ((boundingRect.getY() + boundingRect.getHeight()) / getTileSize());

        if (isColliding(xLeft, yTop))
            return true;
        if (isColliding(xLeft, yBottom))
            return true;
        if (isColliding(xRight, yBottom))
            return true;
        if (isColliding(xRight, yTop))
            return true;

        return false;
    }

    public void loadWorldData() {
        if (worldDataLoaded)
            return;

        FileHandle handle = Config.instance().getFile(Paths.WORLD);
        String rawJson = handle.readString();
        this.data = (new Json()).fromJson(WorldData.class, rawJson);
        biomeTexture = new BiomeTexture[data.GetBiomes().size() + 1];

        int biomeIndex = 0;
        for (BiomeData biome : data.GetBiomes()) {

            biomeTexture[biomeIndex] = new BiomeTexture(biome, data.tileSize);
            biomeIndex++;
        }
        biomeTexture[biomeIndex] = new BiomeTexture(data.roadTileset, data.tileSize);
        worldDataLoaded = true;
    }

    @Override
    public void load(SaveFileData saveFileData) {

        if (biomeImage != null) {
            biomeImage.dispose();
            biomeImage = null;
        }

        loadWorldData();

        biomeImage = saveFileData.readPixmap("biomeImage");
        biomeImagePng = saveFileData.get("biomeImage");
        biomeMap = (long[][]) saveFileData.readObject("biomeMap");
        terrainMap = (int[][]) saveFileData.readObject("terrainMap");


        width = saveFileData.readInt("width");
        height = saveFileData.readInt("height");
        mapObjectIds = new SpritesDataMap(getChunkSize(), this.data.tileSize, this.data.width / getChunkSize());
        mapObjectIds.load(saveFileData.readSubData("mapObjectIds"));
        mapPoiIds = new PointOfInterestMap(getChunkSize(), this.data.tileSize, this.data.width / getChunkSize(), this.data.height / getChunkSize());
        mapPoiIds.load(saveFileData.readSubData("mapPoiIds"));
        seed = saveFileData.readLong("seed");
        // WorldSave replaces the whole world when load throws, so a failure here must not escape
        try {
            if (placeMissingPointsOfInterest())
                rebuildBiomeImage();
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    @Override
    public SaveFileData save() {

        SaveFileData data = new SaveFileData();

        byte[] png = getBiomeImagePng();
        if (png != null)
            data.put("biomeImage", png);
        data.storeObject("biomeMap", biomeMap);
        data.storeObject("terrainMap", terrainMap);
        data.store("width", width);
        data.store("height", height);
        data.store("mapObjectIds", mapObjectIds.save());
        data.store("mapPoiIds", mapPoiIds.save());
        data.store("seed", seed);
        return data;
    }


    public BiomeSpriteData getObject(int id) {
        return mapObjectIds.get(id);
    }

    private static class DrawingInformation {

        private int neighbors;
        private final BiomeTexture regions;
        private final int terrain;

        public DrawingInformation(int neighbors, BiomeTexture regions, int terrain) {

            this.neighbors = neighbors;
            this.regions = regions;
            this.terrain = terrain;
        }

        public void draw(Pixmap drawingPixmap) {
            regions.drawPixmapOn(terrain, neighbors, drawingPixmap);
        }

        public boolean isOpaque() {
            return regions.isOpaque(terrain);
        }
    }

    public Pixmap getBiomeSprite(int x, int y) {
        if (x < 0 || y <= 0 || x >= width || y > height) {
            if (emptyTile == null) {
                emptyTile = new Pixmap(data.tileSize, data.tileSize, Pixmap.Format.RGBA8888);
                emptyTile.setColor(0, 0, 0, 0);
                emptyTile.fill();
            }
            return emptyTile;
        }

        // init exactly once on demand
        if (globalTileDrawing == null) {
            globalTileDrawing = new Pixmap(data.tileSize, data.tileSize, Pixmap.Format.RGBA8888);
        } else {
            // Clean the existing alpha pixels instead of instantiating a new object
            globalTileDrawing.setColor(0, 0, 0, 0);
            globalTileDrawing.fill();
        }

        long biomeIndex = getBiome(x, y);
        int biomeTerrain = getTerrainIndex(x, y);

        drawingInfoCache.clear();

        for (int i = 0; i < biomeTexture.length; i++) {
            if ((biomeIndex & 1L << i) == 0) continue;
            BiomeTexture regions = biomeTexture[i];
            if (x <= 0 || y <= 1 || x >= width - 1 || y >= height) {
                return regions.getPixmap(biomeTerrain);
            }

            int neighbors = 0b000_000_000;
            int bitIndex = 8;
            for (int ny = 1; ny > -2; ny--) {
                for (int nx = -1; nx < 2; nx++) {
                    if ((getBiome(x + nx, y + ny) & 1L << i) != 0 && (biomeTerrain == getTerrainIndex(x + nx, y + ny) || biomeTerrain == 0))
                        neighbors |= (1 << bitIndex);
                    bitIndex--;
                }
            }
            // terrain and structure tiles can be see-through, so the biome ground always goes underneath
            if (biomeTerrain != 0) {
                bitIndex = 8;
                int baseNeighbors = 0;
                for (int ny = 1; ny > -2; ny--) {
                    for (int nx = -1; nx < 2; nx++) {
                        if ((getBiome(x + nx, y + ny) & (1L << i)) != 0)
                            baseNeighbors |= (1 << bitIndex);
                        bitIndex--;
                    }
                }
                drawingInfoCache.add(new DrawingInformation(baseNeighbors, regions, 0));
            }
            drawingInfoCache.add(new DrawingInformation(neighbors, regions, biomeTerrain));
        }

        int lastFullNeighbour = -1;
        int counter = 0;
        for (DrawingInformation info : drawingInfoCache) {
            if (info.neighbors == 0b111_111_111 && info.isOpaque()) lastFullNeighbour = counter;
            counter++;
        }
        counter = 0;
        if (lastFullNeighbour < 0 && !drawingInfoCache.isEmpty()) {
            drawingInfoCache.get(0).neighbors = 0b111_111_111;
        }
        for (DrawingInformation info : drawingInfoCache) {
            if (counter < lastFullNeighbour) {
                counter++;
                continue;
            }
            info.draw(globalTileDrawing);
        }

        return globalTileDrawing;
    }


    public int getTerrainIndex(int x, int y) {
        try {
            return terrainMap[x][height - y - 1] & ~terrainMask;
        } catch (ArrayIndexOutOfBoundsException e) {
            return 0;
        }
    }

    public long getBiomeMapXY(int x, int y) {
        try {
            return biomeMap[x][height - y - 1] & (~(0b1 << data.GetBiomes().size()));
        } catch (ArrayIndexOutOfBoundsException e) {
            return biomeMap[biomeMap.length - 1][biomeMap[biomeMap.length - 1].length - 1];
        }
    }

    public boolean isStructure(int x, int y) {
        try {
            return (terrainMap[x][height - y - 1] & ~isStructureBit) != 0;
        } catch (ArrayIndexOutOfBoundsException e) {
            return false;
        }
    }

    public long getBiome(int x, int y) {
        try {
            return biomeMap[x][height - y - 1];
        } catch (ArrayIndexOutOfBoundsException e) {
            return biomeMap[biomeMap.length - 1][biomeMap[biomeMap.length - 1].length - 1];
        }
    }

    public boolean isColliding(int x, int y) {
        try {
            return (terrainMap[x][height - y - 1] & collisionBit) != 0;
        } catch (ArrayIndexOutOfBoundsException e) {
            return true;
        }
    }

    public WorldData getData() {
        return data;
    }

    private void clearTerrain(int x, int y, int size) {

        for (int xclear = -size; xclear < size; xclear++)
            for (int yclear = -size; yclear < size; yclear++) {
                try {
                    terrainMap[x + xclear][height - 1 - (y + yclear)] = 0;
                } catch (ArrayIndexOutOfBoundsException ignored) {}
            }
    }

    /** A random position for the point of interest in world units, or null if it falls outside the biome. */
    private Vector2 randomPositionInBiome(BiomeData biome, int biomeIndex, PointOfInterestData poi, Random random) {
        float radius = (float) Math.sqrt(((random.nextDouble()) / 2 * poi.radiusFactor));
        float theta = (float) (random.nextDouble() * 2 * Math.PI);
        float x = (float) (radius * Math.cos(theta));
        x *= (biome.width * width / 2);
        x += (biome.startPointX * width);
        float y = (float) (radius * Math.sin(theta));
        y *= (biome.height * height / 2);
        y += (height - (biome.startPointY * height));

        y += (poi.offsetY * (biome.height * height));
        x += (poi.offsetX * (biome.width * width));

        if ((int) x < 0 || (int) y <= 0 || (int) y >= height || (int) x >= width || biomeIndex != highestBiome(getBiome((int) x, (int) y)))
            return null;
        return new Vector2(x * data.tileSize, y * data.tileSize);
    }

    private static boolean isTown(PointOfInterestData poi) {
        return poi.type != null && (poi.type.equals("town") || poi.type.equals("capital"));
    }

    private void nameTown(PointOfInterest town, BiomeData biome) {
        if (town.hasDisplayName())
            return;
        PointOfInterestData poi = town.getData();
        if (poi.displayName == null || poi.displayName.isEmpty())
            town.setDisplayName(biome.getNewTownName());
        else
            town.setDisplayName(poi.getDisplayName());
    }

    private void clearCollisionOnPath(PointOfInterest from, PointOfInterest to) {
        int startX = (int) from.getTilePosition(data.tileSize).x;
        int startY = (int) from.getTilePosition(data.tileSize).y;
        int x1 = (int) to.getTilePosition(data.tileSize).x;
        int y1 = (int) to.getTilePosition(data.tileSize).y;
        int dx = Math.abs(x1 - startX);
        int dy = Math.abs(y1 - startY);
        int sx = startX < x1 ? 1 : -1;
        int sy = startY < y1 ? 1 : -1;
        int err = dx - dy;
        int e2;
        for (int i = 0; i < 1000; i++) {
            if (startX < 0 || startY <= 0 || startX >= width || startY > height) continue;
            if ((terrainMap[startX][height - startY] & collisionBit) != 0)//clear terrain if it has collision
                terrainMap[startX][height - startY] = 0;

            if (startX == x1 && startY == y1)
                break;
            e2 = 2 * err;
            if (e2 > -dy) {
                err = err - dy;
                startX = startX + sx;
            } else if (e2 < dx) {
                err = err + dx;
                startY = startY + sy;
            }
        }
    }

    /** Places the listed points of interest that this world has none of. */
    private boolean placeMissingPointsOfInterest() {
        Set<String> existingNames = new HashSet<>();
        List<Rectangle> occupied = new ArrayList<>();
        List<PointOfInterest> towns = new ArrayList<>();
        for (PointOfInterest poi : mapPoiIds.getAllPointOfInterest()) {
            existingNames.add(poi.getData().name);
            occupied.add(occupiedArea(poi.getPosition().x, poi.getPosition().y));
            if (isTown(poi.getData()))
                towns.add(poi);
        }
        // The saved towns never drew their names from these lists, so a new town could repeat one
        List<String> townNames = new ArrayList<>();
        for (PointOfInterest town : towns)
            townNames.add(town.getEnglishDisplayName());
        for (BiomeData biome : data.GetBiomes())
            biome.getUnusedTownNames().removeAll(townNames);

        List<PointOfInterest> placed = new ArrayList<>();
        int biomeIndex = -1;
        for (BiomeData biome : data.GetBiomes()) {
            biomeIndex++;
            for (PointOfInterestData poi : biome.getPointsOfInterest()) {
                if (existingNames.contains(poi.name))
                    continue;
                // Seeded from the world, so loading the same save again places it in the same spot
                Random random = new Random(seed + 31L * poi.name.hashCode() + biomeIndex);
                for (int i = 0; i < poi.count; i++) {
                    PointOfInterest newPoint = placePointOfInterest(biome, biomeIndex, poi, random, occupied);
                    if (newPoint == null) {
                        System.err.println("Can not place new POI " + poi.name + " in an existing world");
                        break;
                    }
                    if (isTown(poi)) {
                        nameTown(newPoint, biome);
                        towns.add(newPoint);
                    }
                    placed.add(newPoint);
                }
            }
        }

        for (PointOfInterest newPoint : placed) {
            towns.stream().filter(town -> town != newPoint)
                    .min(Comparator.comparingDouble(town -> town.getPosition().dst(newPoint.getPosition())))
                    .ifPresent(town -> clearCollisionOnPath(newPoint, town));
        }
        return !placed.isEmpty();
    }

    private PointOfInterest placePointOfInterest(BiomeData biome, int biomeIndex, PointOfInterestData poi, Random random, List<Rectangle> occupied) {
        // Gives up instead of rerunning all placement as generation does, because the save fixes where the others are
        for (int attempt = 0; attempt < 500; attempt++) {
            Vector2 position = randomPositionInBiome(biome, biomeIndex, poi, random);
            if (position == null || occupied.stream().anyMatch(area -> area.contains(position)))
                continue;
            PointOfInterest newPoint = new PointOfInterest(poi, position, random);
            if (!onMap(newPoint) || !mapPoiIds.add(newPoint))
                continue;
            occupied.add(occupiedArea(position.x, position.y));
            clearTerrain((int) (position.x / data.tileSize), (int) (position.y / data.tileSize), 3);
            return newPoint;
        }
        return null;
    }

    /** A position is a sprite's bottom-left corner, so a point of interest near the top or right edge can hang off the map. */
    private boolean onMap(PointOfInterest point) {
        return new Rectangle(0, 0, getWidthInPixels(), getHeightInPixels()).contains(point.getBoundingRectangle());
    }

    private Rectangle occupiedArea(float x, float y) {
        return new Rectangle(x - data.tileSize * 4, y - data.tileSize * 4, data.tileSize * 8, data.tileSize * 8);
    }

    private long measureGenerationTime(String msg, long lastTime) {
        long currentTime = System.currentTimeMillis();
        System.out.println(msg + " :\t\t" + ((currentTime - lastTime) / 1000f) + " s");
        return currentTime;
    }

    public boolean generateNew(long seed) {
        try {
            if (GuiBase.isMobile())
                GuiBase.getInterface().preventSystemSleep(true);
            final long[] currentTime = {System.currentTimeMillis()};
            long startTime = System.currentTimeMillis();

            loadWorldData();
//////////////////
///////// initialize
//////////////////

            if (seed == 0) {
                seed = random.nextLong();
            }
            this.seed = seed;
            random.setSeed(seed);
            OpenSimplexNoise noise = new OpenSimplexNoise(seed);

            float noiseZoom = data.noiseZoomBiome;
            width = data.width;
            height = data.height;
            //save at all data
            biomeMap = new long[width][height];
            terrainMap = new int[width][height];

            for (int x = 0; x < width; x++) {
                for (int y = 0; y < height; y++) {
                    biomeMap[x][y] = 0;
                    terrainMap[x][y] = 0;
                }
            }

            final int[] biomeIndex = {-1};
            currentTime[0] = measureGenerationTime("loading data", currentTime[0]);
            Map<BiomeStructureData, BiomeStructure> structureDataMap = new ConcurrentHashMap<>();

//////////////////
///////// calculation structure position with wavefunctioncollapse
//////////////////
            List<CompletableFuture<Long>> futures = new ArrayList<>();
            for (BiomeData biome : data.GetBiomes()) {
                if (biome.structures != null) {
                    int biomeWidth = (int) Math.round(biome.width * (double) width);
                    int biomeHeight = (int) Math.round(biome.height * (double) height);
                    for (BiomeStructureData data : biome.structures) {
                        long localSeed = seed;
                        futures.add(CompletableFuture.supplyAsync(()-> {
                            long threadStartTime = System.currentTimeMillis();
                            BiomeStructure structure = new BiomeStructure(data, localSeed, biomeWidth, biomeHeight);
                            structure.initialize();
                            structureDataMap.put(data, structure);
                            return measureGenerationTime("wavefunctioncollapse " + data.sourcePath, threadStartTime);
                        }).exceptionally(ex -> {
                            ex.printStackTrace();
                            return 0L;
                        }));
                    }
                }
            }
            CompletableFuture<?>[] futuresArray = futures.toArray(new CompletableFuture<?>[0]);
            CompletableFuture.allOf(futuresArray).join();
            futures.clear();

//////////////////
///////// calculation each biome position based on noise and radius
//////////////////
            for (BiomeData biome : data.GetBiomes()) {

                biomeIndex[0]++;
                int biomeXStart = (int) Math.round(biome.startPointX * (double) width);
                int biomeYStart = (int) Math.round(biome.startPointY * (double) height);
                int biomeWidth = (int) Math.round(biome.width * (double) width);
                int biomeHeight = (int) Math.round(biome.height * (double) height);

                int beginX = Math.max(biomeXStart - biomeWidth / 2, 0);
                int beginY = Math.max(biomeYStart - biomeHeight / 2, 0);
                int endX = Math.min(biomeXStart + biomeWidth / 2, width);
                int endY = Math.min(biomeYStart + biomeHeight / 2, height);
                if (biome.width == 1.0 && biome.height == 1.0) {
                    beginX = 0;
                    beginY = 0;
                    endX = width;
                    endY = height;
                }
                for (int x = beginX; x < endX; x++) {
                    for (int y = beginY; y < endY; y++) {
                        //value 0-1 based on noise
                        float noiseValue = ((float) noise.eval(x / (float) width * noiseZoom, y / (float) height * noiseZoom) + 1) / 2f;
                        noiseValue *= biome.noiseWeight;
                        //value 0-1 based on dist to origin
                        float distanceValue = ((float) Math.sqrt((x - biomeXStart) * (x - biomeXStart) + (y - biomeYStart) * (y - biomeYStart))) / (Math.max(biomeWidth, biomeHeight) / 2f);
                        distanceValue *= biome.distWeight;
                        if (noiseValue + distanceValue < 1.0 || biome.invertHeight && (1 - noiseValue) + distanceValue < 1.0) {
                            Color color = biome.GetColor();
                            float[] hsv = new float[3];
                            color.toHsv(hsv);
                            int count = (int) ((noiseValue - 0.5) * 10 / 4);
                            //hsv[2]+=(count*0.2);
                            biomeMap[x][y] |= (1L << biomeIndex[0]);
                            int terrainCounter = 1;
                            terrainMap[x][y] = 0;
                            if (biome.terrain != null) {
                                for (BiomeTerrainData terrain : biome.terrain) {
                                    float terrainNoise = ((float) noise.eval(x / (float) width * (noiseZoom * terrain.resolution), y / (float) height * (noiseZoom * terrain.resolution)) + 1) / 2;
                                    if (terrainNoise >= terrain.min && terrainNoise <= terrain.max) {
                                        terrainMap[x][y] = terrainCounter;
                                        //pix.fillRectangle(x*data.miniMapTileSize, y*data.miniMapTileSize,data.miniMapTileSize,data.miniMapTileSize);
                                    }
                                    terrainCounter++;
                                }
                            }
                            if (biome.collision)
                                terrainMap[x][y] |= collisionBit;
                            if (biome.structures != null) {
                                for (BiomeStructureData data : biome.structures) {
                                    while (!structureDataMap.containsKey(data)) {
                                        try {
                                            Thread.sleep(10);
                                        } catch (InterruptedException e) {
                                            throw new RuntimeException(e);
                                        }
                                    }

                                    BiomeStructure structure = structureDataMap.get(data);
                                    int structureXStart = x - (biomeXStart - biomeWidth / 2) - (int) ((data.x * biomeWidth) - (data.width * biomeWidth / 2));
                                    int structureYStart = y - (biomeYStart - biomeHeight / 2) - (int) ((data.y * biomeHeight) - (data.height * biomeHeight / 2));

                                    int structureIndex = structure.objectID(structureXStart, structureYStart);
                                    if (structureIndex >= 0) {

                                        terrainMap[x][y] = terrainCounter + structureIndex;
                                        if (structure.collision(structureXStart, structureYStart))
                                            terrainMap[x][y] |= collisionBit;
                                        terrainMap[x][y] |= isStructureBit;

                                    }

                                    terrainCounter += structure.structureObjectCount();
                                }
                            }
                        }

                    }
                }
            }
            currentTime[0] = measureGenerationTime("biomes in total", currentTime[0]);

//////////////////
///////// set poi placement
//////////////////
            List<PointOfInterest> towns = new ArrayList<>();
            List<PointOfInterest> notTowns = new ArrayList<>();
            List<Rectangle> otherPoints = new ArrayList<>();

            TextureAtlas mapMarker = Config.instance().getAtlas(Paths.MAP_MARKER);
            TextureData texture = mapMarker.getTextures().first().getTextureData();
            if (!texture.isPrepared())
                texture.prepare();
            Pixmap mapMarkerPixmap = texture.consumePixmap();
            clearTerrain((int) (data.width * data.playerStartPosX), (int) (data.height * data.playerStartPosY), 10);
            //otherPoints.add(new Rectangle(((float) data.width * data.playerStartPosX * (float) data.tileSize) - data.tileSize * 3, ((float) data.height * data.playerStartPosY * data.tileSize) - data.tileSize * 3, data.tileSize * 6, data.tileSize * 6));
            boolean running = true;
            here:
            while (running) {
                mapPoiIds = new PointOfInterestMap(getChunkSize(), data.tileSize, data.width / getChunkSize(), data.height / getChunkSize());
                int biomeIndex2 = -1;
                running = false;
                for (BiomeData biome : data.GetBiomes()) {
                    biomeIndex2++;
                    for (PointOfInterestData poi : biome.getPointsOfInterest()) {
                        for (int i = 0; i < poi.count; i++) {
                            for (int counter = 0; counter < 500; counter++)//tries 500 times to find a free point
                            {
                                Vector2 position = randomPositionInBiome(biome, biomeIndex2, poi, random);
                                if (position == null)
                                    continue;
                                float x = position.x;
                                float y = position.y;

                                boolean breakNextLoop = false;
                                for (Rectangle rect : otherPoints) {
                                    if (rect.contains(x, y)) {
                                        breakNextLoop = true;
                                        break;
                                    }
                                }
                                if (breakNextLoop) {
                                    boolean foundSolution = false;
                                    boolean noSolution = false;
                                    breakNextLoop = false;
                                    for (int xi = -1; xi < 2 && !foundSolution; xi++) {
                                        for (int yi = -1; yi < 2 && !foundSolution; yi++) {
                                            for (Rectangle rect : otherPoints) {
                                                if (rect.contains(x + xi * data.tileSize, y + yi * data.tileSize)) {
                                                    noSolution = true;
                                                    break;
                                                }
                                            }
                                            if (!noSolution) {
                                                foundSolution = true;
                                                x = x + xi * data.tileSize;
                                                y = y + yi * data.tileSize;


                                            }
                                        }
                                    }
                                    if (!foundSolution) {
                                        if (counter == 499) {
                                            System.err.print("Can not place POI " + poi.name + "...Rerunning..\n");
                                            running = true;
                                            towns.clear();
                                            notTowns.clear();
                                            otherPoints.clear();
                                            clearTerrain((int) (data.width * data.playerStartPosX), (int) (data.height * data.playerStartPosY), 10);
                                            storedInfo.clear();
                                            continue here;
                                        }
                                        continue;
                                    }
                                }
                                PointOfInterest newPoint = new PointOfInterest(poi, new Vector2(x, y), random);
                                if (!onMap(newPoint))
                                    continue;
                                otherPoints.add(occupiedArea(x, y));
                                clearTerrain((int) (x / data.tileSize), (int) (y / data.tileSize), 3);
                                mapPoiIds.add(newPoint);

                                TextureAtlas.AtlasRegion marker = mapMarker.findRegion(poi.type);

                                if (marker != null) {
                                    int xInPixels = (int) ((x / data.tileSize) * data.miniMapTileSize);
                                    int yInPixels = (int) ((height - (y / data.tileSize)) * data.miniMapTileSize);
                                    xInPixels -= (marker.getRegionWidth() / 2);
                                    yInPixels -= (marker.getRegionHeight() / 2);
                                    drawPixmapLater(mapMarkerPixmap, marker.getRegionX(), marker.getRegionY(),
                                            marker.getRegionWidth(), marker.getRegionHeight(), xInPixels, yInPixels, marker.getRegionWidth(), marker.getRegionHeight());
                                }


                                if (isTown(poi)) {
                                    nameTown(newPoint, biome);
                                    towns.add(newPoint);
                                } else {
                                    notTowns.add(newPoint);
                                }
                                break;
                            }
                        }
                    }
                }
            }
            currentTime[0] = measureGenerationTime("poi placement", currentTime[0]);

//////////////////
///////// sort towns and build roads in between
//////////////////
            List<Pair<PointOfInterest, PointOfInterest>> allSortedTowns = new ArrayList<>();

            HashSet<Long> usedEdges = new HashSet<>();//edge is first 32 bits id of first id and last 32 bits id of second
            for (int i = 0; i < towns.size() - 1; i++) {

                PointOfInterest current = towns.get(i);
                int smallestIndex = -1;
                int secondSmallestIndex = -1;
                float smallestDistance = Float.MAX_VALUE;
                for (int j = 0; j < towns.size(); j++) {

                    if (i == j || usedEdges.contains((long) i | ((long) j << 32)))
                        continue;
                    float dist = current.getPosition().dst(towns.get(j).getPosition());
                    if (dist > data.maxRoadDistance)
                        continue;
                    if (dist < smallestDistance) {
                        smallestDistance = dist;
                        secondSmallestIndex = smallestIndex;
                        smallestIndex = j;

                    }
                }
                if (smallestIndex < 0)
                    continue;
                usedEdges.add((long) i | ((long) smallestIndex << 32));
                usedEdges.add((long) i << 32 | ((long) smallestIndex));
                allSortedTowns.add(Pair.of(current, towns.get(smallestIndex)));

                if (secondSmallestIndex < 0)
                    continue;
                usedEdges.add((long) i | ((long) secondSmallestIndex << 32));
                usedEdges.add((long) i << 32 | ((long) secondSmallestIndex));
                //allSortedTowns.add(Pair.of(current, towns.get(secondSmallestIndex)));
            }
            List<Pair<PointOfInterest, PointOfInterest>> allPOIPathsToNextTown = new ArrayList<>();
            for (int i = 0; i < notTowns.size() - 1; i++) {

                PointOfInterest poi = notTowns.get(i);
                int smallestIndex = -1;
                float smallestDistance = Float.MAX_VALUE;
                for (int j = 0; j < towns.size(); j++) {

                    float dist = poi.getPosition().dst(towns.get(j).getPosition());
                    if (dist < smallestDistance) {
                        smallestDistance = dist;
                        smallestIndex = j;

                    }
                }
                if (smallestIndex < 0)
                    continue;
                allPOIPathsToNextTown.add(Pair.of(poi, towns.get(smallestIndex)));
            }
            biomeIndex[0]++;

            //reset terrain path to the next town
            for (Pair<PointOfInterest, PointOfInterest> poiToTown : allPOIPathsToNextTown) {
                futures.add(CompletableFuture.supplyAsync(()-> {
                    clearCollisionOnPath(poiToTown.getKey(), poiToTown.getValue());
                    return 0L;
                }).exceptionally(ex -> {
                    ex.printStackTrace();
                    return 0L;
                }));
            }
            futuresArray = futures.toArray(new CompletableFuture<?>[0]);
            CompletableFuture.allOf(futuresArray).join();
            futures.clear();
            for (Pair<PointOfInterest, PointOfInterest> townPair : allSortedTowns) {
                futures.add(CompletableFuture.supplyAsync(()-> {
                    int startX = (int) townPair.getKey().getTilePosition(data.tileSize).x;
                    int startY = (int) townPair.getKey().getTilePosition(data.tileSize).y;
                    int x1 = (int) townPair.getValue().getTilePosition(data.tileSize).x;
                    int y1 = (int) townPair.getValue().getTilePosition(data.tileSize).y;
                    for (int x = startX - 1; x < startX + 2; x++) {
                        for (int y = startY - 1; y < startY + 2; y++) {
                            if (x < 0 || y < 0 || x >= width || y >= height) continue;
                            biomeMap[x][height - y - 1] |= (1L << biomeIndex[0]);
                            terrainMap[x][height - y - 1] = 0;
                        }
                    }
                    int dx = Math.abs(x1 - startX);
                    int dy = Math.abs(y1 - startY);
                    int sx = startX < x1 ? 1 : -1;
                    int sy = startY < y1 ? 1 : -1;
                    int err = dx - dy;
                    int e2;
                    for (int i = 0; i < 1000; i++) {
                        if (startX < 0 || startY <= 0 || startX >= width || startY > height) continue;
                        biomeMap[startX][height - startY] |= (1L << biomeIndex[0]);
                        terrainMap[startX][height - startY] = 0;

                        if (startX == x1 && startY == y1)
                            break;
                        e2 = 2 * err;
                        if (e2 > -dy) {
                            err = err - dy;
                            startX = startX + sx;
                        } else if (e2 < dx) {
                            err = err + dx;
                            startY = startY + sy;
                        }
                    }
                    return 0L;
                }).exceptionally(ex -> {
                    ex.printStackTrace();
                    return 0L;
                }));
            }
            futuresArray = futures.toArray(new CompletableFuture<?>[0]);
            CompletableFuture.allOf(futuresArray).join();
            futures.clear();
            currentTime[0] = measureGenerationTime("roads", currentTime[0]);

//////////////////
///////// draw mini map
//////////////////

            Pixmap pix = drawTerrainMiniMap();
            try {
                drawPixmapNow(pix);
            } catch (Exception e) {
                //e.printStackTrace();
            }
            currentTime[0] = measureGenerationTime("mini map", currentTime[0]);


//////////////////
///////// distribute small rocks and trees across the map
//////////////////
            mapObjectIds = new SpritesDataMap(getChunkSize(), data.tileSize, data.width / getChunkSize());
            for (int x = 0; x < width; x++) {
                for (int y = 0; y < height; y++) {
                    int invertedHeight = height - y - 1;
                    int currentBiome = highestBiome(biomeMap[x][invertedHeight]);
                    if (currentBiome >= data.GetBiomes().size())
                        continue;//roads
                    if (isStructure(x, y))
                        continue;
                    BiomeData biome = data.GetBiomes().get(currentBiome);
                    for (String name : biome.spriteNames) {
                        BiomeSpriteData sprite = data.GetBiomeSprites().getSpriteData(name);
                        double spriteNoise = (noise.eval(x / (double) width * noiseZoom * sprite.resolution, y / (double) invertedHeight * noiseZoom * sprite.resolution) + 1) / 2;
                        if (spriteNoise >= sprite.startArea && spriteNoise <= sprite.endArea) {
                            if (random.nextFloat() <= sprite.density) {
                                String spriteKey = sprite.key();
                                int key;
                                if (!mapObjectIds.containsKey(spriteKey)) {

                                    key = mapObjectIds.put(sprite.key(), sprite, data.GetBiomeSprites());
                                } else {
                                    key = mapObjectIds.intKey(spriteKey);
                                }
                                mapObjectIds.putPosition(key, new Vector2((((float) x) + .25f + random.nextFloat() / 2) * data.tileSize, (((float) y + .25f) - random.nextFloat() / 2) * data.tileSize));
                                break;//only on sprite per point
                            }
                        }
                    }
                }
            }
            mapMarkerPixmap.dispose();
            biomeImage = pix;
            biomeImagePng = null;
            measureGenerationTime("sprites", currentTime[0]);
            System.out.println("Generating world took :\t\t" + ((System.currentTimeMillis() - startTime) / 1000f) + " s");
            WorldStage.getInstance().clearCache();

            if (GuiBase.isMobile())
                GuiBase.getInterface().preventSystemSleep(false);
        } catch (Exception e) {
            e.printStackTrace();
            return false;
        }
        return true;
    }

    private Pixmap drawTerrainMiniMap() {
        Pixmap pix = new Pixmap(width * data.miniMapTileSize, height * data.miniMapTileSize, Pixmap.Format.RGBA8888);
        pix.setColor(1, 0, 0, 1);
        pix.fill();
        for (int x = 0; x < width; x++) {
            for (int y = 0; y < height; y++) {
                if (highestBiome(biomeMap[x][y]) >= data.GetBiomes().size()) {
                    Pixmap smallPixmap = createSmallPixmap(data.roadTileset.tilesetAtlas, data.roadTileset.tilesetName, 0);
                    pix.drawPixmap(smallPixmap, x * data.miniMapTileSize, y * data.miniMapTileSize);
                } else {

                    BiomeData biome = data.GetBiomes().get(highestBiome(biomeMap[x][y]));
                    int terrainIndex = terrainMap[x][y] & ~terrainMask;
                    if (terrainIndex > biome.terrain.length) {
                        Pixmap smallPixmap = createSmallPixmap(biome.tilesetAtlas, biome.tilesetName, 0);
                        pix.drawPixmap(smallPixmap, x * data.miniMapTileSize, y * data.miniMapTileSize);

                        terrainIndex -= biome.terrain.length;
                        terrainIndex--;
                        for (BiomeStructureData structData : biome.structures) {
                            if (terrainIndex >= structData.mappingInfo.length) {
                                terrainIndex -= structData.mappingInfo.length;
                                continue;
                            }
                            smallPixmap = createSmallPixmap(structData.structureAtlasPath, structData.mappingInfo[terrainIndex].name, 0);
                            pix.drawPixmap(smallPixmap, x * data.miniMapTileSize, y * data.miniMapTileSize);
                            break;
                        }
                    } else {
                        Pixmap smallPixmap = createSmallPixmap(biome.tilesetAtlas, biome.tilesetName, terrainIndex);
                        pix.drawPixmap(smallPixmap, x * data.miniMapTileSize, y * data.miniMapTileSize);
                    }

                }

            }

        }
        for (Map.Entry<String, Pair<Pixmap, HashMap<String, Pixmap>>> entry : pixmapHash.entrySet()) {
            try {
                entry.getValue().getLeft().dispose();
            } catch (Exception e) {
                //e.printStackTrace();
            }
            for (Map.Entry<String, Pixmap> pairEntry : entry.getValue().getRight().entrySet()) {
                try {
                    pairEntry.getValue().dispose();
                } catch (Exception e) {
                    //e.printStackTrace();
                }
            }
        }
        pixmapHash.clear();
        return pix;
    }

    /**
     * Redraws the mini map from the saved biome, terrain and point of interest data,
     * replacing a damaged image stored in a save file.
     */
    public void rebuildBiomeImage() {
        loadWorldData();
        Pixmap pix = drawTerrainMiniMap();

        TextureAtlas mapMarker = Config.instance().getAtlas(Paths.MAP_MARKER);
        TextureData texture = mapMarker.getTextures().first().getTextureData();
        if (!texture.isPrepared())
            texture.prepare();
        Pixmap mapMarkerPixmap = texture.consumePixmap();
        for (PointOfInterest poi : mapPoiIds.getAllPointOfInterest()) {
            TextureAtlas.AtlasRegion marker = mapMarker.findRegion(poi.getData().type);
            if (marker == null)
                continue;
            pix.drawPixmap(mapMarkerPixmap, marker.getRegionX(), marker.getRegionY(),
                    marker.getRegionWidth(), marker.getRegionHeight(), markerX(poi, marker), markerY(poi, marker), marker.getRegionWidth(), marker.getRegionHeight());
        }
        mapMarkerPixmap.dispose();

        if (biomeImage != null)
            biomeImage.dispose();
        biomeImage = pix;
        biomeImagePng = null;
    }

    /** A copy of the mini map with the markers of the given points of interest in grey; the caller disposes it. */
    public Pixmap getBiomeImageWithGreyMarkers(List<PointOfInterest> pois, float brightness) {
        Pixmap pix = new Pixmap(biomeImage.getWidth(), biomeImage.getHeight(), biomeImage.getFormat());
        pix.setBlending(Pixmap.Blending.None);
        pix.drawPixmap(biomeImage, 0, 0);
        TextureAtlas mapMarker = Config.instance().getAtlas(Paths.MAP_MARKER);
        TextureData texture = mapMarker.getTextures().first().getTextureData();
        if (!texture.isPrepared())
            texture.prepare();
        Pixmap mapMarkerPixmap = texture.consumePixmap();
        Color color = new Color();
        for (PointOfInterest poi : pois) {
            TextureAtlas.AtlasRegion marker = mapMarker.findRegion(poi.getData().type);
            if (marker == null)
                continue;
            int x = markerX(poi, marker), y = markerY(poi, marker);
            for (int dy = 0; dy < marker.getRegionHeight(); dy++) {
                for (int dx = 0; dx < marker.getRegionWidth(); dx++) {
                    if ((mapMarkerPixmap.getPixel(marker.getRegionX() + dx, marker.getRegionY() + dy) & 0xff) == 0)
                        continue;
                    Color.rgba8888ToColor(color, pix.getPixel(x + dx, y + dy));
                    float grey = (0.299f * color.r + 0.587f * color.g + 0.114f * color.b) * brightness;
                    pix.drawPixel(x + dx, y + dy, Color.rgba8888(grey, grey, grey, color.a));
                }
            }
        }
        mapMarkerPixmap.dispose();
        return pix;
    }

    private int markerX(PointOfInterest poi, TextureAtlas.AtlasRegion marker) {
        return (int) ((poi.getPosition().x / data.tileSize) * data.miniMapTileSize) - marker.getRegionWidth() / 2;
    }

    private int markerY(PointOfInterest poi, TextureAtlas.AtlasRegion marker) {
        return (int) ((height - (poi.getPosition().y / data.tileSize)) * data.miniMapTileSize) - marker.getRegionHeight() / 2;
    }

    private byte[] getBiomeImagePng() {
        if (biomeImagePng == null) {
            SaveFileData encoded = new SaveFileData();
            encoded.store("biomeImage", biomeImage);
            biomeImagePng = encoded.get("biomeImage");
        }
        return biomeImagePng;
    }

    HashMap<String, Pair<Pixmap, HashMap<String, Pixmap>>> pixmapHash = new HashMap<>();

    private Pixmap createSmallPixmap(String tilesetName, String key, int i) {

        if (i > 2) i = 2;
        String tileSetNameWithIndex;
        if (i == 0)
            tileSetNameWithIndex = (key);
        else
            tileSetNameWithIndex = (key + "_" + i);
        if (!pixmapHash.containsKey(tilesetName)) {
            TextureAtlas.AtlasRegion region;
            TextureAtlas atlas = Config.instance().getAtlas(tilesetName);
            region = atlas.findRegion(tileSetNameWithIndex);
            TextureData data = region.getTexture().getTextureData();
            if (!data.isPrepared()) {
                data.prepare();
            }
            pixmapHash.put(tilesetName, Pair.of(data.consumePixmap(), new HashMap<>()));
        }
        Pair<Pixmap, HashMap<String, Pixmap>> pair = pixmapHash.get(tilesetName);
        if (!pair.getRight().containsKey(tileSetNameWithIndex)) {
            TextureAtlas atlas = Config.instance().getAtlas(tilesetName);
            TextureAtlas.AtlasRegion region = atlas.findRegion(tileSetNameWithIndex);
            int tileSize = data.tileSize;
            Pixmap smallPixmap = new Pixmap(data.miniMapTileSize, data.miniMapTileSize, Pixmap.Format.RGBA8888);
            smallPixmap.setColor(0, 0, 0, 0);
            smallPixmap.fill();
            smallPixmap.drawPixmap(pair.getLeft(), 0, 0, region.getRegionX(), region.getRegionY(), data.miniMapTileSize, data.miniMapTileSize);
            pair.getRight().put(tileSetNameWithIndex, smallPixmap);
        }
        return pair.getRight().get(tileSetNameWithIndex);

    }

    static class DrawInfo {
        Pixmap mapMarkerPixmap;
        int regionX;
        int regionY;
        int regionWidth;
        int regionHeight;
        int x;
        int y;
        int regionWidth1;
        int regionHeight1;
    }

    final Array<DrawInfo> storedInfo = new Array<>();

    private void drawPixmapLater(Pixmap mapMarkerPixmap, int regionX, int regionY, int regionWidth, int regionHeight, int x, int y, int regionWidth1, int regionHeight1) {
        DrawInfo info = new DrawInfo();
        info.mapMarkerPixmap = mapMarkerPixmap;
        info.regionX = regionX;
        info.regionY = regionY;
        info.regionWidth = regionWidth;
        info.regionHeight = regionHeight;
        info.x = x;
        info.y = y;
        info.regionWidth1 = regionWidth1;
        info.regionHeight1 = regionHeight1;
        storedInfo.add(info);
    }

    private void drawPixmapNow(Pixmap map) {
        for (DrawInfo info : storedInfo)
            map.drawPixmap(info.mapMarkerPixmap, info.regionX, info.regionY, info.regionWidth, info.regionHeight, info.x, info.y, info.regionWidth1, info.regionHeight1);
        storedInfo.clear();
    }

    public int getWidthInTiles() {
        return width;
    }

    public int getHeightInTiles() {
        return height;
    }

    public int getWidthInPixels() {
        return width * data.tileSize;
    }

    public int getHeightInPixels() {
        return height * data.tileSize;
    }

    public int getWidthInChunks() {
        return width / getChunkSize();
    }

    public int getHeightInChunks() {
        return height / getChunkSize();
    }

    public int getTileSize() {
        return data.tileSize;
    }

    public Pixmap getBiomeImage() {
        return biomeImage;
    }

    public List<Pair<Vector2, Integer>> GetMapObjects(int chunkX, int chunkY) {
        return mapObjectIds.positions(chunkX, chunkY);
    }

    public List<PointOfInterest> getPointsOfInterest(Actor player) {
        return mapPoiIds.pointsOfInterest((int) player.getX() / data.tileSize / getChunkSize(), (int) player.getY() / data.tileSize / getChunkSize());
    }

    public List<PointOfInterest> getPointsOfInterest(int chunkX, int chunkY) {
        return mapPoiIds.pointsOfInterest(chunkX, chunkY);
    }

    public PointOfInterest findPointsOfInterest(String name) {
        return mapPoiIds.findPointsOfInterest(name);
    }

    public List<PointOfInterest> getAllPointOfInterest(){
        return mapPoiIds.getAllPointOfInterest();
    }

    public int getChunkSize() {
        return (Math.max(Scene.getIntendedWidth(), Scene.getIntendedHeight())) / data.tileSize;
    }

    public void dispose() {
        drawingInfoCache.clear();
        if (data != null)
            data.disposeSprites();
        Forge.safeDispose(biomeImage, globalTileDrawing, globalTexture, emptyTile);
    }

    public long getSeed() {
        return seed;
    }

    public void setSeed(long seedOffset) {
        random.setSeed(seedOffset + seed);
    }

    public Texture getGlobalTexture() {
        if (globalTexture == null) {
            globalTexture = Forge.getAssets().getTexture(Config.instance().getFile("ui/sprite_markers.png"), true, true);
            System.out.print("Loading auxiliary sprites.\n");
        }
        return globalTexture;
    }

    public static final class AsyncSaveSnapshot implements Disposable {
        private SaveFileData data;

        private AsyncSaveSnapshot(SaveFileData data) {
            this.data = data;
        }

        public SaveFileData encode() {
            SaveFileData result = data;
            if (result == null) {
                throw new IllegalStateException("Snapshot already consumed");
            }
            data = null;
            return result;
        }

        @Override
        public void dispose() {
            data = null;
        }
    }

    public AsyncSaveSnapshot snapshotForAsyncSave() {
        if (biomeImage == null) {
            throw new IllegalStateException("World biome image is unavailable");
        }

        // save() reuses the cached PNG, so it is cheap enough for the calling thread.
        return new AsyncSaveSnapshot(save());
    }
}
