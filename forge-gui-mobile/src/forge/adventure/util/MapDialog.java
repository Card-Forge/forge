package forge.adventure.util;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.audio.Music;
import com.badlogic.gdx.files.FileHandle;
import com.badlogic.gdx.graphics.g2d.Sprite;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.Group;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.ui.Dialog;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.utils.ChangeListener;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Timer;
import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TypingAdapter;
import com.github.tommyettinger.textra.TypingLabel;
import forge.Forge;
import forge.adventure.character.CharacterSprite;
import forge.adventure.character.EnemySprite;
import forge.adventure.data.AdventureQuestData;
import forge.adventure.data.DialogData;
import forge.adventure.data.RewardData;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.scene.TileMapScene;
import forge.adventure.stage.GameHUD;
import forge.adventure.scene.RewardScene;
import forge.adventure.stage.MapStage;
import forge.adventure.world.WorldSave;
import forge.card.ColorSet;
import forge.localinstance.properties.ForgePreferences;
import forge.model.FModel;
import forge.util.Localizer;
import org.apache.commons.lang3.tuple.Pair;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.function.Predicate;

/**
 * MapDialog
 * Implements a dialogue/event tree for dialogs.
 */

public class MapDialog {

    private final MapStage stage;
    private Array<DialogData> data;
    private final int parentID;
    private final static float WIDTH = 250f;
    public String questAccepted = "";
    private final String blockedGateText = "YOU ARE NOT WORTHY, BEGONE!";
    static private final String defaultJSON = "[\n" +
            "  {\n" +
            //"    \"effect\":[],\n" +
            "    \"name\":\"Error\",\n" +
            "    \"text\":\"This is a fallback dialog.\\nPlease check Forge logs for errors.\",\n" +
            "    \"condition\":[],\n" +
            "    \"options\":[\n" +
            "        { \"name\":\"OK\" }\n" +
            "    ]\n" +
            "  }\n" +
            "]";

    private static final HashMap<String, String> upperCaseMap = new HashMap<>(32);
    private final ClickListener skipClickListener;
    private final ChangeListener signalChangeListener;
    private float volumeFade = 1.0f;
    private int volumeFadeStepCount = 0;

    /**
     * Finds the dialogue's TypingLabel, including labels nested inside
     * scrolling containers and other Scene2D groups.
     */
    private static TypingLabel findTypingLabel(Actor actor) {
        if (actor instanceof TypingLabel label)
            return label;

        if (actor instanceof Group group) {
            for (Actor child : group.getChildren()) {
                TypingLabel label = findTypingLabel(child);
                if (label != null)
                    return label;
            }
        }

        return null;
    }

    public MapDialog(String S, MapStage stage, int parentID) {
        this(S, stage, parentID, null);
    }

