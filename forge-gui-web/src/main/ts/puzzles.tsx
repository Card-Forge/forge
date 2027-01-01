// The list of puzzles, and the details of the chosen one with the button that plays it

import { Fragment, type Ref } from 'preact';
import { useLayoutEffect, useMemo, useRef } from 'preact/hooks';
import { BackButton, backStep, HeadControls, PageHeader, PhoneHead, SetupHead, WAY_NAMES } from './header';
import { BriefingCard, DIFFICULTY_STEPS, Level, Picture, type Briefing, type Difficulty } from './briefing';
import { isPortrait } from './form';
import { ICONS } from './icons';
import { Select } from './select';
import { normalize } from './search';
import { changeUi, NO_PUZZLE_FILTER, ui, type PuzzleFilter } from './ui';
import { t, type TextKey } from './text';
import type { Actions } from './actions';
import { game, type Model } from './model';
import type { PuzzleRow } from './protocol';

/** The difficulties the puzzle files use, easiest first. Special is not a step on the scale, so it has no pips. */
const DIFFICULTIES: readonly (readonly [string, TextKey])[] = [['Common', 'lblCommon'], ['Uncommon', 'lblUncommon'], ['Rare', 'lblRare'], ['Mythic', 'lblMythic'],
  ['Special', 'lblWebPuzzlesSpecial']];

export function PuzzlePage({ model, actions }: { model: Model; actions: Actions }) {
  const trail = [
    { label: t('lblStart'), go: () => { changeUi(u => { u.menuChoice = null; }); actions.puzzlesLeave(); } },
    { label: WAY_NAMES.play, go: () => { changeUi(u => { u.menuChoice = 'play'; }); actions.puzzlesLeave(); } },
    { label: t('lblPuzzles') },
  ];
  const all = model.puzzles;
  return (
    <div class="limited-page">
      {isPortrait()
        ? <PhoneHead back={backStep(trail)} title={t('lblPuzzles')} />
        : (
          <PageHeader class="limited-head">
            <div class="head-right">
              <HeadControls />
              <BackButton trail={trail} />
            </div>
          </PageHeader>
        )}
      <SetupHead trail={trail} title={t('lblPuzzles')} sub={all && <Progress all={all} />} />
      {model.error && <p class="limited-error">{model.error}</p>}
      {all ? <Puzzles all={all} actions={actions} /> : <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>}
    </div>
  );
}

const solvedIn = (puzzles: PuzzleRow[]): string => t('lblWebPuzzlesSolvedCount', puzzles.filter(p => p.solved).length, puzzles.length);

function Progress({ all }: { all: PuzzleRow[] }) {
  return (
    <span class="puzzle-progress">
      <span class="track" aria-hidden="true"><i style={{ width: `${(100 * all.filter(p => p.solved).length) / all.length}%` }} /></span>
      {solvedIn(all)}
    </span>
  );
}

/** A row with its name split up, as in "Pauper Puzzles #16 - Near-Death Experience". */
interface Puzzle extends PuzzleRow {
  title: string;
  /** Where the puzzle was published, with its number there. Empty when the name does not say. */
  source: string;
  collection: string;
  level: number;
}

