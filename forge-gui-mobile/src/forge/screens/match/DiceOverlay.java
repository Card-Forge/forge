package forge.screens.match;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.assets.AssetManager;
import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.GL20;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Interpolation;
import com.badlogic.gdx.math.Matrix4;
import com.badlogic.gdx.math.MathUtils;
import com.badlogic.gdx.utils.Disposable;
import com.google.common.eventbus.Subscribe;

import forge.Forge;
import forge.assets.FSkinFont;
import forge.game.Game;
import forge.game.PlanarDice;
import forge.game.event.GameEventRollDice;
import forge.game.event.GameEventRollDie;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.sound.SoundEffectType;
import forge.sound.SoundSystem;
import forge.toolbox.FOverlay;

/**
 * Plays queued 3D dice animations on the mobile match screen.
 *
 * Wiring:
 *   1. When the mobile UI first gets hold of the Game for a match:
 *          DiceOverlay.getInstance().attach(game);          // safe to call repeatedly
 *   2. In Forge.render(), classic path:
 *          DiceOverlay dice = DiceOverlay.getInstance();
 *          dice.update(delta);                      // BEFORE Classic.getInstance().render(screen)
 *          Classic.getInstance().render(screen);
 *          DiceOverlay.getInstance().render();          // AFTER it, so the dice are on top
 *   3. Planar rolls use FOverlay.tap() to skip tumbling; skipAll() cancels animations when leaving the match.
 *
 * onRollDie() runs on the GAME thread (the event bus is synchronous) and holds it on a latch until
 * the die has landed, so dialogs/messages that follow the roll show up after the animation.
 *
 * Multiple dice from one roll arrive as a single GameEventRollDice and tumble together (max MAX_DICE shown).
 * Supported: d4..d20 and the planar die (d4 uses a tetrahedron, d5-d6 a cube, d7-d8 share the octahedron, d9-d10 the trapezohedron,
 * d11-d12 the dodecahedron, d13-d20 the icosahedron). Anything else only plays the sound.
 */
public class DiceOverlay implements Disposable {
    private static final String PLANAR_WALK = ForgeConstants.RES_DIR + "skins/default/planar_walk.png";
    private static final String PLANAR_CHAOS = ForgeConstants.RES_DIR + "skins/default/planar_chaos.png";
    private static final int MAX_QUEUE = 4;      // extra rolls beyond this are skipped
    private static final float ROLL_TIME = 1.2f; // seconds of tumbling (plus Dice3D hold time)
    private static final float OUTCOME_TIME = 1.2f;
    /** Safety net so a stalled render thread (app in background, etc.) can never freeze the game. */
    private static final long MAX_WAIT_MS = 4500;

    private static final int MAX_DICE = 6;      // dice shown at once; the rest are skipped

    private static final class Pending {
        final int sides;
        final int[] results;   // empty for the planar die
        final PlanarDice planar;
        final CountDownLatch latch = new CountDownLatch(1);
        boolean started, cancelled; // guarded by this Pending's monitor
        Pending(int sides, int[] results, PlanarDice planar) {
            this.sides = sides;
            this.results = results;
            this.planar = planar;
        }
    }

    private record OutcomeParticle(float x, float y, float vx, float vy, float size, float life,
            float delay, boolean streak) {}

    private record OutcomeStyle(Color effect, Color face, Color outline) {}

    // Render thread only:
    private final Queue<Pending> queue = new ArrayDeque<>();
    private Pending current;
    private FOverlay inputOverlay;
    private final List<Dice3D> dice = new ArrayList<>();
    private Dice3D.Skin skin;   // shared by all dice of the current roll
    private int cols, rows;
    private float dieSize;      // on-screen size of one die in pixels
    private final Matrix4 savedProjection = new Matrix4();
    private final Matrix4 projection = new Matrix4();
    private final Matrix4 savedTransform = new Matrix4();
    private final Matrix4 labelTransform = new Matrix4();
    private final List<OutcomeParticle> particles = new ArrayList<>();
    private OutcomeStyle outcomeStyle;
    private Texture softTexture;
    private TextureRegion softRegion;
    private FSkinFont outcomeFont;
    private String outcomeLabel;
    private float outcomeTime = -1f;

