package forge.adventure.stage;

import com.badlogic.gdx.math.GridPoint2;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.utils.Timer;
import com.badlogic.gdx.utils.viewport.Viewport;
import forge.Forge;
import forge.adventure.character.CharacterSprite;
import forge.adventure.character.EnemySprite;
import forge.adventure.data.*;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.pointofintrest.PointOfInterest;
import forge.adventure.scene.*;
import forge.adventure.util.*;
import forge.adventure.world.World;
import forge.adventure.world.WorldSave;
import forge.gui.FThreads;
import forge.haptic.HapticEngine;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.screens.TransitionScreen;
import forge.sound.SoundEffectType;
import forge.sound.SoundSystem;
import forge.util.MyRandom;
import forge.util.ScreenUtil;
import org.apache.commons.lang3.tuple.Pair;

import java.util.*;


/**
 * Stage for the over world. Will handle monster spawns
 */
public class WorldStage extends GameStage implements SaveFileContent {
    private static WorldStage instance = null;
    protected EnemySprite currentMob;
    protected Random rand = MyRandom.getRandom();
    WorldBackground background;
    private float spawnDelay = 0;
    private static final float spawnInterval = 4;//todo config
    private PointOfInterestMapSprite collidingPoint;
    protected ArrayList<Pair<Float, EnemySprite>> enemies = new ArrayList<>();
    private final static Float dieTimer = 20f;//todo config
    private Float globalTimer = 0f;
    private transient boolean enterSpawnPOI = false;
    private boolean showGlobalEffectDialog = false;
    private EffectData shownBiomeEffect; //Last biome effect shown, so walking back and forth does not repeat it.
    private EffectData nextBiomeEffect;
    private float nextBiomeEffectTimer = 0;
    private static final float biomeEffectDelay = 1.5f; //Seconds of walking inside a biome before its effect is shown.

    NavArrowActor navArrow;
    final Rectangle tempBoundingRect = new Rectangle();
    final Vector2 enemyMoveVector = new Vector2();
    boolean collided = false;
    private final Vector2 navDirectionVec = new Vector2();
    private final Vector2 biomePosition = new Vector2();
    private final ArrayList<Float> cachedSaveTimeouts = new ArrayList<>(32);
    private final ArrayList<String> cachedSaveNames = new ArrayList<>(32);
    private final ArrayList<Float> cachedSaveXCoords = new ArrayList<>(32);
    private final ArrayList<Float> cachedSaveYCoords = new ArrayList<>(32);
    private final ArrayList<String> cachedSaveQuestIDs = new ArrayList<>(32);

    public WorldStage() {
        super();
        background = new WorldBackground(this);
        addActor(background);
        background.setZIndex(0);
        navArrow = new NavArrowActor();
        addActor(navArrow);
        navArrow.toFront();
    }

    public static WorldStage getInstance() {
        return instance == null ? instance = new WorldStage() : instance;
    }

