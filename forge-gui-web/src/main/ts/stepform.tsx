// A form that asks one question at a time. Each answer decides which questions come next. A ticket beside it sums up the answers

import type { ComponentChildren, JSX } from 'preact';
import { useLayoutEffect, useRef, useState } from 'preact/hooks';
import { reducedMotion } from './dom';
import { t } from './text';
import { normalize } from './search';

// The answered step folds into its line while the next one opens. Both take the same time, so they finish together
const FOLD_MS = 320;
const EASE = 'cubic-bezier(.4, 0, .2, 1)';
/** How long the picked choice shows before its step folds. */
const PICKED_MS = 150;
/** The height of a line that is still to come, which an opening step grows from. */
const LINE_PX = 38;

export interface Step<V> {
  id: string;
  label: string;
  /** The step's name on a folded or upcoming line, for when the question is too long to be that line's label. */
  short?: string;
  /** A short description of the question, shown while the step is still to come. */
  hint: string;
  /** The answers this step owns. They are cleared when an earlier step is answered, unless they still fit. */
  fields: (keyof V)[];
  applies?(v: V): boolean;
  /** Answers the step when it is reached, so it is asked only if the player edits it. */
  preset?(v: V): Partial<V>;
  /** Whether the answer given for was still fits v, in which an earlier step has a new answer. By default it does while the preset is the same. */
  keep?(v: V, was: V): boolean;
  /** The answer as shown on the folded line, or null while unanswered. */
  answer(v: V): string | null;
  render(v: V, set: (patch: Partial<V>) => void): JSX.Element;
}

const applies = <V,>(step: Step<V>, v: V) => step.applies?.(v) ?? true;

/** The first step that applies and has no answer, or null when the form is complete. */
function openStep<V>(steps: Step<V>[], v: V): string | null {
  return steps.find(s => applies(s, v) && s.answer(v) === null)?.id ?? null;
}

const holds = <V,>(v: Partial<V>, patch: Partial<V>) => (Object.keys(patch) as (keyof V)[]).every(field => v[field] === patch[field]);

const keeps = <V,>(step: Step<V>, v: V, was: V) => step.keep?.(v, was) ?? (!!step.preset && holds(step.preset(was), step.preset(v)));

/** Answers a step. In order, each later step then loses an answer that no longer fits, and gets its preset if it is reached without one. */
export function choose<V>(steps: Step<V>[], v: V, id: string, patch: Partial<V>): V {
  if (holds(v, patch)) return v;
  let next = { ...v, ...patch };
  for (const step of steps.slice(steps.findIndex(s => s.id === id) + 1)) {
    if (!keeps(step, next, v)) {
      for (const field of step.fields) if (!(field in patch)) delete next[field];
    }
    if (step.preset && step.id === openStep(steps, next)) next = { ...next, ...step.preset(next) };
  }
  return next;
}

/** A summary of the event, shown beside the questions. It fills in as they are answered. */
export interface Ticket<V> {
  /** The small text above the title. It is "Your event" when left out. */
  kicker?: string;
  title: string | ((v: V) => string);
  /** A picture of the choices so far, between the title and the rows. */
  picture?: (v: V) => JSX.Element | null;
  /** Each row's name and answer, and anything shown after the answer, such as a badge. */
  rows: (v: V) => [string, string | null, ComponentChildren?][];
  /** A note under the button that says what it does. */
  note: string;
  /** Controls under the note, such as a button that opens the mode's preferences. */
  extra?: JSX.Element;
}

/**
 * ready, when given, lets the form be sent while its last step is still open, such as a name typed but not yet entered.
 * A problem with its own button to send the form is a function, given whether the form can be sent.
 */
