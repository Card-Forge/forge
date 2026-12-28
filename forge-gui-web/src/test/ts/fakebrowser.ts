// The parts of a browser that the animation tests need and happy-dom does not have: where each card is on the page, animations and
// their clock. A test uses cardtable.ts instead. Change this file when the page gets a new place for cards, or animates in a new way.
// A copy that waits beside the stack while its spell is paid for is not modelled.

import { vi } from 'vitest';
import type { ZoneType } from '../../main/ts/protocol';

export type Zone = 'board' | 'hand' | 'library' | 'graveyard' | 'exile' | 'command zone';
export const ZONES: Record<Zone, ZoneType> = { board: 'Battlefield', hand: 'Hand', library: 'Library', graveyard: 'Graveyard', exile: 'Exile', 'command zone': 'Command' };

const W = 80, H = 110;
/** The top of each player's row, which holds their board and then their zones. Your hand has a row of its own. */
const ROWS = { opponent: 200, my: 500 }, HAND_Y = 850;
/** Where the zones of a row start. They are far to the right, so a crowded board or hand does not reach them. */
const FAN_X = 10100, TILES_X = 10200, STACK_X = 20000;
const TILES: Zone[] = ['command zone', 'library', 'graveyard', 'exile'];

/** A flight in progress. Its element is drawn between the two shifts until it ends. */
interface Flight { from: number[]; to: number[]; start: number; end: number }
const flights = new Map<HTMLElement, Flight>();

function placeOf(el: HTMLElement): DOMRect {
  if (el.style.position === 'fixed') {
    return new DOMRect(parseFloat(el.style.left), parseFloat(el.style.top), parseFloat(el.style.width), parseFloat(el.style.height));
  }
  if (el.closest('[hidden]')) return new DOMRect();
  const at = (x: number, y: number) => new DOMRect(x, y, W, H);
  const nth = (item: Element, all: string) => 100 * [...document.querySelectorAll(all)].indexOf(item);
  const row = el.closest('#me') ? ROWS.my : ROWS.opponent;
  const card = el.closest('.card[data-key]'), tile = el.closest<HTMLElement>('.zone-tile'), item = el.closest('.stack-item');
  if (card?.closest('#hand')) return at(nth(card, '#hand .card'), HAND_Y);
  if (card?.closest('.battlefield')) return at(nth(card, `#${card.closest('#me') ? 'me' : 'opponent'} .battlefield .card[data-key]`), row);
  if (tile) return at(TILES_X + 100 * TILES.findIndex(z => ZONES[z] === tile.dataset.zone), row);
  if (item) return at(STACK_X, nth(item, '#stack .stack-item'));
  if (el.id === 'stack') return at(STACK_X, 0);
  if (el.id === 'hand') return at(0, HAND_Y);
  if (el.matches('.hand-fan')) return at(FAN_X, row);
  return el.matches('.battlefield') ? at(0, row) : new DOMRect();
}

function nameOf(x: number, y: number): string {
  if (x >= STACK_X) return 'stack';
  if (Math.abs(y - HAND_Y) < 60) return 'my hand';
  const whose = Math.abs(y - ROWS.my) < 60 ? 'my' : Math.abs(y - ROWS.opponent) < 60 ? 'opponent' : null;
  if (!whose) return `somewhere at ${Math.round(x)},${Math.round(y)}`;
  if (x < FAN_X - 50) return `${whose} board`;
  return `${whose} ${x < TILES_X - 50 ? 'hand' : TILES[Math.round((x - TILES_X) / 100)]}`;
}

function shiftNow(el: HTMLElement): number[] {
  const f = flights.get(el);
  if (!f) return [0, 0];
  const t = Math.max(0, Math.min(1, (Date.now() - f.start) / (f.end - f.start)));
  return f.from.map((a, i) => a + (f.to[i] - a) * t);
}

/** Each card's moves since the table last changed, with how long after that each one starts and ends. */
export const moves: { card: string; path: string; start: number; end: number }[] = [];

const proto = HTMLElement.prototype;
const layout = { offsetWidth: 'width', offsetHeight: 'height', offsetLeft: 'x', offsetTop: 'y' } as const;
for (const [name, side] of Object.entries(layout)) {
  Object.defineProperty(proto, name, { configurable: true, get(this: HTMLElement) { return placeOf(this)[side]; } });
}
Object.defineProperty(proto, 'offsetParent', { configurable: true, get: () => null });
proto.getBoundingClientRect = function (this: HTMLElement) {
  const { x, y, width, height } = placeOf(this), [dx, dy] = shiftNow(this);
  return new DOMRect(x + dx, y + dy, width, height);
};
// cardmotion.ts asks whether an animation is a CSS transition, and there are none here
vi.stubGlobal('CSSTransition', class {});

