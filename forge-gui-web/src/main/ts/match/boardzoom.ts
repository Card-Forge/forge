// Zooms and pans a crowded battlefield. At Fit, a row too wide for the board overlaps its cards (battlefield.ts). Zoomed,
// the cards keep their own spacing at the chosen scale, and the player drags or scrolls the board to see the rest

import { byId, make, q, relayout } from '../dom';
import { t } from '../text';
import { trackDrag } from '../press';
import { repaintWhileMoving } from './overlay';

/** The scale and offset of a zoomed board, in pixels of the battlefield's own box. A board at Fit has none. */
interface View { z: number; x: number; y: number; }

/** A battlefield's control. The battlefield is rebuilt when its seat is, so everything here is kept per battlefield, not per seat. */
interface Controls {
  seat: HTMLElement;
  level: HTMLButtonElement;
  out: HTMLButtonElement;
  in: HTMLButtonElement;
  map: SVGSVGElement;
  fades: HTMLElement[];
  tracks: HTMLElement[];
  trackTimer: number;
}

interface Box { x0: number; y0: number; x1: number; y1: number; }
interface CardBox { x: number; y: number; w: number; h: number; }

const LEVELS = [0.6, 0.8, 1, 1.5, 2];
const MIN_Z = 0.5;
const MAX_Z = 2.5;
const MAP_W = 64;
const MAP_H = 26;
/** How long the position bars stay after the board stops moving. */
const TRACK_MS = 900;
/** A mouse wheel notch is about 100. Each event zooms by at most this much, so one notch is a step and not the whole range. */
const MAX_WHEEL = 25;

const views = new WeakMap<HTMLElement, View>();
const controls = new WeakMap<HTMLElement, Controls>();

export function isZoomed(seat: HTMLElement): boolean {
  const board = seat.querySelector<HTMLElement>(':scope > .battlefield');
  return !!board && views.has(board);
}

/** Called after each draw of a seat's battlefield, and again once its cards settle. The cards may have moved, so the view is kept inside them. */
export function updateZoom(seat: HTMLElement): void {
  const board = seat.querySelector<HTMLElement>(':scope > .battlefield');
  if (!board) return;
  if (!controls.has(board)) build(seat, board);
  if (views.has(board) || seat.classList.contains('squeezed')) apply(board);
}

/** Puts every board back to Fit. A new game, or a change to the phone layout, starts unzoomed. */
export function resetZoom(): void {
  for (const board of document.querySelectorAll<HTMLElement>('#match .seat.zoomed > .battlefield')) unzoom(board);
}

function build(seat: HTMLElement, board: HTMLElement): void {
  // A seat's previous battlefield took its view with it
  seat.classList.remove('zoomed', 'panning');
  const bar = make('div', 'board-zoom');
  bar.innerHTML = `<button class="out"><svg viewBox="0 0 16 16"><path d="M3.5 8h9"/></svg></button>
    <button class="level"></button>
    <button class="in"><svg viewBox="0 0 16 16"><path d="M3.5 8h9M8 3.5v9"/></svg></button>
    <svg class="map" viewBox="0 0 ${MAP_W} ${MAP_H}" role="img"></svg>`;
  const c: Controls = {
    seat,
    level: q(bar, '.level'),
    out: q(bar, '.out'),
    in: q(bar, '.in'),
    map: bar.querySelector('.map')!,
    fades: ['l', 'r', 't', 'b'].map(side => make('div', `board-fade ${side}`)),
    tracks: ['x', 'y'].map(axis => make('div', `board-track ${axis}`)),
    trackTimer: 0,
  };
  c.out.title = c.out.ariaLabel = t('lblWebBoardZoomOut');
  c.in.title = c.in.ariaLabel = t('lblWebBoardZoomIn');
  c.level.title = t('lblWebBoardZoomFit');
  c.map.ariaLabel = t('lblWebBoardOverview');
  controls.set(board, c);
  // Your seat is not positioned, because your portrait is placed against the page. So your control goes in the page's grid, over the top-right corner of your area
  if (seat.id === 'me') {
    bar.classList.add('mine');
    document.querySelector('#match > .board-zoom.mine')?.remove();
    byId('match').append(bar);
  } else {
    seat.append(bar);
  }
  board.append(...c.fades, ...c.tracks);

  c.in.onclick = () => zoomTo(board, views.has(board) ? LEVELS.find(l => l > views.get(board)!.z + 1e-3) ?? MAX_Z : 1);
  c.out.onclick = () => zoomTo(board, views.has(board) ? [...LEVELS].reverse().find(l => l < views.get(board)!.z - 1e-3) ?? MIN_Z : 0.8);
  c.level.onclick = () => fit(board);

  c.map.addEventListener('pointerdown', e => {
    if (e.button !== 0) return;
    e.preventDefault();
    if (!views.has(board)) zoomTo(board, 1);
    centreOnMap(board, e);
    trackDrag(e, 0, {
      start: () => { seat.classList.add('panning'); },
      move: ev => { if (ev.pointerId === e.pointerId) centreOnMap(board, ev); },
      end: () => { seat.classList.remove('panning'); },
    });
  });

  // Dragging an empty part of a zoomed board pans it. A card keeps its own press, click and combat drag
  board.addEventListener('pointerdown', e => {
    const v = views.get(board);
    if (!v || e.button !== 0 || (e.target as Element).closest('.card')) return;
    e.preventDefault();
    const from = { x: v.x - e.clientX, y: v.y - e.clientY };
    trackDrag(e, 3, {
      start: () => { seat.classList.add('panning'); },
      move: ev => {
        if (ev.pointerId !== e.pointerId) return;
        v.x = from.x + ev.clientX;
        v.y = from.y + ev.clientY;
        moved(board);
      },
      end: () => { seat.classList.remove('panning'); },
    });
  });
  board.addEventListener('dblclick', e => {
    if (views.has(board) && !(e.target as Element).closest('.card')) fit(board);
  });
  // On a board with the control, Ctrl and the wheel, or a trackpad pinch, zooms at the pointer. The wheel alone pans a zoomed board
  let wheeling = 0;
  board.addEventListener('wheel', e => {
    const v = views.get(board);
    if (!v && !(e.ctrlKey && seat.classList.contains('squeezed'))) return;
    e.preventDefault();
    seat.classList.add('panning');
    clearTimeout(wheeling);
    wheeling = window.setTimeout(() => seat.classList.remove('panning'), 150);
    if (e.ctrlKey) {
      const r = board.getBoundingClientRect();
      const step = Math.max(-MAX_WHEEL, Math.min(MAX_WHEEL, e.deltaY));
      zoomTo(board, Math.min(MAX_Z, Math.max(MIN_Z, (v?.z ?? 1) * Math.exp(-step * 0.01))), e.clientX - r.left, e.clientY - r.top);
      return;
    }
    v!.x -= e.shiftKey ? e.deltaY : e.deltaX;
    v!.y -= e.shiftKey ? 0 : e.deltaY;
    moved(board);
  }, { passive: false });
}

