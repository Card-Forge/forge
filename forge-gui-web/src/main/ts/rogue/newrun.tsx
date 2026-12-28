// Start New Run: the carousel of commanders beside the chosen one's record, Descension levels and run options

import { useEffect, useRef, useState } from 'preact/hooks';
import { Backdrop } from '../dialog';
import { Icon } from '../icons';
import { imageUrl } from '../images';
import { isPortrait } from '../form';
import { t } from '../text';
import { sleeveUrl } from '../avatarsleeves';
import { ROGUE_ICONS } from './icons';
import { place, rolling } from './carousel';
import { CustomRun } from './custom';
import { TraitTile } from './traits';
import { CardGroup, Curve } from '../deck/deckview';
import type { DeckDetails, DescensionStep, RogueChoice, RogueCommander, RogueRoster, Trait } from '../protocol';

/** What the player has chosen so far. pick is the place of the commander in front, or null for the first unlocked one. */
export interface Choice {
  pick: number | null;
  level: number;
  custom: boolean;
  /** The Custom Run page is open in place of the carousel. */
  customOpen: boolean;
  mods: string[];
  /** The phone's Descension sheet is open. */
  sheet: boolean;
  /** The commander's deck that the Starting Deck tab shows. */
  deck: string | null;
}

export const NO_CHOICE: Choice = { pick: null, level: 0, custom: false, customOpen: false, mods: [], sheet: false, deck: null };

export type SetChoice = (change: (c: Choice) => Choice) => void;

const generates = (roster: RogueRoster, c: Choice) => c.custom && roster.modifications.some(m => m.generatesCommander && c.mods.includes(m.id));

/** The roster the carousel shows: the experimental one while a custom run has Experiment. */
export function shown(roster: RogueRoster, c: Choice): RogueCommander[] {
  return c.custom && roster.modifications.some(m => m.experimental && c.mods.includes(m.id)) ? roster.experimental : roster.commanders;
}

export function picked(list: RogueCommander[], c: Choice): number {
  if (c.pick !== null && c.pick < list.length) return c.pick;
  return Math.max(0, list.findIndex(x => !x.unlock));
}

/** The deck of the commander in front, or an empty name with none. */
export function chosenDeck(roster: RogueRoster, c: Choice): string {
  const list = shown(roster, c);
  return list[picked(list, c)]?.deck ?? '';
}

/**
 * The level a run with the commander starts at: outside a custom run, the chosen one lowered to the highest the commander may start,
 * as desktop does when Custom Run is turned off.
 */
export const levelFor = (commander: RogueCommander | undefined, c: Choice) => (c.custom ? c.level : Math.min(c.level, commander?.startable ?? 0));

/** The server's answer when it is about these modifications, or null while it is on its way. */
export const answerFor = (c: Choice, a: RogueChoice | null) => (a && a.modifications.join() === c.mods.join() ? a : null);

/** Whether Start Run may be pressed. startable comes from RogueStart.canBegin, and a custom run waits for the server's answer. */
export function ready(roster: RogueRoster, c: Choice, a: RogueChoice | null): boolean {
  const list = shown(roster, c);
  const commander = list[picked(list, c)];
  if (!c.custom) return !!commander && commander.startable >= 0;
  const answer = answerFor(c, a);
  return !!answer && answer.ready && answer.deck === chosenDeck(roster, c) && answer.descension === c.level;
}

/** What Back does on these pages, or null when it leaves them. Leaving Custom Run turns it off and keeps its ticks for next time, as mobile does. */
export function backFrom(roster: RogueRoster, c: Choice): Choice | null {
  if (c.deck) return { ...c, deck: null };
  if (c.sheet) return { ...c, sheet: false };
  if (!c.customOpen) return null;
  return { ...c, custom: false, customOpen: false, pick: shown(roster, c) === roster.commanders ? c.pick : null };
}

/** The traits the run would start with, or null while a custom run waits for the server's answer. */
export function startingTraits(roster: RogueRoster, c: Choice, a: RogueChoice | null): Trait[] | null {
  if (c.custom) return answerFor(c, a)?.traits ?? null;
  const list = shown(roster, c);
  return roster.starting[levelFor(list[picked(list, c)], c)] ?? [];
}

export const descensionLabel = (level: number) => t('lblRogueDescensionLevel', level ? String(level) : t('lblNone'));

