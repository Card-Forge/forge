package forge.adventure.scene;

import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.math.Vector2;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.InputListener;
import com.badlogic.gdx.scenes.scene2d.Touchable;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Cell;
import com.badlogic.gdx.scenes.scene2d.ui.Container;
import com.badlogic.gdx.scenes.scene2d.ui.Stack;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.TextArea;
import com.badlogic.gdx.scenes.scene2d.ui.TextField;
import com.badlogic.gdx.scenes.scene2d.utils.BaseDrawable;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.SnapshotArray;
import com.badlogic.gdx.graphics.Color;
import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TextraLabel;
import com.github.tommyettinger.textra.TypingLabel;
import com.google.common.collect.Lists;
import com.google.common.collect.Sets;
import forge.Forge;
import forge.adventure.data.AdventureEventData;
import forge.adventure.data.AdventureQuestData;
import forge.adventure.data.AdventureQuestStage;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.pointofintrest.PointOfInterest;
import forge.adventure.pointofintrest.PointOfInterestChanges;
import forge.adventure.stage.PointOfInterestMapSprite;
import forge.adventure.stage.GameHUD;
import forge.adventure.stage.WorldStage;
import forge.adventure.util.AdventureQuestController;
import forge.adventure.util.Controls;
import forge.adventure.util.Current;
import forge.adventure.util.KeyBinding;
import forge.adventure.world.World;
import forge.adventure.world.WorldSave;

import java.util.List;
import java.util.Set;

/**
 * Displays the rewards of a fight or a treasure
 */
public class MapViewScene extends UIScene {
    private static MapViewScene object;
    private final ScrollPane scroll;
    private final Image img;
    private final Image miniMapPlayer;
    private final Group table;
    private final List<TypingLabel> labels;
    private int index = -1;
    private float avatarX = 0, avatarY = 0;
    private Set<Vector2> positions;
    private final List<TypingLabel> details;
    private final float maxZoom = 1.2f;
    private final float minZoom = 0.25f;
    private Set<PointOfInterest> bookmark;
    private int lastOverlayMode = 0; // 0=none, 1=details, 2=events, 3=reputation
    private final List<TypingLabel> bookmarkLabels = Lists.newArrayList();
    private static final Color INK = new Color(0.18f, 0.12f, 0.07f, 1);
    private static final Color RULE = new Color(0.55f, 0.42f, 0.28f, 1);
    private static final Color NOTE_FADED = Color.valueOf("a8977d");
    private static BitmapFont noteFont;
    private static final String BOUNCE = "{JUMP=0.2}";
    private TypingLabel destinationMarker;
    private Table tooltip;
    private PointOfInterest tooltipPoi;
    private boolean tooltipPinned;
    private TextArea noteField;
    private static final float NOTE_WIDTH = 180;
    private boolean swallowKeyUp;

    public static MapViewScene instance() {
        if (object == null)
            object = new MapViewScene();
        return object;
    }

    private MapViewScene() {
        super(Forge.isLandscapeMode() ? "ui/map.json" : "ui/map_portrait.json");
        ui.onButtonPress("done", this::done);
        ui.onButtonPress("quest", this::scroll);
        //TODO:Add Translations for buttons
        ui.onButtonPress("details", this::details);
        ui.onButtonPress("events", this::events);
        ui.onButtonPress("reputation", this::reputation);
        ui.onButtonPress("names", this::names);
        ui.onButtonPress("zoomIn", this::zoomIn);
        ui.onButtonPress("zoomOut", this::zoomOut);
        scroll = new ScrollPane(null,Controls.getSkin()) {
            @Override
            public void addScrollListener() {
                return;
            }
        };
        scroll.setName("map");
        scroll.setActor(Controls.newTextraLabel(""));
        scroll.setWidth(ui.findActor("map").getWidth());
        scroll.setHeight(ui.findActor("map").getHeight());
        ui.addActor(scroll);
        scroll.setZIndex(1);
        labels = Lists.newArrayList();
        positions = Sets.newHashSet();
        bookmark = Sets.newHashSet();
        table = new Group();
        scroll.setActor(table);
        img = new Image();
        miniMapPlayer = new Image();
        img.setPosition(0, 0);
        table.addActor(img);
        table.addActor(miniMapPlayer);
        miniMapPlayer.setZIndex(2);
        details = Lists.newArrayList();
        ui.addListener(new InputListener() {
            public boolean scrolled(InputEvent event, float x, float y, float scrollAmountX, float scrollAmountY) {
                event.cancel();
                scroll.setScrollbarsVisible(true);
                if (scrollAmountY > 0) {
                    zoomOut();
                    return true;
                } else if (scrollAmountY < 0) {
                    zoomIn();
                    return true;
                }
                return false;
            }
        });
        stage.setScrollFocus(ui);
        table.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                PointOfInterest poi = poiAt(x, y);
                if (poi == null)
                    hideTooltip();
                else
                    showTooltip(poi, true);
            }

