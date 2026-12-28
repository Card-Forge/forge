// A card table for the animation tests. A test shows a table, changes it, and checks which cards flew:
//
//   showTable({ 'my hand': ['Forest'] });
//
//   const flights = changeTable({ 'my board': ['Forest'] }, moved('Forest', 'my hand > my board'));
//
//   expect(flights).toEqual({ Forest: 'my hand > my board' });
//
// - "my" is you, the player at the bottom of the page, and "opponent" is the player at the top.
// - Say what Forge says happened with moved(), resolved() and fizzled(). Forge says nothing when a card changes controller, becomes
//   playable or comes back from a cancelled cast. The first two need only the new table, and a cancelled cast has cancelCast().
// - The flights have every card that moved, also one that only made room for another, such as "slid within my hand".
//   A card that kept still, or grew into place, is left out. A card you cannot see, such as one that is milled, reads
//   "a face-down card", and an ability on the stack reads "Bear's ability".
// - A destroyed or exiled permanent does not fly. It reads "destroyed on my board" or "exiled on my board".
// - The real board code draws each table, on the page that fakebrowser.ts stands in for. What only CSS moves, such as an attacker's
//   step forward, is not seen.
// - To say something new about the cards, such as what is attached to what, add a property to Table and use it in modelOf().

import { vi } from 'vitest';
import page from '../../main/resources/web/index.html?raw';
import type { Actions } from '../../main/ts/actions';
import { renderMatch, resetTable } from '../../main/ts/match/board';
import { createModel, type Model } from '../../main/ts/model';
import type { CardView, GameEvent, ZoneType } from '../../main/ts/protocol';
import { cardIn, flightCopies, keyOf, moves, recordUnmaking, type Zone, ZONES } from './fakebrowser';

// A permanent is unmade on a canvas from its picture, and a test has neither. So that is only recorded, with how long it takes
vi.mock('../../main/ts/match/leaving', () => ({
  unmake: (card: HTMLElement, at: DOMRect, _size: unknown, _tapped: boolean, to: ZoneType) => recordUnmaking(card, at, to),
}));

/** Where a card can be. */
type Place = `${'my' | 'opponent'} ${Zone}` | 'stack';
/** A card's move from one place to another. */
type Move = `${Place | 'nowhere'} > ${Place}`;

const PLAYERS = { my: 2, opponent: 3 };

/**
 * The cards in each place. Copies of one card are numbered, such as "Forest 1" and "Forest 2", and pile together on the board.
 * A card named in another property must also be listed in its place. The spells on the stack are yours.
 */
type Table = { [place in Place]?: string[] } & {
  /** Tokens that left the board. Forge says that they moved to a zone, but they are not there afterwards. */
  goneTokens?: string[];
  /** Cards you may play from the place they are in, such as a graveyard. The page also shows them beside your hand. */
  playableFromThere?: string[];
  tapped?: string[];
  /** Creatures with a prepared spell, and the card of that spell. The page shows the spell under its creature. */
  preparedSpells?: Record<string, string>;
  /** Your commander. */
  commander?: string;
  /** Cards with an ability on the stack. */
  abilitiesOnStack?: string[];
  /** A spell you have cast and are asked to pay for. It is in no place until it is paid for, and then it is on the stack. */
  payingFor?: string;
  /** A spell your opponent has cast and not paid for yet. */
  opponentPayingFor?: string;
  /** The first turn has not started, as when the opening hands are drawn. */
  beforeFirstTurn?: boolean;
};

/** A card that is always on your board and never moves. The page does not fly a card you may now play when it had drawn no cards before. */
const BYSTANDER = 'Bystander';

/**
 * The table as Forge sends it to the page, as objects that name each other by number:
 * 1 is the game, 2 and 3 the players, keyOf() a card, 1000 + keyOf() what is printed on it, and 500 + keyOf() its spell or ability on the stack.
 */