/**
 * runs goes back to the unfinished run, and is null with none. begin is given the deck, or an empty name when the commander is generated, and the level.
 * answer is the server's latest about the custom run, and toggle asks it to tick or untick a modification. startDeck is choice.deck's cards once the server sends them.
 */
export function NewRun({ roster, choice, set, runs, begin, answer, toggle, unlocked, startDeck }: {
  roster: RogueRoster; choice: Choice; set: SetChoice; runs: (() => void) | null; begin: (deck: string, level: number) => void;
  answer: RogueChoice | null; toggle: (id: string) => void; unlocked: boolean; startDeck: DeckDetails | null;
}) {
  const list = shown(roster, choice);
  const commander = list[picked(list, choice)];
  const go = () => begin(generates(roster, choice) ? '' : commander.deck, levelFor(commander, choice));
  return choice.customOpen
    ? <CustomRun roster={roster} choice={choice} set={set} begin={go} answer={answer} toggle={toggle} />
    : <Carousel roster={roster} choice={choice} set={set} runs={runs} begin={go} answer={answer} unlocked={unlocked} startDeck={startDeck} />;
}

function Carousel({ roster, choice, set, runs, begin, answer, unlocked, startDeck }: {
  roster: RogueRoster; choice: Choice; set: SetChoice; runs: (() => void) | null; begin: () => void; answer: RogueChoice | null; unlocked: boolean;
  startDeck: DeckDetails | null;
}) {
  const list = shown(roster, choice);
  const n = list.length;
  const at = picked(list, choice);
  const phone = isPortrait();
  const [stop, setStop] = useState<(() => void) | null>(null);
  const [wait, setWait] = useState(0);
  const [traitsTab, setTraitsTab] = useState(false);
  const traits = startingTraits(roster, choice, answer);
  const press = useRef<number | null>(null);
  const swiped = useRef(false);
  useEffect(() => () => stop?.(), [stop]);
  // As on desktop, choosing another commander clears the Descension level outside Custom Run
  const choose = (i: number) => set(c => (picked(list, c) === i ? c
    : { ...c, pick: i, level: c.custom ? c.level : 0, deck: c.deck && !list[i].unlock ? list[i].deck : null }));
  const step = (by: number) => choose((at + by + n) % n);
  const random = () => {
    if (stop) {
      stop();
      return;
    }
    const others = list.map((x, i) => i).filter(i => i !== at && !list[i].unlock);
    if (!others.length) return;
    const to = others[Math.floor(Math.random() * others.length)];
    const end = rolling(at, to, n, (i, ms) => { setWait(ms ?? 0); choose(i); }, () => setStop(null));
    setStop(() => end);
  };
  const hv = (i: number) => (i === at ? 'hv on' : 'hv');
  const can = (i: number) => ready(roster, { ...choice, pick: i }, answer);
  const commander = list[at];
  const go = phone && !choice.sheet && (
    <div class="go" style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: '8px' }}>
      <button disabled={!commander || !!commander.unlock} onClick={() => set(c => ({ ...c, sheet: true }))}>{descensionLabel(levelFor(commander, choice))}</button>
      <button disabled={!roster.custom} aria-pressed={choice.custom} onClick={() => set(c => ({ ...c, custom: true, customOpen: true }))}>{t('lblRogueCustomRun')}</button>
    </div>
  );
  return (
    <div class="rgm" data-pick={at} data-rolling={stop ? '' : undefined} style={stop ? { '--roll': `${wait}ms` } : undefined}
      onPointerDown={e => { press.current = e.clientX; }}
      onPointerUp={e => {
        if (press.current === null) return;
        const dx = e.clientX - press.current;
        press.current = null;
        swiped.current = Math.abs(dx) > 60;
        if (swiped.current) step(dx < 0 ? 1 : -1);
      }}
      onClickCapture={e => {
        // The click that ends a swipe is not a choice
        if (!swiped.current) return;
        swiped.current = false;
        e.stopPropagation();
      }}>
      <div class="rgm-stage rgc">
        {runs && <div class="rgl-crumb"><button class="link" onClick={runs}>{t('lblRogueRuns')}</button><span>›</span><b>{t('lblRogueStartNewRun')}</b></div>}
        <div class="rgc-ring">
          {list.map((c, i) => {
            const p = place(i, at, n);
            const cls = ['rgc-c', c.unlock ? 'lock' : '', c.sleeve != null ? 'sl' : '', p.o === 0 ? 'mid' : p.abs === 1 ? 'near' : ''].filter(Boolean).join(' ');
            // A locked commander shows its deck's own card back, as mobile draws it
            const face = c.image ? `url("${imageUrl(c.image)}")` : c.sleeve != null ? `url("${sleeveUrl(c.sleeve)}")` : undefined;
            return (
              <button key={c.deck} class={cls} data-i={i} aria-pressed={i === at} aria-label={c.name ?? '???'} onClick={() => choose(i)}
                style={{ backgroundImage: face, '--o': p.o, '--abs': p.abs, '--sg': p.sign }}>
                {c.unlock && <Icon d={ROGUE_ICONS.lock} cls="rg-ic" />}
                <i class="rise" />
              </button>
            );
          })}
        </div>
        <div class="rgx-bar">
          <button class="rgx-rand" onClick={random}><Icon d={ROGUE_ICONS.dice} cls="rg-ic" /> {t('lblRandom')}</button>
          <div class="rgx-mid">
            <button data-step="-1" aria-label={t('lblRoguePreviousCommander')} onClick={() => step(-1)}>‹</button>
            <div class="rgx-dots">
              {list.map((c, i) => <button key={c.deck} class={c.unlock ? 'lk' : ''} data-i={i} aria-label={c.name ?? '???'} aria-pressed={i === at} onClick={() => choose(i)} />)}
            </div>
            <button data-step="1" aria-label={t('lblRogueNextCommander')} onClick={() => step(1)}>›</button>
          </div>
          <span />
        </div>
      </div>
      <aside class="rgm-side">
        <div class="rgm-body">
          <div class="rgm-tabs" role="tablist">
            <button role="tab" aria-selected={!traitsTab && !choice.deck} onClick={() => { setTraitsTab(false); set(c => ({ ...c, deck: null })); }}>{t('lblCommander')}</button>
            <button role="tab" aria-selected={traitsTab && !choice.deck} onClick={() => { setTraitsTab(true); set(c => ({ ...c, deck: null })); }}>{t('lblWebRogueTraitsCount', traits?.length ?? 0)}</button>
            <button role="tab" aria-selected={!!choice.deck} disabled={!commander || !!commander.unlock} onClick={() => set(c => ({ ...c, deck: commander.deck }))}>{t('lblRogueStartingDeck')}</button>
          </div>
          {choice.deck ? <StartingDeck details={startDeck} />
            : traitsTab ? <StartingTraits traits={traits} />
            : list.map((c, i) => <div key={c.deck} class={hv(i)}><Words roster={roster} commander={c} choice={choice} set={set} unlocked={unlocked} /></div>)}
        </div>
        <div class="rgm-end">
          {go}
          {list.map((c, i) => (
            <div key={c.deck} class={hv(i)}>
              {c.unlock ? <button class="primary rg-start-btn" disabled>{t('lblRogueStartRun')}</button> : <>
                {roster.custom && (
                  <div class="rgm-opt" hidden={phone}>
                    <button class={choice.custom ? 'rg-toggle on' : 'rg-toggle'} onClick={() => set(x => ({ ...x, custom: true, customOpen: true }))}><span class="sw" />{t('lblRogueCustomRun')}</button>
                  </div>
                )}
                <button class="primary rg-start-btn" disabled={!can(i)} onClick={begin}>{t('lblRogueStartRun')}</button>
              </>}
            </div>
          ))}
        </div>
      </aside>
    </div>
  );
}

