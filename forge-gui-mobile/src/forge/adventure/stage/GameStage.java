package forge.adventure.stage;

import com.badlogic.gdx.Input;
import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.OrthographicCamera;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.math.Rectangle;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Stage;
import com.badlogic.gdx.scenes.scene2d.actions.Actions;
import com.badlogic.gdx.scenes.scene2d.ui.Button;
import com.badlogic.gdx.scenes.scene2d.ui.Dialog;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Scaling;
import com.badlogic.gdx.utils.Timer;
import com.badlogic.gdx.utils.viewport.ScalingViewport;
import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TextraLabel;
import com.github.tommyettinger.textra.TypingAdapter;
import com.github.tommyettinger.textra.TypingLabel;
import forge.Forge;
import forge.Graphics;
import forge.adventure.character.CharacterSprite;
import forge.adventure.character.MapActor;
import forge.adventure.character.PlayerSprite;
import forge.adventure.data.DialogData;
import forge.adventure.data.EffectData;
import forge.adventure.data.PointOfInterestData;
import forge.adventure.pointofintrest.PointOfInterest;
import forge.adventure.scene.RewardScene;
import forge.adventure.scene.Scene;
import forge.adventure.scene.StartScene;
import forge.adventure.scene.TileMapScene;
import forge.adventure.scene.UIScene;
import forge.adventure.util.Config;
import forge.adventure.util.Controls;
import forge.adventure.util.Current;
import forge.adventure.util.KeyBinding;
import forge.adventure.util.MapDialog;
import forge.adventure.util.Paths;
import forge.adventure.world.WorldSave;
import forge.assets.FBufferedImage;
import forge.assets.FImageComplex;
import forge.assets.FSkinImage;
import forge.card.CardImageRenderer;
import forge.card.CardRenderer;
import forge.card.ColorSet;
import forge.deck.Deck;
import forge.deck.DeckProxy;
import forge.game.GameType;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.screens.CoverScreen;
import forge.util.MyRandom;
import forge.util.ScreenUtil;

import java.util.HashMap;
import java.util.Map;

/**
 * Base class to render a player sprite on a map
 * used for the over world and dungeons
 */
public abstract class GameStage extends Stage {

    private final OrthographicCamera camera;
    private boolean zoomChanged;
    Group backgroundSprites;
    SpriteGroup foregroundSprites;
    PlayerSprite player;
    private float touchX = -1;
    private float touchY = -1;
    private final float timer = 0;
    private float animationTimeout = 0;
    public static float maximumScrollDistance = 2f;
    public static float minimumScrollDistance = 0.5f;
    private final Vector2 keyboardInput = new Vector2();
    private final Vector2 controllerInput = new Vector2();
    private final Vector2 touchInput = new Vector2();
    protected final Vector2 touchKnobInput = new Vector2();

    private static final String SCROLLING_TEXT = "scrollingText";
    private String extraAnnouncement = "";

    protected final Dialog dialog;
    protected Stage dialogStage;
    protected boolean dialogOnlyInput;
    protected final Array<TextraButton> dialogButtonMap = new Array<>();
    TextraButton selectedKey;
    private final Vector2 inputPriorityDir = new Vector2();
    private final Vector2 touchConversionVec = new Vector2();
    private final Vector2 touchDiffVec = new Vector2();
    private final Vector2 collisionAdjX = new Vector2();
    private final Vector2 collisionAdjY = new Vector2();
    private final Rectangle collisionBounds = new Rectangle();

    public Dialog getDialog() {
        return dialog;
    }

    public boolean isDialogOnlyInput() {
        return dialogOnlyInput;
    }

    public void setDialogStage(Stage dialogStage) {
        this.dialogStage = dialogStage;
    }

    public void showDialog() {
        if (dialogStage == null) {
            setDialogStage(GameHUD.getInstance());
        }
        GameHUD.getInstance().playerIdle();
        dialogButtonMap.clear();
        for (int i = 0; i < dialog.getButtonTable().getCells().size; i++) {
            dialogButtonMap.add((TextraButton) dialog.getButtonTable().getCells().get(i).getActor());
        }
        dialog.show(dialogStage, Actions.show());
        dialog.setPosition((dialogStage.getWidth() - dialog.getWidth()) / 2, (dialogStage.getHeight() - dialog.getHeight()) / 2);
        dialogOnlyInput = true;

        if (Forge.hasExternalInput() && !dialogButtonMap.isEmpty())
            dialogStage.setKeyboardFocus(dialogButtonMap.first());
    }