/** Zooms to scale z, keeping the point (ax, ay) of the board's box where it is. */
function zoomTo(board: HTMLElement, z: number, ax?: number, ay?: number): void {
  let v = views.get(board);
  if (!v) {
    v = { z: 1, x: 0, y: 0 };
    views.set(board, v);
    controls.get(board)!.seat.classList.add('zoomed');
    // The overlap goes at once, so the cards are measured at their own spacing. The next draw keeps it off
    for (const g of board.querySelectorAll<HTMLElement>('.group')) g.style.removeProperty('--overlap');
    relayout();
  }
  const px = ax ?? board.clientWidth / 2;
  // The buttons zoom about the middle of the owner's edge, so the cards stay beside the player
  const py = ay ?? (getComputedStyle(board).flexDirection === 'column-reverse' ? board.clientHeight : 0);
  const cx = (px - v.x) / v.z;
  const cy = (py - v.y) / v.z;
  v.z = z;
  v.x = px - cx * z;
  v.y = py - cy * z;
  moved(board);
}

function fit(board: HTMLElement): void {
  unzoom(board);
  relayout();
}

function unzoom(board: HTMLElement): void {
  views.delete(board);
  controls.get(board)?.seat.classList.remove('zoomed', 'panning');
  for (const row of board.querySelectorAll<HTMLElement>(':scope > .row')) {
    row.style.transform = '';
    row.style.transformOrigin = '';
  }
}

/** An element's position in the battlefield's box, ignoring transforms. A row can be the offset parent of what it holds. */
function offsetIn(el: HTMLElement, board: HTMLElement): { x: number; y: number } {
  let x = 0;
  let y = 0;
  for (let at: HTMLElement | null = el; at && at !== board; at = at.offsetParent as HTMLElement | null) {
    x += at.offsetLeft;
    y += at.offsetTop;
  }
  return { x, y };
}

function cardBoxes(board: HTMLElement): CardBox[] {
  return [...board.querySelectorAll<HTMLElement>('.group > .slot')].map(s => ({ ...offsetIn(s, board), w: s.offsetWidth, h: s.offsetHeight }));
}

function extent(cards: CardBox[]): Box {
  return cards.reduce<Box>((b, k) => ({
    x0: Math.min(b.x0, k.x), y0: Math.min(b.y0, k.y), x1: Math.max(b.x1, k.x + k.w), y1: Math.max(b.y1, k.y + k.h),
  }), { x0: Infinity, y0: Infinity, x1: -Infinity, y1: -Infinity });
}

/** Keeps the cards over the board. Cards larger than the board always cover it, and smaller ones stay inside it. */
function clamp(board: HTMLElement, v: View, c: Box): void {
  const within = (at: number, near: number, far: number) => Math.min(Math.max(near, far), Math.max(Math.min(near, far), at));
  v.x = within(v.x, -c.x0 * v.z, board.clientWidth - c.x1 * v.z);
  v.y = within(v.y, -c.y0 * v.z, board.clientHeight - c.y1 * v.z);
}