/** The commander's deck as a list, under its curve. */
function StartingDeck({ details }: { details: DeckDetails | null }) {
  if (!details) return null;
  return <>
    <Curve curve={details.stats.curve} spells={details.stats.spells} px={44} />
    <div class="dk-cards" data-list>{details.main.map(g => <CardGroup key={g.heading} heading={g.heading} cards={g.cards} stacked={false} />)}</div>
  </>;
}

/** The run's starting traits as its Effects page draws them. */
function StartingTraits({ traits }: { traits: Trait[] | null }) {
  if (!traits) return null;
  if (!traits.length) return <p class="rg-pnote">{t('lblRogueNoStartingTraits')}</p>;
  return <div class="rgt-tiles rgm-traits">{traits.map((trait, i) => <TraitTile key={i} trait={trait} />)}</div>;
}

function Words({ roster, commander: c, choice, set, unlocked }: {
  roster: RogueRoster; commander: RogueCommander; choice: Choice; set: SetChoice; unlocked: boolean;
}) {
  const level = levelFor(c, choice);
  const lock = choice.custom ? roster.customLock : c.lock;
  if (c.unlock) {
    return <div class="rgm-words"><span class="camp-kicker">{c.record}</span><h1>???</h1><p>{c.unlock}</p></div>;
  }
  return (
    <div class="rgm-words">
      <span class="camp-kicker">{c.record}</span>
      <h1>{c.name}</h1>
      <p>{c.text}</p>
      <div class="camp-chips">{c.themes.map(x => <span key={x} class="camp-chip">{x}</span>)}</div>
      <div class="rgm-facts">
        <div><b>{c.runs}</b><span>{t('lblRogueRuns')}</span></div>
        <div><b>{c.wins}</b><span>{t('lblWins')}</span></div>
        <div><b>{c.maxDescension}</b><span>{t('lblWebRogueMaxDescension')}</span></div>
        <div><b>{c.seen}</b><span>{t('lblRogueCardsSeen')}</span></div>
      </div>
      {!roster.descension ? (
        <div class="rg-sec">
          <Lock text={lock ?? ''} />
          {!roster.custom && <Lock text={t('lblRogueCustomRunWin2RunsWithAnyCommanderToUnlock')} />}
          {!unlocked && <Lock text={t('lblRogueUnlockAetherHint')} />}
        </div>
      ) : (
        <div class="rg-sec">
          <h4>{t('lblRogueDescensionMode')}</h4>
          {lock ? <Lock text={lock} /> : <>
            <Levels levels={roster.levels} level={level} startable={choice.custom ? roster.levels.length : c.startable} next={choice.custom ? null : c.next}
              choose={to => set(x => ({ ...x, level: to }))} />
            <LevelTexts levels={roster.levels} startable={choice.custom ? roster.levels.length : c.startable} next={choice.custom ? null : c.next} />
          </>}
        </div>
      )}
    </div>
  );
}