/** An animation's end. It works as a promise does, but its callbacks run at once, so a test does not have to wait for them. */
class Ending {
  private readonly callbacks: ((landed: boolean) => void)[] = [];
  then(landed?: () => void, cancelled?: () => void): Ending {
    const next = new Ending();
    this.callbacks.push(ok => {
      const run = ok ? landed : cancelled;
      run?.();
      next.settle(ok || !!run);
    });
    return next;
  }
  catch(cancelled: () => void): Ending { return this.then(undefined, cancelled); }
  finally(run: () => void): Ending { return this.then(run, run); }
  settle(ok: boolean): void { for (const run of this.callbacks) run(ok); }
}

/** How far a keyframe moves its element. */
function shiftOf({ translate = '0 0', transform }: Keyframe): number[] {
  const shift = /^(-?[\d.]+)(?:px)? (-?[\d.]+)(?:px)?$/.exec(String(translate));
  if (!shift || String(transform).includes('translate')) throw new Error(`fakebrowser.ts cannot read how far this keyframe moves a card: ${transform ?? translate}`);
  return [Number(shift[1]), Number(shift[2])];
}

const running = new Map<HTMLElement, Set<Animation>>();
proto.getAnimations = function (this: HTMLElement) { return [...running.get(this) ?? []]; };
proto.animate = function (this: HTMLElement, frames: Keyframe[], { duration, delay = 0 }: KeyframeAnimationOptions) {
  const end = delay + Number(duration), card = cardIn(this);
  const all = running.get(this) ?? new Set();
  running.set(this, all);
  if (card) {
    const from = shiftOf(frames[0]), to = shiftOf(frames[frames.length - 1]), { x, y } = placeOf(this);
    if ([...from, ...to].some(Boolean)) {
      const start = nameOf(x + from[0], y + from[1]), stop = nameOf(x + to[0], y + to[1]);
      moves.push({ card, path: start === stop ? `slid within ${start}` : `${start} > ${stop}`, start: delay, end });
      flights.set(this, { from, to, start: Date.now() + delay, end: Date.now() + end });
    }
  }
  const finished = new Ending();
  const stop = (landed: boolean) => {
    if (!all.delete(animation)) return;
    if (!all.size) flights.delete(this);
    finished.settle(landed);
    (landed ? animation.onfinish : animation.oncancel)?.call(animation, new Event('finish') as AnimationPlaybackEvent);
  };
  const animation = { id: '', effect: { getTiming: () => ({ iterations: 1 }) }, finished, cancel: () => stop(false), finish: () => stop(true) } as unknown as Animation;
  all.add(animation);
  setTimeout(() => stop(true), end);
  return animation;
};

/** A permanent that is destroyed or exiled where it is, in place of the page's effect for it. Returns how long that takes. */
export function recordUnmaking(card: HTMLElement, at: DOMRect, to: ZoneType): number {
  const end = to === 'Exile' ? 540 : 870;
  moves.push({ card: cardIn(card) ?? '', path: `${to === 'Exile' ? 'exiled' : 'destroyed'} on ${nameOf(at.x, at.y)}`, start: 0, end });
  return end;
}

/** The number the page knows each card by. A name always has the same one, also in a later game, as Forge reuses its numbers. */
const keys = new Map<string, number>();
export function keyOf(card: string): number {
  if (!keys.has(card)) keys.set(card, 10 + keys.size);
  return keys.get(card)!;
}

/** What a player sees an element as: a card by its name, "Bear's ability" for an ability on the stack, or "a face-down card". */
export function cardIn(el: HTMLElement): string | null {
  // A card is hidden while it is cast (board.css), so a flight it makes then is not seen
  if (!el.matches('.card, .stack-item') || el.matches('.casting')) return null;
  if (el.matches('.card.back')) return 'a face-down card';
  const img = el.querySelector('img'), key = Number(el.matches('.stack-item') ? img?.dataset.key : el.dataset.key);
  // A stand-in made for the flight has no number, so its name is read from its picture
  const name = [...keys].find(([, k]) => k === key)?.[0] ?? /c:(.*?)\|/.exec(decodeURIComponent(img?.src ?? ''))?.[1] ?? 'an unknown card';
  return el.dataset.ability ? `${name}'s ability` : name;
}

/** The copies of cards that were made for a flight and are still on the page. */
export const flightCopies = () => [...document.querySelectorAll<HTMLElement>('.card, .stack-item')].filter(el => el.style.position === 'fixed');