    @Override
    protected void onActing(float delta) {
        if (isPaused() || MapStage.getInstance().isDialogOnlyInput() || Forge.advFreezePlayerControls)
            return;
        drawNavigationArrow();
        if (player.isMoving()) {
            handleMonsterSpawn(delta);
            handleBiomeEffect(delta);
            collided = collided || handlePointsOfInterestCollision();
            globalTimer += delta;

            for (int i = 0; i < enemies.size(); i++) {
                Pair<Float, EnemySprite> pair = enemies.get(i);
                if (globalTimer >= pair.getKey() + pair.getValue().getLifetime()) {
                    AdventureQuestController.instance().updateDespawn(pair.getValue());
                    AdventureQuestController.instance().showQuestDialogs(MapStage.getInstance());
                    foregroundSprites.removeActor(pair.getValue());
                    enemies.remove(i);
                    i--; // index pointer after index reduction step
                    continue;
                }
                EnemySprite mob = pair.getValue();

                if (!currentModifications.containsKey(PlayerModification.Hide)) {
                    enemyMoveVector.set(player.getX(), player.getY()).sub(mob.pos());
                    enemyMoveVector.setLength(mob.speed() * delta);
                    tempBoundingRect.set(mob.getX() + enemyMoveVector.x, mob.getY() + enemyMoveVector.y, mob.getWidth(), mob.getHeight() * mob.getCollisionHeight());

                    if (!mob.getData().flying && WorldSave.getCurrentSave().getWorld().collidingTile(tempBoundingRect)) {
                        tempBoundingRect.set(mob.getX() + enemyMoveVector.x, mob.getY(), mob.getWidth(), mob.getHeight());
                        if (WorldSave.getCurrentSave().getWorld().collidingTile(tempBoundingRect)) {
                            tempBoundingRect.set(mob.getX(), mob.getY() + enemyMoveVector.y, mob.getWidth(), mob.getHeight());
                            if (!WorldSave.getCurrentSave().getWorld().collidingTile(tempBoundingRect)) {
                                mob.moveBy(0, enemyMoveVector.y);
                            }
                        } else {
                            mob.moveBy(enemyMoveVector.x, 0);
                        }
                    } else {
                        mob.moveBy(enemyMoveVector.x, enemyMoveVector.y);
                    }
                }

                if (player.collideWith(mob)) {
                    if (collided)
                        return;
                    collided = true;
                    player.setAnimation(CharacterSprite.AnimationTypes.Attack);
                    player.playEffect(Paths.EFFECT_SPARKS, 0.5f);
                    mob.setAnimation(CharacterSprite.AnimationTypes.Attack);
                    SoundSystem.instance.play(SoundEffectType.Block, false);
                    HapticEngine.vibrate(FPref.UI_VIBRATE_ON_ENEMY_ENCOUNTER, mob.getData().boss ? 400 : 200);
                    Forge.advFreezePlayerControls = true;
                    player.clearCollisionHeight();
                    float attackDuration = Math.max(
                            player.getActionAnimationDuration(CharacterSprite.AnimationTypes.Attack, 0.8f),
                            mob.getActionAnimationDuration(CharacterSprite.AnimationTypes.Attack, 0.8f));
                    startPause(attackDuration, () -> {
                        Forge.setCursor(null, Forge.magnifyToggle ? "1" : "2");
                        SoundSystem.instance.play(SoundEffectType.ManaBurn, false);
                        DuelScene duelScene = DuelScene.instance();
                        FThreads.invokeInEdtNowOrLater(() -> {
                            Forge.setTransitionScreen(new TransitionScreen(() -> {
                                collided = false;
                                duelScene.initDuels(player, mob);
                                BiomeData biome = getBiome();
                                duelScene.setEffectLayers(biome == null ? null : biome.effect, null, biome != null && biome.ignoreGlobalEffect);
                                Forge.switchScene(duelScene);
                            }, ScreenUtil.getInstance().takeScreenshot(), true, false, false, false, "", Current.player().avatar(), mob.getAtlasPath(), Current.player().getName(), mob.getName()));
                            currentMob = mob;
                            WorldSave.getCurrentSave().autoSaveAsync();
                        });
                    });
                    break;
                }
            }
        } else {
            for (int i = 0; i < enemies.size(); i++) {
                enemies.get(i).getValue().setAnimation(CharacterSprite.AnimationTypes.Idle);
            }
        }
        collided = false;
    }

    private void removeEnemy(EnemySprite currentMob) {
        currentMob.removeAfterEffects();
        Iterator<Pair<Float, EnemySprite>> it = enemies.iterator();
        while (it.hasNext()) {
            Pair<Float, EnemySprite> pair = it.next();
            if (pair.getValue() == currentMob) {
                it.remove();
                return;
            }
        }
    }

    @Override
    public void setWinner(boolean playerIsWinner, boolean isArena) {
        if (playerIsWinner) {
            currentMob.clearCollisionHeight();
            Current.player().win();
            player.setAnimation(CharacterSprite.AnimationTypes.Attack);
            float attackDuration = Math.max(1f,
                    player.getActionAnimationDuration(CharacterSprite.AnimationTypes.Attack, 1f));
            currentMob.playEffect(Paths.EFFECT_BLOOD, 0.5f);
            Timer.schedule(new Timer.Task() {
                @Override
                public void run() {
                    currentMob.setAnimation(CharacterSprite.AnimationTypes.Death);
                    currentMob.resetCollisionHeight();
                    float deathDuration = currentMob.getActionAnimationDuration(CharacterSprite.AnimationTypes.Death, 0.3f);
                    startPause(deathDuration, () -> {
                        RewardScene.instance().loadRewards(currentMob.getRewards(), RewardScene.Type.Loot, null);
                        WorldStage.this.removeEnemy(currentMob);
                        AdventureQuestController.instance().updateQuestsWin(currentMob);
                        AdventureQuestController.instance().showQuestDialogs(MapStage.getInstance());
                        Forge.switchScene(RewardScene.instance());
                        currentMob = null;
                    });
                }
            }, attackDuration);
        } else {
            currentMob.clearCollisionHeight();
            player.setAnimation(CharacterSprite.AnimationTypes.Hit);
            currentMob.setAnimation(CharacterSprite.AnimationTypes.Attack);
            float resultAnimationDuration = Math.max(
                    player.getActionAnimationDuration(CharacterSprite.AnimationTypes.Hit, 0.5f),
                    currentMob.getActionAnimationDuration(CharacterSprite.AnimationTypes.Attack, 0.5f));
            startPause(resultAnimationDuration, () -> {
                currentMob.resetCollisionHeight();
                boolean defeated = Current.player().defeated();
                AdventureQuestController.instance().updateQuestsLose(currentMob);
                AdventureQuestController.instance().showQuestDialogs(MapStage.getInstance());
                boolean defeatedFromBoss = currentMob.getData().boss && !isArena;
                WorldStage.this.removeEnemy(currentMob);
                currentMob = null;
                if (defeated) {
                    WorldStage.getInstance().resetPlayerLocation();
                } else if (defeatedFromBoss) {
                    WorldStage.getInstance().defeatedFromBoss();
                }
            });
        }
    }


