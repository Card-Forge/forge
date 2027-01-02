// The controller. It is the only place that talks to the server, and it draws the model once per frame

import { connect } from './net';
import { createModel, applyState, cardMenu, concedingEndsGame, isLocal, oldestRequest, players, stackPick } from './model';
// The campaigns and their modes. A build without a mode removes its line
import './campaign/register';
import './planarconquest/register';
import './quest/register';
import './rogue/register';
import { campaigns } from './campaigns';
import { asked, createActions, type Actions } from './actions';
import { changeUi, initUi, resetMatchUi, transition, ui } from './ui';
import { initForm, isPortrait } from './form';
import { initPress } from './press';
import { initSheets, matchHistory } from './sheet';
import { keyCommand, type KeyCommand } from './keys';
import { rememberName, rememberedAvatar, rememberedName, rememberedSleeve } from './identity';
import { renderScreens, pageUnder, screenOf, slideWay } from './screens';
import { confirmShown } from './match/questionparts';
import { renderMatch, renderSky, resetTable } from './match/board';
import { resetZoom } from './match/boardzoom';
import { startTable } from './lobby/lobby';
import { followRename } from './gauntlets';
import { arriveAtMatch } from './match/matchentry';
import { renderPrompt, flash, pressPromptButton } from './match/prompt';
import { appendLog, clearLog, initLog, logTints } from './match/log';
import { initSide, renderSide, showLog } from './match/side';
import { initDetail, nextFace, renderDetail } from './preview';
import { initStack, showStack } from './match/stack';
import { askConcede } from './match/gamemenu';
import { noteOpeningAnswer } from './match/opening';
import { showShortcuts } from './options';
import { initOverlay, drawOverlay } from './match/overlay';
import { afterCombatDrags, initCombatDrag, renderCombatDrag } from './match/combatdrag';
import { boundKeys, initSettings, onServerSettings, rememberGuestAutoPass, restoreGuestSettings, setGuest, setting, shortcutKeys } from './settings';
import { behindItsBoard, passingFor } from './match/pauserules';
import { createPacer } from './match/pacer';
import { setVersion } from './links';
import { goBack } from './header';
import { pressScene } from './hooks';
import { applyAudioSettings, playMusic, playSound } from './audio';
import { rememberStops, restoreStops } from './match/stopmemory';
import { byId, isTyping, relayout, saveText } from './dom';
import { pictureArrived } from './images';
import { initNotices, showNotice } from './notices';
import { followRoute, initRoute, renewToken, showRoute } from './route';
import { forgetWakeLock, keepAwake } from './wakelock';
import { deleteDeviceDeck, listDeviceDecks, putDeviceDeck } from './deck/devicedecks';
import type { Send, ServerMessage } from './protocol';
import { closeShownZones } from './match/zones';
import { packsOpened } from './limited/packintro';
import { setNewTourney } from './limited/tourneychoices';

const model = createModel();
const pacer = createPacer(model, apply);
let scheduled = false;
// Requested once, so a slow answer is not requested again by every message that arrives meanwhile
let askedAddresses = false;
// A guest's settings are kept in its server session, so the browser sends the settings it stored to each session it is given.
// A seat handed over moves the browser to another session on the same connection
let restoredFor: number | null = null;
// A guest's decks are stored in its browser, so each connection sends the server the list
let sentDeviceDecks = false;
// A sound or log line arrives before its board update. It is applied after that board, or alone after 300 ms if no board follows (pauserules.ts)
const send = connect(behindItsBoard(msg => pacer.receive(msg), 300), online => {
  byId('banner').hidden = online;
  // The server replays the chat on every connection, so the browser clears it when the connection drops
  if (!online) {
    restoredFor = null;
    sentDeviceDecks = false;
    model.chat = [];
  }
});

// Otherwise a script error is only visible in the player's own browser. The first few are enough to tell what broke
let reported = 0;
const report = (text: string): void => {
  if (reported++ < 5) send({ t: 'pageError', text: text.slice(0, 1500) });
};
window.addEventListener('error', e => report(String((e.error as Error | undefined)?.stack ?? e.message)));
window.addEventListener('unhandledrejection', e => report(String((e.reason as Error | undefined)?.stack ?? e.reason)));

