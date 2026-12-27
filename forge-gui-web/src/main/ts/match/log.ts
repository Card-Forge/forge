// The game log panel, kept scrolled to the newest entry unless the player has scrolled back

import { imageUrl, setSymbolText } from '../images';
import { hoverable } from '../preview';
import { byId, make } from '../dom';
import type { LogMessage } from '../protocol';
import { createNameSplitter } from './logtint';

const MAX_ENTRIES = 400;

// Whether the log stays scrolled to the newest entry. It is false while the player has scrolled back
let stick = true;
// True after a game's empty replay, so the last game's entries stay until the new game's first one
let stale = false;

export function initLog(): void {
  const log = byId('log');
  // Only the player's own scrolling counts. A thumbnail loading or old entries being removed also scrolls the log
  let handled = 0;
  const byHand = () => { handled = Date.now(); };
  for (const type of ['wheel', 'touchmove', 'pointerdown', 'keydown']) log.addEventListener(type, byHand, { passive: true });
  log.addEventListener('scroll', () => {
    if (Date.now() - handled < 1000) stick = log.scrollHeight - log.scrollTop - log.clientHeight < 24;
  });
  // When the prompt below grows, the log shrinks without a new entry. Without this the newest entry would go out of view
  new ResizeObserver(() => toBottom(log)).observe(log);
}

// The tints differ in lightness as well as hue, so they can be told apart with red-green colour blindness
const PLAYER_TINTS = ['#8fc3ff', '#f0a35e', '#c3a8ff', '#5fd0c0', '#f3a6c8', '#a9b7c9', '#d6c9f0'];

/** Returns a function that tints each player name in an element. @see {@link createNameSplitter} for the matching limits. */
function nameTinter(tints: readonly { name: string; colour: string }[]): (el: HTMLElement) => void {
  if (!tints.length) return () => {};
  const colours = new Map(tints.map(t => [t.name, t.colour]));
  const split = createNameSplitter([...colours.keys()]);

  return el => {
    const walker = document.createTreeWalker(el, NodeFilter.SHOW_TEXT);
    const texts: Text[] = [];
    while (walker.nextNode()) texts.push(walker.currentNode as Text);
    for (const text of texts) {
      const runs = split(text.data);
      if (!runs.some(run => run.name !== null)) continue;
      text.replaceWith(...runs.map(run => {
        if (run.name === null) return document.createTextNode(run.text);
        const who = make('b', 'log-player');
        who.style.color = colours.get(run.name) ?? '';
        who.textContent = run.text;
        return who;
      }));
    }
  };
}

/** The colour each player's name takes in the log and the chat. */
export function logTints(players: readonly { name: string; local: boolean }[]): { name: string; colour: string }[] {
  let next = 0;
  return players.filter(p => p.name).map(p => ({ name: p.name, colour: p.local ? 'var(--accent-2)' : PLAYER_TINTS[next++ % PLAYER_TINTS.length] }));
}

/** Empties the log for a match the page has just opened, so the last match's entries never show in it. */
export function clearLog(): void {
  byId('log').replaceChildren();
  stale = false;
  stick = true;
}

// The server replays the whole log on connect (full) and sends new entries after that
export function appendLog(msg: LogMessage, tints: readonly { name: string; colour: string }[] = []): void {
  const root = byId('log');
  if (msg.full && !msg.entries.length) {
    stale = true;
    return;
  }
  if (msg.full || stale) {
    clearLog();
  }
  const tint = nameTinter(tints);
  for (const { entry, imageKey } of msg.entries.slice(-MAX_ENTRIES)) {
    // The type's class is prefixed because a bare class (mana, turn) would match the board's CSS rule of the same name
    const el = make('div', `log-entry log-${entry.type.toLowerCase()}`);
    // Entries about a card show it, as the desktop log does
    if (imageKey) {
      const thumb = make('img', 'thumb');
      thumb.alt = '';
      thumb.src = imageUrl(imageKey);
      thumb.dataset.key = String(entry.sourceCard?.ref);
      thumb.dataset.zoom = thumb.src;
      thumb.addEventListener('error', () => thumb.remove());
      // A thumbnail that loads after the entry makes the log taller. Without this the newest line would be off screen
      thumb.addEventListener('load', () => toBottom(root));
      hoverable(thumb);
      el.append(thumb);
    }
    const text = document.createElement('span');
    setSymbolText(text, entry.message);
    tint(text);
    el.append(text);
    root.append(el);
  }
  while (root.childElementCount > MAX_ENTRIES) root.firstChild?.remove();
  toBottom(root);
}

function toBottom(root: HTMLElement): void {
  if (stick) {
    root.scrollTop = root.scrollHeight;
  }
}
