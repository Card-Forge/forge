package forge.adventure.scene;

import com.badlogic.gdx.controllers.Controller;
import com.badlogic.gdx.controllers.ControllerListener;
import com.badlogic.gdx.controllers.Controllers;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.utils.Disposable;
import forge.Forge;
import forge.adventure.util.Config;
import forge.adventure.util.ShaderDrawable;
import forge.sound.SoundSystem;
import forge.util.ShaderUtil;

/**
 * Base class for all rendered scenes
 */
public abstract class Scene implements Disposable {

    static class SceneControllerListener implements ControllerListener {
        // On iOS, IosControllerManager fires connected() during Controllers
        // initialization for already-present controllers — before any scene
        // exists, so Forge.getCurrentScene() can still be null here.

        @Override
        public void connected(Controller controller) {
            Scene scene = Forge.getCurrentScene();
            if (scene != null) {
                scene.connected(controller);
            }
        }

        @Override
        public void disconnected(Controller controller) {
            Scene scene = Forge.getCurrentScene();
            if (scene != null) {
                scene.disconnected(controller);
            }
        }

        @Override
        public boolean buttonDown(Controller controller, int i) {
            if (!SoundSystem.instance.hasWindowFocus()) {
                return false;
            }
            Scene scene = Forge.getCurrentScene();
            return scene != null && scene.buttonDown(controller, i);
        }

        @Override
        public boolean buttonUp(Controller controller, int i) {
            if (!SoundSystem.instance.hasWindowFocus()) {
                return false;
            }
            Scene scene = Forge.getCurrentScene();
            return scene != null && scene.buttonUp(controller, i);
        }

        @Override
        public boolean axisMoved(Controller controller, int i, float v) {
            if (!SoundSystem.instance.hasWindowFocus()) {
                return false;
            }
            Scene scene = Forge.getCurrentScene();
            return scene != null && scene.axisMoved(controller, i, v);
        }
    }

    static private SceneControllerListener listener = null;

    public Scene() {
        if (listener == null) {
            listener = new SceneControllerListener();
            Controllers.addListener(listener);
        }
    }

    public static int getIntendedWidth() {
        return Forge.isLandscapeMode() ? Config.instance().getConfigData().screenWidth : Config.instance().getConfigData().screenHeight;
    }

    public static int getIntendedHeight() {
        return Forge.isLandscapeMode() ? Config.instance().getConfigData().screenHeight : Config.instance().getConfigData().screenWidth;
    }

    // past this mismatch in shape the picture is visibly stretched; 4:3 and 20:9 screens stay under it
    private static final float MAX_STRETCH = 1.35f;

    private static boolean isStretchTooStrong() {
        float stretch = ((float) Forge.getScreenWidth() / getIntendedWidth()) / ((float) Forge.getScreenHeight() / getIntendedHeight());
        return Math.max(stretch, 1 / stretch) > MAX_STRETCH;
    }

    // the intended size, or a larger one in the screen's own shape on near-square and other unusual screens
    public static float getViewWidth() {
        return isStretchTooStrong() ? Forge.getScreenWidth() / getDefaultUIScale() : getIntendedWidth();
    }

    public static float getViewHeight() {
        return isStretchTooStrong() ? Forge.getScreenHeight() / getDefaultUIScale() : getIntendedHeight();
    }

    /** Width of the canvas UI scenes and the HUD are laid out on. The world uses the view size. */
    public static float getUIWidth() {
        int magnification = getUIMagnification();
        return magnification == 0 ? getViewWidth() : (float) Forge.getScreenWidth() / magnification;
    }

    public static float getUIHeight() {
        int magnification = getUIMagnification();
        return magnification == 0 ? getViewHeight() : (float) Forge.getScreenHeight() / magnification;
    }

    /** Screen pixels per canvas unit at the default UI size, where the intended size fills the screen. */
    public static float getDefaultUIScale() {
        return Math.min((float) Forge.getScreenWidth() / getIntendedWidth(), (float) Forge.getScreenHeight() / getIntendedHeight());
    }

    /**
     * The whole number of screen pixels per canvas unit that comes closest to the chosen UI scaling, so the pixel
     * font stays sharp, and never so many that a layout no longer fits. 0 means the canvas is the intended size.
     */
    private static int getUIMagnification() {
        int scaling = Config.instance().getSettingData().uiScaling;
        if (scaling <= 0 || scaling >= 100)
            return 0;
        float scale = getDefaultUIScale();
        int fits = (int) scale;
        if (fits < 1)
            return 0;
        return Math.max(1, Math.min(fits, Math.round(scale * scaling / 100f)));
    }

    public abstract void act(float delta);

    public abstract void render();

    public boolean leave() {
        return true;
    }

    public void enter() {

    }


    public void connected(Controller controller) {

    }

    public void disconnected(Controller controller) {

    }

    public boolean buttonDown(Controller controller, int buttonIndex) {
        return false;
    }

    public boolean buttonUp(Controller controller, int buttonIndex) {
        return false;
    }

    public boolean axisMoved(Controller controller, int axisIndex, float value) {
        return true;
    }

    public void updateInput() {

    }
    public void resize(int width, int height) {

    }

    private ShaderDrawable lastPreviewDrawable, lastScreenshotDrawable;
    private float uniformWidth = 0;
    private float uniformHeight = 0;
    private float uniformPixelSize = 0;
    // move here so Scene can access it
    public ShaderDrawable getLastPreviewDrawable(TextureRegion region) {
        float width = getIntendedWidth();
        float height = getIntendedHeight();
        float mul = 1.2f;
        float pixelSize = width > height ? (width / height) * mul : (height / width) * mul;

        // sync to local vars
        this.uniformWidth = width;
        this.uniformHeight = height;
        this.uniformPixelSize = pixelSize;

        if (lastPreviewDrawable == null) {
            lastPreviewDrawable = new ShaderDrawable(ShaderUtil.getInstance().getShaderPix());
            lastPreviewDrawable.setUniformSetter(shader -> {
                shader.setUniformf("u_resolution", this.uniformWidth, this.uniformHeight);
                shader.setUniformf("u_pixelSize", this.uniformPixelSize);
                shader.setUniformf("u_bias", 0.8f);
            });
        }

        lastPreviewDrawable.setRegion(region);
        return lastPreviewDrawable;
    }
}