function named(row: PuzzleRow): Puzzle {
  const dash = row.name.indexOf(' - ');
  // Some sources end in a website in brackets and a date
  const source = dash < 0 ? '' : row.name.slice(0, dash).replace(/ \(.*\)/, '').replace(/ \d+$/, '');
  return {
    ...row, title: dash < 0 ? row.name : row.name.slice(dash + 3), source, collection: source.replace(/ #\d+$/, ''),
    level: DIFFICULTIES.findIndex(([name]) => name === row.difficulty),
  };
}

/** "Win before opponent's next turn" ends this turn, and its files can have any limit. */
const NEXT_TURN = /next turn/i;
/** A puzzle without a real limit has at least this many turns. */
const NO_LIMIT = 100;

/** The goal as a sentence, such as "Win this turn". */
function goalOf(p: Puzzle): string {
  // The game plays a file with no goal as Win
  const goal = p.goal?.toLowerCase() || 'win';
  if (goal === 'survive') return p.turnsLeft <= 1 ? t('lblWebPuzzlesSurviveThisTurn') : t('lblWebPuzzlesSurviveTurns', p.turnsLeft);
  if (goal !== 'win') {
    const words = goal[0].toUpperCase() + goal.slice(1);
    if (p.turnsLeft >= NO_LIMIT || NEXT_TURN.test(goal)) return words;
    return p.turnsLeft <= 1 ? t('lblWebPuzzlesGoalThisTurn', words) : t('lblWebPuzzlesGoalWithin', words, p.turnsLeft);
  }
  if (p.turnsLeft >= NO_LIMIT) return t('lblWinProper');
  return p.turnsLeft <= 1 ? t('lblWebPuzzlesWinThisTurn') : t('lblWebPuzzlesWinWithin', p.turnsLeft);
}

const isOneTurn = (p: Puzzle): boolean => p.turnsLeft <= 1 || NEXT_TURN.test(p.goal ?? '');

function matches(p: Puzzle, f: PuzzleFilter): boolean {
  return (!f.collection || p.collection === f.collection) && (!f.set || p.set === f.set) && (!f.difficulty || p.difficulty === f.difficulty)
    && (!f.length || isOneTurn(p) === (f.length === 'one')) && (!f.status || p.solved === (f.status === 'solved'))
    && normalize([p.name, ...p.cards, p.description ?? ''].join(' ')).includes(normalize(f.find.trim()));
}

const onScale = (p: Puzzle): boolean => p.level >= 0 && p.level < DIFFICULTY_STEPS;

const difficultyOf = (p: Puzzle): Difficulty => ({ name: p.level < 0 ? p.difficulty ?? '' : t(DIFFICULTIES[p.level][1]), step: onScale(p) ? p.level : undefined });

const byTitle = (a: Puzzle, b: Puzzle): number => a.title.localeCompare(b.title, undefined, { numeric: true });

function sorted(rows: Puzzle[]): Puzzle[] {
  const { sort } = ui.puzzles;
  // The server sends the newest set first
  if (sort === 'newest') return rows;
  if (sort === 'name') return [...rows].sort(byTitle);
  const rank = (p: Puzzle) => (!onScale(p) ? DIFFICULTY_STEPS : sort === 'hardest' ? DIFFICULTY_STEPS - 1 - p.level : p.level);
  return [...rows].sort((a, b) => rank(a) - rank(b) || byTitle(a, b));
}

const groupOf = (p: Puzzle): string => p.set ?? p.collection;

/** The rows under their set, or under their collection when they have no set. Any order but the newest first is one group with no name. */
function grouped(rows: Puzzle[]): [string, Puzzle[]][] {
  const groups = new Map<string, Puzzle[]>();
  for (const p of rows) {
    const name = ui.puzzles.sort === 'newest' ? groupOf(p) : '';
    const group = groups.get(name);
    if (group) group.push(p);
    else groups.set(name, [p]);
  }
  return [...groups];
}

const distinct = (values: (string | undefined)[]): string[] => [...new Set(values.filter((v): v is string => !!v))];

function Puzzles({ all, actions }: { all: PuzzleRow[]; actions: Actions }) {
  const puzzles = useMemo(() => all.map(named), [all]);
  const filter = ui.puzzles;
  const rows = sorted(puzzles.filter(p => matches(p, filter)));
  const open = rows.find(p => p.id === filter.open) ?? rows[0];
  const chosen = useRef<HTMLButtonElement>(null);
  const arrived = useRef(false);
  useLayoutEffect(() => {
    // After a match, the page returns to the puzzle that was played. On a phone, closing the details above a row moves that row
    if (filter.open) chosen.current?.scrollIntoView({ block: arrived.current ? 'nearest' : 'center' });
    arrived.current = true;
  }, [filter.open]);
  const step = (e: KeyboardEvent & { currentTarget: HTMLElement }) => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    const buttons = [...e.currentTarget.querySelectorAll<HTMLButtonElement>('.puzzle-row')];
    const at = buttons.indexOf(document.activeElement as HTMLButtonElement);
    const next = at < 0 ? undefined : buttons[at + (e.key === 'ArrowDown' ? 1 : -1)];
    if (!next) return;
    e.preventDefault();
    next.focus();
    next.click();
  };
  const narrowed = (Object.keys(NO_PUZZLE_FILTER) as (keyof PuzzleFilter)[]).some(k => filter[k]);
  return (
    <div class="puzzles">
      <Filters puzzles={puzzles} />
      <div class="puzzle-count">
        <span>{rows.length === 1 ? t('lblWebPuzzlesOneCount') : t('lblWebPuzzlesCount', rows.length)}</span>
        {narrowed && <button onClick={() => changeUi(u => { Object.assign(u.puzzles, NO_PUZZLE_FILTER); })}>{t('lblClearFilter')}</button>}
        <Select value={filter.sort} label={t('lblSort')} prefix={t('lblSort')} change={v => changeUi(u => { u.puzzles.sort = v; })} choices={[
          { value: 'newest', label: t('lblWebPuzzlesNewest') }, { value: 'easiest', label: t('lblWebPuzzlesEasiest') },
          { value: 'hardest', label: t('lblWebPuzzlesHardest') }, { value: 'name', label: t('lblName') }]} />
      </div>
      {!open ? <p class="muted">{t('lblWebPuzzlesNoMatch')}</p> : (
        <div class="puzzle-split">
          <div onKeyDown={step}>
            {grouped(rows).map(([name, group]) => (
              <section key={name}>
                {name && <h3 class="puzzle-group">{name}<small>{solvedIn(puzzles.filter(p => groupOf(p) === name))}</small></h3>}
                {group.map(p => (
                  <Fragment key={p.id}>
                    <Row puzzle={p} button={p === open ? chosen : undefined} />
                    {p === open && isPortrait() && <Details puzzle={p} actions={actions} />}
                  </Fragment>
                ))}
              </section>
            ))}
          </div>
          {!isPortrait() && <Details puzzle={open} actions={actions} />}
        </div>
      )}
    </div>
  );
}

