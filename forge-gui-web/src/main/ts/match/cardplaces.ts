// Records where every card is drawn before the board is redrawn, so cardmotion.ts knows where each move starts

import type { Place } from '../protocol';

/** Where a card was drawn and its old element, so a trip can still run after the element has left the page. */
export interface Snapshot {
  rect: DOMRect;
  ghost: HTMLElement | null;
  /** Its centre in the layout, before any transform. A tilt or an attacker's step forward does not change it. */
  laid?: { x: number; y: number };
  /** Its size in the layout, before any transform, so a copy of a tapped card is rotated as the card was. */
  size?: { w: number; h: number };
  /** How far a slide or flight in progress has moved it from its resting place. */
  drift?: { x: number; y: number };
  /** Whether it was tapped. It is stored because the ghost is the live element and keeps changing after the snapshot. */
  tapped?: boolean;
}

/**
 * Every card drawn just before the board was redrawn, by the place it is drawn and its key. The same card can be drawn in
 * more than one place, such as a prepared spell under its creature and in the hand strip, so these must not overwrite each other.
 */
const lastSeen = new Map<string, Snapshot>();
/** The snapshot that best represents each card for a move event, by card key. It covers the hand, board, stack, open zones and zone tile tops. */
const moveSeen = new Map<string, Snapshot>();
/** The card copy the player last clicked or dragged, so a move from a zone that shows more than one copy starts from the one they used. */
const pickedFrom = new Map<string, { region: string; el: HTMLElement }>();
/** Where a card will rest when its flight ends. It is stored because a flight's transform changes what the element measures. */
const resting = new Map<string, DOMRect>();

/** Set for a new table. Its cards reuse the old table's keys, so the old positions say nothing about where they come from. */
let fresh = false;

/** Forgets every place the next time the board is redrawn, for a new table. */
export function forgetPlaces(): void {
  resting.clear();
  pickedFrom.clear();
  fresh = true;
}

/** Records where every card is just before the board is redrawn, because the board can also move between frames without an event. */
export function noteBoard(): void {
  if (fresh) {
    fresh = false;
    lastSeen.clear();
    moveSeen.clear();
    pickedFrom.clear();
    ownPlace.clear();
    covered = new Set();
    lastShape = '';
    lastHand = '';
    return;
  }
  notePiles();
  note();
}

/** The place on the page a card element is drawn. A card shown in two places has a snapshot for each. */
function regionOf(el: HTMLElement): string {
  if (el.closest('#zones')) return 'zones';
  if (el.closest('#hand')) return 'hand';
  const seat = el.closest<HTMLElement>('.seat');
  if (seat) {
    const owner = seat.dataset.player ?? seat.id;
    return el.closest('.battlefield') ? 'board' : `seat:${owner}`;
  }
  return '';
}

const seenKey = (region: string, key: string) => `${region}\u0000${key}`;

export const anythingSeen = () => lastSeen.size > 0;

/** The old snapshot of a card in one place on the page. */
export function seenIn(region: string, key: string): Snapshot | undefined {
  return lastSeen.get(seenKey(region, key));
}

/** The old snapshot of a card in the place that best represents it for a move. */
export function seenAnywhere(key: string): Snapshot | undefined {
  return moveSeen.get(key);
}

/** The old snapshot of a card element in the place it is drawn. */
export function seenAt(el: HTMLElement, key = el.dataset.key as string): Snapshot | undefined {
  return seenIn(regionOf(el), key);
}

/** Every card element already drawn for a key, such as a prepared spell's hand copy and battlefield ghost. */
export function drawnCopies(key: string): Set<HTMLElement> {
  const copies = new Set<HTMLElement>();
  const suffix = `\u0000${key}`;
  for (const [name, snapshot] of lastSeen) {
    if (name.endsWith(suffix) && snapshot.ghost) {
      copies.add(snapshot.ghost);
    }
  }
  const best = moveSeen.get(key)?.ghost;
  if (best) {
    copies.add(best);
  }
  return copies;
}

/** Records which drawn copy of a card the player used, so its move can start from there even if the game zone has no copy of its own. */
export function noteCardOrigin(el: HTMLElement): void {
  const key = el.dataset.key;
  const region = regionOf(el);
  if (key && region) {
    pickedFrom.set(key, { region, el });
  }
}