    /**
     * Show a one-button message using the stage's existing modal dialog. Returns false when
     * another Adventure dialog is already active so the caller can retry without losing it.
     */
    public boolean showImageLoadFailureDialog(String title, String message) {
        if (dialogOnlyInput) {
            return false;
        }

        dialog.getButtonTable().clear();
        dialog.getContentTable().clear();
        dialog.clearListeners();

        TextraButton ok = Controls.newTextButton(Forge.getLocalizer().getMessage("lblOK"), this::hideDialog);
        dialog.getButtonTable().add(ok).width(240f);
        TypingLabel label = Controls.newTypingLabel(title + "\n\n" + message.replace("[", "[["));
        label.setWrap(true);
        label.skipToTheEnd();
        addScrollingText(label, 250f);
        dialog.setKeepWithinStage(true);
        showDialog();
        return true;
    }

    public void hideDialog() {
        dialog.hide(Actions.sequence(Actions.sizeTo(dialog.getOriginX(), dialog.getOriginY(), 0.3f), Actions.hide()));
        dialogOnlyInput = false;
        selectedKey = null;
        dialog.clearListeners();
    }

    /**
     * Triggered when the hud is showing a dialog, which is tracked separately
     *
     * @param isShowing Whether a dialog is currently showing
     */
    public void hudIsShowingDialog(boolean isShowing) {
        dialogOnlyInput = isShowing;
    }

    public void effectDialog(EffectData effectData) {
        effectDialog(effectData.getIntro(Forge.getLocalizer().getMessage("lblEffectDialogDescription")), effectData.getEnemySideDescription(), null);
    }