// While messages are held, the prompt on screen is from an earlier board. An answer sent now would go to a prompt the player has not seen.
// A spectator's buttons control playback and answer no prompt, so they are sent at once
const HELD_INPUT = new Set(['selectCard', 'selectPlayer', 'selectStackItem', 'useMana', 'ok', 'cancel', 'endTurn', 'undo']);
const sendNow: Send = msg => {
  if (!pacer.holding() || !HELD_INPUT.has(msg.t) || model.spectating) send(msg);
  else console.warn(`Not sent while the page catches up: ${msg.t}`);
};
const wire = createActions(sendNow);
const actions = {
  ...wire,
  // Cancel during a pass stops the pass. The host accepts that at any time, even while the page catches up
  cancel: () => {
    noteOpeningAnswer(model, false);
    if (pacer.holding() && passingFor(model.controls)) wire.stopYield();
    else wire.cancel();
  },
  // When the concession ends the game, the plays the player would have watched are skipped
  concede: () => {
    if (concedingEndsGame(model)) pacer.hurry();
    wire.concede();
  },
  // The zones the game shows close at once, as an answered dialog does. Not while the page catches up, because then OK is not sent
  ok: () => {
    noteOpeningAnswer(model, true);
    if (!pacer.holding()) {
      closeShownZones(model);
      schedule();
    }
    afterCombatDrags(() => wire.ok());
  },
  // An answered request is removed from the model at once, so its dialog closes without waiting for the server
  answer: (id, value) => {
    model.requests.delete(id);
    wire.answer(id, value);
    schedule();
  },
  // A previous answer belongs to a previous menu, so the new menu opens only when its own answer arrives
  askStackMenu: key => {
    model.stackMenu = null;
    wire.askStackMenu(key);
  },
  // The engine thread waits for the answer, so the question is cleared as soon as it is answered
  answerHostChoice: (id, value) => {
    model.hostChoice = null;
    wire.answerHostChoice(id, value);
    schedule();
  },
  commitImport: c => {
    model.nameTaken = null;
    wire.commitImport(c);
  },
  addDeckFile: (text, format, clash) => {
    model.nameTaken = null;
    wire.addDeckFile(text, format, clash);
  },
  sealedCreate: c => {
    model.nameTaken = null;
    model.error = null;
    wire.sealedCreate(c);
  },
  poolTourney: (name, tourney) => {
    model.error = null;
    wire.poolTourney(name, tourney);
  },
  tourneyStart: pool => {
    model.error = null;
    wire.tourneyStart(pool);
  },
  gauntletStart: (contest, deck) => {
    model.error = null;
    wire.gauntletStart(contest, deck);
  },
  gauntletQuick: (commander, opponents, types, games, deck) => {
    model.error = null;
    wire.gauntletQuick(commander, opponents, types, games, deck);
  },
  gauntletPlay: (name, deck) => {
    model.error = null;
    wire.gauntletPlay(name, deck);
  },
  gauntletRename: (name, to) => {
    model.error = null;
    wire.gauntletRename(name, to);
  },
  gauntletDelete: name => {
    model.error = null;
    wire.gauntletDelete(name);
  },
  dismissError: () => {
    model.error = null;
    schedule();
  },
  ...campaigns()?.actions(sendNow, model, schedule),
} as Actions;

// A change made inside a view transition must draw at once, so it does not start a slide of its own
initUi(schedule, draw);
initForm(() => {
  // Panels that only one layout draws are closed when the layout changes
  ui.menuSheet = null;
  ui.handOpen = false;
  ui.stopsOpen = false;
  ui.zonesFor = null;
  resetZoom();
  relayout();
  schedule();
});
initNotices(model, schedule);
initPress();
initRoute();
initSheets();
initDetail(actions);
initStack(actions);
initOverlay(schedule);
initCombatDrag(actions);
initLog();
initSide();
initSettings(actions.setSetting, () => {
  applyAudioSettings();
  schedule();
});