/** Where a moving card came from. A card drawn in more than one place starts from the copy the player used, or from the zone its move began in. */
export function seenFor(key: string, from: Place | undefined): Snapshot | undefined {
  const picked = pickedFrom.get(key);
  if (picked) {
    pickedFrom.delete(key);
    const was = seenIn(picked.region, key);
    if (was?.ghost === picked.el) {
      return was;
    }
  }
  if (from?.zone === 'Battlefield') {
    return seenIn('board', key) ?? moveSeen.get(key);
  }
  if (from?.zone === 'Hand') {
    return seenIn('hand', key) ?? moveSeen.get(key);
  }
  return moveSeen.get(key);
}

/** Whether a card is in the middle of a move. An endless animation, such as a flyer's hover, does not count. */
function moving(el: HTMLElement): boolean {
  return el.getAnimations().some(a => a.effect?.getTiming().iterations !== Infinity);
}

export function restingRect(el: HTMLElement): DOMRect {
  const key = el.dataset.key as string;
  const held = resting.get(key);
  if (held && moving(el)) {
    return held;
  }
  resting.delete(key);
  return el.getBoundingClientRect();
}

export function setRestingRect(key: string, rect: DOMRect): void {
  resting.set(key, rect);
}

const CARDS = '#me .card[data-key], #opponent .card[data-key], #hand .card[data-key], #zones .card[data-key]';
export const HAND_CARDS = '#hand .card[data-key]';
export const ZONE_CARDS = '#zones .card[data-key]';
export const stackItems = () => [...document.querySelectorAll<HTMLElement>('#stack .stack-item:not(.awaiting)')];

/** Where the page layout puts an element's centre. Offsets ignore every transform, but a bounding box does not. */
export function laidCentre(el: HTMLElement): { x: number; y: number } {
  let x = el.offsetWidth / 2;
  let y = el.offsetHeight / 2;
  for (let at: HTMLElement | null = el; at; at = at.offsetParent as HTMLElement | null) {
    x += at.offsetLeft - (at.offsetParent?.scrollLeft ?? 0);
    y += at.offsetTop - (at.offsetParent?.scrollTop ?? 0);
  }
  return { x, y };
}

/** The keys of the cards a pile holds behind its top card. They have no element, but they have not moved. */
let covered = new Set<string>();
/** The cards drawn last frame with their own element, not folded into a pile. */
const ownPlace = new Set<string>();

function notePiles(): void {
  covered = new Set();
  for (const { keys, top } of pileSlots()) {
    for (const key of keys) {
      if (key !== top.dataset.key) {
        covered.add(key);
      }
    }
  }
}

export function pileSlots(): { keys: string[]; top: HTMLElement }[] {
  const out: { keys: string[]; top: HTMLElement }[] = [];
  for (const slot of document.querySelectorAll<HTMLElement>('.slot[data-members]')) {
    const top = slot.querySelector<HTMLElement>(':scope > .card:last-child');
    if (top) {
      out.push({ keys: (slot.dataset.members ?? '').split(','), top });
    }
  }
  return out;
}

/** The battlefields' slots in order, each with its cards. The result changes only when what a row holds changes. */
function boardShape(): string {
  // A zone that switches between one line and two moves its cards as much as a card arriving or leaving
  const lines = [...document.querySelectorAll<HTMLElement>('.battlefield .group')].map(g => g.dataset.lines ?? '').join('');
  return lines + '#' + [...document.querySelectorAll<HTMLElement>('#me .battlefield .slot, #opponent .battlefield .slot')]
    .map(slot => `${slot.dataset.members ?? ''}:${[...slot.querySelectorAll<HTMLElement>('.card')].map(c => c.dataset.key).join('+')}`)
    .join('|');
}

const handShape = () => [...document.querySelectorAll<HTMLElement>(HAND_CARDS)].map(c => c.dataset.key).join(',');

let lastShape = '';
let lastHand = '';
let lastZones = '';
const zonesShape = () => [...document.querySelectorAll<HTMLElement>(ZONE_CARDS)].map(c => c.dataset.key).join(',');

