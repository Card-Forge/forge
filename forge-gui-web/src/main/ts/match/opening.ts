// The opening hand on a desktop. After who goes first, the hand is laid out large over the board with the mulligan's questions,
// in the coin toss's panel style. Keeping lowers it into the hand row. A phone keeps its hand drawer (hand.ts)

import { game, me, players, type Model } from '../model';
import { byId, make, replay } from '../dom';
import { leave } from '../closing';
import { isPortrait } from '../form';
import { keyName } from '../keys';
import { boundKeys } from '../settings';
import { t } from '../text';
import { starterShowing } from './firstplayer';
import { layOutHand } from './hand';
import type { Actions } from '../actions';
import type { GameEvent, Prompt, PromptButton } from '../protocol';

/** Mulligans taken this game, by player key. */
const mulligans = new Map<number, number>();
/** The panel was open in the last frame. While the other players decide, it stays open with nothing to answer. */
let open = false;
/** The hand's cards at the end of the last frame. A card dealt since then is flown by its deal, not slid (cardmotion.ts). */
let lastHand = new Set<string>();
/** The opening question the player last answered, and whether another follows: a mulligan deals a new hand, and the cards a London mulligan puts on the bottom are chosen before its next keep question. */
let answered: { prompt: Prompt; more: boolean } | null = null;
/** The player answered Mulligan this game. Their own mulligan event arrives only after a London mulligan's bottom question. */
let tookMulligan = false;

/**
 * Notes the player's answer to an opening question. After the last answer the hand goes down at once. The first turn's state arrives
 * moments later and is held while its banner shows (pacer.ts), so a hand that waited for it would stay up through the banner.
 */
export function noteOpeningAnswer(model: Model, ok: boolean): void {
  const p = model.prompt;
  if (!p?.opening || !(ok ? p.ok.enabled : p.cancel.enabled)) return;
  if (p.opening === 'keep' && !ok) tookMulligan = true;
  answered = { prompt: p, more: p.opening === 'keep' ? !ok : tookMulligan };
}

export function resetOpening(): void {
  mulligans.clear();
  tookMulligan = false;
  open = false;
  lastHand = new Set();
  answered = null;
  document.getElementById('opening')?.remove();
  document.getElementById('match')?.classList.remove('opening');
}

/**
 * Run after the hand is drawn, so a change of layout slides the hand's cards from where they were. A hand that was hidden
 * while who goes first was shown has not been seen anywhere, so it is not slid: its deal flies the cards into the panel (cardmotion.ts).
 */
export function renderOpening(model: Model, actions: Actions, events: readonly GameEvent[], wasHidden: boolean): void {
  for (const e of events) {
    if (e.kind === 'gameStarted') {
      mulligans.clear();
      tookMulligan = false;
    }
    if (e.kind === 'mulliganed') mulligans.set(e.player.ref, (mulligans.get(e.player.ref) ?? 0) + 1);
  }
  const p = model.prompt;
  const before = !game(model)?.Turn && !model.gameOver && !model.spectating && !!me(model) && !isPortrait() && !starterShowing();
  // Between its own answers the panel stays open with nothing to answer. Any other question before the first turn is the prompt's
  if (p?.opening && p !== answered?.prompt) answered = null;
  const show = before && (answered ? answered.more : !!p?.opening);
  if (show !== open) {
    const move = () => {
      byId('match').classList.toggle('opening', show);
      // The hand was laid out for the old place this frame (renderHand)
      layOutHand();
    };
    if (wasHidden) move();
    else slideHand(move);
  }
  open = show;
  lastHand = new Set([...document.querySelectorAll<HTMLElement>('#hand .card')].map(el => el.dataset.key ?? ''));
  let panel = document.getElementById('opening');
  if (!show) {
    leave(panel?.classList.contains('closing') ? null : panel);
    return;
  }
  if (!panel || panel.classList.contains('closing')) {
    panel?.remove();
    panel = make('div', '');
    panel.id = 'opening';
    panel.setAttribute('role', 'dialog');
    byId('match').append(panel);
  }
  drawPanel(panel, model, p?.opening ? p : null, actions);
}

/** The question, the room the hand is laid over, then the answers. While waiting, each other player's mulligans replace the answers. */
function drawPanel(panel: HTMLElement, model: Model, p: Prompt | null, actions: Actions): void {
  const lines = (p?.message ?? '').trim().split(/\n\s*\n/).map(s => s.trim()).filter(Boolean);
  const mine = mulligans.get(me(model)?.$key ?? -1) ?? 0;
  const title = make('h3', '');
  const small = make('small', '');
  if (!p) {
    title.textContent = t('lblWaitingForOpponent');
  } else if (p.opening === 'keep') {
    // The engine's message says who goes first, then asks the question
    title.textContent = lines.at(-1) ?? '';
    small.textContent = [...lines.slice(0, -1), mine ? `${t('lblMulligan')} ${mine}` : ''].filter(Boolean).join(' · ');
  } else {
    title.textContent = lines[0] ?? '';
  }
  if (small.textContent) title.append(small);
  const room = make('div', 'room');
  let foot: HTMLElement;
  if (p) {
    foot = make('div', 'first-answers');
    foot.append(answer(p.ok, 'primary ok', keyName(boundKeys().ok), () => actions.ok()), answer(p.cancel, 'cancel', 'Esc', () => actions.cancel()));
  } else {
    foot = make('div', 'others');
    for (const other of players(model).filter(o => o.$key !== me(model)?.$key)) {
      const chip = make('div', 'other');
      const name = make('b', '');
      name.textContent = other.Name ?? '';
      const count = make('span', '');
      const n = mulligans.get(other.$key) ?? 0;
      count.textContent = n ? `${t('lblMulligan')} ${n}` : '';
      chip.append(name, count);
      foot.append(chip);
    }
  }
  panel.replaceChildren(title, room, foot);
}

/** One of the prompt's buttons, with its key. A button the engine has disabled stays in place, disabled. */
function answer(spec: PromptButton, cls: string, key: string, send: () => void): HTMLElement {
  const button = make('button', cls);
  button.type = 'button';
  button.textContent = spec.label;
  button.disabled = !spec.enabled;
  const kbd = make('kbd', '');
  kbd.textContent = key;
  button.append(kbd);
  button.onclick = () => {
    replay(button, 'pressed');
    send();
  };
  return button;
}

/**
 * Moves the hand between the panel and its row, sliding and resizing each card from where it was. The cards scale from their
 * bottom centre (hand.css), so that point is matched. A card being dealt, or already in flight, is left to its flight.
 */
function slideHand(change: () => void): void {
  const cards = [...document.querySelectorAll<HTMLElement>('#hand .card')]
    .filter(el => lastHand.has(el.dataset.key ?? '') && el.getAnimations().length === 0 && el.offsetParent);
  const was = cards.map(el => el.getBoundingClientRect());
  change();
  cards.forEach((el, i) => {
    const now = el.getBoundingClientRect();
    const from = was[i];
    if (!now.width || !from.width) return;
    const dx = from.left + from.width / 2 - (now.left + now.width / 2), dy = from.bottom - now.bottom;
    el.animate([{ translate: `${dx}px ${dy}px`, scale: `${from.width / now.width}` }, { translate: '0px 0px', scale: '1' }],
      { duration: 500, delay: i * 40, easing: 'cubic-bezier(.25, .8, .25, 1)', fill: 'backwards' });
  });
}
