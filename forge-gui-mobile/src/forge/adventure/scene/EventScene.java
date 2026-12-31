package forge.adventure.scene;

import com.badlogic.gdx.graphics.Color;
import com.badlogic.gdx.graphics.g2d.TextureRegion;
import com.badlogic.gdx.scenes.scene2d.Actor;
import com.badlogic.gdx.scenes.scene2d.InputEvent;
import com.badlogic.gdx.scenes.scene2d.ui.Image;
import com.badlogic.gdx.scenes.scene2d.ui.ScrollPane;
import com.badlogic.gdx.scenes.scene2d.ui.Table;
import com.badlogic.gdx.scenes.scene2d.ui.Window;
import com.badlogic.gdx.scenes.scene2d.utils.ClickListener;
import com.badlogic.gdx.utils.Align;
import com.badlogic.gdx.utils.Array;
import com.badlogic.gdx.utils.Scaling;
import com.github.tommyettinger.textra.TextraButton;
import com.github.tommyettinger.textra.TextraLabel;
import com.github.tommyettinger.textra.TypingLabel;
import forge.Forge;
import forge.adventure.character.EnemySprite;
import forge.adventure.data.AdventureEventData;
import forge.adventure.data.DialogData;
import forge.adventure.player.AdventurePlayer;
import forge.adventure.pointofintrest.PointOfInterestChanges;
import forge.adventure.stage.GameHUD;
import forge.adventure.stage.IAfterMatch;
import forge.adventure.stage.MapStage;
import forge.adventure.stage.WorldStage;
import forge.adventure.util.AdventureEventController;
import forge.adventure.util.Config;
import forge.adventure.util.Controls;
import forge.adventure.util.Current;
import forge.adventure.world.WorldSave;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.gamemodes.limited.LimitedDeckEvaluator;
import forge.gamemodes.tournament.Tournament;
import forge.gamemodes.tournament.TournamentView;
import forge.gamemodes.tournament.system.TournamentPairing;
import forge.gui.FThreads;
import forge.screens.TransitionScreen;
import forge.sound.SoundEffectType;
import forge.sound.SoundSystem;
import forge.util.Localizer;
import forge.util.ScreenUtil;

import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static forge.adventure.util.AdventureEventController.EventStatus.*;

public class EventScene extends MenuScene implements IAfterMatch {
    TextraLabel money, shards;
    TextraButton advance, back, editDeck, nextPage, previousPage, reroll;
    private Table scrollContainer;
    private float rerollLift, rerollJoinDrop, rerollJoinWiden;
    private boolean rerollLayout;
    ScrollPane scroller;
    Table root, headerTable, metaDraftTable;
    int pageIndex = 0;
    Scene lastGameScene;

    Table[] eventPages;

    static AdventureEventData currentEvent;
    static PointOfInterestChanges changes;

    private Array<DialogData> entryDialog;

    private int packsSelected = 0; //Used for meta drafts, booster drafts will use existing logic.

