package forge.adventure.scene;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.Input;
import com.badlogic.gdx.controllers.Controllers;
import com.badlogic.gdx.graphics.Pixmap;
import com.badlogic.gdx.graphics.Texture;
import com.badlogic.gdx.graphics.g2d.Batch;
import com.badlogic.gdx.graphics.g2d.BitmapFont;
import com.badlogic.gdx.graphics.g2d.GlyphLayout;
import com.badlogic.gdx.graphics.g2d.Sprite;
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
import com.badlogic.gdx.scenes.scene2d.utils.Drawable;
import com.badlogic.gdx.scenes.scene2d.utils.TextureRegionDrawable;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.IntSet;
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
import forge.adventure.util.NavArrowActor;
import forge.adventure.world.World;
import forge.adventure.world.WorldSave;

import java.util.Comparator;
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
    private static final float INSET_SIZE = 44;
    private final IntSet swallowKeyUp = new IntSet();
    private static final int SEARCH_RESULTS = 5;
    // Height of a row of map buttons plus a margin
    private static final float BUTTON_CLEARANCE = 28;
    private static final Color PARCHMENT = Color.valueOf("e4d2aa");
    private final NavArrowActor playerArrow = new NavArrowActor();
    private final TextField searchField = Controls.newTextField("");
    private final Table searchBox = new Table();
    private final Table searchResults = new Table();
    private final Drawable searchShade = Controls.getSkin().newDrawable("white-pixel", new Color(0, 0, 0, 0.12f));
    private final Drawable insetFrame = Controls.getSkin().newDrawable("pressedMap", new Color(0.85f, 0.85f, 0.85f, 1));
    private final TextraLabel searchTagLabel = Controls.newTextraLabel("");
    private final Container<Container<TextraLabel>> searchTag = new Container<>(new Container<>(searchTagLabel));
    private final List<PointOfInterest> searchMatches = Lists.newArrayList();
    private final List<TypingLabel> searchLabels = Lists.newArrayList();
    private int searchIndex;
    private float searchReturnX, searchReturnY;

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
        ui.onButtonPress("search", this::openSearch);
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
        playerArrow.setTouchable(Touchable.disabled);
        ui.addActor(playerArrow);
        buildSearch();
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
                closeSearch(false);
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
        Container<?> inset;
        Table text = new Table();
        text.add(titleLabel).left();
        if (changes.isVisited()) {
            Sprite sprite = poi.getSprite();
            float largest = Math.max(sprite.getRegionWidth(), sprite.getRegionHeight());
            // whole-number scales keep the pixel art even
            float scale = largest <= 16 ? 2 : largest > INSET_SIZE - 8 ? 0.5f : 1;
            inset = new Container<>(new Image(sprite)).size(sprite.getRegionWidth() * scale, sprite.getRegionHeight() * scale);
            String type = typeLabel(poi);
            if (type != null) {
                text.row();
                text.add(Controls.newTextraLabel("[%80]" + QuestLogScene.INK_SOFT + type)).left();
            }
        } else {
            inset = new Container<>(Controls.newTextraLabel("[%200]" + QuestLogScene.INK_SOFT + "?"));
        }
        TextraLabel progress = null;
        if (WorldSave.getCurrentSave().isPointOfInterestCleared(poi.getID())) {
            progress = Controls.newTextraLabel("[%80][+Cleared] " + QuestLogScene.INK_SOFT + Forge.getLocalizer().getMessage("lblMapCleared"));
        } else if (changes.getFloorCount() > 1 && changes.getClearedFloorCount() < changes.getFloorCount()) {
            progress = Controls.newTextraLabel("[%80]" + QuestLogScene.INK_SOFT + Forge.getLocalizer().getMessage("lblMapFloorsCleared",
                    changes.getClearedFloorCount(), changes.getFloorCount()));
        }
        if (progress != null) {
            text.row();
            text.add(progress).left().padTop(1);
        }
        inset.setBackground(insetFrame);
        Table heading = new Table();
        heading.add(inset).size(INSET_SIZE);
        heading.add(text).padLeft(6);
        tooltip.add(heading).left();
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
        float minWidth = 8 + INSET_SIZE + 6 + text.getPrefWidth() + 8 + (star == null ? 0 : star.getWidth() + 2) + (track == null ? 0 : track.getWidth() + 2) + 8;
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

    private static String typeLabel(PointOfInterest poi) {
        String type = poi.getData().type;
        if (type == null)
            return null;
        String key = switch (type) {
            case "town" -> "lblMapTown";
            case "capital" -> "lblMapCapital";
            case "castle" -> "lblMapCastle";
            case "cave" -> "lblMapCave";
            case "dungeon" -> "lblMapDungeon";
            case "sidebosseasy" -> "lblMapSideBossEasy";
            case "sidebossmoderate" -> "lblMapSideBossModerate";
            case "sidebosshard" -> "lblMapSideBossHard";
            default -> null;
        };
        return key == null ? null : Forge.getLocalizer().getMessage(key);
    }

    private void layoutTooltip(float minWidth, TextraLabel star, TextraLabel track) {
        sizeToCells(tooltip, minWidth);
        // The icons straddle the top edge, just inside the right corner
        float right = tooltip.getWidth() - 10;
        for (TextraLabel icon : new TextraLabel[] {star, track}) {
            if (icon == null)
                continue;
            tooltip.addActor(icon);
            right -= icon.getWidth();
            icon.setPosition(right, tooltip.getHeight() - icon.getHeight() * 0.8f);
            right -= 2;
        }
    }

    // Sizes a pad(7, 8, 6, 8) paper table from its cells, because the paper background's 48px minimum would inflate getPrefHeight
    private static void sizeToCells(Table paper, float minWidth) {
        float contentWidth = 0, contentHeight = 0;
        for (Cell<?> cell : paper.getCells()) {
            contentWidth = Math.max(contentWidth, cell.getPrefWidth() + cell.getPadLeft());
            contentHeight += cell.getPrefHeight() + cell.getPadTop();
        }
        paper.setSize(Math.max(8 + contentWidth + 8, minWidth), 7 + contentHeight + 6);
        paper.invalidate();
        paper.layout();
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

    private void buildSearch() {
        searchField.setFocusTraversal(false);
        TextField.TextFieldStyle style = new TextField.TextFieldStyle(searchField.getStyle());
        searchBox.setBackground(style.background);
        style.background = null;
        style.focusedBackground = null;
        style.fontColor = Color.WHITE;
        style.focusedFontColor = Color.WHITE;
        searchField.setStyle(style);
        searchField.addListener(new ChangeListener() {
            @Override
            public void changed(ChangeEvent event, Actor actor) {
                updateSearchResults();
            }
        });
        searchBox.setTouchable(Touchable.enabled);
        searchBox.add(Controls.newTextraLabel("[%60][+Magnifier]")).padLeft(3);
        searchBox.add(searchField).growX().padLeft(2);
        searchResults.setTouchable(Touchable.enabled);
        searchResults.setBackground(Controls.getSkin().get("paper", ScrollPane.ScrollPaneStyle.class).background);
        searchResults.pad(7, 8, 6, 8);
        searchTag.getActor().setBackground(Controls.getSkin().newDrawable("white-pixel", PARCHMENT));
        searchTag.getActor().pad(0, 3, 0, 3);
        searchTag.setBackground(Controls.getSkin().newDrawable("white-pixel", Color.BLACK));
        searchTag.pad(1);
        searchTag.setTouchable(Touchable.disabled);
    }

    private boolean isSearching() {
        return searchBox.hasParent();
    }

    private boolean isTypingSearch() {
        return isSearching() && stage.getKeyboardFocus() == searchField;
    }

    private void openSearch() {
        hideTooltip();
        Actor button = ui.findActor("search");
        button.setVisible(false);
        float width = Math.min(160, scroll.getWidth() - 60);
        searchBox.setBounds(button.getX() + (button.getWidth() - width) / 2, button.getY(), width, button.getHeight());
        ui.addActor(searchBox);
        searchReturnX = scroll.getScrollX();
        searchReturnY = scroll.getScrollY();
        searchField.setCursorPosition(searchField.getText().length());
        updateSearchResults();
        if (Controllers.getCurrent() != null) {
            requestTextInput(searchField.getText(), text -> {
                searchField.setText(text);
                updateSearchResults();
                stage.setKeyboardFocus(searchField);
            });
        } else {
            // Next frame, because Android delivers the typed character of the key that opened the search after its release
            Gdx.app.postRunnable(() -> {
                if (isSearching())
                    stage.setKeyboardFocus(searchField);
            });
            Gdx.input.setOnscreenKeyboardVisible(true);
        }
    }

    private void closeSearch(boolean restoreView) {
        if (!isSearching())
            return;
        searchBox.remove();
        searchResults.remove();
        clearSearchLabels();
        if (stage.getKeyboardFocus() == searchField)
            stage.setKeyboardFocus(null);
        Gdx.input.setOnscreenKeyboardVisible(false);
        ui.findActor("search").setVisible(true);
        if (restoreView) {
            scroll.setScrollX(searchReturnX);
            scroll.setScrollY(searchReturnY);
        }
    }

    private void pickSearchResult(PointOfInterest poi) {
        closeSearch(false);
        showTooltip(poi, true);
    }

    private void updateSearchResults() {
        String query = searchField.getText().trim();
        searchMatches.clear();
        if (!query.isEmpty()) {
            for (PointOfInterest poi : Current.world().getAllPointOfInterest()) {
                PointOfInterestChanges changes = WorldSave.getCurrentSave().peekPointOfInterestChanges(poi.getID());
                if (poi.getActive() && changes.isVisited() && (indexOfIgnoreCase(poi.getDisplayName(), query) >= 0
                        || indexOfIgnoreCase(changes.getNote(), query) >= 0))
                    searchMatches.add(poi);
            }
            Vector2 player = WorldStage.getInstance().getPlayerSprite().getCenter();
            searchMatches.sort(Comparator.comparingDouble(poi -> poi.getPosition().dst2(player)));
            if (searchMatches.size() > SEARCH_RESULTS)
                searchMatches.subList(SEARCH_RESULTS, searchMatches.size()).clear();
        }
        searchResults.clearChildren();
        clearSearchLabels();
        if (searchMatches.isEmpty()) {
            searchResults.remove();
            return;
        }
        for (PointOfInterest poi : searchMatches) {
            Table row = new Table();
            row.setTouchable(Touchable.enabled);
            row.add(Controls.newTextraLabel("[BLACK]" + highlight(poi.getDisplayName(), query, "[BLACK]"))).left().expandX();
            String note = WorldSave.getCurrentSave().peekPointOfInterestChanges(poi.getID()).getNote().replace('\n', ' ');
            if (indexOfIgnoreCase(note, query) >= 0) {
                row.row();
                row.add(Controls.newTextraLabel("[%80][/]" + QuestLogScene.INK_SOFT + highlight(excerpt(note, query), query, QuestLogScene.INK_SOFT))).left();
            }
            row.addListener(new ClickListener() {
                @Override
                public void clicked(InputEvent event, float x, float y) {
                    pickSearchResult(poi);
                }
            });
            searchResults.add(row).growX().row();
            TypingLabel label = Controls.newTypingLabel("[%?BLACKEN]" + poi.getDisplayName().replace("[", "[["));
            label.skipToTheEnd();
            label.setTouchable(Touchable.disabled);
            table.addActor(label);
            searchLabels.add(label);
        }
        sizeToCells(searchResults, searchBox.getWidth());
        searchResults.setPosition(searchBox.getX() + (searchBox.getWidth() - searchResults.getWidth()) / 2, searchBox.getY() - 2 - searchResults.getHeight());
        ui.addActor(searchResults);
        table.addActor(searchTag);
        selectSearchResult(0);
    }

    private void selectSearchResult(int selected) {
        searchIndex = selected;
        for (int i = 0; i < searchMatches.size(); i++) {
            ((Table) searchResults.getCells().get(i).getActor()).setBackground(i == selected ? searchShade : null);
            searchLabels.get(i).setVisible(i != selected);
        }
        PointOfInterest poi = searchMatches.get(selected);
        searchTagLabel.setText("[BLACK]" + poi.getDisplayName().replace("[", "[["));
        searchTag.pack();
        // Centres the place in the free space between the results and the bottom buttons
        float freeTop = searchResults.getY() - scroll.localToStageCoordinates(new Vector2(0, 0)).y;
        float offset = scroll.getHeight() / 2 - (BUTTON_CLEARANCE + freeTop) / 2;
        scroll.scrollTo(poiMapX(poi), poiMapY(poi) + offset, 0, 0, true, true);
    }

    private void placeSearchLabels() {
        for (int i = 0; i < searchLabels.size(); i++) {
            TypingLabel label = searchLabels.get(i);
            PointOfInterest poi = searchMatches.get(i);
            label.setPosition(poiMapX(poi) - label.getWidth() / 2, poiMapY(poi) - label.getHeight() / 2);
            if (i == searchIndex)
                searchTag.setPosition(poiMapX(poi) - searchTag.getWidth() / 2, poiMapY(poi) + 6);
        }
    }

    private void clearSearchLabels() {
        for (TypingLabel label : searchLabels)
            label.remove();
        searchLabels.clear();
        searchTag.remove();
    }

    // Matches char by char, because toLowerCase can change a string's length and shift every index after it
    private static int indexOfIgnoreCase(String text, String query) {
        for (int i = 0; i + query.length() <= text.length(); i++) {
            if (text.regionMatches(true, i, query, 0, query.length()))
                return i;
        }
        return -1;
    }

    // Wraps the first match in the match colour, then returns to base
    private static String highlight(String text, String query, String base) {
        int at = indexOfIgnoreCase(text, query);
        if (at < 0)
            return text.replace("[", "[[");
        return text.substring(0, at).replace("[", "[[") + QuestLogScene.TRACKED + text.substring(at, at + query.length()).replace("[", "[[")
                + base + text.substring(at + query.length()).replace("[", "[[");
    }

    // A window of the note around the match, so a long note keeps the result list narrow
    private static String excerpt(String note, String query) {
        final int length = 36;
        if (note.length() <= length)
            return note;
        int at = indexOfIgnoreCase(note, query);
        int start = Math.max(0, Math.min(at - 12, note.length() - length));
        int end = Math.min(note.length(), start + length);
        return (start > 0 ? "…" : "") + note.substring(start, end) + (end < note.length() ? "…" : "");
    }

    private void placePlayerArrow() {
        Vector2 player = miniMapPlayer.localToStageCoordinates(new Vector2(miniMapPlayer.getWidth() / 2, miniMapPlayer.getHeight() / 2));
        Vector2 origin = scroll.localToStageCoordinates(new Vector2(0, 0));
        float w = scroll.getWidth(), h = scroll.getHeight();
        if (player.x >= origin.x && player.x <= origin.x + w && player.y >= origin.y && player.y <= origin.y + h) {
            playerArrow.setVisible(false);
            return;
        }
        // The chevron is drawn 24 units out from the actor's position
        float halfW = w / 2 - 10 - 24, halfH = h / 2 - BUTTON_CLEARANCE - 24;
        float cx = origin.x + w / 2, cy = origin.y + h / 2;
        Vector2 direction = new Vector2(player.x - cx, player.y - cy);
        float t = Math.min(halfW / Math.abs(direction.x), halfH / Math.abs(direction.y));
        playerArrow.setPosition(cx + direction.x * t, cy + direction.y * t);
        playerArrow.navTargetAngle = direction.angleDeg();
        playerArrow.setVisible(true);
    }

    @Override
    public void act(float delta) {
        super.act(delta);
        if (tooltipPinned) {
            Vector2 anchor = table.localToStageCoordinates(new Vector2(poiMapX(tooltipPoi), poiMapY(tooltipPoi)));
            placeTooltip(anchor.x, anchor.y);
        }
        placeSearchLabels();
        placePlayerArrow();
    }

    @Override
    public boolean keyPressed(int keycode) {
        // Map buttons fire on key release, so swallow the release of any key pressed while a POI is selected or a search is open
        if (tooltipPinned || isTypingSearch())
            swallowKeyUp.add(keycode);
        if (isTypingSearch()) {
            if (KeyBinding.Back.isPressed(keycode))
                closeSearch(true);
            // W and S type into the field
            else if (!searchMatches.isEmpty() && KeyBinding.Up.isPressed(keycode, keycode != Input.Keys.W))
                selectSearchResult((searchIndex + searchMatches.size() - 1) % searchMatches.size());
            else if (!searchMatches.isEmpty() && KeyBinding.Down.isPressed(keycode, keycode != Input.Keys.S))
                selectSearchResult((searchIndex + 1) % searchMatches.size());
            return true;
        }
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
        if (swallowKeyUp.remove(keycode)) {
            // Picks next frame, because Android delivers Enter's typed character after its release, and the pick focuses the note field
            if (isTypingSearch() && KeyBinding.Use.isPressed(keycode) && !searchMatches.isEmpty()) {
                PointOfInterest poi = searchMatches.get(searchIndex);
                Gdx.app.postRunnable(() -> {
                    if (isSearching())
                        pickSearchResult(poi);
                });
            }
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
        closeSearch(false);
        hideTooltip();
        swallowKeyUp.clear();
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
        ui.fitToUICanvas();
        // the pane is added in code, so it follows the layout's map element after a UI scaling change
        Actor map = ui.findActor("map");
        scroll.setSize(map.getWidth(), map.getHeight());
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