function modelOf(table: Table, paying = !!table.payingFor): Model {
  const model = createModel();
  const put = (key: number, value: object) => { model.objects.set(key, { $key: key, ...value } as never); model.visible.add(key); };
  const refs = (cards: string[] = []) => cards.map(card => ({ ref: keyOf(card) }));
  const addCard = (card: string, zone: ZoneType, player: number) => {
    const key = keyOf(card), name = card.replace(/ \d+$/, ''), spell = table.preparedSpells?.[card];
    const view: Partial<CardView> = { CurrentState: { ref: 1000 + key }, Zone: zone, Owner: { ref: player }, Controller: { ref: player },
      Tapped: table.tapped?.includes(card), IsCommander: card === table.commander, PreparedSpell: spell ? { ref: keyOf(spell) } : undefined };
    put(key, view);
    // You cannot see the cards in a library or in your opponent's hand
    if (zone === 'Library' || (zone === 'Hand' && player === PLAYERS.opponent)) model.visible.delete(key);
    put(1000 + key, { Name: name, ImageKey: `c:${name}|TST|1`, Type: 'Creature' });
  };
  model.root = 1;
  model.localPlayers = [PLAYERS.my];
  const spells = table.stack ?? [], abilities = table.abilitiesOnStack ?? [];
  for (const card of spells) addCard(card, 'Stack', PLAYERS.my);
  for (const card of [...spells, ...abilities]) {
    put(500 + keyOf(card), { SourceCard: { ref: keyOf(card) }, ActivatingPlayer: { ref: PLAYERS.my }, Ability: abilities.includes(card) });
  }
  for (const whose of ['my', 'opponent'] as const) {
    const zones: Partial<Record<ZoneType, { ref: number }[]>> = { Flashback: whose === 'my' ? refs(table.playableFromThere) : [] };
    for (const [zone, type] of Object.entries(ZONES) as [Zone, ZoneType][]) {
      const place: Place = `${whose} ${zone}`, cards = [...(place === 'my board' ? [BYSTANDER] : []), ...table[place] ?? []];
      zones[type] = refs(cards);
      for (const card of cards) addCard(card, type, PLAYERS[whose]);
    }
    put(PLAYERS[whose], { Name: whose, Commander: whose === 'my' && table.commander ? refs([table.commander]) : [], ...zones });
  }
  put(1, { Players: Object.values(PLAYERS).map(ref => ({ ref })), Turn: table.beforeFirstTurn ? 0 : 1, Stack: [...spells, ...abilities].map(card => ({ ref: 500 + keyOf(card) })) });
  const button = { label: '', enabled: false };
  model.prompt = { t: 'prompt', message: '', priority: !paying, ok: button, cancel: button, focusOk: false, paying, endsTurn: false,
    selectable: [], selectableMin: 0, selectablePlayers: [], selectableStack: [], highlighted: [] } as unknown as Model['prompt'];
  return model;
}

/** Starts a new game. The page is built once, because the board code keeps parts of it between games. */
export function newGame(): void {
  if (vi.isFakeTimers()) wait();
  for (const copy of flightCopies()) copy.remove();
  lastTable = {};
  vi.useFakeTimers({ now: 0 });
  if (!document.getElementById('match')) {
    document.body.innerHTML = /<body[^>]*>([\s\S]*)<\/body>/.exec(page)![1].replace(/<script[\s\S]*?<\/script>/g, '');
    document.getElementById('match')!.hidden = false;
  }
  resetTable();
}

const actions = new Proxy({}, { get: () => () => {} }) as Actions;

/** Something Forge says happened, to a card or in the game. */
interface Happening { card?: string; from?: string; to?: string; event: GameEvent }

let lastTable: Table = {};

const cardsAt = (table: Table, place: string) => table[place as Place] ?? [];
const placed = (table: Table) => Object.keys(table).filter(key => /^(my|opponent) |^stack$/.test(key)).flatMap(key => cardsAt(table, key));

/** Stops a test whose tables and events do not agree, because the page would draw them and the test could pass for the wrong reason. */
function check(table: Table, happenings: Happening[]): void {
  const cards = placed(table), before = placed(lastTable);
  const twice = cards.find((card, i) => cards.indexOf(card) !== i);
  if (twice) throw new Error(`"${twice}" is in two places on this table`);
  const { goneTokens = [], playableFromThere = [], tapped = [], abilitiesOnStack = [], preparedSpells = {}, payingFor, opponentPayingFor } = table;
  const missing = [...playableFromThere, ...tapped, ...abilitiesOnStack, ...Object.entries(preparedSpells).flat()].find(card => !cards.includes(card));
  if (missing) throw new Error(`"${missing}" is not in any place on this table`);
  const unpaid = [payingFor, opponentPayingFor], known = [...cards, ...before, ...unpaid];
  const seen = new Set<string>();
  for (const { card, from, to } of happenings) {
    if (!card) continue;
    if (!known.includes(card)) throw new Error(`"${card}" is not on this table or the one before it`);
    const wasUnpaid = from === 'stack' && [lastTable.payingFor, lastTable.opponentPayingFor].includes(card);
    if (from && from !== 'nowhere' && !wasUnpaid && !seen.has(card) && !cardsAt(lastTable, from).includes(card)) {
      throw new Error(`"${card}" moved from ${from}, but it was not there on the table before`);
    }
    seen.add(card);
    const last = happenings.filter(h => h.card === card && h.to).at(-1)?.to;
    if (to && to === last && !cardsAt(table, to).includes(card) && !goneTokens.includes(card) && !(to === 'stack' && unpaid.includes(card))) {
      throw new Error(`"${card}" moved to ${to}, but it is not there on this table`);
    }
  }
}

/** Stops a test that forgot an event. Only a change of controller moves a card, from board to board, without one. */
function checkForgotten(table: Table, happenings: Happening[]): void {
  const placeIn = (from: Table, card: string) => [from.payingFor, from.opponentPayingFor].includes(card) ? 'stack'
    : Object.keys(ZONES).flatMap(zone => [`my ${zone}`, `opponent ${zone}`]).concat('stack').find(place => cardsAt(from, place).includes(card));
  for (const card of [...placed(table), table.payingFor, table.opponentPayingFor]) {
    if (!card || happenings.some(h => h.card === card && h.to)) continue;
    const was = placeIn(lastTable, card), is = placeIn(table, card);
    if (!was || was === is || (was.endsWith('board') && is?.endsWith('board'))) continue;
    const hint = lastTable.payingFor === card ? '. To cancel a spell, use cancelCast()' : '';
    throw new Error(`"${card}" went from ${was} to ${is}, but no moved() says so${hint}`);
  }
}