// keys.ts decides what each key does, based on what is open, except Escape inside a dialog or menu
document.addEventListener('keydown', e => {
  const target = e.target instanceof HTMLElement ? e.target : null;
  // Enter on a button focused with Tab presses that button instead of confirming a dialog's answer or starting the table
  if (e.key === 'Enter' && target instanceof HTMLButtonElement && target.matches(':focus-visible') && target.closest('#dialog-layer, #lobby')) return;
  const command = keyCommand({
    key: e.key,
    code: e.keyCode,
    ctrl: e.ctrlKey,
    shift: e.shiftKey,
    alt: e.altKey,
    meta: e.metaKey,
    typing: isTyping(target),
  }, model, ui, boundKeys(), shortcutKeys());
  if (!command) {
    return;
  }
  e.preventDefault();
  runKey(command);
});

/** Whether a dialog, menu or popup lies over the page. */
const covered = (): boolean => !!document.querySelector('.backdrop, .rg-dialog, [role=menu], .popup, .ty-moment');

function runKey(command: KeyCommand): void {
  switch (command) {
    case 'closeOptions': changeUi(u => { u.optionsOpen = false; }); break;
    case 'closeConcede': changeUi(u => { u.concedeAsk = false; }); break;
    case 'closeGameMenu': changeUi(u => { u.gameMenu = null; }); break;
    case 'confirmRequest': {
      const req = oldestRequest(model);
      if (req) confirmShown(req.id);
      break;
    }
    case 'foldRequest': changeUi(u => { u.requestFolded = oldestRequest(model)?.id ?? null; }); break;
    case 'unfoldRequest': changeUi(u => { u.requestFolded = null; }); break;
    case 'closeShown': {
      const shown = oldestRequest(model);
      if (shown) actions.answer(shown.id, []);
      break;
    }
    case 'closeVolume': changeUi(u => { u.volumeOpen = false; }); break;
    case 'closeHandSettings': changeUi(u => { u.handSettingsOpen = false; }); break;
    case 'closeStackMenu': changeUi(u => { u.stackMenuAt = null; }); break;
    case 'alwaysYes': actions.autoYieldTop(true); break;
    case 'alwaysNo': actions.autoYieldTop(false); break;
    case 'showStack': showStack(); break;
    case 'showLog': showLog(); break;
    // Desktop shows its dev panel only in dev mode. On the web only the host gets the dev menu
    case 'showDev': if (setting('devMode') && model.host && !model.spectating) changeUi(u => { u.gameMenu = 'dev'; }); break;
    case 'concede': askConcede(model); break;
    case 'yieldOptions': changeUi(u => { u.gameMenu = 'stops'; }); break;
    case 'macroRepeat': actions.macroRepeat(); break;
    case 'showShortcuts': showShortcuts(); break;
    case 'closeStops': changeUi(u => { u.stopsOpen = false; }); break;
    case 'closeZones': changeUi(u => { u.openZones.clear(); u.zonesMinimised = false; }); break;
    case 'closePicker': changeUi(u => { u.picker = null; }); break;
    case 'closeImporter': changeUi(u => { u.importer = null; }); break;
    case 'closeBrowse': changeUi(u => { u.browse = null; }); break;
    case 'closeGauntletDeck': changeUi(u => { u.gauntletDeck = null; }); break;
    // An open dialog or popup hears the same press and closes itself, so the page stays where it is
    case 'back': if (!ui.volumeOpen && !covered()) goBack(); break;
    case 'continueScene': if (!covered()) pressScene(null); break;
    case 'editorUndo': actions.editorUndo(); break;
    case 'declineHostChoice': if (model.hostChoice && (model.hostChoice.kind === 'confirm' || model.hostChoice.min === 0)) actions.answerHostChoice(model.hostChoice.id, []); break;
    case 'ok': pressPromptButton('ok'); actions.ok(); break;
    case 'cancel': {
      pressPromptButton('cancel');
      const pick = stackPick(model);
      if (pick) actions.answer(pick.id, []); else actions.cancel();
      break;
    }
    case 'toggleAutoPass': pressPromptButton('auto-pass'); actions.toggleAutoPass(); break;
    case 'endTurn': pressPromptButton('end-turn'); if (model.controls?.untilEndOfTurn) actions.stopYield(); else actions.endTurn(); break;
    case 'undo': pressPromptButton('undo'); actions.undo(); break;
    case 'nextFace': nextFace(model); break;
    case 'cardText': changeUi(u => { u.cardText = !u.cardText; }); break;
    case 'startMatch': if (model.lobby && !covered()) startTable(model.lobby, actions); break;
    case 'castWithoutCost':
    case 'castWithCost': {
      const req = oldestRequest(model);
      if (req?.kind === 'costs') actions.answer(req.id, command === 'castWithCost' ? [0] : []);
      break;
    }
    case 'closeCardMenu': {
      const menu = cardMenu(model);
      if (menu) actions.answer(menu.id, []);
      break;
    }
    default: {
      const menu = cardMenu(model);
      if (menu && command.startsWith('pickCardMenu')) actions.answer(menu.id, [Number(command.slice(-1)) - 1]);
      if (command.startsWith('pickChoice') && !covered()) pressScene(Number(command.slice(-1)) - 1);
    }
  }
}