    private volatile Pending lastPlanarRoll;
    private volatile Thread renderThread;
    private WeakReference<Game> attached = new WeakReference<>(null);

    public static DiceOverlay instance;

    public static synchronized DiceOverlay getInstance() {
        if (instance == null) {
            instance = new DiceOverlay();
        }
        return instance;
    }

    /** Subscribes to the game's events once; repeated calls for the same game are ignored. */
    public synchronized void attach(Game game) {
        if (game != null && attached.get() == game) {
            return;
        }
        lastPlanarRoll = null;
        if (game == null) {
            return;
        }
        attached = new WeakReference<>(game);
        game.subscribeToEvents(this);
    }

    // game thread

    /** Planar die only; numeric dice come in through GameEventRollDice. */
    @Subscribe
    public void onRollDie(GameEventRollDie ev) {
        if (ev.planar() != null) {
            lastPlanarRoll = null;
            await(accept(6, new int[0], ev.planar()));
        }
    }

    public boolean consumePlanarDiceAnimationStarted() {
        final Pending p = lastPlanarRoll;
        lastPlanarRoll = null;
        if (p == null) {
            return false;
        }
        synchronized (p) {
            if (!p.started) {
                p.cancelled = true;
            }
            return p.started;
        }
    }

    @Subscribe
    public void onRollDice(GameEventRollDice ev) {
        int[] r = new int[ev.results().size()];
        for (int i = 0; i < r.length; i++) {
            r[i] = ev.results().get(i);
        }
        await(accept(ev.sides(), r, null));
    }