export const Lock = ({ text }: { text: string }) => <div class="rg-lock"><Icon d={ROGUE_ICONS.lock} cls="rg-ic" /><span>{text}</span></div>;

/** None and the levels, those above startable locked. next is the tip of the level after startable. */
export function Levels({ levels, level, startable, next, choose }: {
  levels: DescensionStep[]; level: number; startable: number; next?: string | null; choose: (level: number) => void;
}) {
  return (
    <div class="rgm-lv">
      {[t('lblNone'), ...levels.map(l => l.name)].map((name, i) => {
        const locked = i > startable;
        const tip = next && i === startable + 1 ? { 'data-term': t('lblRogueLevel', i), 'data-tip': next } : {};
        return (
          <button key={i} aria-pressed={i === level} disabled={locked} {...tip} onClick={() => choose(i)}>
            <b>{i || '–'}</b>{name}{locked && <Icon d={ROGUE_ICONS.lock} cls="rg-ic" />}
          </button>
        );
      })}
    </div>
  );
}

/** What each open level does, in order, then how the next level is unlocked, as mobile's Descension sheet lists them. */
export function LevelTexts({ levels, startable, next }: { levels: DescensionStep[]; startable: number; next?: string | null }) {
  return (
    <div class="rgm-lvtext">
      {levels.slice(0, Math.max(0, startable)).map((l, i) => <p key={i}><b>{`${t('lblRogueNamedLevel', i + 1, l.name)}:`}</b> {l.text}</p>)}
      {next && <Lock text={next} />}
    </div>
  );
}

/** The phone's Descension levels, in a sheet over the page. */
export function DescensionSheet({ roster, choice, set }: { roster: RogueRoster; choice: Choice; set: SetChoice }) {
  const list = shown(roster, choice);
  const c = list[picked(list, choice)];
  const close = () => set(x => ({ ...x, sheet: false }));
  const startable = choice.custom ? roster.levels.length : c?.startable ?? 0;
  const level = levelFor(c, choice);
  const lock = choice.custom ? roster.customLock : c?.lock;
  return (
    <Backdrop layer="rg-psheet" dismiss={close}>
      <div class="box">
        <i class="grab" />
        <div class="bd">
          <h3>{t('lblRogueDescensionMode')}</h3>
          {lock ? <Lock text={lock} /> : <>
            <Levels levels={roster.levels} level={level} startable={startable} choose={to => set(x => ({ ...x, level: to }))} />
            <LevelTexts levels={roster.levels} startable={startable} next={choice.custom ? null : c?.next} />
          </>}
        </div>
        <div class="ft2"><button class="primary" onClick={close}>{t('lblDone')}</button></div>
      </div>
    </Backdrop>
  );
}