function apply(msg: ServerMessage): void {
  switch (msg.t) {
    case 'hello':
      model.host = msg.host;
      setGuest(!model.host);
      setVersion(msg.version);
      // This runs before any game opens, so the game starts with these settings instead of being corrected later
      if (!model.host && restoredFor !== msg.session) {
        restoredFor = msg.session;
        restoreGuestSettings();
        restoreStops(actions.setStops);
      }
      model.canClaimHost = msg.canClaimHost;
      model.hostPassword = msg.hostPassword;
      onServerSettings(msg.settings);
      applyAudioSettings();
      // The next game of a match stays on this screen, so only a match just opened loses the log of the one before
      if (msg.screen === 'playing' && model.screen !== 'playing') clearLog();
      model.screen = msg.screen;
      model.eventPool = msg.eventPool ?? null;
      model.eventKind = msg.eventKind ?? null;
      model.campaign = msg.campaign ?? null;
      model.campaignSave = msg.campaignSave ?? null;
      campaigns()?.hello(model, msg);
      model.drafting = msg.drafting;
      if (!msg.drafting) {
        model.draft = null;
        ui.draftHidden = false;
      }
      // A picker belongs to the setup table it was opened over
      if (model.screen !== 'setup') ui.picker = null;
      model.spectating = msg.spectating;
      model.playerName = msg.playerName ?? '';
      model.nameSent = false;
      if (model.playerName) {
        rememberName(model.playerName);
      } else if (!model.canClaimHost) {
        // While the host seat is free, the name prompt is shown instead, because that prompt offers the seat
        offerRememberedName();
      }
      setNewTourney(msg.newTourney);
      model.looks = { avatarCount: msg.avatarCount, sleeveCount: msg.sleeveCount };
      model.savedSleeveArt = msg.sleeveArt ?? [];
      model.error = null;
      // A new lobby has its own address. Returning to the same lobby keeps the address
      if (msg.screen !== 'setup') {
        model.addresses = null;
        askedAddresses = false;
      }
      model.networked = msg.networked;
      // The server replays open requests after every hello
      model.requests.clear();
      if (msg.screen !== 'playing') {
        model.objects.clear();
        model.puzzle = null;
        model.gameOver = false;
        model.matchScore = [];
        // Nothing draws the match after it is left, so a card still waiting for payment would stay drawn over the menu
        resetTable();
        send({ t: 'decks' });
      }
      followRoute(model.host, msg.screen, send);
      if (!model.host && !sentDeviceDecks) {
        sentDeviceDecks = true;
        void listDeviceDecks().then(decks => actions.deviceDecks(decks));
      }
      break;
    case 'editor':
      // When the editor closes on a pool's deck, the pools are requested again, because the new deck changes them
      if (!msg.state && model.editor && model.screen === 'event') wire.limitedOpen(model.eventKind ?? 'SEALED');
      model.editor = msg.state ?? null;
      showRoute(model.editor);
      break;
    // Scrolling requests the next page of the same query. That page is appended to the rows already shown
    case 'catalogue':
      if (msg.request !== asked.catalogue) return;
      model.catalogue = msg.offset > 0 && model.catalogue ? { ...msg, rows: [...model.catalogue.rows, ...msg.rows] } : msg;
      break;
    case 'importResult':
      if (msg.request !== asked.import) return;
      model.importResult = msg;
      break;
    case 'nameTaken': model.nameTaken = msg.name; break;
    case 'limitedOptions': model.limitedOptions = msg; break;
    case 'formats': model.formats = msg.formats; break;
    case 'cardSets': model.cardSets = msg.sets; break;
    case 'excludedSets': model.excludedSets = msg; break;
    case 'limitedPools': model.limitedPools = msg; break;
    case 'puzzles': model.puzzles = msg.puzzles; break;
    case 'puzzle': model.puzzle = msg; break;
    case 'gauntlets':
      followRename(model.gauntlets, msg);
      model.gauntlets = msg;
      break;
    case 'tourney':
      model.tourney = msg.tourney ?? null;
      // The open run changes the list, so it is read again when the player returns to it
      if (model.tourney?.gauntlet) model.gauntlets = null;
      break;
    case 'tourneySaves': model.tourneySaves = msg.saves; break;
    case 'draft':
      model.draft = msg;
      model.error = null;
      break;
    case 'deviceDeck':
      void (msg.text ? putDeviceDeck({ id: msg.id, text: msg.text, format: msg.format }) : deleteDeviceDeck(msg.id));
      return;
    case 'extraChoices':
      model.extraChoices = msg;
      break;
    case 'decks':
      model.decks = msg.decks;
      model.decksFormat = msg.format;
      model.deckCardPool = msg.cardPool ?? null;
      model.deckGen = msg.deckGen ?? null;
      break;
    case 'lobby': {
      model.lobby = msg.table ?? null;
      // Renaming your seat renames you, so the name is stored for the next server you join
      const mine = model.lobby?.seats[model.lobby.mySeat]?.name;
      if (mine) rememberName(mine);
      // The host makes a web request to find its external address, so it is requested once per lobby
      if (!model.lobby?.shareable) {
        askedAddresses = false;
      } else if (!model.addresses && !askedAddresses) {
        askedAddresses = true;
        send({ t: 'addresses' });
      }
      break;
    }
    case 'addresses': model.addresses = msg.list; break;
    case 'chat': model.chat = [...model.chat, { from: msg.from ?? '', text: msg.text, earlier: msg.earlier }]; break;
    // The server sends the whole list on every change, so it replaces the old one
    case 'presence': model.presence = msg.people; break;
    case 'deckDetails': model.deckDetails = msg.deck; break;
    case 'deckMatches': model.deckMatches = { ...model.deckMatches, [msg.kind]: msg }; break;
    case 'cardSearch': model.cardNames = msg.names ?? []; break;
    case 'printings': model.printings = { name: msg.name, list: msg.printings ?? [] }; break;
    case 'hostChoice': model.hostChoice = msg; break;
    case 'packsOpened': packsOpened(msg); break;
    case 'error':
      // A stored name can belong to someone else on this server. It is forgotten so the player is asked for another
      if (model.nameSent) {
        model.nameSent = false;
        rememberName(null);
      }
      model.error = msg.message;
      break;
    case 'state':
      applyState(model, msg);
      // The next game of a match reuses the previous game's card keys, so all state keyed on them is cleared
      if (msg.full) {
        model.gameOver = false;
        model.matchScore = [];
        model.prompt = null;
        model.drawOffer = null;
        model.zones = [];
        model.playable = null;
        model.cardDetails.clear();
        model.playerDetails.clear();
        model.stackMenu = null;
        resetMatchUi();
        resetTable();
      }
      break;
    case 'prompt': model.prompt = msg; break;
    case 'zones': model.zones = msg.show; break;
    case 'request':
      model.requests.set(msg.id, msg);
      break;
    case 'drawOffer': model.drawOffer = msg.open ? msg : null; break;
    case 'autoDecisions': model.autoDecisions = msg; break;
    case 'gameOver':
      model.gameOver = true;
      model.matchScore = msg.score;
      model.drawOffer = null;
      break;
    case 'sound': playSound(msg); return;
    case 'playable':
      model.playable = msg;
      break;
    case 'controls':
      model.controls = msg;
      onServerSettings(msg.settings);
      applyAudioSettings();
      if (!model.host) {
        rememberStops(msg);
        rememberGuestAutoPass(msg.autoPass);
      }
      break;
    case 'log':
      appendLog(msg, logTints(players(model).map(p => ({ name: p.Name ?? '', local: isLocal(model, p) }))));
      return;
    case 'detail': model.cardDetails.set(msg.key, msg); break;
    case 'playerDetail': model.playerDetails.set(msg.key, msg); break;
    case 'stackMenu': model.stackMenu = msg; break;
    case 'notice': showNotice(msg); break;
    case 'devState': model.devState = msg; break;
    case 'devDump': saveText(msg.text, 'game-state.txt', 'text/plain'); return;
    case 'deckFileText': saveText(msg.text, `${msg.name}.dck`, 'text/plain'); return;
    case 'flash': flash(); return;
    case 'pictureReady': pictureArrived(msg.key, msg.art); break;
    case 'joinToken':
      renewToken(msg.token);
      // The invite links shown carry the token, so they are asked for again
      model.addresses = null;
      askedAddresses = !!model.lobby?.shareable;
      if (askedAddresses) send({ t: 'addresses' });
      break;
    default: campaigns()?.message(model, msg); break;
  }
  schedule();
}