    private void await(CountDownLatch done) {
        if (done != null) {
            try {
                done.await(MAX_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private CountDownLatch accept(int sides, int[] results, PlanarDice planar) {
        if (!FModel.getPreferences().getPrefBoolean(FPref.UI_COIN_DICE_ANIMATION)) {
            return null; // setting off = old behaviour
        }
        if (Thread.currentThread() == renderThread) {
            return null; // never block the render thread
        }
        if (planar == null) {
            if (results.length == 0 || !DiceShape.supportsNumbered(sides)) {
                return null; // unsupported size
            }
            for (int r : results) {
                if (r < 1 || r > sides) {
                    return null;
                }
            }
        }
        final Pending p = new Pending(sides, results, planar);
        if (planar != null) {
            lastPlanarRoll = p;
        }
        Gdx.app.postRunnable(new Runnable() {
            @Override public void run() { enqueue(p); }
        });
        return p.latch;
    }

    // render thread

    private void enqueue(Pending p) {
        if (queue.size() < MAX_QUEUE) {
            queue.add(p);
        } else {
            p.latch.countDown();
        }
    }

    /** Loads (once, cached by the AssetManager) a PNG from the dice skin folder. */
    private Pixmap pixmap(String path) {
        AssetManager am = Forge.getAssets().manager();
        if (!am.isLoaded(path, Pixmap.class)) {
            am.load(path, Pixmap.class);
            am.finishLoadingAsset(path);
        }
        return am.get(path, Pixmap.class);
    }

    /** Grid layout + on-screen die size for n dice (render thread). */
    private void layout(int n) {
        float w = Gdx.graphics.getBackBufferWidth();
        float h = Gdx.graphics.getBackBufferHeight();
        cols = n <= 3 ? n : (n + 1) / 2;
        rows = (n + cols - 1) / cols;
        dieSize = Math.min(Math.min(w, h) * 0.5f, Math.min(w * 0.95f / cols, h * 0.45f / rows));
    }

    private void startNext() {
        Pending p = queue.poll();
        if (p == null) {
            return;
        }
        synchronized (p) {
            if (p.cancelled) {
                p.latch.countDown();
                return;
            }
        }
        current = p;
        try {
            int n = p.planar != null ? 1 : Math.min(p.results.length, MAX_DICE);
            layout(n);
            // render a bit above the on-screen size (smoother edges), but never more than needed
            int fb = MathUtils.clamp(Math.round(dieSize * 1.3f), 256, 1024);
            int cell = fb >= 400 ? 256 : 128;

            if (p.planar != null) {
                skin = Dice3D.Skin.planar(pixmap(PLANAR_WALK), pixmap(PLANAR_CHAOS), cell);
                Dice3D d = new Dice3D(skin, fb);
                int face;
                switch (p.planar) {
                    case Planeswalk: face = 0; break;
                    case Chaos:      face = 1; break;
                    default:         face = 2 + MathUtils.random(3); break; // one of the 4 blank faces
                }
                d.roll(face, ROLL_TIME);
                dice.add(d);
                prepareOutcome(p.planar);
                inputOverlay = new FOverlay(null) {
                    @Override
                    protected void doLayout(final float width, final float height) {
                        // Dice are rendered separately in back-buffer coordinates.
                    }

                    @Override
                    public boolean tap(final float x, final float y, final int count) {
                        if (current == p) {
                            if (!d.isSettled()) {
                                d.settle();
                            } else {
                                d.skip();
                            }
                        }
                        return true;
                    }
                };
                synchronized (p) {
                    if (p.cancelled) {
                        finishCurrent();
                        return;
                    }
                    inputOverlay.show();
                    SoundSystem.instance.play(SoundEffectType.RollDie, SoundEffectType.RollDie.isSynced());
                    p.started = true;
                }
                return;
            }
            skin = Dice3D.Skin.numbered(p.sides, cell);
            for (int i = 0; i < n; i++) {
                float time = ROLL_TIME + (n > 1 ? MathUtils.random(0f, 0.3f) : 0f);
                Dice3D d = new Dice3D(skin, fb);
                d.rollValue(p.results[i], time);
                dice.add(d);
            }
        } catch (Exception e) {
            Gdx.app.error("DiceOverlay", "failed to start dice animation", e);
            finishCurrent();
            releaseQueue();
        }
    }

    private void finishCurrent() {
        if (inputOverlay != null) {
            inputOverlay.hide();
            inputOverlay = null;
        }
        for (Dice3D d : dice) {
            d.dispose();
        }
        dice.clear();
        particles.clear();
        outcomeLabel = null;
        outcomeTime = -1f;
        if (skin != null) {
            skin.dispose();
            skin = null;
        }
        if (current != null) {
            current.latch.countDown();
            current = null;
        }
    }

    private void releaseQueue() {
        Pending p;
        while ((p = queue.poll()) != null) {
            p.latch.countDown();
        }
    }

    /** Call every frame, outside of an open SpriteBatch. */
    public void update(float dt) {
        renderThread = Thread.currentThread();
        if (dice.isEmpty()) {
            startNext();
            if (dice.isEmpty()) {
                return;
            }
        }
        if (outcomeTime >= 0f) {
            outcomeTime += dt;
        }
        // the dice are rendered into FrameBuffers, which must not happen while Forge's batch is open
        final Batch fb = Forge.getGraphics().getBatch();
        final boolean wasDrawing = fb.isDrawing();
        if (wasDrawing) {
            fb.end();
        }
        boolean allDone = true;
        for (Dice3D d : dice) {
            d.update(dt);
            allDone &= d.isDone();
        }
        if (wasDrawing) {
            fb.begin();
        }
        if (allDone) {
            finishCurrent();
        }
    }

    /**
     * Draws the finished dice pictures in a centred grid through Forge's shared batch.
     * Call after Classic.render(screen). Works whether or not the batch is currently open.
     */
    public void render() {
        if (dice.isEmpty()) {
            return;
        }
        final Batch b = Forge.getGraphics().getBatch();
        final boolean wasDrawing = b.isDrawing();
        float w = Gdx.graphics.getBackBufferWidth();
        float h = Gdx.graphics.getBackBufferHeight();
        int n = dice.size();
        layout(n); // recomputed so a screen rotation mid-roll still looks right
        float size = dieSize;
        float top = (h + size * rows) / 2f - size; // bottom edge of the first row

        // borrow the batch: own pixel projection and colour, restored afterwards
        savedProjection.set(b.getProjectionMatrix());
        savedTransform.set(b.getTransformMatrix());
        final float oldColor = b.getPackedColor();
        final int srcColor = b.getBlendSrcFunc(), dstColor = b.getBlendDstFunc();
        final int srcAlpha = b.getBlendSrcFuncAlpha(), dstAlpha = b.getBlendDstFuncAlpha();
        final boolean wasBlending = b.isBlendingEnabled();
        projection.setToOrtho2D(0, 0, w, h);
        b.setProjectionMatrix(projection);
        b.setTransformMatrix(labelTransform.idt());
        if (!wasDrawing) {
            b.begin();
        }
        try {
            for (int i = 0; i < n; i++) {
                Dice3D d = dice.get(i);
                int row = i / cols;
                int inRow = Math.min(cols, n - row * cols);
                float x = (w - size * inRow) / 2f + (i % cols) * size; // short rows are centred
                float y = top - row * size;
                b.setColor(1f, 1f, 1f, d.getAlpha());
                b.draw(d.getRegion(), x, y, size, size);
            }
            if (current.planar != null) {
                drawPlanarOutcome(b, w, top, size);
            }
        } finally {
            if (!wasDrawing) {
                b.end();
            }
            b.setPackedColor(oldColor);
            b.setTransformMatrix(savedTransform);
            b.setProjectionMatrix(savedProjection);
            b.setBlendFunctionSeparate(srcColor, dstColor, srcAlpha, dstAlpha);
            if (!wasBlending) {
                b.disableBlending();
            }
        }
    }

    private void drawPlanarOutcome(Batch b, float width, float dieBottom, float size) {
        Dice3D d = dice.get(0);
        if (outcomeTime < 0f && d.isSettled() && !d.isDone()) {
            // This frame shows the settled face. Reveal the label starting with the next frame.
            d.holdResult(OUTCOME_TIME);
            outcomeTime = 0f;
            SoundEffectType sound = switch (current.planar) {
                case Chaos -> SoundEffectType.Daytime;
                case Planeswalk -> SoundEffectType.TakeShard;
                case Blank -> SoundEffectType.Sorcery;
            };
            SoundSystem.instance.play(sound, sound.isSynced());
        }
        if (outcomeTime > 0f) {
            drawOutcome(b, width, dieBottom, size, d.getAlpha());
        }
    }

    private void prepareOutcome(PlanarDice result) {
        outcomeLabel = Forge.getLocalizer().getMessageorUseDefault("lbl" + result.name(), result.name())
            .toUpperCase(Locale.ROOT);
        outcomeFont = FSkinFont.card(48).bold();
        if (softTexture == null) {
            createSoftTexture();
        }
        switch (result) {
            case Chaos:
                outcomeStyle = new OutcomeStyle(new Color(1f, 0.22f, 0.06f, 1f),
                    new Color(1f, 0.88f, 0.55f, 1f), new Color(0.35f, 0.025f, 0.01f, 1f));
                for (int i = 0; i < 44; i++) {
                    float angle = MathUtils.random(0f, MathUtils.PI2);
                    float speed = MathUtils.random(0.3f, 0.75f);
                    particles.add(new OutcomeParticle(MathUtils.random(-0.2f, 0.2f), 0f,
                        MathUtils.cos(angle) * speed, MathUtils.sin(angle) * speed,
                        MathUtils.random(0.03f, 0.065f), MathUtils.random(0.55f, 1.1f),
                        MathUtils.random(0f, 0.08f), true));
                }
                break;
            case Planeswalk:
                outcomeStyle = new OutcomeStyle(new Color(0.15f, 0.65f, 1f, 1f),
                    new Color(0.9f, 0.98f, 1f, 1f), new Color(0.015f, 0.12f, 0.35f, 1f));
                for (int i = 0; i < 32; i++) {
                    float side = i % 2 == 0 ? -1f : 1f;
                    boolean ray = i < 12;
                    particles.add(new OutcomeParticle(side * MathUtils.random(0.2f, 0.35f),
                        MathUtils.random(-0.12f, 0.12f), side * MathUtils.random(0.2f, 0.45f),
                        MathUtils.random(-0.04f, 0.04f), ray ? MathUtils.random(0.35f, 0.65f) : 0.035f,
                        MathUtils.random(0.75f, 1.1f), MathUtils.random(0f, 0.15f), ray));
                }
                break;
            default:
                outcomeStyle = new OutcomeStyle(new Color(0.6f, 0.65f, 0.72f, 1f),
                    new Color(0.95f, 0.96f, 0.98f, 1f), new Color(0.07f, 0.08f, 0.1f, 1f));
                for (int i = 0; i < 20; i++) {
                    particles.add(new OutcomeParticle(MathUtils.random(-0.32f, 0.32f), MathUtils.random(-0.08f, 0.08f),
                        MathUtils.random(-0.12f, 0.12f), MathUtils.random(0.04f, 0.14f),
                        MathUtils.random(0.2f, 0.35f), 0.9f, i * 0.015f, false));
                }
                break;
        }
    }

    private void createSoftTexture() {
        int textureSize = 64;
        float center = (textureSize - 1) / 2f;
        Pixmap glow = new Pixmap(textureSize, textureSize, Pixmap.Format.RGBA8888);
        glow.setBlending(Pixmap.Blending.None);
        try {
            for (int y = 0; y < textureSize; y++) {
                for (int x = 0; x < textureSize; x++) {
                    float radius = MathUtils.clamp(1f - (float)Math.hypot(x - center, y - center) / center, 0f, 1f);
                    glow.setColor(1f, 1f, 1f, Interpolation.smooth.apply(radius));
                    glow.drawPixel(x, y);
                }
            }
            softTexture = new Texture(glow);
            softTexture.setFilter(Texture.TextureFilter.Linear, Texture.TextureFilter.Linear);
            softRegion = new TextureRegion(softTexture);
        } finally {
            glow.dispose();
        }
    }

    private void drawOutcome(Batch b, float width, float dieBottom, float size, float alpha) {
        float intro = Interpolation.smooth.apply(Math.min(1f, outcomeTime / 0.18f));
        float scale = Math.min(size * 0.14f / outcomeFont.getCapHeight(),
            width * 0.82f / outcomeFont.getBounds(outcomeLabel).width);
        float cx = width / 2f;
        float cy = Math.max(size * 0.18f, dieBottom - size * 0.09f);
        float opacity = intro * alpha;
        b.enableBlending();
        b.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        drawGlow(b, Color.BLACK, opacity * 0.85f, cx, cy, size * 1.15f, size * 0.38f, 0f);
        b.setBlendFunction(GL20.GL_SRC_ALPHA,
            current.planar == PlanarDice.Blank ? GL20.GL_ONE_MINUS_SRC_ALPHA : GL20.GL_ONE);
        float pulse = Math.max(0f, 1f - outcomeTime / 0.35f);
        float expansion = Interpolation.pow3Out.apply(Math.min(1f, outcomeTime / 0.5f));
        drawGlow(b, outcomeStyle.effect(), opacity * (0.25f + pulse), cx, cy,
            size * (0.5f + expansion * 0.9f), size * (0.15f + expansion * 0.3f), 0f);
        drawOutcomeParticles(b, cx, cy, size, opacity);
        b.setBlendFunction(GL20.GL_SRC_ALPHA, GL20.GL_ONE_MINUS_SRC_ALPHA);
        drawOutcomeLabel(b, cx, cy, scale, intro, opacity);
    }

    private void drawOutcomeLabel(Batch b, float cx, float cy, float scale, float intro, float opacity) {
        float labelScale = scale * (0.85f + 0.15f * intro);
        labelTransform.idt().translate(cx, cy, 0f).scale(labelScale, labelScale, 1f);
        b.setTransformMatrix(labelTransform);
        float textWidth = outcomeFont.getBounds(outcomeLabel).width;
        float x = -textWidth / 2f;
        float y = outcomeFont.getCapHeight() / 2f;
        float outline = 2.2f / labelScale;
        outcomeStyle.outline().a = opacity;
        // Follow Graphics.drawOutlinedText's offset passes, with a stroke sized in screen pixels.
        for (int i = 0; i < 8; i++) {
            float angle = i * MathUtils.PI / 4f;
            outcomeFont.draw(b, outcomeLabel, outcomeStyle.outline(), x + MathUtils.cos(angle) * outline,
                y + MathUtils.sin(angle) * outline, textWidth, false, 0);
        }
        outcomeStyle.face().a = opacity;
        outcomeFont.draw(b, outcomeLabel, outcomeStyle.face(), x, y, textWidth, false, 0);
    }

    private void drawGlow(Batch b, Color color, float alpha, float x, float y, float w, float h, float angle) {
        b.setColor(color.r, color.g, color.b, alpha);
        b.draw(softRegion, x - w / 2f, y - h / 2f, w / 2f, h / 2f, w, h, 1f, 1f, angle);
    }

    private void drawOutcomeParticles(Batch b, float cx, float cy, float size, float alpha) {
        for (OutcomeParticle p : particles) {
            float age = outcomeTime - p.delay();
            if (age <= 0f || age >= p.life()) {
                continue;
            }
            float t = age / p.life();
            float x = cx + size * (p.x() + p.vx() * age);
            float y = cy + size * (p.y() + p.vy() * age);
            float w = size * p.size();
            float h = w;
            float opacity = (1f - t * t) * alpha;
            float angle = 0f;
            switch (current.planar) {
                case Chaos:
                    y -= size * 0.18f * age * age;
                    angle = MathUtils.atan2(p.vy() - 0.36f * age, p.vx()) * MathUtils.radiansToDegrees;
                    h = w * (1f - t * 0.5f);
                    w = h * 3f;
                    break;
                case Planeswalk:
                    w *= 0.6f + t;
                    h = p.streak() ? size * 0.035f : w;
                    break;
                default:
                    x += size * 0.035f * MathUtils.sin(age * 5f + p.x() * 12f);
                    w *= 0.5f + t * 1.8f;
                    h = w * 0.7f;
                    opacity *= 0.85f;
                    break;
            }
            drawGlow(b, outcomeStyle.effect(), opacity, x, y, w, h, angle);
            if (current.planar != PlanarDice.Blank) {
                drawGlow(b, outcomeStyle.face(), opacity * 0.9f, x, y, w * 0.55f, h * 0.45f, angle);
            }
        }
    }

    public boolean isActive() {
        return !dice.isEmpty() || !queue.isEmpty();
    }

    /** Wire this to a tap to skip whatever is playing (the game continues immediately). */
    public void skipAll() {
        releaseQueue();
        for (Dice3D d : dice) {
            d.skip();
        }
    }

    @Override
    public void dispose() {
        lastPlanarRoll = null;
        releaseQueue();
        finishCurrent();
        if (softTexture != null) {
            softTexture.dispose();
            softTexture = null;
            softRegion = null;
        }
        Dice3D.releaseShared();
    }
}
