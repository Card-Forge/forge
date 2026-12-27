import { ui, type UiState } from '../ui';
import { registerMode } from '../campaign/modes';
import { RogueHub } from './rogue';
import { sceneOptions } from './questions';
import type { CodexTab } from './codex';
import type { Model } from '../model';
import type { RogueAether, RogueAnnounce, RogueChoice, RogueCodexPage, RogueHistoryPage, RogueHome, RogueMap, RogueQuestion, RogueRoster, RogueRunDeck, RogueTraits } from '../protocol';

export type RogueTab = 'runs' | 'aether' | 'codex' | 'history';

declare module '../model' {
  interface Model {
    rogueHome: RogueHome | null;
    rogueRoster: RogueRoster | null;
    rogueMap: RogueMap | null;
    rogueRunDeck: RogueRunDeck | null;
    rogueTraits: RogueTraits | null;
    rogueAether: RogueAether | null;
    /** The Codex's tab last asked for. */
    rogueCodexPage: RogueCodexPage | null;
    rogueHistoryPage: RogueHistoryPage | null;
    /** The server's latest answer about a custom run before it starts. */
    rogueChoice: RogueChoice | null;
    /** The question the flow waits on. It is cleared here as soon as it is answered. */
    rogueQuestion: RogueQuestion | null;
    /** What was won or unlocked and not yet shown, oldest first. */
    rogueAnnounced: RogueAnnounce[];
  }
}

declare module '../ui' {
  interface UiState {
    rogueTab: RogueTab;
    /** Start New Run was pressed over an unfinished run, so Runs shows the commanders instead of the run. */
    rogueNewRun: boolean;
    /** The question whose scene View Map folded, so the page beneath can be read. */
    rogueFolded: number | null;
    /** The run's deck is open, read only, over a decision. */
    rogueDeckView: boolean;
    /** The map node whose panel is shown in place of the current node's, such as a plane ahead read before it can be entered. */
    rogueViewing: number | null;
    /** The map is shown whole, fitted to the page. */
    rogueWhole: boolean;
    /** The phone's sheet of the plane shown is open. */
    rogueSheet: boolean;
    /** The run's page shown: its map, or its traits or the Codex in place of the map or of the decision drawn over it. */
    roguePage: 'map' | 'traits' | 'codex';
    /** The Aetherwork whose ranks the Aether shows, by id, or null for the first. */
    rogueWork: string | null;
    rogueCodexTab: CodexTab;
    /** The Codex entry chosen, or null for the first, which a phone shows as the list. */
    rogueCodexId: string | null;
    /** The question whose battle spoils the run's bar has counted in, or 0. */
    rogueLanded: number;
    /** The Echoes an Aetherwork's rank-up has still to count off the bar. */
    rogueEchoesOwed: number;
    /** A new run was begun, and its map's first look has still to scroll down from the boss. */
    rogueIntro: boolean;
  }
}

interface RogueActions {
  rogueSelect(snapshot: number, node: number): void;
  rogueEnter(snapshot: number, node: number): void;
  rogueReroll(snapshot: number, node: number): void;
  rogueAbandon(snapshot: number): void;
  /** Opens the run's deck in the deck editor. */
  rogueEditDeck(snapshot: number): void;
  /** deck is empty when a custom run generates its commander. */
  rogueBegin(snapshot: number, deck: string, custom: boolean, modifications: string[], descension: number): void;
  rogueStartDeck(deck: string): void;
  /** Asks about a custom run, after ticking or unticking toggle when it is set. */
  rogueChoose(deck: string, modifications: string[], descension: number, toggle?: string): void;
  rogueAnswer(id: number, value: unknown): void;
  rogueAetherUpgrade(snapshot: number, work: string): void;
  rogueAetherToggle(snapshot: number, work: string, on: boolean): void;
  rogueAetherExpand(snapshot: number): void;
  /** kind names what is reset, such as aether. */
  rogueReset(snapshot: number, kind: string): void;
  rogueCodex(tab: string, id: string | null): void;
  rogueHistory(): void;
  /** Shows the deck a finished run ended with, by its id. */
  rogueHistoryDeck(run: number): void;
  /** tool names a dev mode tool, such as echoes. unlocks names what unlockAll unlocks. */
  rogueDev(snapshot: number, tool: string, unlocks?: string[]): void;
  /** The oldest announcement has been shown. */
  rogueAnnounced(): void;
}

declare module '../actions' {
  interface Actions extends RogueActions {}
}