    public boolean handlePointsOfInterestCollision() {
        for (Actor actor : foregroundSprites.getChildren()) {
            if (!(actor instanceof PointOfInterestMapSprite)) {
                continue;
            }

            PointOfInterestMapSprite point = (PointOfInterestMapSprite) actor;

            // Release the lock only after leaving the previous POI.
            if (point == collidingPoint) {
                if (!player.collideWith(point.getBoundingRect())) {
                    collidingPoint = null;
                } else {
                    continue;
                }
            }

            if (!point.getPointOfInterest().getActive()) {
                continue;
            }

            if (!player.collideWith(point.getBoundingRect())) {
                continue;
            }

            // Lock this POI before any scene transition.
            collidingPoint = point;
            clearReachedDestination(point.getPointOfInterest());
            WorldSave.getCurrentSave().autoSaveAsync();
            WorldSave.getCurrentSave().getPointOfInterestChanges(point.getPointOfInterest().getID()).visit();
            point.getMapSprite().checkOut();

            // Do this last because it switches scenes.
            loadPOI(point.getPointOfInterest());
            return true;
        }

        return false;
    }


    // A tracked quest keeps its objective until the stage is done, so only another destination ends here
    private void clearReachedDestination(PointOfInterest poi) {
        if (poi == Current.player().getNavigationTarget() && Current.player().getQuests().stream().noneMatch(q -> q.isTracked))
            Current.player().setNavigationTarget(null);
    }

    public void loadPOI(PointOfInterest poi) {
        clearReachedDestination(poi);
        try {
            stop();
            TileMapScene.instance().load(poi);
            TileMapScene.instance().setFromWorldMap(true);
            Forge.switchScene(TileMapScene.instance());
        } catch (Exception e) {
            System.err.println("Error loading map...");
            e.printStackTrace();
        }
    }

    @Override
    public boolean isColliding(Rectangle boundingRect) {
        if (currentModifications.containsKey(PlayerModification.Fly))
            return false;
        return WorldSave.getCurrentSave().getWorld().collidingTile(boundingRect);
    }

    @Override
    public Vector2 adjustMovement(Vector2 direction, Rectangle boundingRect) {
        if (isColliding(boundingRect)) //if player is already colliding (after flying or teleport) allow to move off collision
            return direction;
        return super.adjustMovement(direction, boundingRect);
    }

    public boolean spawn(String enemy) {
        return spawn(WorldData.getEnemy(enemy));
    }