// After a server restart or on a first visit, the server does not know this browser. The browser sends the name it last used
function offerRememberedName(): void {
  const name = rememberedName();
  if (name) {
    model.nameSent = true;
    send({ t: 'setName', name, avatar: rememberedAvatar(), sleeve: rememberedSleeve() });
  }
}

// Otherwise a file dropped on the page would open in its place and end the session
for (const kind of ['dragover', 'drop']) {
  addEventListener(kind, e => { if ((e as DragEvent).dataTransfer?.types.includes('Files')) e.preventDefault(); });
}
// The browser releases the wake lock when the page is hidden, so the next draw requests it again
document.addEventListener('visibilitychange', () => {
  forgetWakeLock();
  schedule();
});

function schedule(): void {
  if (scheduled) return;
  scheduled = true;
  requestAnimationFrame(() => { scheduled = false; render(); });
}

/** The page last drawn under the editor. */
let shownUnder = '';
/** A slide to another page has started but not yet drawn. Its own draw shows every change made meanwhile. */
let sliding = false;

function render(): void {
  if (sliding) return;
  const way = slideWay(shownUnder, pageUnder(model));
  if (!way) {
    draw();
    return;
  }
  sliding = true;
  const slid = () => {
    sliding = false;
    draw();
  };
  transition(slid, slid, () => ({ screen: way }));
}