/** Whether what a row on the battlefield holds has changed since the last frame. */
export const boardChanged = () => boardShape() !== lastShape;
export const handChanged = () => handShape() !== lastHand;
export const zonesChanged = () => zonesShape() !== lastZones;

/** Whether a card had its own element last frame, not folded into a pile. */
export const hadOwnPlace = (key: string) => ownPlace.has(key);

/** Where a hovered hand card rests. It is computed from the resting transform (hand.css), because setting that transform would cut the hover rise short. */
function unhovered(el: HTMLElement): DOMRect {
  const style = getComputedStyle(el);
  const [ox, oy] = style.transformOrigin.split(' ').map(parseFloat);
  const w = el.offsetWidth, h = el.offsetHeight;
  // The box that holds the card's corners under a transform, measured from its transform origin
  const reach = (m: DOMMatrix) => {
    const corners = [[0, 0], [w, 0], [0, h], [w, h]].map(([x, y]) => m.transformPoint(new DOMPoint(x - ox, y - oy)));
    const xs = corners.map(p => p.x), ys = corners.map(p => p.y);
    return { left: Math.min(...xs), top: Math.min(...ys), right: Math.max(...xs), bottom: Math.max(...ys) };
  };
  const now = reach(new DOMMatrix(style.transform === 'none' ? undefined : style.transform));
  const rect = el.getBoundingClientRect();
  const drop = parseFloat(el.style.getPropertyValue('--drop')) || 0;
  const tilt = parseFloat(el.style.getPropertyValue('--tilt')) || 0;
  const rest = reach(new DOMMatrix().translate(0, drop).rotate(tilt));
  const x = rect.left - now.left, y = rect.top - now.top;
  return new DOMRect(x + rest.left, y + rest.top, rest.right - rest.left, rest.bottom - rest.top);
}

/** Records where every card is now, for the moves in the next frame. */
function note(): void {
  lastShape = boardShape();
  lastHand = handShape();
  lastZones = zonesShape();
  lastSeen.clear();
  moveSeen.clear();
  ownPlace.clear();
  for (const el of document.querySelectorAll<HTMLElement>(CARDS)) {
    // Store the element itself. An element that leaves the page is never reused, so it keeps this frame's look for a ghost
    const rest = el.matches('#hand .card:hover') ? unhovered(el) : restingRect(el);
    const now = moving(el) ? el.getBoundingClientRect() : rest;
    const key = el.dataset.key as string;
    const snapshot: Snapshot = {
      rect: rest, ghost: el, laid: laidCentre(el), size: { w: el.offsetWidth, h: el.offsetHeight }, tapped: el.classList.contains('tapped'),
      drift: { x: now.left + now.width / 2 - (rest.left + rest.width / 2), y: now.top + now.height / 2 - (rest.top + rest.height / 2) },
    };
    lastSeen.set(seenKey(regionOf(el), key), snapshot);
    // The last element in document order represents the card for moves, as before. The places the move starts from override this
    moveSeen.set(key, snapshot);
    ownPlace.add(key);
  }
  for (const el of stackItems()) {
    const key = el.querySelector('img')?.dataset.key;
    if (key && !moveSeen.has(key)) {
      moveSeen.set(key, { rect: el.getBoundingClientRect(), ghost: null });
    }
  }
  // The top card of a zone tile, such as a commander in its tile, starts from its picture there
  for (const img of document.querySelectorAll<HTMLElement>('.zone-tile img[data-key]:not([hidden])')) {
    const key = img.dataset.key as string;
    const rect = img.getBoundingClientRect();
    if (key && rect.width && !moveSeen.has(key)) {
      moveSeen.set(key, { rect, ghost: null });
    }
  }
  // A copy folded into a pile is at the pile's top card, so if it leaves, it leaves from there
  for (const { keys, top } of pileSlots()) {
    const topKey = top.dataset.key as string;
    const shown = seenIn(regionOf(top), topKey) ?? moveSeen.get(topKey);
    for (const key of keys) {
      if (shown && covered.has(key)) {
        const copy = { ...shown };
        lastSeen.set(seenKey(regionOf(top), key), copy);
        moveSeen.set(key, copy);
      }
    }
  }
}