function Filters({ puzzles }: { puzzles: Puzzle[] }) {
  const filter = ui.puzzles;
  const pick = <K extends Exclude<keyof PuzzleFilter, 'find'>>(field: K, label: string, any: string, choices: { value: PuzzleFilter[K]; label: string }[]) => (
    <Select value={filter[field] as string} label={label} cls={filter[field] ? 'on' : undefined}
      change={v => changeUi(u => { Object.assign(u.puzzles, { [field]: v }); })} choices={[{ value: '', label: any }, ...choices]} />
  );
  const same = (values: string[]) => values.map(v => ({ value: v, label: v }));
  const size = (collection: string) => puzzles.filter(p => p.collection === collection).length;
  return (
    <div class="puzzle-tools">
      <input type="search" placeholder={t('lblWebPuzzlesSearch')} aria-label={t('lblWebPuzzlesSearch')} value={filter.find}
        onInput={e => { const text = e.currentTarget.value; changeUi(u => { u.puzzles.find = text; }); }} />
      {pick('collection', t('lblCollection'), t('lblWebPuzzlesAllCollections'), same(distinct(puzzles.map(p => p.collection)).sort((a, b) => size(b) - size(a))))}
      {pick('set', t('lblSet'), t('lblWebPuzzlesAllSets'), same(distinct(puzzles.map(p => p.set))))}
      {pick('difficulty', t('lblDifficulty'), t('lblWebPuzzlesAnyDifficulty'), DIFFICULTIES.map(([value, name]) => ({ value, label: t(name) })))}
      {pick('length', t('lblWebPuzzlesLength'), t('lblWebPuzzlesAnyLength'),
        [{ value: 'one', label: t('lblWebPuzzlesOneTurn') }, { value: 'more', label: t('lblWebPuzzlesMoreTurns') }])}
      {pick('status', t('lblStatus'), t('lblWebPuzzlesAnyStatus'),
        [{ value: 'unsolved', label: t('lblWebPuzzlesUnsolved') }, { value: 'solved', label: t('lblWebPuzzlesSolved') }])}
    </div>
  );
}

const Ribbon = ({ puzzle }: { puzzle: Puzzle }) => (puzzle.solved ? <span class="puzzle-ribbon">{t('lblWebPuzzlesSolved')}</span> : null);

/** Only the chosen row is a tab stop, so Tab goes on to its Play button. The arrow keys move between rows. */
function Row({ puzzle, button }: { puzzle: Puzzle; button?: Ref<HTMLButtonElement> }) {
  return (
    <button ref={button} class={puzzle.solved ? 'puzzle-row solved' : 'puzzle-row'} aria-pressed={!!button} tabIndex={button ? 0 : -1}
      onClick={() => changeUi(u => { u.puzzles.open = puzzle.id; })}>
      <Ribbon puzzle={puzzle} />
      <Picture art={puzzle.art} />
      <span class="puzzle-name"><b>{puzzle.title}</b><small>{goalOf(puzzle)}</small></span>
      <Level {...difficultyOf(puzzle)} />
    </button>
  );
}

function briefingOf(p: Puzzle): Briefing {
  return { art: p.art, title: p.title, source: p.source, goal: goalOf(p), difficulty: p.difficulty ? difficultyOf(p) : undefined, opponent: p.opponent, text: p.description,
    note: p.humanControl ? { icon: ICONS.users, text: t('lblWebPuzzlesBothSides') } : undefined };
}

/** The briefing of the puzzle being played. Its goal counts down with the game's turns. */
export function playedPuzzle(model: Model): Briefing | null {
  if (!model.puzzle) return null;
  const { puzzle, lastTurn } = model.puzzle;
  // The game is at turn 1 until the puzzle's own turn is set
  const turnsLeft = puzzle.turnsLeft >= NO_LIMIT ? puzzle.turnsLeft : Math.min(puzzle.turnsLeft, lastTurn - (game(model)?.Turn ?? 0) + 1);
  return briefingOf(named({ ...puzzle, turnsLeft }));
}

function Details({ puzzle, actions }: { puzzle: Puzzle; actions: Actions }) {
  return (
    <aside class={puzzle.solved ? 'puzzle-details solved' : 'puzzle-details'}>
      <Ribbon puzzle={puzzle} />
      <BriefingCard briefing={briefingOf(puzzle)}>
        <button class="primary" onClick={() => actions.puzzleStart(puzzle.id)}>{t('lblPlay')}</button>
      </BriefingCard>
    </aside>
  );
}
