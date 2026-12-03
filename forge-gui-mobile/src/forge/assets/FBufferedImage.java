package forge.assets;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap.Format;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.SpriteBatch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.graphics.glutils.FrameBuffer;
import com.badlogic.gdx.math.Matrix4;

import com.badlogic.gdx.math.Rectangle;
import forge.Forge;
import forge.Graphics;
import forge.gui.FThreads;

//Special graphics object for rendering to a texture
public abstract class FBufferedImage extends FImageComplex {
    private final float width, height, opacity;
    private FrameBuffer frameBuffer;

    public FBufferedImage(float width0, float height0) {
        this(width0, height0, 1);
    }

    public FBufferedImage(float width0, float height0, float opacity0) {
        width = Math.max(width0, 2f);
        height = Math.max(height0, 2f);
        opacity = opacity0;
    }

    @Override
    public float getWidth() {
        return width;
    }

    @Override
    public float getHeight() {
        return height;
    }

    @Override
    public int getRegionX() {
        return 0;
    }

    @Override
    public int getRegionY() {
        return 0;
    }

    @Override
    public TextureRegion getTextureRegion() {
        return checkFrameBuffer() == null ? null : new TextureRegion(checkFrameBuffer().getColorBufferTexture());
    }

    @Override
    public Texture getTexture() {
        return checkFrameBuffer() == null ? null : checkFrameBuffer().getColorBufferTexture();
    }

    public void clear() {
        final FrameBuffer fb = frameBuffer;
        if (fb != null) {
            frameBuffer = null;
            //must be disposed on EDT thread
            FThreads.invokeInEdtNowOrLater(fb::dispose);
        }
    }

    public FrameBuffer checkFrameBuffer() {
        try {
            if (frameBuffer == null) {
                Graphics g = Forge.getGraphics();
                SpriteBatch batch = g.getBatch();
                boolean wasScissorEnabled = Gdx.gl.glIsEnabled(GL20.GL_SCISSOR_TEST);
                boolean wasDrawing = batch.isDrawing(); //don't assume - check, so we never call end() on an already-paused batch
                final float savedColor = batch.getPackedColor(); //the batch is shared with the stage, so its tint can be left over from any actor
                Matrix4 savedProjection = wasDrawing ? new Matrix4(batch.getProjectionMatrix()) : null;
                float savedRegionHeight = wasDrawing ? g.getRegionHeight() : 0f;
                Rectangle savedBounds = wasDrawing ? g.getBounds() : null;
                Rectangle savedVisibleBounds = wasDrawing ? g.getVisibleBounds() : null;
                if (wasScissorEnabled) Gdx.gl.glDisable(GL20.GL_SCISSOR_TEST);
                frameBuffer = new FrameBuffer(Format.RGBA8888, (int) width, (int) height, false);

                try {
                    if (wasDrawing) batch.end();
                    frameBuffer.begin();
                    Gdx.gl.glClearColor(0, 0, 0, 0);
                    Gdx.gl.glClear(GL20.GL_COLOR_BUFFER_BIT);
                    Matrix4 fboMatrix = new Matrix4().setToOrtho2D(0, 0, width, height);
                    g.setBounds(width, height);
                    g.setProjectionMatrix(fboMatrix);
                    batch.begin();
                    final boolean separateAlpha = separateAlphaBlend();
                    final int srcColor = batch.getBlendSrcFunc(), dstColor = batch.getBlendDstFunc();
                    final int srcAlpha = batch.getBlendSrcFuncAlpha(), dstAlpha = batch.getBlendDstFuncAlpha();
                    //always render with a plain white tint and normal blending, whatever state the caller left behind,
                    //otherwise the cached image can be drawn dark or washed out for as long as it is kept
                    batch.setPackedColor(Color.WHITE_FLOAT_BITS);
                    if (separateAlpha)
                        batch.setBlendFunctionSeparate(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA, GL20.GL_ONE, GL20.GL_ONE_MINUS_SRC_ALPHA);
                    else
                        batch.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
                    try {
                        draw(g, width, height);
                    } finally {
                        batch.setBlendFunctionSeparate(srcColor, dstColor, srcAlpha, dstAlpha);
                    }
                    batch.end();
                } finally {
                    try {
                        //draw() may have thrown before the batch was ended above; never begin() a batch that is still drawing
                        if (batch.isDrawing()) batch.end();
                        frameBuffer.end();
                        if (wasDrawing) {
                            g.setProjectionMatrix(savedProjection);
                            g.setBounds(savedBounds);
                            g.setVisibleBounds(savedVisibleBounds);
                            g.setRegionHeight(savedRegionHeight);
                            batch.begin();
                        }
                    } finally {
                        //whatever happened above, give the shared state back as it was found
                        if (wasScissorEnabled) Gdx.gl.glEnable(GL20.GL_SCISSOR_TEST);
                        batch.setPackedColor(savedColor);
                    }
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return frameBuffer;
    }

    public void dispose() {
        //forget the buffer too, so a disposed image is drawn again on the next use instead of showing a dead texture
        final FrameBuffer fb = frameBuffer;
        if (fb != null) {
            frameBuffer = null;
            fb.dispose();
        }
    }

    /**
     * Subclasses that draw translucent content return true, so the alpha channel of the buffer is blended correctly
     * (ONE as source) and the result is not partly see-through. Off by default, so other buffers are unchanged.
     */
    protected boolean separateAlphaBlend() {
        return false;
    }

    protected abstract void draw(Graphics g, float w, float h);

    @Override
    public void draw(Graphics g, float x, float y, float w, float h) {
        if (opacity < 1) {
            g.setAlphaComposite(opacity);
        }
        g.drawFlippedImage(getTexture(), x, y, w, h); //need to draw image flipped because of how FrameBuffer works
        if (opacity < 1) {
            g.resetAlphaComposite();
        }
    }
}