    public MapDialog(String S, MapStage stage, int parentID, String sourceMapFile) {
        this.stage = stage;
        this.parentID = parentID;
        // An "issueQuest" action in a map object's dialog gives the player that quest (unless they already have it).
        this.signalChangeListener = new ChangeListener() {
            @Override
            public void changed(ChangeEvent changeEvent, Actor actor) {
                if (questAccepted == null || questAccepted.isEmpty())
                    return;
                int questID = Integer.parseInt(questAccepted);
                if (Current.player().getQuests().stream().noneMatch(q -> q.getID() == questID))
                    Current.player().addQuest(questID, false);
            }
        };
        addQuestAcceptedListener(signalChangeListener);
        this.skipClickListener = new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                if (event.getListenerActor() instanceof Dialog d) {
                    TypingLabel label = findTypingLabel(d.getContentTable());
                    if (label != null)
                        label.skipToTheEnd();
                }
                super.clicked(event, x, y);
            }
        };

        try {
            if (S == null || S.isEmpty()) {
                System.err.print("Dialog error. Dialog property is empty.\n");
                this.data = JSONStringLoader.parse(Array.class, DialogData.class, defaultJSON, defaultJSON);
                return;
            }
            this.data = JSONStringLoader.parse(Array.class, DialogData.class, S, defaultJSON);
        } catch (Exception exception) {
            exception.printStackTrace();
        }
    }

    public MapDialog(DialogData prebuiltDialog, MapStage stage, int parentID, AdventureQuestData prebuiltQuestData) {
        this.stage = stage;
        this.parentID = parentID;
        this.skipClickListener = new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                if (event.getListenerActor() instanceof Dialog d) {
                    TypingLabel label = findTypingLabel(d.getContentTable());
                    if (label != null)
                        label.skipToTheEnd();
                }
                super.clicked(event, x, y);
            }
        };

        this.signalChangeListener = new ChangeListener() {
            @Override
            public void changed(ChangeEvent changeEvent, Actor actor) {
                if (prebuiltQuestData != null && questAccepted != null && !questAccepted.isEmpty() && Integer.parseInt(questAccepted) == prebuiltQuestData.getID()) {
                    Current.player().addQuest(prebuiltQuestData, false);
                } else {
                    Current.player().addQuest(questAccepted, false);
                }
            }
        };

        try {
            if (prebuiltDialog == null) {
                System.err.print("Dialog error. Dialog provided is null.\n");
                this.data = JSONStringLoader.parse(Array.class, DialogData.class, defaultJSON, defaultJSON);
                return;
            }
            this.data = new Array<>();
            this.data.add(prebuiltDialog);
            addQuestAcceptedListener(signalChangeListener);
        } catch (Exception exception) {
            exception.printStackTrace();
        }
    }

    Pair<FileHandle, Music> audio = null;

    void unload() {
        if (audio != null) {
            audio.getRight().setOnCompletionListener(null);
            audio.getRight().stop();
            Forge.getAssets().manager().unload(audio.getLeft().path());
            audio = null;
        }
    }

    void disposeAudio() {
        disposeAudio(false);
    }

    void disposeAudio(boolean fadeout) {
        if (fadeout && audio != null) {
            this.volumeFade = 1.0f;
            this.volumeFadeStepCount = 10;

            Timer.schedule(new Timer.Task() {
                @Override
                public void run() {
                    volumeFadeStepCount--;
                    volumeFade -= 0.1f;
                    if (volumeFade < 0.1f) {
                        volumeFade = 0.1f;
                    }

                    if (audio != null) {
                        audio.getRight().setVolume(volumeFade);
                        if (volumeFadeStepCount <= 0) {
                            unload();
                            this.cancel(); // Terminate the recurring timer safely
                        }
                    } else {
                        this.cancel();
                    }
                }
            }, 0.1f, 0.1f, 10);
        } else {
            unload();
        }
    }

    private boolean loadDialog(DialogData dialog) { //Displays a dialog with dialogue and possible choices.
        setEffects(dialog.action);
        if (dialog.options.length == 0 && dialog.text.isEmpty() && dialog.action.length > 0){
            stage.hideDialog();
            emitDialogFinished();
            return false; //Allows for use of empty dialogs as area-based effect triggers
        }

        Dialog D = stage.getDialog();
        Localizer L = Forge.getLocalizer();
        D.getTitleTable().clear();
        D.getContentTable().clear();
        D.getButtonTable().clear(); //Clear tables to start fresh.
        D.clearListeners();
        Sprite sprite = null;

        Actor actor = stage.getByID(parentID);
        if (actor instanceof CharacterSprite && !dialog.narrator)
            sprite = ((CharacterSprite) actor).getAvatar();
        String text; //Check for localized string (locname), otherwise print text.
        if (dialog.loctext != null && !dialog.loctext.isEmpty()) text = L.getMessageorUseDefault(dialog.loctext, dialog.text);
        else text = dialog.text;
        disposeAudio();
        if (dialog.voiceFile != null) {
            FileHandle file = Gdx.files.absolute(Config.instance().getFilePath(dialog.voiceFile));
            if (file.exists()) {
                Music voice = Forge.getAssets().getMusic(file);
                if (voice != null) {
                    audio = Pair.of(file, voice);
                }
            }
            if (audio != null) {
                int vol = FModel.getPreferences().getPrefInt(ForgePreferences.FPref.UI_VOL_MUSIC);
                if (vol > 0) {
                    fadeOut();
                    audio.getRight().setOnCompletionListener(music -> fadeIn());
                    audio.getRight().play();
                }
            } else {
                fadeIn();
            }
        } else {
            fadeIn();
        }
        // Only used by castle though this should be controlled by map creator as dialog option but no one has updated it in ages
        boolean blockedGate;
        if (blockedGateText.equalsIgnoreCase(text))
            blockedGate = true;
        else {
            blockedGate = false;
        }
        TypingLabel A = Controls.newTypingLabel(text);
        A.setWrap(true);
        Array<TextraButton> buttons = new Array<>();
        A.setTypingListener(new TypingAdapter() {
            @Override
            public void end() {
                float delay = 0.09f;
                for (TextraButton button : buttons) {
                    Timer.schedule(new Timer.Task() {
                        @Override
                        public void run() {
                            button.setVisible(true);
                        }
                    }, delay);
                    delay += 0.10f;
                }
            }
        });
        float width;
        if (sprite != null) {
            if (actor instanceof EnemySprite && !((EnemySprite) actor).hidden) {
                String name = actor.getName();
                TypingLabel label =  Controls.newTypingLabel("[%?BLACKEN]-" + name + "-");
                label.skipToTheEnd();
                D.getTitleTable().add(label).left().expand();
            }
            D.getContentTable().add(new Image(sprite)).width(30).height(30).top();
            width = WIDTH - 30;
        } else {
            width = WIDTH;
        }
        if (dialog.options != null) {
            int i = 0;
            for (DialogData option : dialog.options) {
                if (isConditionOk(option.condition)) {
                    String name; //Get localized label if present.
                    if (option.locname != null && !option.locname.isEmpty()) name = L.getMessageorUseDefault(option.locname, option.name);
                    else name = option.name;
                    TextraButton B;
                    if (option.isDisabled) {
                        B = Controls.newTextButton(name);
                        B.setDisabled(true);
                    } else {
                        B = Controls.newTextButton(name, () -> {
                            loadDialog(option);
                            if (blockedGate) {
                                // TODO: Add support for extra dialog actions and maybe animated bounce back..
                                stage.getPlayerSprite().moveBy(0f, -stage.getPlayerSprite().getHeight());
                            }
                        });
                    }
                    B.getTextraLabel().setWrap(true); //We want this to wrap in case it's a wordy choice.
                    buttons.add(B);
                    B.setVisible(false);
                    D.getButtonTable().add(B).width(WIDTH - 10); //The button table also returns a Cell when adding.
                    //TODO: Reducing the space a tiny bit could help. But should be fine as long as there aren't more than 4-5 options.
                    D.getButtonTable().row(); //Add a row. Tried to allow a few per row but it was a bit erratic.
                    i++;
                    B.setDisabled(option.isDisabled);
                }
            }
            D.addListener(skipClickListener);
            if (i == 0) {
                stage.hideDialog();
                emitDialogFinished();
                return false;
            }
            else{
                stage.addScrollingText(A, width);
                stage.showDialog();
                return true;
            }
        } else {
            stage.hideDialog();
            return false;
        }
    }

    protected List<ChangeListener> dialogCompleteList = new ArrayList<>();
    protected List<ChangeListener> questAcceptedList = new ArrayList<>();
    public void addDialogCompleteListener(ChangeListener listener) {
        dialogCompleteList.add(listener);
    }
    public void addQuestAcceptedListener(ChangeListener listener){
        questAcceptedList.add(listener);
    }

    private void emitDialogFinished(){
        if (dialogCompleteList != null && dialogCompleteList.size() > 0) {
            ChangeListener.ChangeEvent evt = new ChangeListener.ChangeEvent();
            for (ChangeListener listener : dialogCompleteList) {
                listener.changed(evt, null);
            }
        }
    }

    private void emitQuestAccepted(){
        if (questAcceptedList != null && questAcceptedList.size() > 0) {
            ChangeListener.ChangeEvent evt = new ChangeListener.ChangeEvent();
            for (ChangeListener listener : questAcceptedList) {
                listener.changed(evt, null);
            }
        }
    }

    void fadeIn() {
        disposeAudio(true);
        GameHUD.getInstance().fadeIn();
    }

    void fadeOut() {
        GameHUD.getInstance().fadeOut();
    }

    public boolean activate() { //Method for actors to show their dialogues.
        boolean dialogShown = false;
        for (DialogData dialog : data) {
            if (isConditionOk(dialog.condition)) {
                if (loadDialog(dialog))
                    dialogShown = true;
            }
        }
        return dialogShown;
    }

    void setEffects(DialogData.ActionData[] data) {
        if (data == null) return;
        for (DialogData.ActionData E : data) {
            if (E == null){
                continue;
            }
            if (E.removeItem != null&& (!E.removeItem.isEmpty())) { //Removes an item from the player's inventory.
                Current.player().removeItem(E.removeItem);
            }
            if (E.addItem != null&& (!E.addItem.isEmpty())) { //Gives an item to the player.
                Current.player().addItem(E.addItem);
            }
            if (E.addLife != 0) { //Gives (positive or negative) life to the player. Cannot go over max health.
                Current.player().heal(E.addLife);
            }
            if (E.addGold != 0) { //Gives (positive or negative) gold to the player.
                if (E.addGold > 0) Current.player().giveGold(E.addGold);
                else Current.player().takeGold(-E.addGold);
            }
            if (E.addShards != 0) { //Gives (positive or negative) mana shards to the player.
                if (E.addShards > 0) Current.player().addShards(E.addShards);
                else Current.player().takeShards(-E.addShards);
            }
            if (E.addMapReputation != 0) {
                if (E.POIReference != null && !E.POIReference.isEmpty()) {
                    if(E.POIReference.contains("$")) {
                        // When this happens, we have a quest with a poi reference that failed to store the target in saved poi tokens
                        if(TileMapScene.instance().rootPoint == null) {
                            // This previously caused an exception because the rootPoint reflects the last POI visited.
                            // If the save file was loaded and the quest is completed, and we don't have the poi token,
                            // getting the changes assumes the root point as where to apply the reputation. In
                            // actuality, we should not, so we basically should do nothing because we are going to just
                            // generate a new poi with the replacement token name if we fix that issue.
                        } else {
                            // In this case, we can follow the previous path to grant reputation to the last place
                            // visited, so the player gets *something* for reputation, however erroneously.
                            stage.getChanges().addMapReputation(E.addMapReputation);
                        }
                    } else {
                        WorldSave.getCurrentSave().getPointOfInterestChanges(E.POIReference).addMapReputation(E.addMapReputation);
                    }
                } else {
                    stage.getChanges().addMapReputation(E.addMapReputation);
                }
            }
            if (E.deleteMapObject != 0) { //Removes a dummy object from the map.
                if (E.deleteMapObject < 0) stage.deleteObject(parentID);
                else stage.deleteObject(E.deleteMapObject);
            }
            if (E.activateMapObject != 0){
                stage.activateMapObject(E.activateMapObject);
            }
            if (E.battleWithActorID != 0) { //Starts a battle with the given enemy ID.
                if (E.battleWithActorID < 0) stage.beginDuel(stage.getEnemyByID(parentID));
                else stage.beginDuel(stage.getEnemyByID(E.battleWithActorID));
            }
            if (E.giveBlessing != null) { //Gives a blessing for your next battle.
                Current.player().addBlessing(E.giveBlessing);
            }
            if (E.setColorIdentity != null && !E.setColorIdentity.isEmpty()) { //Sets color identity (use sparingly)
                Current.player().setColorIdentity(E.setColorIdentity);
            }
            if (E.setCharacterFlag != null && !E.setCharacterFlag.key.isEmpty()) { //Set a quest to given value.
                Current.player().setCharacterFlag(E.setCharacterFlag.key, E.setCharacterFlag.val);
            }
            if (E.advanceCharacterFlag != null && !E.advanceCharacterFlag.isEmpty()) { //Increase a given quest flag by 1.
                Current.player().advanceCharacterFlag(E.advanceCharacterFlag);
            }
            if (E.setQuestFlag != null && !E.setQuestFlag.key.isEmpty()) { //Set a quest to given value.
                Current.player().setQuestFlag(E.setQuestFlag.key, E.setQuestFlag.val);
            }
            if (E.advanceQuestFlag != null && !E.advanceQuestFlag.isEmpty()) { //Increase a given quest flag by 1.
                Current.player().advanceQuestFlag(E.advanceQuestFlag);
            }
            if (E.setMapFlag != null && !E.setMapFlag.key.isEmpty()) { //Set a local quest to given value.
                stage.setQuestFlag(E.setMapFlag.key, E.setMapFlag.val);
            }
            if (E.advanceMapFlag != null && !E.advanceMapFlag.isEmpty()) { //Increase a given local quest flag by 1.
                stage.advanceQuestFlag(E.advanceMapFlag);
            }
            if (E.setEffect != null) { //Replace current effects.
                EnemySprite EN = stage.getEnemyByID(parentID);
                EN.effect = E.setEffect;
            }
            if (E.grantRewards != null && E.grantRewards.length > 0) {
                Array<Reward> ret = new Array<Reward>();
                for(RewardData rdata:E.grantRewards) {
                    ret.addAll(rdata.generate(false, true));
                }
                RewardScene.instance().loadRewards(ret, RewardScene.Type.QuestReward, null);
                Forge.switchScene(RewardScene.instance());
            }
            if (E.grantRewardsChoice != null && E.grantRewardsChoice.length > 0) {
               Array<Reward> ret = new Array<Reward>();
               for(RewardData rdata:E.grantRewardsChoice) {
                   ret.addAll(rdata.generate(false, true));
               }
               RewardScene.instance().loadSelectableRewards(ret, RewardScene.Type.RewardChoice, 1);
               Forge.switchScene(RewardScene.instance());
            }
            if (E.issueQuest != null && (!E.issueQuest.isEmpty())) {
                questAccepted = E.issueQuest;
                emitQuestAccepted();
            }
        }
    }

    public boolean canShow() {
        if (data == null) return false;
        for (DialogData dialog : data) {
            if (isConditionOk(dialog.condition)) {
                return true;
            }
        }
        return false;
    }

    /** True when this dialogue shows in place of a duel right now, and no branch of it fights or removes its own actor. */
    public boolean isTalkOnly() {
        return canShow() && !anyBranch(data, branch -> anyAction(branch,
                action -> isSelf(action.battleWithActorID, parentID) || isSelf(action.deleteMapObject, parentID)));
    }

    public boolean removesSelf() {
        return anyBranch(data, branch -> anyAction(branch, action -> isSelf(action.deleteMapObject, parentID)));
    }

    /** True when some branch of a map object's dialogue gives loot at no cost and removes the object. Paid stock is a shop, not loot. */
    public static boolean isFreeLoot(String json, int objectID) {
        Array<DialogData> dialogs = JSONStringLoader.parse(Array.class, DialogData.class, json, "[]");
        return anyBranch(dialogs, branch -> anyAction(branch, MapDialog::givesLoot)
                && anyAction(branch, action -> isSelf(action.deleteMapObject, objectID))
                && !anyAction(branch, MapDialog::costsSomething));
    }

    private static boolean givesLoot(DialogData.ActionData action) {
        return action.addItem != null && !action.addItem.isEmpty() || action.addGold > 0 || action.addShards > 0
                || action.grantRewards != null && action.grantRewards.length > 0
                || action.grantRewardsChoice != null && action.grantRewardsChoice.length > 0;
    }

    private static boolean costsSomething(DialogData.ActionData action) {
        return action.addGold < 0 || action.addShards < 0 || action.removeItem != null && !action.removeItem.isEmpty();
    }

    private static boolean anyBranch(Iterable<DialogData> dialogs, Predicate<DialogData> test) {
        if (dialogs == null) return false;
        for (DialogData dialog : dialogs) {
            if (test.test(dialog) || dialog.options != null && anyBranch(Arrays.asList(dialog.options), test))
                return true;
        }
        return false;
    }

    private static boolean anyAction(DialogData dialog, Predicate<DialogData.ActionData> test) {
        if (dialog.action == null) return false;
        for (DialogData.ActionData action : dialog.action) {
            if (action != null && test.test(action))
                return true;
        }
        return false;
    }

    private static boolean isSelf(int actorID, int ownerID) {
        return actorID < 0 || actorID == ownerID;
    }

    public boolean isConditionOk(DialogData.ConditionData[] data) {
        if (data == null) return true;
        AdventurePlayer player = Current.player();
        for (DialogData.ConditionData condition : data) {
            //TODO:Check for card in inventory.
            if (condition.item != null && !condition.item.isEmpty()) { //Check for an item in player's inventory.
                if (!player.hasItem(condition.item)) {
                    if (!condition.not) return false; //Only return on a false.
                } else if (condition.not) return false;
            }
            if (condition.colorIdentity != null && !condition.colorIdentity.isEmpty()) { //Check for player's color ID.
                if (player.getColorIdentity().hasAllColors(ColorSet.fromNames(condition.colorIdentity.toCharArray()).getColor())) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
            if (condition.hasGold != 0) { //Check for at least X gold.
                if (player.getGold() < condition.hasGold) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
            if (condition.hasShards != 0) { //Check for at least X gold.
                if (player.getShards() < condition.hasShards) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
            if (condition.hasLife != 0) { //Check for at least X life..
                if (player.getLife() < condition.hasLife + 1) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
            if (condition.hasMapReputation != Integer.MIN_VALUE){ //Check for at least X reputation.
                if ( stage.getChanges().getMapReputation() < condition.hasMapReputation + 1) {
                    if (!condition.not) return false;
                } else if(condition.not) return false;
            }
            if (condition.hasBlessing != null && !condition.hasBlessing.isEmpty()){ //Check for a named blessing.
                if(!player.hasBlessing(condition.hasBlessing)){
                   if(!condition.not) return false;
                } else if(condition.not) return false;
            }
            if (condition.actorID != 0) { //Check for actor ID.
                if (!stage.lookForID(condition.actorID)) {
                    if (!condition.not) return false; //Same as above.
                } else if (condition.not) return false;
            }
            if (condition.getCharacterFlag != null) {
                String key = condition.getCharacterFlag.key;
                String cond = condition.getCharacterFlag.op;
                int val = condition.getCharacterFlag.val;
                int QF = player.getCharacterFlag(key);
                if (!player.checkCharacterFlag(key)) return false; //If the quest is not ongoing, stop.
                if (!checkFlagCondition(QF, cond, val)) {
                    if (!condition.not) return false;
                } else {
                    if (condition.not) return false;
                }
            }
            if (condition.checkCharacterFlag != null && !condition.checkCharacterFlag.isEmpty()) {
                if (!player.checkCharacterFlag(condition.checkCharacterFlag)) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
            if (condition.getQuestFlag != null) {
                String key = condition.getQuestFlag.key;
                String cond = condition.getQuestFlag.op;
                int val = condition.getQuestFlag.val;
                int QF = player.getQuestFlag(key);
                if (!player.checkQuestFlag(key)) return false; //If the quest is not ongoing, stop.
                if (!checkFlagCondition(QF, cond, val)) {
                    if (!condition.not) return false;
                } else {
                    if (condition.not) return false;
                }
            }
            if (condition.checkQuestFlag != null && !condition.checkQuestFlag.isEmpty()) {
                if (!player.checkQuestFlag(condition.checkQuestFlag)) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
            if (condition.getMapFlag != null) {
                String key = condition.getMapFlag.key;
                String cond = condition.getMapFlag.op;
                int val = condition.getMapFlag.val;
                int QF = stage.getQuestFlag(key);
                if (!stage.checkQuestFlag(key)) return false; //If the quest is not ongoing, stop.
                if (!checkFlagCondition(QF, cond, val)) {
                    if (!condition.not) return false;
                } else {
                    if (condition.not) return false;
                }
            }
            if (condition.checkMapFlag != null && !condition.checkMapFlag.isEmpty()) {
                if (!stage.checkQuestFlag(condition.checkMapFlag)) {
                    if (!condition.not) return false;
                } else if (condition.not) return false;
            }
        }
        return true;
    }

    public static boolean checkFlagCondition(int flag, String condition, int value) {
        if (condition == null) return false;

        String upperCondition = upperCaseMap.get(condition);
        if (upperCondition == null) {
            upperCondition = condition.toUpperCase();
            upperCaseMap.put(condition, upperCondition);
        }

        switch (upperCondition) {
            case "EQUALS":
            case "EQUAL":
            case "=":
                return flag == value;
            case "NOTEQUAL":
            case "!=":
                return flag != value;
            case "LESSTHAN":
            case "<":
                return flag < value;
            case "MORETHAN":
            case ">":
                return flag > value;
            case "LE_THAN":
            case "<=":
                return flag <= value;
            case "ME_THAN":
            case ">=":
                return flag >= value;
            default:
                return false;
        }
    }
}