/** The player moved the board, so the position bars show and the arrows over the board follow it. */
function moved(board: HTMLElement): void {
  const c = controls.get(board)!;
  apply(board);
  for (const tr of c.tracks) tr.classList.add('live');
  clearTimeout(c.trackTimer);
  c.trackTimer = window.setTimeout(() => { for (const tr of c.tracks) tr.classList.remove('live'); }, TRACK_MS);
  repaintWhileMoving();
}

/** Places the rows for the view, and draws the overview, the edge fades, the position bars and the label. */
function apply(board: HTMLElement): void {
  const c = controls.get(board);
  // A hidden seat, such as an unopened tab, has no size. Its view is kept for when it shows again
  if (!c || !board.clientWidth) return;
  const v = views.get(board);
  const cards = cardBoxes(board);
  const box = extent(cards);
  const empty = !(box.x1 > box.x0 && box.y1 > box.y0);
  if (v && !empty) {
    clamp(board, v, box);
    // Each row scales about the battlefield's corner, so the rows move as one surface
    for (const row of board.querySelectorAll<HTMLElement>(':scope > .row')) {
      row.style.transformOrigin = `${-row.offsetLeft}px ${-row.offsetTop}px`;
      row.style.transform = `translate(${v.x}px, ${v.y}px) scale(${v.z})`;
    }
  }
  c.level.textContent = v ? `${Math.round(v.z * 100)}%` : t('lblWebBoardZoomFit');
  c.in.disabled = !!v && v.z >= MAX_Z - 1e-3;
  c.out.disabled = !!v && v.z <= MIN_Z + 1e-3;
  if (empty) {
    c.map.innerHTML = '';
    return;
  }
  const s = scaleOf(box);
  const ox = (MAP_W - (box.x1 - box.x0) * s) / 2;
  const oy = (MAP_H - (box.y1 - box.y0) * s) / 2;
  const X = (x: number) => ox + (x - box.x0) * s;
  const Y = (y: number) => oy + (y - box.y0) * s;
  let svg = cards.map(k => `<rect class="card-dot" x="${X(k.x).toFixed(1)}" y="${Y(k.y).toFixed(1)}" width="${Math.max(1, k.w * s * 0.8).toFixed(1)}" height="${Math.max(1, k.h * s * 0.8).toFixed(1)}" rx=".5"/>`).join('');
  const more = { l: false, r: false, t: false, b: false };
  if (v) {
    const seen = { x0: -v.x / v.z, y0: -v.y / v.z, x1: (board.clientWidth - v.x) / v.z, y1: (board.clientHeight - v.y) / v.z };
    more.l = seen.x0 > box.x0 + 2;
    more.r = seen.x1 < box.x1 - 2;
    more.t = seen.y0 > box.y0 + 2;
    more.b = seen.y1 < box.y1 - 2;
    const x0 = Math.max(0, X(seen.x0)), x1 = Math.min(MAP_W, X(seen.x1)), y0 = Math.max(0, Y(seen.y0)), y1 = Math.min(MAP_H, Y(seen.y1));
    svg += `<rect class="in-view" x="${x0.toFixed(1)}" y="${y0.toFixed(1)}" width="${Math.max(0, x1 - x0).toFixed(1)}" height="${Math.max(0, y1 - y0).toFixed(1)}" rx="2"/>`;
    const fx = (seen.x1 - seen.x0) / (box.x1 - box.x0), fy = (seen.y1 - seen.y0) / (box.y1 - box.y0);
    c.tracks[0].hidden = fx >= 1;
    c.tracks[1].hidden = fy >= 1;
    c.tracks[0].style.left = `${Math.max(0, (seen.x0 - box.x0) / (box.x1 - box.x0)) * 100}%`;
    c.tracks[0].style.width = `${Math.min(1, fx) * 100}%`;
    c.tracks[1].style.top = `${Math.max(0, (seen.y0 - box.y0) / (box.y1 - box.y0)) * 100}%`;
    c.tracks[1].style.height = `${Math.min(1, fy) * 100}%`;
  }
  c.map.innerHTML = svg;
  for (const f of c.fades) f.classList.toggle('on', more[f.classList[1] as keyof typeof more]);
}

function centreOnMap(board: HTMLElement, e: PointerEvent): void {
  const v = views.get(board);
  const c = controls.get(board);
  if (!v || !c) return;
  const box = extent(cardBoxes(board));
  const r = c.map.getBoundingClientRect();
  const s = scaleOf(box);
  const x = box.x0 + (e.clientX - r.left - (MAP_W - (box.x1 - box.x0) * s) / 2) / s;
  const y = box.y0 + (e.clientY - r.top - (MAP_H - (box.y1 - box.y0) * s) / 2) / s;
  v.x = board.clientWidth / 2 - x * v.z;
  v.y = board.clientHeight / 2 - y * v.z;
  moved(board);
}

const scaleOf = (box: Box) => Math.min((MAP_W - 4) / (box.x1 - box.x0), (MAP_H - 4) / (box.y1 - box.y0));