function draw(): void {
  // This frame shows the events since the last frame, each once
  const events = model.events;
  model.events = [];
  const page = screenOf(model);
  const under = pageUnder(model);
  // The page keeps its scroll position from before the match. Without this, a new table would open scrolled halfway down
  if (shownUnder === 'match' && under !== 'match') window.scrollTo(0, 0);
  const enteringMatch = under === 'match' && shownUnder !== 'match';
  shownUnder = under;
  byId('editor').hidden = page !== 'editor';
  // A Rogue Commander run's deck is drawn in the run's Deck tab, so the run's page stays in use around it (rogue.css places it)
  const tabbed = page === 'editor' && !!model.editor?.removals;
  document.documentElement.toggleAttribute('data-editor-tab', tabbed);
  for (const id of ['menu', 'lobby', 'limited', 'drafting', 'campaign', 'match']) {
    const el = byId(id);
    // A phone's editor hides the page under it, and the page that started a match stays drawn until the board is on screen (match/matchentry.ts)
    el.hidden = (id !== (under === 'name' ? 'menu' : under) || (page === 'editor' && isPortrait() && !tabbed)) && !el.classList.contains('to-match');
    // On a desktop the page under the editor stays visible but cannot be used
    el.inert = page === 'editor' && !tabbed;
  }
  matchHistory(page === 'match');
  void keepAwake(page === 'match' && !model.gameOver);
  renderScreens(model, actions);
  // No music on the name page, because the player's volume settings are not known yet
  playMusic(page === 'name' ? null : page !== 'match' ? 'menu' : model.gameOver ? null : 'match');
  if (model.screen !== 'playing') {
    // Every page's cards use the same preview, so it is drawn when no match is running too
    renderDetail(model);
    return;
  }
  renderSide(model);
  renderSky(model);
  renderMatch(model, actions, events);
  arriveAtMatch(enteringMatch);
  renderPrompt(model, actions);
  renderDetail(model);
  renderCombatDrag(model);
  drawOverlay(model);
}