export function StepForm<V>({ title, steps, value, onChange, sentence, action, submit, problem, busy, ticket, ready }: {
  title?: string; steps: Step<V>[]; value: V; onChange: (v: V) => void; sentence?: (v: V) => string;
  action: string | ((v: V) => string); submit: () => void; problem?: JSX.Element | null | ((sendable: boolean) => JSX.Element | null); busy?: boolean; ticket?: Ticket<V>;
  ready?: boolean;
}) {
  // An edited step keeps its answer until another is given. Any new value ends the edit
  const [editing, setEditing] = useState<{ id: string; of: V } | null>(null);
  const edited = editing?.of === value ? editing.id : null;
  const open = edited ?? openStep(steps, value);
  const label = typeof action === 'string' ? action : action(value);
  const sendable = !busy && edited === null && (ready ?? open === null);
  const trouble = typeof problem === 'function' ? problem(sendable) : problem;
  const button = <button class={ticket ? 'primary big' : 'primary'} disabled={!sendable} onClick={submit}>{busy ? t('lblWebSetupOpening') : label}</button>;
  const questions = <Questions steps={steps} value={value} open={open} edited={edited !== null} edit={id => setEditing(id === null ? null : { id, of: value })}
    onChange={onChange} title={title} />;
  const ticketEl = useRef<HTMLElement>(null);
  const rows = ticket?.rows(value) ?? [];
  const shownRows = useRef<(string | null)[] | null>(null);
  const shownPicture = useRef<string[] | null>(null);
  // A new answer fades into the ticket. So does a new picture, or the card a picture gained
  useLayoutEffect(() => {
    const el = ticketEl.current;
    if (!el) return;
    const before = shownRows.current;
    shownRows.current = rows.map(([, v]) => v);
    const picture = el.querySelector<HTMLElement>('.ticket-head + :not(dl)');
    const images = picture ? [...picture.querySelectorAll('img')].map(i => i.src) : [];
    const pictureBefore = shownPicture.current;
    shownPicture.current = images;
    if (!before || reducedMotion()) return;
    el.querySelectorAll('dd').forEach((dd, i) => {
      const now = rows[i]?.[1] ?? null;
      if (now !== null && now !== before[i]) fadeIn(dd, 280, 140);
    });
    if (picture && pictureBefore && images.join() !== pictureBefore.join()) {
      const added = [...picture.querySelectorAll('img')].filter(i => !pictureBefore.includes(i.src));
      const target = pictureBefore.length && added.length === 1 ? added[0].parentElement ?? picture : picture;
      target.animate([{ opacity: 0, transform: 'scale(1.04)' }, { opacity: 1, transform: 'none' }], { duration: 520, delay: 140, easing: EASE, fill: 'backwards' });
    }
  });
  // The ticket's edge turns gold once when the form is sent
  useLayoutEffect(() => {
    if (busy && ticketEl.current && !reducedMotion()) {
      ticketEl.current.animate([{ borderColor: 'var(--line-bright)' }, { borderColor: 'var(--accent-2)', offset: .4 }, { borderColor: 'var(--line-bright)' }],
        { duration: 900, easing: 'ease-in-out' });
    }
  }, [busy]);
  if (ticket) {
    return (
      <div class="wiz-ticket">
        {questions}
        <aside class="ticket" ref={ticketEl} aria-label={ticket.kicker ?? t('lblWebSetupYourEvent')}>
          <div class="ticket-head">
            <span class="ticket-kicker">{ticket.kicker ?? t('lblWebSetupYourEvent')}</span>
            <b>{typeof ticket.title === 'string' ? ticket.title : ticket.title(value)}</b>
          </div>
          {ticket.picture?.(value)}
          <dl>
            {rows.map(([name, v, after]) => <>
              <dt key={name}>{name}</dt><dd class={v === null ? 'pending' : undefined}>{v ?? t('lblWebSetupNotChosenYet')}{v !== null && after}</dd>
            </>)}
          </dl>
          <div class="ticket-foot">
            {trouble}
            {button}
            {ticket.note && <small>{ticket.note}</small>}
            {ticket.extra}
          </div>
        </aside>
      </div>
    );
  }
  return (
    <div class="wiz">
      {questions}
      {open === null && (
        <div class="wfoot">
          {trouble ?? <span class="sentence">{sentence?.(value)}</span>}
          {button}
        </div>
      )}
    </div>
  );
}