            @Override
            public boolean mouseMoved(InputEvent event, float x, float y) {
                if (tooltipPinned)
                    return false;
                PointOfInterest poi = poiAt(x, y);
                if (poi != tooltipPoi) {
                    hideTooltip();
                    if (poi != null)
                        showTooltip(poi, false);
                }
                if (tooltip != null)
                    placeTooltip(event.getStageX(), event.getStageY());
                return false;
            }

            @Override
            public void exit(InputEvent event, float x, float y, int pointer, Actor toActor) {
                super.exit(event, x, y, pointer, toActor);
                if (pointer == -1 && !tooltipPinned && (toActor == null || !toActor.isDescendantOf(table)))
                    hideTooltip();
            }
        });
    }

    private float poiMapX(PointOfInterest poi) {
        return img.getScaleX() * getMapX(poi.getPosition().x) + img.getX();
    }

    private float poiMapY(PointOfInterest poi) {
        return img.getScaleY() * getMapY(poi.getPosition().y) + img.getY();
    }

    private PointOfInterest poiAt(float x, float y) {
        PointOfInterest nearest = null;
        float nearestDist = 8 * 8;
        for (PointOfInterest poi : Current.world().getAllPointOfInterest()) {
            if (!poi.getActive())
                continue;
            float dist = Vector2.dst2(x, y, poiMapX(poi), poiMapY(poi));
            if (dist < nearestDist) {
                nearestDist = dist;
                nearest = poi;
            }
        }
        return nearest;
    }

    private void showTooltip(PointOfInterest poi, boolean pinned) {
        hideTooltip();
        PointOfInterestChanges changes = pinned ? WorldSave.getCurrentSave().getPointOfInterestChanges(poi.getID())
                : WorldSave.getCurrentSave().peekPointOfInterestChanges(poi.getID());
        tooltipPoi = poi;
        tooltipPinned = pinned;
        tooltip = new Table();
        tooltip.setBackground(Controls.getSkin().get("paper", ScrollPane.ScrollPaneStyle.class).background);
        tooltip.pad(7, 8, 6, 8).left();
        tooltip.setTouchable(pinned ? Touchable.enabled : Touchable.disabled);
        String title = changes.isVisited() ? poi.getDisplayName() : "[/]" + Forge.getLocalizer().getMessage("lblMapUnexplored");
        TextraLabel titleLabel = Controls.newTextraLabel("[BLACK]" + title);
        tooltip.add(titleLabel).left();
        TextraLabel star = null;
        if (pinned || changes.isBookmarked()) {
            star = Controls.newTextraLabel(changes.isBookmarked() ? "[+Star]" : "[#7a7a7a][+Star]");
            star.addListener(new ClickListener() {
                @Override
                public void clicked(InputEvent event, float x, float y) {
                    setBookmarked(poi, changes, !changes.isBookmarked());
                    showTooltip(poi, true);
                }
            });
            star.pack();
        }
        boolean isTarget = poi == WorldStage.getInstance().getNavigationPOI();
        TextraLabel track = null;
        if (pinned || isTarget) {
            track = Controls.newTextraLabel(isTarget ? "[+GPS]" : "[#7a7a7a][+GPS]");
            track.addListener(new ClickListener() {
                @Override
                public void clicked(InputEvent event, float x, float y) {
                    AdventureQuestController.trackQuest(isTarget ? null : questFor(poi));
                    Current.player().setNavigationTarget(isTarget ? null : poi);
                    drawQuestMarkers();
                    showTooltip(poi, true);
                }
            });
            track.pack();
        }
        TextraLabel starLabel = star, trackLabel = track;
        float minWidth = 8 + titleLabel.getPrefWidth() + 8 + (star == null ? 0 : star.getWidth() + 2) + (track == null ? 0 : track.getWidth() + 2) + 8;
        boolean cleared = WorldSave.getCurrentSave().isPointOfInterestCleared(poi.getID());
        if (cleared) {
            tooltip.row();
            tooltip.add(Controls.newTextraLabel("[%80][+Cleared] " + QuestLogScene.INK_SOFT + Forge.getLocalizer().getMessage("lblMapCleared"))).left().padTop(1);
        } else if (changes.getFloorCount() > 1 && changes.getClearedFloorCount() < changes.getFloorCount()) {
            tooltip.row();
            tooltip.add(Controls.newTextraLabel("[%80]" + QuestLogScene.INK_SOFT + Forge.getLocalizer().getMessage("lblMapFloorsCleared",
                    changes.getClearedFloorCount(), changes.getFloorCount()))).left().padTop(1);
        }
        if (pinned) {
            noteField = newNoteField(changes, () -> layoutTooltip(minWidth, starLabel, trackLabel));
            tooltip.row();
            // libgdx hides a field's message text while it has focus, and this field takes focus on open
            TextraLabel placeholder = Controls.newTextraLabel("[/][#" + NOTE_FADED + "]" + Forge.getLocalizer().getMessage("lblMapAddNote"));
            placeholder.setTouchable(Touchable.disabled);
            placeholder.setVisible(changes.getNote().isEmpty());
            noteField.addListener(new ChangeListener() {
                @Override
                public void changed(ChangeEvent event, Actor actor) {
                    placeholder.setVisible(noteField.getText().isEmpty());
                }
            });
            tooltip.add(new Stack(noteField, new Container<>(placeholder).top().left().padLeft(1))).width(NOTE_WIDTH).left().padTop(3);
        } else if (!changes.getNote().isEmpty()) {
            TextraLabel noteLabel = Controls.newTextraLabel("[BLACK]" + changes.getNote().replace("[", "[["));
            tooltip.row();
            Cell<?> noteCell = tooltip.add(noteLabel).left().padTop(3);
            if (noteLabel.getPrefWidth() > NOTE_WIDTH) {
                noteLabel.setWrap(true);
                noteLabel.setWidth(NOTE_WIDTH);
                noteLabel.layout();
                noteCell.width(NOTE_WIDTH).height(noteLabel.getPrefHeight());
            }
        }
        addQuests(poi, pinned);

        layoutTooltip(minWidth, star, track);

        ui.addActor(tooltip);
        if (pinned) {
            Vector2 anchor = table.localToStageCoordinates(new Vector2(poiMapX(poi), poiMapY(poi)));
            placeTooltip(anchor.x, anchor.y);
            stage.setKeyboardFocus(noteField);
            noteField.setCursorPosition(noteField.getText().length());
        }
    }

    // Sizes from the cells, because the paper background's 48px minimum would inflate getPrefHeight
    private void layoutTooltip(float minWidth, TextraLabel star, TextraLabel track) {
        float contentWidth = 0, contentHeight = 0;
        for (Cell<?> cell : tooltip.getCells()) {
            contentWidth = Math.max(contentWidth, cell.getPrefWidth() + cell.getPadLeft());
            contentHeight += cell.getPrefHeight() + cell.getPadTop();
        }
        float width = Math.max(8 + contentWidth + 8, minWidth);
        tooltip.setSize(width, 7 + contentHeight + 6);
        tooltip.invalidate();
        tooltip.layout();
        // The icons straddle the top edge, just inside the right corner
        float right = width - 10;
        for (TextraLabel icon : new TextraLabel[] {star, track}) {
            if (icon == null)
                continue;
            tooltip.addActor(icon);
            right -= icon.getWidth();
            icon.setPosition(right, tooltip.getHeight() - icon.getHeight() * 0.8f);
            right -= 2;
        }
    }

    private void addQuests(PointOfInterest poi, boolean pinned) {
        boolean first = true;
        for (AdventureQuestData quest : Current.player().getQuests()) {
            List<AdventureQuestStage> stages = Lists.newArrayList();
            for (AdventureQuestStage stage : quest.getActiveStages()) {
                if (stage.getTargetPOI() != null && stage.getTargetPOI().getID().equals(poi.getID()))
                    stages.add(stage);
            }
            if (stages.isEmpty())
                continue;
            if (first) {
                // When a POI is selected, the note's ruled line already separates the quests, so skip the divider
                if (!pinned) {
                    tooltip.row();
                    tooltip.add(new Image(Controls.getSkin().newDrawable("white-pixel", RULE))).height(1).expandX().fillX().padTop(7);
                }
                tooltip.row();
                tooltip.add(Controls.newTextraLabel("[%90]" + QuestLogScene.INK_SOFT + Forge.getLocalizer().getMessage("lblQuests"))).left().padTop(pinned ? 7 : 4);
            }
            tooltip.row();
            TextraLabel name = Controls.newTextraLabel(QuestLogScene.TRACKED + quest.getName());
            if (pinned) {
                name.addListener(new ClickListener() {
                    @Override
                    public void clicked(InputEvent event, float x, float y) {
                        clearMap();
                        Forge.switchScene(QuestLogScene.instance(MapViewScene.this).showQuest(quest));
                    }
                });
            }
            tooltip.add(name).left().padTop(first ? 1 : 5);
            for (AdventureQuestStage stage : stages) {
                tooltip.row();
                tooltip.add(Controls.newTextraLabel("[%80]" + QuestLogScene.INK + "☐ " + stage.name)).left().padTop(1).padLeft(4);
            }
            first = false;
        }
    }

    private void hideTooltip() {
        if (tooltip != null)
            tooltip.remove();
        if (noteField != null && stage.getKeyboardFocus() == noteField)
            stage.setKeyboardFocus(null);
        tooltip = null;
        tooltipPoi = null;
        tooltipPinned = false;
        noteField = null;
    }

    // Places the tooltip up and right of the point, or on the other side where it would leave the map
    private void placeTooltip(float x, float y) {
        Vector2 min = scroll.localToStageCoordinates(new Vector2(0, 0));
        float px = x + 10, py = y + 10;
        if (px + tooltip.getWidth() > min.x + scroll.getWidth())
            px = x - 10 - tooltip.getWidth();
        if (py + tooltip.getHeight() + 8 > min.y + scroll.getHeight())
            py = y - 10 - tooltip.getHeight();
        px = Math.min(px, min.x + scroll.getWidth() - tooltip.getWidth());
        py = Math.min(py, min.y + scroll.getHeight() - tooltip.getHeight());
        tooltip.setPosition(Math.max(min.x, px), Math.max(min.y, py));
    }

    private TextArea newNoteField(PointOfInterestChanges changes, Runnable onRowsChanged) {
        TextField.TextFieldStyle style = new TextField.TextFieldStyle(Controls.getSkin().get(TextField.TextFieldStyle.class));
        style.font = getNoteFont();
        style.fontColor = INK;
        style.focusedFontColor = INK;
        style.cursor = Controls.getSkin().newDrawable("white-pixel", INK);
        style.cursor.setMinWidth(1);
        TextureRegion pixel = Controls.getSkin().getRegion("white-pixel");
        float lineHeight = style.font.getLineHeight();
        BaseDrawable ruledLine = new BaseDrawable() {
            @Override
            public void draw(Batch batch, float x, float y, float width, float height) {
                Color old = batch.getColor().cpy();
                batch.setColor(NOTE_FADED);
                for (float lineY = y + height - getTopHeight() - lineHeight; lineY >= y; lineY -= lineHeight)
                    batch.draw(pixel, x, lineY + 1, width, 1);
                batch.setColor(old);
            }
        };
        ruledLine.setLeftWidth(1);
        ruledLine.setRightWidth(1);
        ruledLine.setTopHeight(1);
        ruledLine.setBottomHeight(3);
        style.background = ruledLine;
        style.focusedBackground = ruledLine;
        TextArea field = new TextArea(changes.getNote(), style);
        field.setMaxLength(200);
        field.setPrefRows(noteRows(changes.getNote()));
        field.addListener(new ChangeListener() {
            int rows = noteRows(changes.getNote());

            @Override
            public void changed(ChangeEvent event, Actor actor) {
                changes.setNote(field.getText());
                int newRows = noteRows(field.getText());
                if (newRows != rows) {
                    rows = newRows;
                    field.setPrefRows(rows);
                    // setPrefRows does not invalidate, and the Stack around the field caches its height
                    field.invalidateHierarchy();
                    onRowsChanged.run();
                }
            }
        });
        return field;
    }

    // Measured slightly narrower than the TextArea, so its new row exists before the text wraps into it
    private static int noteRows(String text) {
        BitmapFont font = getNoteFont();
        GlyphLayout layout = new GlyphLayout(font, text, Color.WHITE, NOTE_WIDTH - 8, Align.left, true);
        return Math.max(1, Math.round((layout.height - font.getCapHeight()) / font.getLineHeight()) + 1);
    }

    // A private copy of the skin font, because Controls.getBitmapFont changes the shared font's scale
    private static BitmapFont getNoteFont() {
        if (noteFont == null) {
            BitmapFont skinFont = Controls.getSkin().getFont("default");
            noteFont = new BitmapFont(skinFont.getData().fontFile, skinFont.getRegion(), skinFont.getData().flipped);
            noteFont.setUseIntegerPositions(false);
        }
        return noteFont;
    }

    private void setBookmarked(PointOfInterest poi, PointOfInterestChanges changes, boolean val) {
        changes.setIsBookmarked(val);
        PointOfInterestMapSprite sprite = WorldStage.getInstance().getMapSprite(poi);
        if (sprite != null)
            sprite.setBookmarked(val, poi);
        else if (val)
            addBookmark(poi);
        else
            removeBookmark(poi);
        drawBookmarks();
    }

    private void drawBookmarks() {
        for (TypingLabel label : bookmarkLabels)
            label.remove();
        bookmarkLabels.clear();
        for (PointOfInterest poi : bookmark) {
            TypingLabel label = Controls.newTypingLabel("[%75][+Star] ");
            table.addActor(label);
            bookmarkLabels.add(label);
            label.setPosition(poiMapX(poi) - label.getWidth() / 2, poiMapY(poi) - label.getHeight() / 2);
            label.skipToTheEnd();
        }
    }

    // The bouncing marker is where the overworld arrow points
    private void drawQuestMarkers() {
        for (TypingLabel label : labels)
            label.remove();
        labels.clear();
        positions.clear();
        if (destinationMarker != null)
            destinationMarker.remove();
        destinationMarker = null;
        PointOfInterest arrowTarget = WorldStage.getInstance().getNavigationPOI();
        for (AdventureQuestData adq : Current.player().getQuests()) {
            for (AdventureQuestStage stage : adq.getActiveStages()) {
                PointOfInterest poi = stage.getTargetPOI();
                if (poi == null || positions.contains(poi.getPosition()))
                    continue; //don't map duplicate position to prevent stacking
                boolean isTarget = arrowTarget != null && poi.getID().equals(arrowTarget.getID());
                labels.add(addMarker(poi, (isTarget ? BOUNCE + "[+GPS]{ENDJUMP}" : "[+GPS]") + "[%?BLACKEN] " + adq.name));
            }
        }
        // Kept out of labels, which the quest button cycles through
        if (arrowTarget != null && !positions.contains(arrowTarget.getPosition()))
            destinationMarker = addMarker(arrowTarget, BOUNCE + "[+GPS]");
        index = -1;
        TextraButton questButton = ui.findActor("quest");
        if (questButton != null) {
            questButton.setDisabled(labels.isEmpty());
            questButton.setVisible(!labels.isEmpty());
        }
    }

    private static AdventureQuestData questFor(PointOfInterest poi) {
        AdventureQuestData found = null;
        for (AdventureQuestData adq : Current.player().getQuests()) {
            if (adq.getActiveStages().stream().anyMatch(stage -> stage.hasValidPOI(poi)) && (found == null || adq.isTracked))
                found = adq;
        }
        return found;
    }

    private TypingLabel addMarker(PointOfInterest poi, String text) {
        TypingLabel label = Controls.newTypingLabel(text);
        table.addActor(label);
        label.setPosition(poiMapX(poi) - label.getWidth() / 2, poiMapY(poi) - label.getHeight() / 2);
        label.skipToTheEnd();
        positions.add(poi.getPosition());
        return label;
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        if (tooltipPinned) {
            Vector2 anchor = table.localToStageCoordinates(new Vector2(poiMapX(tooltipPoi), poiMapY(tooltipPoi)));
            placeTooltip(anchor.x, anchor.y);
        }
    }

    @Override
    public boolean keyPressed(int keycode) {
        // Map buttons fire on key release, so swallow the release of any key pressed while a POI is selected
        swallowKeyUp = tooltipPinned;
        if (tooltipPinned && KeyBinding.Back.isPressed(keycode)) {
            hideTooltip();
            return true;
        }
        // While typing a note, Enter starts a new line and letters must not trigger the map's key bindings
        if (noteField != null && stage.getKeyboardFocus() == noteField)
            return true;
        if (tooltipPinned && KeyBinding.Use.isPressed(keycode)) {
            hideTooltip();
            return true;
        }
        return super.keyPressed(keycode);
    }

    @Override
    public boolean keyReleased(int keycode) {
        if (swallowKeyUp) {
            swallowKeyUp = false;
            return true;
        }
        return super.keyReleased(keycode);
    }

    public boolean done() {
        clearMap();
        Forge.switchToLast();
        return true;
    }

    private void clearMap() {
        hideTooltip();
        GameHUD.getInstance().getTouchpad().setVisible(false);
        SnapshotArray<Actor> allActors = table.getChildren();
        for (int i = 0; i < allActors.size; i++) {
            if (allActors.get(i) instanceof TypingLabel) {
                allActors.get(i).remove();
                i--;
            }
        }
        labels.clear();
        positions.clear();
        details.clear();
        bookmarkLabels.clear();
        miniMapPlayer.setScale(1);
        img.setScale(1);
        img.setPosition(0,0);
        index = -1;
    }

    public void addBookmark(PointOfInterest point) {
        if (point == null)
            return;
        bookmark.add(point);
    }

    public void removeBookmark(PointOfInterest point) {
        if (point == null)
            return;
        bookmark.remove(point);
    }

    public boolean scroll() {
        if (!labels.isEmpty()) {
            index++;
            if (index >= labels.size()) {
                index = -1;
                scroll.scrollTo(avatarX, avatarY, miniMapPlayer.getWidth(), miniMapPlayer.getHeight(), true, true);
                return true;
            }
            TypingLabel label = labels.get(index);
            scroll.scrollTo(label.getX(), label.getY(), miniMapPlayer.getWidth(), miniMapPlayer.getHeight(), true, true);
        }
        return true;
    }

    private void setOverlayButtonStates(int mode) {
        String[] buttons = {"details", "events", "reputation", "names"};
        // Each mode shows only the *next* button in the cycle
        // mode 0 (none/names): show "details"
        // mode 1 (details):    show "events"
        // mode 2 (events):     show "reputation"
        // mode 3 (reputation): show "names"
        int activeIndex = mode; // the button to show (wraps: 0->details, 1->events, 2->reputation, 3->names)
        for (int i = 0; i < buttons.length; i++) {
            TextraButton btn = ui.findActor(buttons[i]);
            if (btn != null) {
                btn.setVisible(i == activeIndex);
                btn.setDisabled(i != activeIndex);
            }
        }
    }

    public void details() {
        lastOverlayMode = 1;
        setOverlayButtonStates(1);
        List<PointOfInterest> allPois = Current.world().getAllPointOfInterest();
        for (PointOfInterest poi : allPois) {
            for (AdventureEventData data : AdventurePlayer.current().getEvents()) {
                if (data.sourceID.equals(poi.getID())) {
                    StringBuilder sb = new StringBuilder();

                    sb.append("[%?BLACKEN]");
                    if (data.isDraftComplete) {
                        sb.append("[red]!!![]");
                    }
                    sb.append(" ").append(data.getCardBlock());

                    TypingLabel label = Controls.newTypingLabel(sb.toString());
                    table.addActor(label);
                    details.add(label);
                    label.setPosition(img.getScaleX()*(getMapX(poi.getPosition().x) - label.getWidth() / 2) + img.getX(), img.getScaleY()*(getMapY(poi.getPosition().y) - label.getHeight() / 2) + img.getY());
                    label.skipToTheEnd();
                }
            }
        }
    }

    public void events() {
        lastOverlayMode = 2;
        setOverlayButtonStates(2);
        for (TypingLabel detail : details) {
            table.removeActor(detail);
        }
        List<PointOfInterest> allPois = Current.world().getAllPointOfInterest();
        details.clear();
        for (PointOfInterest poi : allPois) {
            int rep = WorldSave.getCurrentSave().getPointOfInterestChanges(poi.getID()).getMapReputation();
            if (rep != 0) {
                TypingLabel label = Controls.newTypingLabel("[%?BLACKEN] " + rep);
                table.addActor(label);
                details.add(label);
                label.setPosition(img.getScaleX()*(getMapX(poi.getPosition().x) - label.getWidth() / 2) + img.getX(), img.getScaleY()*(getMapY(poi.getPosition().y) - label.getHeight() / 2) + img.getY());
                label.skipToTheEnd();
            }
        }
    }

    public void reputation() {
        lastOverlayMode = 3;
        setOverlayButtonStates(3);
        for (TypingLabel detail : details) {
            table.removeActor(detail);
        }
        details.clear();
        List<PointOfInterest> allPois = Current.world().getAllPointOfInterest();
        for (PointOfInterest poi : allPois) {
            if (WorldSave.getCurrentSave().getPointOfInterestChanges(poi.getID()).isVisited()) {
                if (poi.getData().isDungeon() || "castle".equalsIgnoreCase(poi.getData().type)) {
                    TypingLabel label = Controls.newTypingLabel("[%?BLACKEN] " + poi.getDisplayName());
                    table.addActor(label);
                    details.add(label);
                    label.setPosition(img.getScaleX()*(getMapX(poi.getPosition().x) - label.getWidth() / 2) + img.getX(), img.getScaleY()*(getMapY(poi.getPosition().y) - label.getHeight() / 2) + img.getY());
                    label.skipToTheEnd();
                }
            }
        }
    }

    public void names() {
        lastOverlayMode = 0;
        setOverlayButtonStates(0);
        for (TypingLabel detail : details) {
            table.removeActor(detail);
        }
        details.clear();
    }

    public void zoomOut() {
        if (img.getScaleX()*0.9f > minZoom) {
            img.setPosition((scroll.getScrollX() + scroll.getWidth()/2) * 0.1f + 0.9f * img.getX(), (scroll.getMaxY() - scroll.getScrollY() + scroll.getHeight()/2) * 0.1f + 0.9f * img.getY());
            img.setScale(img.getScaleX() * 0.9f);
            miniMapPlayer.setPosition((scroll.getScrollX() + scroll.getWidth()/2) * 0.1f + 0.9f * miniMapPlayer.getX(), (scroll.getMaxY() - scroll.getScrollY() + scroll.getHeight()/2) * 0.1f + 0.9f * miniMapPlayer.getY());
            miniMapPlayer.setScale(miniMapPlayer.getScaleX() * 0.9f);
            for (Actor actor : table.getChildren()) {
                if (actor instanceof TypingLabel) {
                    actor.setPosition((scroll.getScrollX() + scroll.getWidth()/2) * 0.1f + 0.9f * actor.getX(), (scroll.getMaxY() - scroll.getScrollY() + scroll.getHeight()/2) * 0.1f + 0.9f * actor.getY());
                }
            }
        }
    }
    public void zoomIn() {
        if (img.getScaleX()*1.1f < maxZoom) {
            img.setPosition(-(scroll.getScrollX() + scroll.getWidth()/2) * 0.1f + 1.1f * img.getX(), -(scroll.getMaxY() - scroll.getScrollY() + scroll.getHeight()/2) * 0.1f + 1.1f * img.getY());
            img.setScale(img.getScaleX() * 1.1f);
            miniMapPlayer.setPosition(-(scroll.getScrollX() + scroll.getWidth()/2) * 0.1f + 1.1f * miniMapPlayer.getX(), -(scroll.getMaxY() - scroll.getScrollY() + scroll.getHeight()/2) * 0.1f + 1.1f * miniMapPlayer.getY());
            miniMapPlayer.setScale(miniMapPlayer.getScaleX() * 1.1f);
            for (Actor actor : table.getChildren()) {
                if (actor instanceof TypingLabel) {
                    actor.setPosition(-(scroll.getScrollX() + scroll.getWidth()/2) * 0.1f + 1.1f * actor.getX(), -(scroll.getMaxY() - scroll.getScrollY() + scroll.getHeight()/2) * 0.1f + 1.1f * actor.getY());
                }
            }
        }
    }

    @Override
    public void enter() {
        World world = WorldSave.getCurrentSave().getWorld();
        Pixmap biomeImage = world.getBiomeImage();
        List<PointOfInterest> cleared = Lists.newArrayList();
        for (PointOfInterest poi : world.getAllPointOfInterest()) {
            if (WorldSave.getCurrentSave().isPointOfInterestCleared(poi.getID()))
                cleared.add(poi);
        }
        Texture miniMapTexture;
        if (cleared.isEmpty()) {
            miniMapTexture = Forge.getAssets().getNewMiniMapTexture(biomeImage);
        } else {
            Pixmap greyed = world.getBiomeImageWithGreyMarkers(cleared, 0.4f);
            miniMapTexture = Forge.getAssets().getNewMiniMapTexture(greyed);
            greyed.dispose();
        }
        img.setSize(biomeImage.getWidth(), biomeImage.getHeight());
        img.getParent().setSize(biomeImage.getWidth(), biomeImage.getHeight());
        img.setDrawable(new TextureRegionDrawable(miniMapTexture));
        miniMapPlayer.setDrawable(new TextureRegionDrawable(Current.player().avatar()));
        miniMapPlayer.setSize(Current.player().avatar().getRegionWidth(), Current.player().avatar().getRegionHeight());
        avatarX = getMapX(WorldStage.getInstance().getPlayerSprite().getX()) - miniMapPlayer.getWidth() / 2;
        avatarY = getMapY(WorldStage.getInstance().getPlayerSprite().getY()) - miniMapPlayer.getHeight() / 2;
        miniMapPlayer.setPosition(avatarX, avatarY);
        miniMapPlayer.layout();
        scroll.scrollTo(avatarX, avatarY, miniMapPlayer.getWidth(), miniMapPlayer.getHeight(), true, true);
        drawQuestMarkers();
        drawBookmarks();
        for (PointOfInterest poi : cleared) {
            TypingLabel label = Controls.newTypingLabel("[%75][+Cleared]");
            table.addActor(label);
            label.setPosition(getMapX(poi.getPosition().x) - label.getWidth() / 2, getMapY(poi.getPosition().y) - label.getHeight() / 2);
            label.skipToTheEnd();
        }

        setOverlayButtonStates(0);
        TextraButton zoomInButton = ui.findActor("zoomIn");
        if (zoomInButton != null) {
            zoomInButton.setVisible(true);
            zoomInButton.setDisabled(false);
        }
        TextraButton zoomOutButton = ui.findActor("zoomOut");
        if (zoomOutButton != null) {
            zoomOutButton.setVisible(true);
            zoomOutButton.setDisabled(false);
        }
        // Restore last overlay mode
        if (lastOverlayMode == 1) details();
        else if (lastOverlayMode == 2) events();
        else if (lastOverlayMode == 3) reputation();

        super.enter();
    }
    float getMapX(float posX) {
        return (posX / (float) WorldSave.getCurrentSave().getWorld().getTileSize() / (float) WorldSave.getCurrentSave().getWorld().getWidthInTiles()) * img.getWidth();
    }
    float getMapY(float posY) {
        return (posY / (float) WorldSave.getCurrentSave().getWorld().getTileSize() / (float) WorldSave.getCurrentSave().getWorld().getHeightInTiles()) * img.getHeight();
    }

    public void clearBookMarks() {
        if (bookmark != null)
            bookmark.clear();
    }
}