    private void handleMonsterSpawn(float delta) {
        for (EnemySprite questSprite : AdventureQuestController.instance().getQuestSprites()) {
            if (!foregroundSprites.getChildren().contains(questSprite, true)) {
                spawnQuestSprite(questSprite,2.5f);
            }
        }

        World world = WorldSave.getCurrentSave().getWorld();
        int currentBiome = World.highestBiome(world.getBiome((int) ((player.getX() + player.getWidth() / 2f) / world.getTileSize()), (int) (player.getY() / world.getTileSize())));
        List<BiomeData> biomeData = WorldSave.getCurrentSave().getWorld().getData().GetBiomes();
        float sprintingMod = currentModifications.containsKey(PlayerModification.Sprint) ? 2 : 1;
        if (biomeData.size() <= currentBiome) {// "if isOnRoad
            player.setMoveModifier(1.5f * sprintingMod);
            return;
        }
        player.setMoveModifier(1.0f * sprintingMod);
        BiomeData data = biomeData.get(currentBiome);
        if (data == null) return;

        spawnDelay -= delta;
        if (spawnDelay >= 0) return;
        spawnDelay = spawnInterval + (rand.nextFloat() * 4.0f);

        ArrayList<EnemyData> list = data.getEnemyList();
        if (list == null)
            return;
        EnemyData enemyData = data.getEnemy(1.0f);
        EnemyData extraSpawnForQuests = data.getExtraSpawnEnemy(1.0f);
        if (extraSpawnForQuests != null) {
            float spawnPicker = rand.nextFloat();

            if (spawnPicker > 0.5f) //todo: make this difficulty dependent, more enemies on harder difficulty
            {
                spawn(enemyData);
                spawn(extraSpawnForQuests);
            }
            else if (spawnPicker > 0.2f) {
                spawn(extraSpawnForQuests);
            }
            else {
                spawn(enemyData);
            }

        }
        else spawn(enemyData);
    }

    private boolean spawn(EnemySprite sprite){
        if (sprite == null)
            return false;
        float unit = Scene.getIntendedHeight() / 6f;
        Vector2 spawnPos = new Vector2(1, 1);
        for (int j = 0; j < 10; j++) {
            spawnPos.setLength(unit + (unit * 3) * rand.nextFloat());
            spawnPos.setAngleDeg(360 * rand.nextFloat());
            for (int i = 0; i < 10; i++) {
                boolean enemyXIsBigger = sprite.getX() > player.getX();
                boolean enemyYIsBigger = sprite.getY() > player.getY();
                sprite.setX(player.getX() + spawnPos.x + (i * sprite.getWidth() * (enemyXIsBigger ? 1 : -1)));//maybe find a better way to get spawn points
                sprite.setY(player.getY() + spawnPos.y + (i * sprite.getHeight() * (enemyYIsBigger ? 1 : -1)));
                if (sprite.getData().flying || !WorldSave.getCurrentSave().getWorld().collidingTile(sprite.boundingRect())) {
                    enemies.add(Pair.of(globalTimer, sprite));
                    foregroundSprites.addActor(sprite);
                    return true;
                }
            }
        }
        return false;
    }

    private boolean spawn(EnemyData enemyData) {
        if (enemyData == null)
            return false;
        EnemySprite sprite = new EnemySprite(enemyData);
        return spawn(sprite);

    }