/** The questions. Answered ones are folded to a line, then comes the open one, then those still to come. */
function Questions<V>({ steps, value, open, edited, edit, onChange, title }: {
  steps: Step<V>[]; value: V; open: string | null; edited: boolean; edit: (id: string | null) => void; onChange: (v: V) => void; title?: string;
}) {
  const shown = steps.filter(s => applies(s, value));
  const openAt = open === null ? shown.length : shown.findIndex(s => s.id === open);
  const root = useRef<HTMLDivElement>(null);
  const clicked = useRef<Element | null>(null);
  /** The step just answered, or null for a reopened step, and the open step's height before the change. */
  const folding = useRef<{ id: string | null; height: number } | null>(null);
  // The picked choice keeps a gold edge and the others dim. After a moment the step folds and the next one opens
  const answer = (id: string, patch: Partial<V>) => {
    const next = choose(steps, value, id, patch);
    const panel = root.current?.querySelector<HTMLElement>('.stp-open');
    const settle = () => {
      edit(null);
      onChange(next);
    };
    if (!panel || reducedMotion()) {
      settle();
      return;
    }
    if (panel.classList.contains('choosing')) return;
    folding.current = { id, height: panel.offsetHeight };
    panel.classList.add('choosing');
    clicked.current?.classList.add('picked');
    setTimeout(settle, PICKED_MS);
  };
  const reopen = (id: string) => {
    if (!reducedMotion()) folding.current = { id: null, height: 0 };
    edit(id);
  };
  const cancel = (id: string) => {
    const panel = root.current?.querySelector<HTMLElement>('.stp-open');
    if (panel && !reducedMotion()) folding.current = { id, height: panel.offsetHeight };
    edit(null);
  };
  // The folding step keeps its element, because the open step and its folded line share a key
  useLayoutEffect(() => {
    const change = folding.current;
    folding.current = null;
    if (!change || !root.current) return;
    const line = change.id ? root.current.querySelector<HTMLElement>(`.stp.done[data-step="${change.id}"]`) : null;
    if (line) fold(line, change.height);
    const opened = root.current.querySelector<HTMLElement>('.stp-open');
    if (opened) unfold(opened);
  });
  return (
    <div class="wiz-steps" ref={root}>
      {title && <h3 class="wiz-title">{title}</h3>}
      {shown.map((step, i) => {
        if (i < openAt) {
          return (
            <div key={step.id} class="stp done" data-step={step.id}>
              <span class="num" aria-hidden="true">✓</span>
              <span class="lab">{step.short ?? step.label}</span>
              <span class="val">{step.answer(value)}{step.preset && holds(value, step.preset(value)) && <span class="muted"> · {t('lblDefault')}</span>}</span>
              <button class="link" onClick={() => reopen(step.id)}>{t('lblEdit')}</button>
            </div>
          );
        }
        if (i === openAt) {
          return (
            <div key={step.id} class="stp-open" onClickCapture={e => { clicked.current = (e.target as Element).closest('button'); }}>
              <div class="q"><span class="num">{i + 1}</span><b>{step.label}</b>{edited && <button class="link" onClick={() => cancel(step.id)}>{t('lblCancel')}</button>}</div>
              {step.render(value, patch => answer(step.id, patch))}
            </div>
          );
        }
        return (
          <div key={step.id} class="stp todo">
            <span class="num">{i + 1}</span><span class="lab">{step.short ?? step.label}</span><span class="val">{step.answer(value) ?? step.hint}</span>
          </div>
        );
      })}
    </div>
  );
}

const fadeIn = (el: Element, duration: number, delay: number) =>
  el.animate([{ opacity: 0 }, { opacity: 1 }], { duration, delay, easing: 'ease-out', fill: 'backwards' });

/** Shrinks the step that was open down to its folded line. Then its tick fades in. */
function fold(line: HTMLElement, from: number): void {
  const to = line.offsetHeight;
  line.style.overflow = 'hidden';
  line.animate([
    { height: `${from}px`, marginBlock: '6px', borderColor: 'var(--accent-2)', backgroundColor: 'var(--surface)', borderRadius: '10px' },
    { height: `${to}px`, marginBlock: '0px', borderColor: 'var(--line)', backgroundColor: 'transparent', borderRadius: '0px' },
  ], { duration: FOLD_MS, easing: EASE }).finished.then(() => { line.style.overflow = ''; }, () => {});
  const tick = line.querySelector('.num');
  if (tick) fadeIn(tick, 220, 160);
}

/** Grows the newly open step from the height of a line. Its choices fade in one after another. */
function unfold(panel: HTMLElement): void {
  const to = panel.offsetHeight;
  panel.style.overflow = 'hidden';
  panel.animate([{ height: `${LINE_PX}px`, opacity: .5 }, { height: `${to}px`, opacity: 1 }], { duration: FOLD_MS, easing: EASE })
    .finished.then(() => { panel.style.overflow = ''; }, () => {});
  [...panel.querySelectorAll('button')].slice(0, 12).forEach((b, i) => fadeIn(b, 200, 100 + i * 14));
}

/** A list to choose from, filtered by the typed text. An item's third part is drawn after its label and is not searched. */
export function Pick({ items, placeholder, pick }: { items: [string, string, ComponentChildren?][]; placeholder: string; pick: (id: string) => void }) {
  const [filter, setFilter] = useState('');
  const shown = items.filter(([, label]) => normalize(label).includes(normalize(filter.trim())));
  return (
    <div class="pick">
      <input type="search" placeholder={placeholder} value={filter} onInput={e => setFilter(e.currentTarget.value)} />
      <div class="pick-list">
        {shown.map(([id, label, after]) => <button key={id} onClick={() => pick(id)}>{label}{after}</button>)}
        {shown.length === 0 && <p class="hint">{t('lblWebSetupNothingMatches')}</p>}
      </div>
    </div>
  );
}