/** How each card moved, by card, such as { Forest: 'my hand > my board' }. A card that moved twice has both, joined by "then". */
type Flights = Record<string, string>;
export const NOTHING_FLEW: Flights = {};

function flightsIn(list: typeof moves): Flights {
  const out: Flights = {};
  for (const { card, path } of list) out[card] = out[card] ? `${out[card]}, then ${path}` : path;
  return out;
}

/** Changes the table to this one, with what Forge says happened. Returns the cards that flew because of it. */
export function changeTable(table: Table, ...happenings: Happening[]): Flights {
  check(table, happenings);
  checkForgotten(table, happenings);
  lastTable = table;
  moves.length = 0;
  renderMatch(modelOf(table), actions, happenings.map(h => h.event));
  return flightsIn(moves);
}

/** Shows the table that a test starts from, with every card at rest. */
export function showTable(table: Table): void {
  changeTable(table);
  wait();
}

/**
 * Cancels the spell you are paying for, which puts the table back to this one.
 * Forge sends no event for it, and closes the payment prompt one update after the card is back.
 */
export function cancelCast(table: Table): Flights {
  check(table, []);
  lastTable = table;
  moves.length = 0;
  renderMatch(modelOf(table, true), actions, []);
  renderMatch(modelOf(table), actions, []);
  return flightsIn(moves);
}

/** Lets this much time pass. Every flight has landed after the usual time. */
export const wait = (ms = 5000) => { vi.advanceTimersByTime(ms); };

/** When each flight of a card starts and ends, first to last, in milliseconds after the table changed. */
export function flightTimes(card: string): { start: number; end: number }[] {
  const times = moves.filter(m => m.card === card).map(({ start, end }) => ({ start, end })).sort((a, b) => a.start - b.start);
  if (!times.length) throw new Error(`"${card}" did not fly`);
  return times;
}

/** Where a card on the board or in your hand is shown at this moment, also part way through a flight. */
export function positionOf(card: string): { x: number; y: number } {
  const el = document.querySelector<HTMLElement>(`#match .card[data-key="${keyOf(card)}"]`);
  if (!el) throw new Error(`"${card}" is not shown on the board or in the hand`);
  const { x, y } = el.getBoundingClientRect();
  return { x, y };
}

/** How many cards the page shows on the stack, or the number it shows on a zone. */
export function countOf(place: 'stack' | `${'my' | 'opponent'} ${'library' | 'graveyard' | 'exile'}`): number {
  if (place === 'stack') return document.querySelectorAll('#stack .stack-item').length;
  const [whose, zone] = place.split(' ');
  return Number(document.querySelector(`#${whose === 'my' ? 'me' : 'opponent'} .zone-tile[data-zone="${ZONES[zone as Zone]}"] .zone-count`)?.textContent);
}

/** The names of the cards whose copies, made for a flight, are still on the page. */
export const copiesOnPage = () => flightCopies().map(cardIn);

/** Forge says that a card changed zone. "nowhere" is where a new token comes from. */
export function moved(card: string, move: Move): Happening {
  const [from, to] = move.split(' > ');
  const zoneOf = (place: string) => {
    if (place === 'nowhere') return undefined;
    if (place === 'stack') return { zone: 'Stack' as const };
    const [whose, ...zone] = place.split(' ');
    return { zone: ZONES[zone.join(' ') as Zone], player: { ref: PLAYERS[whose as 'my' | 'opponent'] } };
  };
  const event: GameEvent = { kind: 'cardMoved', card: { ref: keyOf(card) }, from: zoneOf(from), to: zoneOf(to) };
  return { card, from, to, event: to === 'stack' ? { ...event, caster: zoneOf(from)?.player } : event };
}

const leftStack = (card: string, failed: boolean): Happening => ({ card, event: { kind: 'stackResolved', source: { ref: keyOf(card) }, fizzled: failed } });
/** Forge says that a spell on the stack resolved. */
export const resolved = (card: string) => leftStack(card, false);
/** Forge says that a spell failed on the stack, because it was countered or lost its targets. */
export const fizzled = (card: string) => leftStack(card, true);

/** Forge says that the game starts, and who goes first. The page shows that player until firstPlayerShown(). */
export const gameStarts = (first: 'my' | 'opponent'): Happening => ({ event: { kind: 'gameStarted', first: { ref: PLAYERS[first] } } });

/** Ends the page's display of who goes first. It ends with a CSS animation, which a test does not run, so wait() does not end it. */
export function firstPlayerShown(): void {
  document.getElementById('first-reveal')!.dispatchEvent(Object.assign(new Event('animationend'), { animationName: 'first-reveal' }));
}