    /** @param details the effect text, starting with the header that says which side gets it */
    public void effectDialog(String intro, String details, Runnable onClose) {
        dialog.getButtonTable().clear();
        dialog.getContentTable().clear();
        dialog.clearListeners();
        TextraButton ok = Controls.newTextButton("OK", () -> {
            hideDialog();
            if (onClose != null)
                onClose.run();
        });
        ok.setVisible(false);
        TypingLabel L = Controls.newTypingLabel("{GRADIENT=CYAN;WHITE;1;1}" + intro + "{ENDGRADIENT}\n" + details);
        L.setTypingListener(new TypingAdapter() {
            @Override
            public void end() {
                ok.setVisible(true);
            }
        });
        dialog.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                L.skipToTheEnd();
                super.clicked(event, x, y);
            }
        });
        dialog.getButtonTable().add(ok).width(240f);
        addScrollingText(L, 250f);
        dialog.setKeepWithinStage(true);
        showDialog();
    }

    /** Adds the dialog's text last, scrolling with a more-arrow when the rest of the dialog leaves too little room. */
    public void addScrollingText(TypingLabel label, float width) {
        label.setWrap(true);
        label.setWidth(width);
        label.layout();
        float room = GameHUD.getInstance().getHeight() - dialog.getPrefHeight() - 30;
        boolean overflows = label.getPrefHeight() > room;
        Table text = new Table();
        if (overflows) {
            // 6 gap + 2 scroll bar + 5 right margin keeps the dialog at the same width
            label.setWidth(width - 13);
            label.layout();
            text.add(label).width(width - 13).padRight(6);
            // typing would carry on below the visible part, so show it all at once
            label.skipToTheEnd();
        } else {
            text.add(label).width(width);
        }
        ScrollPane pane = new ScrollPane(text, RewardScene.thinScrollBarStyle());
        pane.setName(SCROLLING_TEXT);
        pane.setScrollingDisabled(true, false);
        pane.setFadeScrollBars(false);
        // a ScrollPane only takes scroll focus on touch-down, so hovering hands it the mouse wheel
        pane.addListener(new InputListener() {
            @Override
            public void enter(InputEvent event, float x, float y, int pointer, Actor fromActor) {
                if (pointer == -1)
                    event.getStage().setScrollFocus(pane);
            }
        });
        Table content = dialog.getContentTable();
        if (overflows) {
            int column = content.add(pane).width(width - 5).height(room - 5).padTop(5).padRight(5).getColumn();
            content.row();
            for (int i = 0; i < column; i++)
                content.add();
            content.add(new RewardScene.MoreArrow(pane)).padTop(4);
        } else {
            content.add(pane).width(width).height(label.getPrefHeight()).row();
        }
    }

    /** Scrolls the dialog's text half a page, for keys and controllers. @return false when the text has nothing to scroll */
    protected boolean scrollDialogText(boolean down) {
        if (!(dialog.findActor(SCROLLING_TEXT) instanceof ScrollPane pane) || pane.getMaxY() <= 0)
            return false;
        pane.setScrollY(pane.getScrollY() + (down ? 0.5f : -0.5f) * pane.getHeight());
        return true;
    }

    public boolean dialogInput(int keycode) {
        if (dialogOnlyInput) {
            if (KeyBinding.Up.isPressed(keycode) && !scrollDialogText(false)) {
                selectPreviousDialogButton();
            }
            if (KeyBinding.Down.isPressed(keycode) && !scrollDialogText(true)) {
                selectNextDialogButton();
            }
            if (KeyBinding.ScrollUp.isPressed(keycode)) {
                scrollDialogText(false);
            }
            if (KeyBinding.ScrollDown.isPressed(keycode)) {
                scrollDialogText(true);
            }
            if (KeyBinding.Use.isPressed(keycode)) {
                performTouch(dialogStage.getKeyboardFocus());
            }
        }
        return true;
    }

    public void performTouch(Actor actor) {
        if (actor == null)
            return;
        actor.fire(UIScene.eventTouchDown());
        Timer.schedule(new Timer.Task() {
            @Override
            public void run() {
                actor.fire(UIScene.eventTouchUp());
            }
        }, 0.10f);
    }

    private void selectNextDialogButton() {
        if (dialogButtonMap.size < 2)
            return;
        if (!(dialogStage.getKeyboardFocus() instanceof Button)) {
            dialogStage.setKeyboardFocus(dialogButtonMap.first());
            return;
        }
        for (int i = 0; i < dialogButtonMap.size; i++) {
            if (dialogStage.getKeyboardFocus() == dialogButtonMap.get(i)) {
                i += 1;
                i %= dialogButtonMap.size;
                dialogStage.setKeyboardFocus(dialogButtonMap.get(i));
                return;
            }
        }
    }

    private void selectPreviousDialogButton() {
        if (dialogButtonMap.size < 2)
            return;
        if (!(dialogStage.getKeyboardFocus() instanceof Button)) {
            dialogStage.setKeyboardFocus(dialogButtonMap.first());
            return;
        }
        for (int i = 0; i < dialogButtonMap.size; i++) {
            if (dialogStage.getKeyboardFocus() == dialogButtonMap.get(i)) {
                i -= 1;
                if (i < 0)
                    i = dialogButtonMap.size - 1;
                dialogStage.setKeyboardFocus(dialogButtonMap.get(i));
                return;
            }
        }
    }

    public void showImageDialog(String message, FBufferedImage fb, Runnable runnable) {
        dialog.getContentTable().clear();
        dialog.getButtonTable().clear();
        dialog.clearListeners();

        if (fb != null && fb.getTexture() != null) {
            TextureRegion tr = new TextureRegion(fb.getTexture());
            tr.flip(true, true);
            Image image = new Image(tr);
            image.setScaling(Scaling.fit);
            dialog.getContentTable().add(image).height(100);
            dialog.getContentTable().row();
        }
        TypingLabel L = Controls.newTypingLabel(message);
        L.skipToTheEnd();
        dialog.getButtonTable().add(Controls.newTextButton("OK", () -> {
            hideDialog();
            Timer.schedule(new Timer.Task() {
                @Override
                public void run() {
                    if (fb != null)
                        fb.dispose();
                }
            }, 0.5f);
            if (runnable != null) {
                runnable.run();
            }
        })).width(240f);
        addScrollingText(L, 250f);
        dialog.setKeepWithinStage(true);
        setDialogStage(GameHUD.getInstance());
        showDialog();
    }

    public void showDeckAwardDialog(String message, Deck deck, Runnable runnable) {
        dialog.getContentTable().clear();
        dialog.getButtonTable().clear();
        dialog.clearListeners();
        DeckProxy dp = new DeckProxy(deck, "Constructed", GameType.Constructed, null);
        FImageComplex cardArt = CardRenderer.getCardArt(dp.getHighestCMCCard());
        if (cardArt != null && cardArt.getTextureRegion() != null) {
            TextureRegion textureRegion = cardArt.getTextureRegion();
            if (CardImageRenderer.forgeArt == cardArt)
                textureRegion.flip(false, true); // fix inverted
            Image art = new Image(textureRegion);
            art.setWidth(58);
            art.setHeight(46);
            art.setPosition(25, 43);
            Image image = new Image(FSkinImage.ADV_DECKBOX.getTextureRegion());
            image.setWidth(60);
            image.setHeight(80);
            image.setPosition(24, 10);
            ColorSet colorSet = DeckProxy.getColorIdentity(deck);
            TypingLabel deckColors = Controls.newTypingLabel(Controls.colorIdToTypingString(colorSet, true).toUpperCase());
            deckColors.skipToTheEnd();
            deckColors.setAlignment(Align.center);
            deckColors.setPosition(14, 44);
            // Textra reads square brackets as markup, and precon names carry set and year in brackets
            TextraLabel deckname = Controls.newTextraLabel(deck.getName().replace("[", "[["));
            deckname.setAlignment(Align.center);
            deckname.setWrap(true);
            deckname.setWidth(80);
            deckname.setPosition(14, 28);
            Group group = new Group();
            group.addActor(art);
            group.addActor(image);
            group.addActor(deckColors);
            group.addActor(deckname);
            dialog.getContentTable().add(group).height(100).width(100).center();
            dialog.getContentTable().row();
        } else {
            TypingLabel label = Controls.newTypingLabel("[%120]" + Controls.colorIdToTypingString(DeckProxy.getColorIdentity(deck)).toUpperCase() + "\n[%]" + deck.getName().replace("[", "[["));
            label.skipToTheEnd();
            label.setAlignment(Align.center);
            dialog.getContentTable().add(label).align(Align.center);
            dialog.getContentTable().row();
        }

        TypingLabel L = Controls.newTypingLabel(message);
        L.skipToTheEnd();

        dialog.getButtonTable().add(Controls.newTextButton("OK", () -> {
            hideDialog();
            if (runnable != null)
                runnable.run();
        })).width(240);
        addScrollingText(L, 250f);
        dialog.setKeepWithinStage(true);
        setDialogStage(GameHUD.getInstance());
        showDialog();
    }

    public boolean axisMoved(Controller controller, int axisIndex, float value) {
        if (MapStage.getInstance().isDialogOnlyInput() || isPaused()) {
            return true;
        }
        controllerInput.set(controller.getAxis(0), -controller.getAxis(1));
        return true;
    }

    public void setTouchKnobInput(float x, float y) {
        touchKnobInput.set(x, y);
    }

    enum PlayerModification {
        Sprint,
        Hide,
        Fly

    }

    HashMap<PlayerModification, Float> currentModifications = new HashMap<>();

    public void modifyPlayer(PlayerModification mod, float value) {
        currentModifications.merge(mod, value, Float::sum);
    }

    public void flyFor(float value) {
        modifyPlayer(PlayerModification.Fly, value);
        player.playEffect(Paths.EFFECT_FLY);
    }

    public void hideFor(float value) {
        modifyPlayer(PlayerModification.Hide, value);
        player.setColor(player.getColor().r, player.getColor().g, player.getColor().b, 0.5f);
        player.playEffect(Paths.EFFECT_HIDE);
    }

    public void sprintFor(float value) {
        modifyPlayer(PlayerModification.Sprint, value);
        player.playEffect(Paths.EFFECT_SPRINT);
    }

    public void startPause(float i) {
        startPause(i, null);
    }

    public void startPause(float i, Runnable runnable) {
        onEndAction = runnable;
        animationTimeout = i;
        player.setMovementDirection(Vector2.Zero);
    }

    public boolean isPaused() {
        return animationTimeout > 0;
    }

    public GameStage() {
        super(new ScalingViewport(Scaling.stretch, Scene.getIntendedWidth(), Scene.getIntendedHeight(), new OrthographicCamera()), Forge.getGraphics().getBatch());
        WorldSave.getCurrentSave().onLoad(() -> {
            if (player == null)
                return;
            foregroundSprites.removeActor(player);
            player = null;
            GameStage.this.getPlayerSprite();
        });
        camera = (OrthographicCamera) getCamera();

        backgroundSprites = new Group();
        foregroundSprites = new SpriteGroup();


        addActor(backgroundSprites);
        addActor(foregroundSprites);

        dialog = Controls.newDialog("");
    }

    public void setWinner(boolean b, boolean a) {
    }

    /** The saved world camera zoom, set by the World Scale setting and the mouse wheel. */
    public static float getWorldZoom() {
        float zoom = Config.instance().getSettingData().worldZoom;
        return zoom <= 0 ? 1f : MathUtils.clamp(zoom, minimumScrollDistance, maximumScrollDistance);
    }

    /** Saves a mouse-wheel zoom, once on leaving rather than on every wheel step. */
    public void saveWorldZoom() {
        if (!zoomChanged)
            return;
        zoomChanged = false;
        Config.instance().saveSettings();
    }

    public void setBounds(float width, float height) {
        getViewport().setWorldSize(width, height);
    }

    // not Viewport.update, which would widen the camera to the whole map set by setBounds
    public void resizeScreen(int width, int height) {
        getViewport().setScreenBounds(0, 0, width, height);
        camera.viewportWidth = Scene.getViewWidth();
        camera.viewportHeight = Scene.getViewHeight();
        camera.update();
    }

    public PlayerSprite getPlayerSprite() {
        if (player == null) {
            player = new PlayerSprite(this);
            foregroundSprites.addActor(player);
        }
        return player;
    }

    public SpriteGroup getSpriteGroup() {
        return foregroundSprites;
    }

    public Group getBackgroundSprites() {
        return backgroundSprites;
    }


    Runnable onEndAction;

    @Override
    public final void act(float delta) {
        super.act(delta);

        if (animationTimeout >= 0) {
            animationTimeout -= delta;
            return;
        }

        Array<PlayerModification> modsToRemove = new Array<>();
        for (Map.Entry<PlayerModification, Float> mod : currentModifications.entrySet()) {
            mod.setValue(mod.getValue() - delta);
            if (mod.getValue() < 0)
                modsToRemove.add(mod.getKey());
        }
        for (PlayerModification mod : modsToRemove) {
            currentModifications.remove(mod);
            onRemoveEffect(mod);
        }

        if (onEndAction != null) {
            onEndAction.run();
            onEndAction = null;
        }

        if (isPaused() || isDialogOnlyInput() || Forge.advFreezePlayerControls) {
            keyboardInput.setZero();
            controllerInput.setZero();
            touchInput.setZero();
            touchKnobInput.setZero();
            player.getMovementDirection().setZero();
            player.stop();
        } else {
            keyboardInput.setZero();
            if (KeyBinding.Left.isPressed())  keyboardInput.x -= 1;
            if (KeyBinding.Right.isPressed()) keyboardInput.x += 1;
            if (KeyBinding.Up.isPressed())    keyboardInput.y += 1;
            if (KeyBinding.Down.isPressed())  keyboardInput.y -= 1;

            // Input priority: touch > controller > keyboard
            inputPriorityDir.setZero();
            if (touchX >= 0 && touchInput.len() > 0.2f) {
                inputPriorityDir.set(touchInput);
            } else if (controllerInput.len() > 0.2f) {
                inputPriorityDir.set(controllerInput);
            } else if (touchKnobInput.len() > 0.2f) {
                inputPriorityDir.set(touchKnobInput);
            } else {
                inputPriorityDir.set(keyboardInput);
            }

            if (inputPriorityDir.len() < 0.01f) {
                player.stop();
            } else {
                player.getMovementDirection().set(inputPriorityDir);
            }

            if (touchX >= 0) {
                Vector2 target = this.screenToStageCoordinates(touchConversionVec.set(touchX, touchY));
                target.x -= player.getWidth() / 2f;
                touchDiffVec.set(target.sub(player.pos()));

                if (touchDiffVec.len() < 2) {
                    touchInput.setZero();
                    player.stop();
                } else {
                    touchInput.set(touchDiffVec);
                }
            }
        }

        float halfWidth = Scene.getViewWidth() * camera.zoom / 2f;
        float halfHeight = Scene.getViewHeight() * camera.zoom / 2f;
        float mapWidth = getViewport().getWorldWidth();
        float mapHeight = getViewport().getWorldHeight();
        // a map smaller than the zoomed-out view is centred rather than pinned to one edge
        camera.position.x = mapWidth < 2 * halfWidth ? mapWidth / 2 : MathUtils.clamp(player.pos().x, halfWidth, mapWidth - halfWidth);
        camera.position.y = mapHeight < 2 * halfHeight ? mapHeight / 2 : MathUtils.clamp(player.pos().y, halfHeight, mapHeight - halfHeight);

        onActing(delta);
    }

    private void onRemoveEffect(PlayerModification mod) {
        switch (mod) {
            case Hide:
                player.setColor(player.getColor().r, player.getColor().g, player.getColor().b, 1f);
                break;
            case Fly:
                player.removeEffect(Paths.EFFECT_FLY);
                break;
            case Sprint:
                player.removeEffect(Paths.EFFECT_SPRINT);
                break;
        }
    }

    abstract protected void onActing(float delta);

    @Override
    public boolean keyDown(int keycode) {
        super.keyDown(keycode);
        if (isPaused())
            return true;
        if (KeyBinding.Left.isPressed(keycode)) {
            keyboardInput.x = -1;
        }
        if (KeyBinding.Right.isPressed(keycode)) {
            keyboardInput.x = +1;
        }
        if (KeyBinding.Up.isPressed(keycode)) {
            keyboardInput.y = +1;
        }
        if (KeyBinding.Down.isPressed(keycode)) {
            keyboardInput.y = -1;
        }
        if (keycode == Input.Keys.F5)//todo config
        {
            if (TileMapScene.instance().currentMap().isInMap()) {
                DialogData noQuicksave = new DialogData();
                DialogData noQuicksaveOK = new DialogData();
                noQuicksave.text = Forge.getLocalizer().getMessageorUseDefault("lblQuicksaveOnlyOnWorldMap", "Game not saved. Quicksave is only available on the world map.");
                noQuicksaveOK.name = Forge.getLocalizer().getMessage("lblOK");
                noQuicksave.options = new DialogData[]{noQuicksaveOK};
                MapDialog noQuicksaveDialog = new MapDialog(noQuicksave, MapStage.getInstance(), -1, null);
                showDialog();
                noQuicksaveDialog.activate();
            } else {
                getPlayerSprite().storePos();
                WorldSave.requestPreview(true); // saved right away, so no stale preview and no cooldown
                WorldSave.getCurrentSave().quickSave();
            }
        }
        if (keycode == Input.Keys.F8)//todo config
        {
            if (!TileMapScene.instance().currentMap().isInMap()) {
                WorldSave.getCurrentSave().quickLoad();
                enter();
            }
        }
        if (keycode == Input.Keys.F11) {
            debugCollision(false);

        }
        if (keycode == Input.Keys.F12) {
            debugCollision(true);

        }
        if (keycode == Input.Keys.F2) {
            // prevent going to Debug Zone by accident if Debug Map isn't enabled..
            if (GameHUD.getInstance().isDebugMap()) {
                TileMapScene S = TileMapScene.instance();
                PointOfInterestData P = PointOfInterestData.getPointOfInterest("DEBUGZONE");
                if (P != null) {
                    PointOfInterest PoI = new PointOfInterest(P, new Vector2(0, 0), MyRandom.getRandom());
                    S.load(PoI);
                    Forge.switchScene(S);
                }
            } else {
                System.out.println("Enable Debug Map for Debug Zone.");
            }
        }
        if (keycode == Input.Keys.F11) {
            debugCollision(false);
            for (Actor actor : foregroundSprites.getChildren()) {
                if (actor instanceof MapActor) {
                    ((MapActor) actor).setBoundDebug(false);
                }
            }
            player.setBoundDebug(false);
            setDebugAll(false);
        }
        return true;
    }

    public void debugCollision(boolean b) {
        for (Actor actor : foregroundSprites.getChildren()) {
            if (actor instanceof MapActor) {
                ((MapActor) actor).setBoundDebug(b);
            }
        }
        setDebugAll(b);
        player.setBoundDebug(b);
    }

    @Override
    public boolean scrolled(float amountX, float amountY) {
        if (isPaused())
            return true;
        camera.zoom += (amountY * 0.03);
        if (camera.zoom < minimumScrollDistance)
            camera.zoom = minimumScrollDistance;
        if (camera.zoom > maximumScrollDistance)
            camera.zoom = maximumScrollDistance;
        Config.instance().getSettingData().worldZoom = camera.zoom;
        zoomChanged = true;
        return super.scrolled(amountX, amountY);
    }

    @Override
    public boolean touchDragged(int screenX, int screenY, int pointer) {
        if (isPaused())
            return true;
        if (!GuiBase.isAndroid()) {
            touchX = screenX;
            touchY = screenY;
        }

        return true;
    }

    @Override
    public boolean touchDown(int screenX, int screenY, int pointer, int button) {
        if (isPaused())
            return true;
        if (!GuiBase.isAndroid()) {
            touchX = screenX;
            touchY = screenY;
        }


        return true;
    }

    public void stop() {
        WorldStage.getInstance().getPlayerSprite().setMovementDirection(Vector2.Zero);
        MapStage.getInstance().getPlayerSprite().setMovementDirection(Vector2.Zero);
        touchInput.setZero();
        touchKnobInput.setZero();
        keyboardInput.setZero();
        controllerInput.setZero();
        touchX = -1;
        touchY = -1;
        player.stop();
    }

    @Override
    public boolean touchUp(int screenX, int screenY, int pointer, int button) {
        stop();
        return true;
    }

    @Override
    public boolean keyUp(int keycode) {
        if (isPaused())
            return true;
        if (KeyBinding.Left.isPressed(keycode) || KeyBinding.Right.isPressed(keycode)) {
            player.getMovementDirection().x = 0;
            if (!player.isMoving())
                stop();
        }
        if (KeyBinding.Down.isPressed(keycode) || KeyBinding.Up.isPressed(keycode)) {
            player.getMovementDirection().y = 0;
            if (!player.isMoving())
                stop();
        }
        return false;
    }

    @Override
    public boolean touchCancelled(int screenX, int screenY, int pointer, int button) {
        stop();
        return super.touchCancelled(screenX, screenY, pointer, button);
    }

    public void openMenu() {
        if (Forge.advFreezePlayerControls)
            return;
        WorldSave.requestPreview();
        Forge.switchScene(StartScene.instance());
    }

    public void enter() {
        stop();
        camera.zoom = getWorldZoom();
        if (!extraAnnouncement.isEmpty()) {
            showImageDialog(extraAnnouncement, null, this::clearExtraAnnouncement);
        }
    }

    public void leave() {
        stop();
    }

    public boolean isColliding(Rectangle boundingRect) {
        return false;
    }

    public void prepareCollision(Vector2 pos, Vector2 direction, Rectangle boundingRect) {
    }

    public Vector2 adjustMovement(Vector2 direction, Rectangle boundingRect) {
        // populate our local cars in-place via .set() instead of .cpy()
        collisionAdjX.set(direction);
        collisionAdjY.set(direction);
        boolean foundX = false;
        boolean foundY = false;

        while (true) {
            collisionBounds.set(boundingRect.x + collisionAdjX.x, boundingRect.y + collisionAdjX.y, boundingRect.width, boundingRect.height);
            if (!isColliding(collisionBounds)) {
                foundX = true;
                break;
            }
            if (collisionAdjX.x == 0)
                break;

            if (collisionAdjX.x >= 0)
                collisionAdjX.x = Math.max(0, collisionAdjX.x - 0.2f);
            else
                collisionAdjX.x = Math.min(0, collisionAdjX.x + 0.2f);
        }

        while (true) {
            collisionBounds.set(boundingRect.x + collisionAdjY.x, boundingRect.y + collisionAdjY.y, boundingRect.width, boundingRect.height);
            if (!isColliding(collisionBounds)) {
                foundY = true;
                break;
            }
            if (collisionAdjY.y == 0)
                break;

            if (collisionAdjY.y >= 0)
                collisionAdjY.y = Math.max(0, collisionAdjY.y - 0.2f);
            else
                collisionAdjY.y = Math.min(0, collisionAdjY.y + 0.2f);
        }

        if (foundY && foundX) {
            return collisionAdjX.len() > collisionAdjY.len() ? collisionAdjX : collisionAdjY;
        } else if (foundY) {
            return collisionAdjY;
        } else if (foundX) {
            return collisionAdjX;
        }

        collisionAdjX.setZero();
        return collisionAdjX;
    }

    protected void teleported(Vector2 position) {

    }

    public void setPosition(Vector2 position) {
        getPlayerSprite().setPosition(position);
        teleported(position);
    }

    public void resetPlayerLocation() {
        PointOfInterest poi = Current.world().findPointsOfInterest("Spawn");
        if (poi != null) {
            Forge.advFreezePlayerControls = true;
            PlayerSprite playerSprite = getPlayerSprite();
            playerSprite.setAnimation(CharacterSprite.AnimationTypes.Death);
            playerSprite.playEffect(Paths.EFFECT_BLOOD, 0.5f);
            float deathDuration = playerSprite.getActionAnimationDuration(CharacterSprite.AnimationTypes.Death, 1f);
            Timer.schedule(new Timer.Task() {
                @Override
                public void run() {
                showImageDialog(Current.generateDefeatMessage(true), getDefeatBadge(),
                    () -> FThreads.invokeInEdtNowOrLater(() -> Forge.setTransitionScreen(new CoverScreen(() -> {
                        Forge.advFreezePlayerControls = false;
                        WorldStage.getInstance().setPosition(new Vector2(poi.getPosition().x - 16f, poi.getPosition().y + 16f));
                        WorldStage.getInstance().loadPOI(poi);
                        WorldSave.getCurrentSave().autoSave();
                        Forge.clearTransitionScreen();
                    }, ScreenUtil.getInstance().takeScreenshot()))));
                }
            }, deathDuration);
        }//Spawn shouldn't be null
    }

    public void defeatedFromBoss() {
        if (!Current.player().hasEquippedItem())
            return;
        Forge.advFreezePlayerControls = true;
        PlayerSprite playerSprite = getPlayerSprite();
        playerSprite.setAnimation(CharacterSprite.AnimationTypes.Hit);
        playerSprite.playEffect(Paths.EFFECT_BLOOD, 0.5f);
        float hitDuration = playerSprite.getActionAnimationDuration(CharacterSprite.AnimationTypes.Hit, 1f);
        Timer.schedule(new Timer.Task() {
            @Override
            public void run() {
                showImageDialog(Current.generateDefeatMessage(false), getDefeatBadge(), () -> Forge.advFreezePlayerControls = false);
            }
        }, hitDuration);
    }

    private FBufferedImage getDefeatBadge() {
        FileHandle defeat = Config.instance().getFile("ui/defeat.png");
        if (defeat.exists()) {
            TextureRegion tr = new TextureRegion(Forge.getAssets().getTexture(defeat, true, false));
            tr.flip(true, false);
            return new FBufferedImage(176, 200) {
                @Override
                protected void draw(Graphics g, float w, float h) {
                    g.drawImage(tr, 0, 0, 176, 200);
                }
            };
        }
        return null;
    }

    public void setExtraAnnouncement(String message) {
        extraAnnouncement = message;
    }

    public void clearExtraAnnouncement() {
        extraAnnouncement = "";
    }
}