    private boolean spawnQuestSprite(EnemySprite sprite, float distanceMultiplier){
        if (sprite == null)
            return false;
        float unit = Scene.getIntendedHeight() / 6f;
        Vector2 spawnPos = new Vector2(1, 1);
        for (int j = 0; j < 10; j++) {
            spawnPos.setLength((unit + (unit * 3) * rand.nextFloat()) * distanceMultiplier);
            spawnPos.setAngleDeg(360 * rand.nextFloat());
            for (int i = 0; i < 10; i++) {
                boolean enemyXIsBigger = sprite.getX() > player.getX();
                boolean enemyYIsBigger = sprite.getY() > player.getY();
                sprite.setX(player.getX() + spawnPos.x + (i * sprite.getWidth() * (enemyXIsBigger ? 1 : -1)));//maybe find a better way to get spawn points
                sprite.setY(player.getY() + spawnPos.y + (i * sprite.getHeight() * (enemyYIsBigger ? 1 : -1)));
                if (sprite.getData().flying || !WorldSave.getCurrentSave().getWorld().collidingTile(sprite.boundingRect())) {
                    enemies.add(Pair.of(globalTimer, sprite));
                    foregroundSprites.addActor(sprite);
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void draw() {
        background.setPlayerPos(player.getX(), player.getY());
        //spriteGroup.setCullingArea(new Rectangle(player.getX()-getViewport().getWorldHeight()/2,player.getY()-getViewport().getWorldHeight()/2,getViewport().getWorldHeight(),getViewport().getWorldHeight()));
        super.draw();
    }

    public void enterSpawnPOI(){
        enterSpawnPOI = true; //On a new game, we want to automatically enter spawn POI the player overlaps with.
        showGlobalEffectDialog = true;
        shownBiomeEffect = null;
    }

    /** Returns true once after a new game starts, when the plane-wide effect should be shown. */
    public boolean consumeGlobalEffectDialog() {
        boolean show = showGlobalEffectDialog;
        showGlobalEffectDialog = false;
        return show;
    }

    private BiomeData getBiome() {
        return GameScene.instance().getBiomeDataByPosition(biomePosition.set(player.getX(), player.getY()));
    }

    /** Returns the biome at the world position stored when the player last left the world map. */
    public BiomeData getStoredBiome() {
        return GameScene.instance().getBiomeDataByPosition(biomePosition.set(Current.player().getWorldPosX(), Current.player().getWorldPosY()));
    }

    private void handleBiomeEffect(float delta) {
        BiomeData biome = getBiome();
        EffectData biomeEffect = biome == null ? null : biome.effect;
        if (biomeEffect != nextBiomeEffect) {
            nextBiomeEffect = biomeEffect;
            nextBiomeEffectTimer = 0;
        }
        if (biomeEffect == null || biomeEffect == shownBiomeEffect)
            return;
        nextBiomeEffectTimer += delta;
        //Notifications queue, so waiting avoids showing an effect after the player has left its biome.
        if (nextBiomeEffectTimer < biomeEffectDelay || GameHUD.getInstance().isShowingNotification())
            return;
        shownBiomeEffect = biomeEffect;
        GameHUD.getInstance().addNotification(biomeEffect.getIntro(Forge.getLocalizer().getMessage("lblBiomeEffectDescription"))
                + "\n" + biomeEffect.getEnemySideDescription());
    }

    public PointOfInterestMapSprite getMapSprite(PointOfInterest poi) {
        if (poi == null)
            return null;
        for (Actor actor : foregroundSprites.getChildren()) {
            if (actor.getClass() == PointOfInterestMapSprite.class) {
                PointOfInterestMapSprite point = (PointOfInterestMapSprite) actor;
                if (poi == point.getPointOfInterest() && poi.getPosition() == point.getPointOfInterest().getPosition())
                    return point;
            }
        }
        return null;
    }

    @Override
    public void enter() {
        getPlayerSprite().LoadPos();
        getPlayerSprite().setMovementDirection(Vector2.Zero);
        if (enterSpawnPOI) {
            enterSpawnPOI = false;
            PointOfInterest poi = Current.world().findPointsOfInterest("Spawn");
            if (poi != null) { //shouldn't be null
                WorldStage.getInstance().loadPOI(poi);
                // adjust player sprite to prevent triggering the poi collision point when leaving the spawn on New Game
                WorldStage.getInstance().getPlayerSprite().storePos(poi.getPosition().x, poi.getPosition().y + 18f);
            }
        }
        else {
            collidingPoint = null;
            for (Actor actor : foregroundSprites.getChildren()) {
                if (!(actor instanceof PointOfInterestMapSprite)) {
                    continue;
                }
                PointOfInterestMapSprite point = (PointOfInterestMapSprite) actor;
                if (player.collideWith(point.getBoundingRect())) {
                    collidingPoint = point;
                    break;
                }
            }
        }
        setBounds(WorldSave.getCurrentSave().getWorld().getWidthInPixels(), WorldSave.getCurrentSave().getWorld().getHeightInPixels());
        GridPoint2 pos = background.translateFromWorldToChunk(player.getX(), player.getY());
        background.loadChunk(pos.x, pos.y);
        super.enter();
    }

    @Override
    public void leave() {
        getPlayerSprite().storePos();
        background.dispose();
    }

    @Override
    public void load(SaveFileData data) {
        try {
            clearCache();
            showGlobalEffectDialog = false;
            MapStage.getInstance().clearIsInMap();
            GameHUD.getInstance().clearNotifications();
            List<Float> timeouts = (List<Float>) data.readObject("timeouts");
            List<String> names = (List<String>) data.readObject("names");
            List<Float> x = (List<Float>) data.readObject("x");
            List<Float> y = (List<Float>) data.readObject("y");
            List<String> questStageIDs = (List<String>) data.readObject("questStageIDs");
            for (int i = 0; i < timeouts.size(); i++) {
                EnemySprite sprite = new EnemySprite(WorldData.getEnemy(names.get(i)));
                sprite.setX(x.get(i));
                sprite.setY(y.get(i));
                sprite.questStageID = questStageIDs.get(i);
                if (sprite.questStageID != null)
                    AdventureQuestController.instance().rematchQuestSprite(sprite);
                enemies.add(Pair.of(timeouts.get(i), sprite));
                foregroundSprites.addActor(sprite);
            }
            globalTimer = data.readFloat("globalTimer");
            BiomeData biome = getStoredBiome();
            shownBiomeEffect = biome == null ? null : biome.effect;
        } catch (Exception e) {

        }
    }

    public void clearCache() {
        for (Pair<Float, EnemySprite> enemy : enemies)
            foregroundSprites.removeActor(enemy.getValue());
        enemies.clear();
        background.clear();
        player = null;
    }

    @Override
    public SaveFileData save() {
        SaveFileData data = new SaveFileData();

        cachedSaveTimeouts.clear();
        cachedSaveNames.clear();
        cachedSaveXCoords.clear();
        cachedSaveYCoords.clear();
        cachedSaveQuestIDs.clear();

        for (int i = 0; i < enemies.size(); i++) {
            Pair<Float, EnemySprite> enemy = enemies.get(i);
            cachedSaveTimeouts.add(enemy.getKey());
            cachedSaveNames.add(enemy.getValue().getData().getName());
            cachedSaveXCoords.add(enemy.getValue().getX());
            cachedSaveYCoords.add(enemy.getValue().getY());
            cachedSaveQuestIDs.add(enemy.getValue().questStageID);
        }

        data.storeObject("timeouts", cachedSaveTimeouts);
        data.storeObject("names", cachedSaveNames);
        data.storeObject("x", cachedSaveXCoords);
        data.storeObject("y", cachedSaveYCoords);
        data.storeObject("questStageIDs", cachedSaveQuestIDs);
        data.store("globalTimer", globalTimer);
        return data;
    }

    @Override
    public Viewport getViewport() {
        return super.getViewport();
    }


    public void removeNearestEnemy() {
        float shortestDist = Float.MAX_VALUE;
        EnemySprite enemy = null;
        for (Pair<Float, EnemySprite> pair : enemies) {
            float dist = pair.getValue().pos().sub(player.pos()).len();
            if (dist < shortestDist) {
                shortestDist = dist;
                enemy = pair.getValue();
            }
        }
        if (enemy != null) {
            enemy.playEffect(Paths.EFFECT_KILL);
            removeEnemy(enemy);
            player.playEffect(Paths.TRIGGER_KILL);
        }
    }

    /** The POI the arrow points at, or null when it follows an enemy or nothing. A tracked quest keeps one objective until it is done, then moves to the nearest left. */
    public PointOfInterest getNavigationPOI() {
        AdventurePlayer player = Current.player();
        for (AdventureQuestData adq : player.getQuests()) {
            if (!adq.isTracked)
                continue;
            PointOfInterest destination = player.getNavigationTarget();
            if (destination == null || adq.getActiveStages().stream().noneMatch(stage -> stage.hasValidPOI(destination)))
                player.setNavigationTarget(adq.getClosestValidPOI(getPlayerSprite().getCenter()));
            break;
        }
        return player.getNavigationTarget();
    }

    private void drawNavigationArrow() {
        Vector2 navDirection = null;
        PointOfInterest destination = getNavigationPOI();
        for (AdventureQuestData adq : Current.player().getQuests()) {
            if (adq.isTracked && destination == null) {
                if (adq.getTargetEnemySprite() == null
                        && adq.getActiveStages().size() > 0
                        && adq.qualifiesForDetachedQuest(adq.getActiveStages().get(0))) {
                    AdventureQuestStage brokenStage = adq.getActiveStages().get(0);
                    adq.fixOrphanedHuntQuest(brokenStage);
                    AdventureQuestController.instance().addQuestSprites(brokenStage);
                    // When we first load, we will not do this in time to actually spawn the sprite
                    // until the next loop, but as soon as the player moves, if the On the Hunt quest
                    // is tracked, we will immediately point to that sprite
                }

                if (adq.getTargetEnemySprite() != null) {
                    EnemySprite target = adq.getTargetEnemySprite();
                    for (int i = 0; i < enemies.size(); i++) {
                        EnemySprite sprite = enemies.get(i).getValue();
                        if (sprite.equals(target)) {
                            navDirectionVec.set(adq.getTargetEnemySprite().getCenter()).sub(player.getCenter());
                            navDirection = navDirectionVec;
                        }
                    }
                }
                break;
            }
        }
        if (destination != null)
            navDirection = navDirectionVec.set(destination.getCenter()).sub(player.getCenter());
        if (navDirection != null) {
            navArrow.navTargetAngle = navDirection.angleDeg();
            navArrow.setVisible(true);
            navArrow.setPosition(getPlayerSprite().getX() + (getPlayerSprite().getWidth() / 2), getPlayerSprite().getY() + (getPlayerSprite().getHeight() / 2));
        } else {
            navArrow.setVisible(false);
        }
    }
}