    private EventScene() {
        super(Forge.isLandscapeMode() ? "ui/event.json" : "ui/event_portrait.json");
        Localizer localizer = Forge.getLocalizer();
        // TODO: Add translation
        float townPriceModifier = changes == null ? 1f : changes.getTownPriceModifier();
        DialogData introDialog = new DialogData();
        introDialog.text = "Enter this event?";
        DialogData enterWithCoin = new DialogData();

        DialogData enterWithShards = new DialogData();
        enterWithShards.name = String.format("Spend %d [+shards]", Math.round(currentEvent.eventRules.shardsToEnter * townPriceModifier));
        DialogData enterWithGold = new DialogData();
        enterWithGold.name = String.format("Spend %d [+gold]", Math.round(currentEvent.eventRules.goldToEnter * townPriceModifier));

        DialogData.ConditionData hasGold = new DialogData.ConditionData();
        hasGold.hasGold = Math.round(currentEvent.eventRules.goldToEnter * townPriceModifier);
        enterWithGold.condition = new DialogData.ConditionData[]{hasGold};

        DialogData.ConditionData hasShards = new DialogData.ConditionData();
        hasShards.hasShards = Math.round(currentEvent.eventRules.shardsToEnter * townPriceModifier);
        enterWithShards.condition = new DialogData.ConditionData[]{hasShards};

        if (currentEvent.eventRules.acceptsChallengeCoin) {
            enterWithCoin.name = localizer.getMessage("advRedeemChallengeCoin");

            DialogData.ConditionData hasCoin = new DialogData.ConditionData();
            hasCoin.item = "Challenge Coin";
            enterWithCoin.condition = new DialogData.ConditionData[]{hasCoin};

            DialogData.ActionData giveCoin = new DialogData.ActionData();
            giveCoin.removeItem = hasCoin.item;
            enterWithCoin.action = new DialogData.ActionData[]{giveCoin};
        } else if (currentEvent.eventRules.acceptsSilverChallengeCoin) {
            enterWithCoin.name = localizer.getMessage("advRedeemSilverChallengeCoin");
            DialogData.ConditionData hasCoin = new DialogData.ConditionData();
            hasCoin.item = "Silver Challenge Coin";
            enterWithCoin.condition = new DialogData.ConditionData[]{hasCoin};

            DialogData.ActionData giveCoin = new DialogData.ActionData();
            giveCoin.removeItem = hasCoin.item;
            enterWithCoin.action = new DialogData.ActionData[]{giveCoin};
        } else if (currentEvent.eventRules.acceptsBronzeChallengeCoin) {
            enterWithCoin.name = localizer.getMessage("advRedeemBronzeChallengeCoin");
            DialogData.ConditionData hasCoin = new DialogData.ConditionData();
            hasCoin.item = "Bronze Challenge Coin";
            enterWithCoin.condition = new DialogData.ConditionData[]{hasCoin};

            DialogData.ActionData giveCoin = new DialogData.ActionData();
            giveCoin.removeItem = hasCoin.item;
            enterWithCoin.action = new DialogData.ActionData[]{giveCoin};

        } else {
            DialogData.ConditionData alwaysFalse = new DialogData.ConditionData();
            alwaysFalse.item = "NonexistentItem";
            enterWithCoin.condition = new DialogData.ConditionData[]{alwaysFalse};
        }

        DialogData.ActionData spendGold = new DialogData.ActionData();
        spendGold.addGold = -Math.round(currentEvent.eventRules.goldToEnter * townPriceModifier);
        enterWithGold.action = new DialogData.ActionData[]{spendGold};

        DialogData.ActionData spendShards = new DialogData.ActionData();
        spendShards.addShards = -Math.round(currentEvent.eventRules.shardsToEnter * townPriceModifier);
        enterWithShards.action = new DialogData.ActionData[]{spendShards};


        DialogData decline = new DialogData();
        //todo: add translation
        decline.name = "Do not enter event";

        enterWithCoin.callback = (result) -> {
            currentEvent.eventStatus = AdventureEventController.EventStatus.Entered;
            refresh();
        };
        enterWithShards.callback = (result) -> {
            currentEvent.eventStatus = AdventureEventController.EventStatus.Entered;
            refresh();
        };
        enterWithGold.callback = (result) -> {
            currentEvent.eventStatus = AdventureEventController.EventStatus.Entered;
            refresh();
        };

        introDialog.options = new DialogData[4];
        introDialog.options[0] = enterWithCoin;
        introDialog.options[1] = enterWithShards;
        introDialog.options[2] = enterWithGold;
        introDialog.options[3] = decline;

        entryDialog = new Array<>();
        entryDialog.add(introDialog);

        TypingLabel blessingScroll = Controls.newTypingLabel("[BLACK]" + currentEvent.getDescription(changes));
        blessingScroll.skipToTheEnd();
        blessingScroll.setAlignment(Align.topLeft);
        blessingScroll.setWrap(true);

        ui.onButtonPress("return", EventScene.this::back);
        ui.onButtonPress("advance", EventScene.this::advance);
        ui.onButtonPress("editDeck", EventScene.this::editDeck);

        back = ui.findActor("return");
        advance = ui.findActor("advance");
        nextPage = ui.findActor("nextPage");
        nextPage.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                if (nextPage.isDisabled())
                    return;
                nextPage(false);
            }
        });

        previousPage = ui.findActor("previousPage");
        previousPage.addListener(new ClickListener() {
            @Override
            public void clicked(InputEvent event, float x, float y) {
                if (previousPage.isDisabled())
                    return;
                nextPage(true);
            }
        });

        editDeck = ui.findActor("editDeck");

        ui.onButtonPress("reroll", EventScene.this::reroll);
        reroll = ui.findActor("reroll");
        if (reroll != null) {
            rerollLift = reroll.getY() - back.getY();
            rerollJoinDrop = advance.getY() - (reroll.getY() - 4 - advance.getHeight());
            rerollJoinWiden = back.getRight() - advance.getRight();
        }

        Window window = ui.findActor("scrollWindow");
        root = ui.findActor("enemies");


        Window header = ui.findActor("header");
        header.toFront();
        headerTable = new Table(Controls.getSkin());
        headerTable.add("Event Standings").expand();
        header.add(headerTable).expand();

        ScrollPane blessing = ui.findActor("blessingInfo");
        blessing.setActor(blessingScroll);
        blessingScroll.setWidth(blessing.getWidth() - 5);
        blessing.layout();
        if (blessingScroll.getHeight() > blessing.getHeight()) {
            Color ink = new Color(0.12f, 0.11f, 0.09f, 1);
            blessing.setStyle(RewardScene.thinScrollBarStyle(ink));
            blessing.setFadeScrollBars(false);
            blessing.setScrollingDisabled(true, false);
            Table padded = new Table();
            padded.add(blessingScroll).growX().top().padRight(6);
            blessing.setActor(padded);
            // the bar sits 12 below the page's top and 8 in from its thin right edge, and the arrow on the page below the text
            Actor page = ui.findActor("stats");
            RewardScene.MoreArrow arrow = new RewardScene.MoreArrow(blessing);
            arrow.setColor(ink);
            float bottom = page.getY() + 8 + arrow.getHeight() + 4;
            blessing.setBounds(blessing.getX(), bottom, page.getRight() - 8 - blessing.getX(), page.getTop() - 12 - bottom);
            arrow.setPosition(blessing.getX() + (blessing.getWidth() - arrow.getWidth()) / 2, page.getY() + 8);
            blessing.layout();
            blessing.getParent().addActor(arrow);
        }
        window.add(root);

        metaDraftTable = ui.findActor("metaDraftTable");
        root.add(metaDraftTable);
        metaDraftTable.setVisible(false);

        refresh();
    }

    private void refresh() {
        if (metaDraftTable.isVisible()) {
            scrollContainer = metaDraftTable;
            headerTable.clear();
            //todo: add translation
            headerTable.add("Pack Selection");

            if (currentEvent.eventStatus == Entered) {
                loadMetaDraft();
            }

        } else {
            scrollContainer = new Table(Controls.getSkin());
            scrollContainer.row();

            Tournament tournament = currentEvent.tournament();
            TournamentView view = tournament == null ? null : tournament.view();
            List<Integer> order = view == null ? IntStream.range(0, currentEvent.participants.length).boxed().collect(Collectors.toList())
                    : view.standings().stream().map(TournamentView.Standing::entrant).collect(Collectors.toList());
            for (int entrant : order) {
                AdventureEventData.AdventureEventParticipant participant = currentEvent.participant(entrant);
                Image avatar = participant.getAvatar();
                avatar.setScaling(Scaling.stretch);
                scrollContainer.add(avatar).pad(5).size(16).fillY();
                scrollContainer.add().width(16);

                boolean out = currentEvent.eventStatus == Started && view.entrants().get(entrant).out();
                TextraLabel participantName = Controls.newTextraLabel((out ? "[RED]" : "") + participant.getName());
                participantName.setWrap(true);

                scrollContainer.add(participantName).fillX().pad(5).width(120);
                scrollContainer.add().width(16);
                scrollContainer.add(record(view, entrant)).pad(5);
                scrollContainer.row();
            }

            int rounds = currentEvent.rounds();
            eventPages = new Table[rounds + 1];
            eventPages[0] = scrollContainer;
            for (int i = 0; i < rounds; i++) {

                Table round = new Table(Controls.getSkin());
                round.row();

                List<TournamentView.Match> matches = view == null ? List.of() : view.schedule().get(i);

                if (matches.isEmpty()) {
                    round.add(Controls.newTextraLabel(Forge.getLocalizer().getMessage("advPairingsNotGenerated")));
                } else {
                    Table roundScrollContainer = new Table(Controls.getSkin());
                    for (TournamentView.Match match : matches) {
                        AdventureEventData.AdventureEventParticipant p1 = currentEvent.participant(match.players().get(0));
                        AdventureEventData.AdventureEventParticipant p2 = match.players().size() < 2 ? null : currentEvent.participant(match.players().get(1));

                        Table p1Table = new Table(Controls.getSkin());

                        Image p1Avatar = p1.getAvatar();
                        p1Avatar.setScaling(Scaling.stretch);

                        p1Table.add(p1Avatar).pad(5).size(16).fillY().top();
                        String color = match.winner() == 0 ? "[GREEN]" : match.winner() == 1 ? "[RED]" : "";
                        TypingLabel p1Name = Controls.newTypingLabel(color + p1.getName());
                        p1Name.skipToTheEnd();
                        p1Name.setWrap(true);
                        p1Table.add(p1Name).width(50).expandX().top();

                        roundScrollContainer.add(p1Table).left().uniformY().top().padBottom(10);

                        Table verbTable = new Table(Controls.getSkin());

                        //todo: add translations
                        if (p2 == null) {
                            verbTable.add("has a bye").expand().fillX().top();
                        } else if (match.winner() == 0) {
                            verbTable.add("defeated").expand().fillX().top();
                        } else if (match.winner() == 1) {
                            verbTable.add("defeated by").expand().fillX().top();
                        } else {
                            verbTable.add("versus").expand().fillX().top();
                        }

                        roundScrollContainer.add(verbTable).padLeft(10).padRight(10).top();

                        Table p2Table = new Table(Controls.getSkin());
                        if (p2 != null) {
                            Image p2Avatar = p2.getAvatar();
                            p2Avatar.setScaling(Scaling.stretch);
                            String color2 = match.winner() == 1 ? "[GREEN]" : match.winner() == 0 ? "[RED]" : "";
                            TypingLabel p2Name = Controls.newTypingLabel(color2 + p2.getName());
                            p2Name.skipToTheEnd();
                            p2Name.setWrap(true);
                            p2Table.add(p2Name).width(50).expandX().top();
                            p2Table.add(p2Avatar).pad(5).size(16).fillY().top();
                        }
                        roundScrollContainer.add(p2Table).right().uniformY().top().padBottom(10);
                        roundScrollContainer.row();
                    }
                    round.add(roundScrollContainer).expandX().fillX();
                    round.row();
                }
                eventPages[i + 1] = round;
            }
        }
        performTouch(scrollPaneOfActor(scrollContainer)); //can use mouse wheel if available to scroll

        root.clear();
        scrollContainer.layout();
        scroller = new ScrollPane(scrollContainer);

        root.add(scroller).fill().prefWidth(root.getWidth());

        root.layout();
        scroller.layout();

        scroller.clear();
        scroller.setActor(eventPages[pageIndex]);
        performTouch(scroller);

        if (reroll != null) {
            int price = Config.instance().getConfigData().eventRerollPrice;
            reroll.setVisible(canReroll());
            layoutForReroll(canReroll());
            reroll.setText("[+Refresh][+shards]" + price);
            reroll.setDisabled(Current.player().getShards() < price);
        }

        //todo: add translations
        switch (currentEvent.eventStatus) {
            case Available:
                nextPage.setDisabled(true);
                previousPage.setDisabled(true);
                editDeck.setDisabled(true);
                editDeck.setVisible(false);
                advance.setText("Join Event");
                advance.setVisible(true);
                break;
            case Entered:
                nextPage.setDisabled(true);
                previousPage.setDisabled(true);
                editDeck.setDisabled(true);
                editDeck.setVisible(false);
                if (currentEvent.getDraft() != null) {
                    advance.setText("Enter Draft");
                } else if (currentEvent.format == AdventureEventController.EventFormat.Sealed) {
                    advance.setText("Create Deck");
                } else {
                    advance.setText("Select Deck");
                }
                advance.setVisible(true);
                break;
            case Ready:
                advance.setText("Start Event");
                advance.setVisible(true);
                editDeck.setDisabled(false);
                editDeck.setVisible(true);
                nextPage.setDisabled(false);
                previousPage.setDisabled(false);
                break;
            case Started:
                advance.setText("Play round " + currentEvent.tournament().view().round());
                advance.setVisible(true);
                editDeck.setDisabled(false);
                editDeck.setVisible(true);
                nextPage.setDisabled(false);
                previousPage.setDisabled(false);
                break;
            case Completed:
                advance.setText("Collect Rewards");
                advance.setVisible(true);
                editDeck.setDisabled(true);
                editDeck.setVisible(false);
                nextPage.setDisabled(false);
                previousPage.setDisabled(false);
                break;
            case Awarded:
            case Abandoned:
                advance.setVisible(false);
                editDeck.setDisabled(true);
                editDeck.setVisible(false);
                nextPage.setDisabled(false);
                previousPage.setDisabled(false);
                AdventureEventController.instance().finalizeEvent(currentEvent);
                break;
        }
    }

    private static EventScene object;

    public static EventScene instance(Scene lastGameScene, AdventureEventData event, PointOfInterestChanges localChanges) {
        currentEvent = event;
        changes = localChanges;
        // if (object == null)
        object = new EventScene();
        if (lastGameScene != null)
            object.lastGameScene = lastGameScene;
        return object;
    }

    private void nextPage(boolean reverse) {
        //todo: add translations
        headerTable.clear();
        if (!reverse && ++pageIndex >= eventPages.length) {
            pageIndex = 0;
        } else if (reverse && --pageIndex < 0) {
            pageIndex = eventPages.length - 1;
        }
        if (pageIndex == 0) {
            headerTable.add("Event Standings").expand();
        } else {
            headerTable.add("Round " + (pageIndex) + " of " + (eventPages.length - 1));
        }

        refresh();
    }

    @Override
    public void enter() {
        super.enter();
        GameHUD.getInstance().updateBGM();
        scrollContainer.clear();

        if (money != null) {
            WorldSave.getCurrentSave().getPlayer().onGoldChange(() -> money.setText("[+Gold] [BLACK]" + AdventurePlayer.current().getGold()));
        }
        if (shards != null) {
            WorldSave.getCurrentSave().getPlayer().onShardsChange(() -> shards.setText("[+Shards] [BLACK]" + AdventurePlayer.current().getShards()));
        }
        performTouch(scrollPaneOfActor(scrollContainer)); //can use mouse wheel if available to scroll

        if (currentEvent.eventStatus == Entered) {
            loadMetaDraft();
        }

        refresh();
    }

    public void editDeck() {
        TextureRegion textureRegion = null;
        if (lastGameScene instanceof UIScene uiScene)
            textureRegion = uiScene.getUIBackground();
        DeckEditScene.getInstance(textureRegion).loadEvent(currentEvent);
        Forge.switchScene(DeckEditScene.getInstance(textureRegion));
    }

    private boolean canReroll() {
        return reroll != null && Config.instance().getConfigData().eventRerollPrice > 0 && currentEvent.eventStatus == Available;
    }

    // Puts Back beside the reroll button with a full width Join Event below, and shortens the info panel above.
    private void layoutForReroll(boolean show) {
        if (show == rerollLayout)
            return;
        rerollLayout = show;
        int sign = show ? 1 : -1;
        back.moveBy(0, sign * rerollLift);
        advance.moveBy(0, -sign * rerollJoinDrop);
        advance.setWidth(advance.getWidth() + sign * rerollJoinWiden);
        for (String name : Forge.isLandscapeMode() ? new String[]{"stats", "blessingInfo"} : new String[]{"scrollWindow"}) {
            Actor panel = ui.findActor(name);
            panel.setHeight(panel.getHeight() - sign * rerollLift);
            panel.moveBy(0, sign * rerollLift);
        }
    }

    private void reroll() {
        AdventureEventData rerolled = null;
        //A realm with few event sets can still offer the same event after these tries.
        for (int attempt = 0; attempt < 5; attempt++) {
            AdventureEventData candidate = AdventureEventController.instance().createEvent(Current.world().getRandom().nextLong());
            if (candidate == null)
                continue;
            rerolled = candidate;
            if (candidate.format != currentEvent.format || !candidate.cardBlockName.equals(currentEvent.cardBlockName))
                break;
        }
        if (rerolled == null)
            return;

        Current.player().takeShards(Config.instance().getConfigData().eventRerollPrice);
        SoundSystem.instance.play(SoundEffectType.Shuffle, false);
        Current.player().removeEvent(currentEvent);
        AdventureEventController.instance().initializeEvent(rerolled, currentEvent.sourceID, currentEvent.eventOrigin, changes);
        Forge.switchScene(EventScene.instance(lastGameScene, rerolled, changes));
    }

    public void advance() {
        switch (currentEvent.eventStatus) {
            case Available:
                activate(entryDialog); //Entry fee pop-up
                break;
            case Entered: //Start draft or select deck
                //Show progress / wait indicator? Draft can take a while to generate
                switch (currentEvent.format) {
                    case Draft:
                        editDeck();
                        break;
                    case Sealed:
                        if (currentEvent.registeredDeck.get(DeckSection.Sideboard) == null) {
                            currentEvent.generateSealedPool();
                        }
                        currentEvent.eventStatus = Ready;
                        editDeck();
                        break;
                    case Jumpstart:
                        loadMetaDraft();
                }
                break;
            case Ready: //Commit to selected deck
                if(!validateDeck())
                    break;
                currentEvent.startEvent();
            case Started: //Play next round
                if(!validateDeck())
                    break;
                advance.setDisabled(true);
                startRound();
                break;
            case Completed://Show results, allow collection of rewards
            case Awarded: //Show results but don't allow any further interaction
                advance.setDisabled(true);
                currentEvent.giveRewards();
                break;

            case Abandoned: //Show results but don't allow any interaction
                break;
        }
        refresh();
    }

    @Override
    public boolean back() {
        if (currentEvent.eventStatus.equals(Awarded)) {
            AdventureEventController.instance().finalizeEvent(currentEvent);
            currentEvent = null;
        }
        Forge.switchScene(lastGameScene == null ? GameScene.instance() : lastGameScene);
        return true;
    }

    public void startRound() {
        Tournament tournament = currentEvent.tournament();
        TournamentPairing humanMatch = tournament.pairingOf(0);
        if (humanMatch != null) {
            int opponent = Tournament.entrants(humanMatch).stream().filter(e -> e != 0).findFirst().get();
            TournamentView view = tournament.view();
            DuelScene duelScene = DuelScene.instance();
            AdventureEventData.AdventureEventParticipant other = currentEvent.participant(opponent);
            EnemySprite enemy = other.getSprite();
            currentEvent.nextOpponent = other;
            advance.setDisabled(true);
            TransitionScreen transitionScreen = new TransitionScreen(() -> {
                duelScene.initDuels(WorldStage.getInstance().getPlayerSprite(), enemy, false, currentEvent);
                duelScene.setEffectLayers(null, null, MapStage.getInstance().ignoresGlobalEffect());
                advance.setDisabled(false);
                Forge.switchScene(duelScene);
            }, ScreenUtil.getInstance().takeScreenshot(), true, false, false, false,"",
            Current.player().avatar(), enemy.getAtlasPath(), Current.player().getName(), enemy.getName(), record(view, 0), record(view, opponent));
            transitionScreen.eventDuel = true;
            FThreads.invokeInEdtNowOrLater(() -> Forge.setTransitionScreen(transitionScreen));
        } else {
            decideAiMatches();
            finishRound();
            advance.setDisabled(false);
        }
    }

    /** Decides the round's matches between opponents. They wait for the player's match, because sealed decks are built while it loads. */
    private void decideAiMatches() {
        //Todo: Actually run match simulation here
        Tournament tournament = currentEvent.tournament();
        for (TournamentPairing match : tournament.undecided()) {
            if (!tournament.hasHuman(match))
                tournament.reportWeighted(match, this::strength);
        }
    }

    private double strength(int entrant) {
        Deck deck = currentEvent.participant(entrant).getDeck();
        return deck == null ? 0 : LimitedDeckEvaluator.getDeckDraftValue(deck); // Null if a sealed deck was never built
    }

    public void setWinner(boolean winner, boolean isArena) {
        decideAiMatches();
        Tournament tournament = currentEvent.tournament();
        TournamentPairing humanMatch = tournament.pairingOf(0);
        int side = Tournament.entrants(humanMatch).indexOf(0);
        List<Integer> games = DuelScene.instance().score();
        if (side == 1) {
            Collections.reverse(games);
        }
        int winningSide = winner ? side : 1 - side;
        // A player who quits the match loses it, so the opponent gets the games they still needed
        games.set(winningSide, currentEvent.eventRules.gamesPerMatch / 2 + 1);
        tournament.report(humanMatch, winningSide, games, Tournament.Decided.PLAYED);

//        if (winner) {
//            AdventureQuestController.instance().updateQuestsWin(currentMob,enemies);
//            AdventureQuestController.instance().showQuestDialogs(MapStage.this);
//        } else {
//           AdventureQuestController.instance().updateQuestsLose(currentMob);
//           AdventureQuestController.instance().showQuestDialogs(MapStage.this);
//        }

        finishRound();
    }

    public void finishRound() {
        // TODO: Handle the scenario where a 3-match duel includes a draw. 
        // Currently, the system does not account for draws, which may lead to incorrect behavior.
        // Consider adding logic to track and resolve draw matches, ensuring the overall match outcome is determined correctly.
        if (currentEvent.tournament().isOver()) {
            finishEvent();
        }
        refresh();
    }

    public void finishEvent() {
        currentEvent.finish();
    }

    /** An entrant's match record as wins-losses. */
    private static String record(TournamentView view, int entrant) {
        if (view == null) {
            return "0-0";
        }
        TournamentView.Standing standing = view.standings().stream().filter(s -> s.entrant() == entrant).findFirst().get();
        return String.format("%d-%d", standing.wins(), standing.losses());
    }

    public void loadMetaDraft() {
        if(currentEvent.jumpstartBoosters.isEmpty()) {
            metaDraftTable.setVisible(false);
            return;
        }

        metaDraftTable.setVisible(true);

        metaDraftTable.clear();
        for (Deck deckOption : currentEvent.jumpstartBoosters) {
            if (metaDraftTable.hasChildren())
                metaDraftTable.row();

            final TypingLabel packName = Controls.newTypingLabel(deckOption.getName().replaceFirst("^[A-Z]([A-Z|\\d]){2}\\s", ""));
            packName.skipToTheEnd();

            metaDraftTable.add(packName);
            //TODO: Replace with translations

            TextraButton previewButton = Controls.newTextButton("Preview");
            previewButton.addListener(new ClickListener() {
                public void clicked(InputEvent event, float x, float y) {
                    Forge.switchScene(DeckPreviewScene.getInstance(deckOption));
                }
            });

            TextraButton selectButton = Controls.newTextButton("Select");
            if (deckOption.getTags().contains("Selected")) {
                packName.setColor(Color.FOREST);
                selectButton.setColor(Color.FOREST);
                selectButton.setDisabled(true);
            } else {
                selectButton.addListener(new ClickListener() {
                    public void clicked(InputEvent event, float x, float y) {
                        selectButton.clearListeners();
                        deckOption.getTags().add("Selected");
                        if (!selectedJumpstartPackIsLast(deckOption)) {
                            loadMetaDraft();
                        } else {
                            metaDraftTable.setVisible(false);
                        }
                    }
                });
            }

            metaDraftTable.add(previewButton).padLeft(10);
            metaDraftTable.add(selectButton).padLeft(10);
        }
        eventPages[0] = metaDraftTable;
    }

    private boolean validateDeck() {
        String deckError = currentEvent.format.getDeckFormat().getDeckConformanceProblem(currentEvent.registeredDeck);

        if(deckError != null) {
            DialogData warning = new DialogData();
            warning.locname = "lblInvalidDeck";
            warning.text = "Deck " + deckError; //Needs localization but so does getDeckConformanceProblem.

            DialogData dismiss = new DialogData();
            dismiss.locname = "lblOK";
            warning.options = new DialogData[]{dismiss};

            loadDialog(warning);
            return false;
        }
        return true;
    }

    private boolean selectedJumpstartPackIsLast(Deck selectedPack) {
        int packsToPick = 3;
        int packsPicked = 0;
        Deck currentPicks = new Deck();
        for (Deck deckOption : currentEvent.jumpstartBoosters) {
            if (deckOption.getTags().contains("Selected")) {
                packsPicked++;
                currentPicks.getMain().addAll(deckOption.getAllCardsInASinglePool());
            }
            if (packsPicked >= packsToPick) {
                currentEvent.registeredDeck.getMain().clear();
                currentEvent.registeredDeck.getMain().addAll(currentPicks.getAllCardsInASinglePool());
                metaDraftTable.setVisible(false);
                currentEvent.eventStatus = Ready;
                refresh();
                return true;
            }
        }
        return false;
    }


}