/** The pages' fields when Rogue is not open. Announcements not yet shown are kept, and the server sends them again on the next visit. */
const NO_ROGUE = { rogueHome: null, rogueRoster: null, rogueMap: null, rogueRunDeck: null, rogueTraits: null, rogueAether: null, rogueCodexPage: null, rogueHistoryPage: null, rogueChoice: null, rogueQuestion: null } satisfies Partial<Model>;

// A winding trail between two points
const ICON = <><circle cx="12" cy="37" r="4" /><circle cx="36" cy="11" r="4" /><path d="M16 37h10a7 7 0 0 0 0-14h-4a7 7 0 0 1 0-12h10" /></>;

/** What the pages show when Rogue opens. */
const FRESH_UI = {
  rogueTab: 'runs', rogueNewRun: false, rogueFolded: null, rogueDeckView: false, rogueViewing: null, rogueWhole: false, rogueSheet: false,
  roguePage: 'map', rogueWork: null, rogueCodexTab: 'stats', rogueCodexId: null, rogueLanded: 0, rogueEchoesOwed: 0, rogueIntro: false,
} satisfies Partial<UiState>;

Object.assign(ui, FRESH_UI);

registerMode({
  mode: 'rogue',
  fields: () => ({ ...NO_ROGUE, rogueAnnounced: [] }),
  hello: (model, msg) => {
    if (msg.campaign !== 'rogue') {
      Object.assign(model, NO_ROGUE);
      Object.assign(ui, FRESH_UI);
    }
  },
  stored: ['rogueHome', 'rogueRoster', 'rogueMap', 'rogueRunDeck', 'rogueTraits', 'rogueAether', 'rogueCodexPage', 'rogueHistoryPage', 'rogueChoice', 'rogueQuestion'],
  message: (model, msg) => {
    if (msg.t !== 'rogueAnnounce') return false;
    // The server sends again what this page may already hold after each visit or reload
    if (!model.rogueAnnounced.some(a => a.id === msg.id)) model.rogueAnnounced = [...model.rogueAnnounced, msg];
    return true;
  },
  actions: (send, model, schedule): RogueActions => ({
    rogueSelect: (snapshot, node) => send({ t: 'rogueSelect', snapshot, node }),
    rogueEnter: (snapshot, node) => {
      model.error = null;
      send({ t: 'rogueEnter', snapshot, node });
    },
    rogueReroll: (snapshot, node) => send({ t: 'rogueReroll', snapshot, node }),
    rogueAbandon: snapshot => send({ t: 'rogueAbandon', snapshot }),
    rogueEditDeck: snapshot => send({ t: 'rogueEditDeck', snapshot }),
    rogueBegin: (snapshot, deck, custom, modifications, descension) => {
      model.error = null;
      ui.rogueIntro = true;
      send({ t: 'rogueBegin', snapshot, deck, custom, modifications, descension });
    },
    rogueStartDeck: deck => send({ t: 'rogueStartDeck', deck }),
    rogueChoose: (deck, modifications, descension, toggle) => send({ t: 'rogueChoose', deck, modifications, descension, toggle }),
    rogueAetherUpgrade: (snapshot, work) => send({ t: 'rogueAetherUpgrade', snapshot, work }),
    rogueAetherToggle: (snapshot, work, on) => send({ t: 'rogueAetherToggle', snapshot, work, on }),
    rogueAetherExpand: snapshot => send({ t: 'rogueAetherExpand', snapshot }),
    rogueReset: (snapshot, kind) => send({ t: 'rogueReset', snapshot, kind }),
    rogueCodex: (tab, id) => send({ t: 'rogueCodex', tab, id: id ?? undefined }),
    rogueHistory: () => send({ t: 'rogueHistory' }),
    rogueHistoryDeck: run => send({ t: 'rogueHistoryDeck', run }),
    rogueDev: (snapshot, tool, unlocks) => send({ t: 'rogueDev', snapshot, tool, unlocks }),
    rogueAnswer: (id, value) => {
      model.rogueQuestion = null;
      ui.rogueDeckView = false;
      send({ t: 'rogueAnswer', id, value });
      schedule();
    },
    rogueAnnounced: () => {
      send({ t: 'rogueAnnounced', id: model.rogueAnnounced[0].id });
      model.rogueAnnounced = model.rogueAnnounced.slice(1);
      schedule();
    },
  }),
  // A scene folded away, or under an announcement, takes no keys
  sceneKeys: (model, state) => {
    const options = sceneOptions(model.rogueQuestion);
    return options && !model.rogueAnnounced.length && state.rogueFolded !== model.rogueQuestion!.id ? options : null;
  },
  Page: RogueHub,
  tile: {
    icon: ICON, art: 'c:Path of Ancestry|C17|1', name: 'lblRogueCommander', blurb: 'lblWebRogueBlurb',
  },
});
