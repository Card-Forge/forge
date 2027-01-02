// The gauntlets page: the contests and the player's own gauntlets, the form for a quick one, and the page of the one that is open

import { Fragment } from 'preact';
import { useEffect, useLayoutEffect, useState } from 'preact/hooks';
import { BriefingCard, Picture } from './briefing';
import { ChallengePage, Narrow, Progress, Ribbon, Rows } from './challenges';
import { CloseButton, Confirm } from './dialog';
import { DeckFinder } from './deck/deckfinder';
import { isPortrait } from './form';
import { Icon, ICONS } from './icons';
import { GAMES, gamesLabel } from './limited/tourneychoices';
import { useMoment } from './limited/tourney';
import { beatLine, winnerOf, YOU } from './limited/tourneyview';
import { normalize } from './search';
import { Select } from './select';
import { NameForm } from './shelf';
import { StepForm, type Step } from './stepform';
import { Pips } from './symbols';
import { longDate, t, type TextKey } from './text';
import { changeUi, NO_GAUNTLET_FILTER, ui, type GauntletFilter, type UiState } from './ui';
import type { Actions } from './actions';
import type { Model } from './model';
import type { DeckType, GauntletList, GauntletRow, TourneyGauntlet, TourneyState } from './protocol';

interface Gauntlet extends GauntletRow {
  key: string;
  saved: boolean;
  status: Exclude<GauntletFilter['status'], ''>;
}

const savedKey = (name: string) => `saved/${name}`;

const gauntletsOf = ({ saved, contests }: GauntletList): Gauntlet[] => [
  ...saved.map((g): Gauntlet => ({ ...g, key: savedKey(g.id), saved: true, status: g.wins > 0 ? 'started' : 'none' })),
  ...contests.map((g): Gauntlet => ({ ...g, key: `contest/${g.id}`, saved: false, status: g.completed ? 'completed' : 'none' })),
];

/** The server can shorten a typed name, so a renamed gauntlet stays chosen by being the only new one in the next list. */
export function followRename(was: GauntletList | null, now: GauntletList): void {
  const has = (list: GauntletList | null, key: string | null) => !!list?.saved.some(g => savedKey(g.id) === key);
  const added = now.saved.filter(g => !has(was, savedKey(g.id)));
  if (added.length === 1 && has(was, ui.gauntlets.open) && !has(now, ui.gauntlets.open)) ui.gauntlets.open = savedKey(added[0].id);
}

type Choosing = NonNullable<UiState['gauntletDeck']>;

export function GauntletPage({ model, actions }: { model: Model; actions: Actions }) {
  const [creating, setCreating] = useState(false);
  const choosing = ui.gauntletDeck;
  const format = choosing?.commander ? 'Commander' : 'Constructed';
  const run = model.tourney?.gauntlet;
  useEffect(() => setCreating(false), [run?.name]);
  const choose = (next: Choosing) => {
    actions.browseFormat(next.commander ? 'Commander' : 'Constructed');
    changeUi(u => { u.gauntletDeck = next; });
  };
  const unchoose = () => changeUi(u => { u.gauntletDeck = null; });
  const close = () => {
    changeUi(u => { u.gauntlets.open = savedKey(run!.name); });
    actions.gauntletClose();
  };
  // Closing tells the server to drop a quick gauntlet it is still generating
  const back = () => {
    setCreating(false);
    actions.gauntletClose();
  };
  const list = model.gauntlets;
  const done = list?.contests.filter(c => c.completed).length ?? 0;
  const total = list?.contests.length ?? 0;
  return (
    <>
      <ChallengePage model={model} title={t('lblGauntlets')} leave={() => actions.gauntletsLeave()}
        at={run ? { title: run.name, back: close } : creating ? { title: t('lblQuickGauntlet'), back } : null}
        sub={run ? datedLine(run) : !creating && total > 0 && <Progress done={done} total={total} text={t('lblWebGauntletsCompletedCount', done, total)} />}>
        {run ? <Run key={model.tourney!.id} tourney={model.tourney!} run={run} actions={actions} choose={choose} close={close} />
          : creating && list ? <QuickForm list={list} model={model} actions={actions} choose={choose} />
          : list ? <List list={list} actions={actions} choose={choose} create={() => setCreating(true)} />
          : <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>}
      </ChallengePage>
      {/* The finder picks its first tab from the list, so it waits for this format's */}
      {choosing && (model.decksFormat === format
        ? <DeckFinder model={model} actions={actions} close={unchoose} choose={{ format, take: choosing.take }} />
        : (
          <div class="finder-back">
            <div class="finder">
              <header class="finder-head"><h2>{t('lblWebLobbyChooseDeck')}</h2><CloseButton onClick={unchoose} /></header>
              <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>
            </div>
          </div>
        ))}
    </>
  );
}

/** Shows a page opened from the scrolled list from its top. */
const useTop = () => useLayoutEffect(() => window.scrollTo(0, 0), []);

const opponentsLine = (n: number) => (n === 1 ? t('lblWebGauntletsOneOpponent') : t('lblWebGauntletsOpponents', n));

/** Each choice of the length filter, with its fewest and most opponents. */
const LENGTHS: readonly (readonly [Exclude<GauntletFilter['length'], ''>, number, number])[] = [['short', 1, 10], ['medium', 11, 25], ['long', 26, Infinity]];

function matches(g: Gauntlet, f: GauntletFilter): boolean {
  const length = LENGTHS.find(([id]) => id === f.length);
  return (!f.format || g.format === f.format) && (!f.status || g.status === f.status)
    && (!length || (g.opponents.length >= length[1] && g.opponents.length <= length[2]))
    && normalize([g.name, ...g.opponents].join(' ')).includes(normalize(f.find.trim()));
}

const byName = (a: Gauntlet, b: Gauntlet) => a.name.localeCompare(b.name, undefined, { numeric: true });

function List({ list, actions, choose, create }: { list: GauntletList; actions: Actions; choose: (c: Choosing) => void; create: () => void }) {
  const filter = ui.gauntlets;
  const all = gauntletsOf(list);
  const rows = all.filter(g => matches(g, filter))
    .sort((a, b) => Number(b.saved) - Number(a.saved) || (filter.sort === 'fewest' ? a.opponents.length - b.opponents.length : 0) || byName(a, b));
  const open = rows.find(g => g.key === filter.open) ?? rows[0];
  const set = (part: Partial<GauntletFilter>) => changeUi(u => { Object.assign(u.gauntlets, part); });
  const narrowed = (Object.keys(NO_GAUNTLET_FILTER) as (keyof GauntletFilter)[]).some(k => filter[k]);
  const details = open && (open.saved ? <SavedDetails key={open.key} gauntlet={open} actions={actions} choose={choose} />
    : <ContestDetails contest={open} actions={actions} choose={choose} />);
  return (
    <div class="puzzles">
      <div class="puzzle-tools">
        <input type="search" placeholder={t('lblWebGauntletsSearch')} aria-label={t('lblWebGauntletsSearch')} value={filter.find} onInput={e => set({ find: e.currentTarget.value })} />
        <Narrow value={filter.format} label={t('lblFormat')} any={t('lblWebGauntletsAnyFormat')} change={format => set({ format })}
          choices={[...new Set(all.flatMap(g => g.format ?? []))].sort().map(f => ({ value: f, label: f }))} />
        <Narrow value={filter.length} label={t('lblWebPuzzlesLength')} any={t('lblWebPuzzlesAnyLength')} change={length => set({ length })}
          choices={LENGTHS.map(([value, from, to]) => ({ value, label: to === Infinity ? `${from}+` : t('lblWebSetupRange', from, to) }))} />
        <Narrow value={filter.status} label={t('lblStatus')} any={t('lblWebPuzzlesAnyStatus')} change={status => set({ status })}
          choices={[{ value: 'none', label: t('lblWebGauntletsNotStarted') }, { value: 'started', label: t('lblWebGauntletsInProgress') },
            { value: 'completed', label: t('lblWebGauntletsCompleted') }]} />
        <button class="primary gt-quick" onClick={create}>+ {t('lblQuickGauntlet')}</button>
      </div>
      <div class="puzzle-count">
        <span>{rows.length === 1 ? t('lblWebGauntletsOneCount') : t('lblWebGauntletsCount', rows.length)}</span>
        {narrowed && <button onClick={() => set(NO_GAUNTLET_FILTER)}>{t('lblClearFilter')}</button>}
        <Select value={filter.sort} label={t('lblSort')} prefix={t('lblSort')} change={sort => changeUi(u => { u.gauntlets.sort = sort; })}
          choices={[{ value: 'name', label: t('lblName') }, { value: 'fewest', label: t('lblWebGauntletsFewest') }]} />
      </div>
      <div class="puzzle-split">
        <Rows open={filter.open}>
          {!open && <p class="muted">{t('lblWebGauntletsNoMatch')}</p>}
          {([['lblWebGauntletsYours', true], ['lblGauntletContests', false]] as const).map(([name, saved]) => rows.some(g => g.saved === saved) && (
            <section key={name}>
              <h3 class="puzzle-group">{t(name)}</h3>
              {rows.filter(g => g.saved === saved).map(g => (
                <Fragment key={g.key}>
                  <Row gauntlet={g} chosen={g === open} />
                  {g === open && isPortrait() && details}
                </Fragment>
              ))}
            </section>
          ))}
        </Rows>
        {!isPortrait() && details}
      </div>
    </div>
  );
}

const roundOf = (g: Gauntlet) => t('lblWebTourneyRoundOf', g.wins + 1, g.opponents.length);

/** Only the chosen row is a tab stop, so Tab goes on to its buttons. */
function Row({ gauntlet: g, chosen }: { gauntlet: Gauntlet; chosen: boolean }) {
  return (
    <button class={g.completed ? 'puzzle-row gt-row solved' : 'puzzle-row gt-row'} aria-pressed={chosen} tabIndex={chosen ? 0 : -1}
      onClick={() => changeUi(u => { u.gauntlets.open = g.key; })}>
      {g.completed && <span class="gt-tick" role="img" aria-label={t('lblWebGauntletsCompleted')}><Icon d={ICONS.check} /></span>}
      <Picture art={g.art} />
      <span class="puzzle-name"><b>{g.name}</b><small>{g.saved ? g.deck ?? opponentsLine(g.opponents.length) : datedLine(g)}</small></span>
      <span class="gt-round">{g.status === 'started' ? roundOf(g) : g.saved ? t('lblWebGauntletsNotStarted') : opponentsLine(g.opponents.length)}</span>
    </button>
  );
}

/** The date, then the description. The row of a contest and the page of an open gauntlet have it under the name. */
const datedLine = (g: { date?: string | null; description?: string | null }) => [g.date && longDate(g.date), g.description].filter(Boolean).join(' · ');

const sourceOf = (g: Gauntlet) => [g.format, g.date && longDate(g.date)].filter(Boolean).join(' · ');

function ContestDetails({ contest: c, actions, choose }: { contest: Gauntlet; actions: Actions; choose: (c: Choosing) => void }) {
  return (
    <aside class={c.completed ? 'puzzle-details solved' : 'puzzle-details'}>
      {c.completed && <Ribbon text={t('lblWebGauntletsCompleted')} />}
      <BriefingCard briefing={{ art: c.art, title: c.name, source: sourceOf(c), goal: opponentsLine(c.opponents.length), text: c.description }}>
        <ol class="gt-opps" key={c.key}>{c.opponents.map((name, i) => <li key={i}><span>{i + 1}</span>{name}</li>)}</ol>
        <button class="primary" onClick={() => choose({ commander: c.commander, take: deck => actions.gauntletStart(c.id, deck) })}>{t('lblWebLobbyChooseDeck')}</button>
      </BriefingCard>
    </aside>
  );
}

const Track = ({ done, total }: { done: number; total: number }) => (
  <span class="gt-track" aria-hidden="true"><i style={{ width: `${(100 * done) / total}%` }} /></span>
);

function SavedDetails({ gauntlet: g, actions, choose }: { gauntlet: Gauntlet; actions: Actions; choose: (c: Choosing) => void }) {
  const [asking, setAsking] = useState<'name' | 'delete' | null>(null);
  const change = <button class={g.deck ? undefined : 'primary'} onClick={() => choose({ commander: g.commander, take: deck => actions.gauntletPlay(g.id, deck) })}>{t('lblWebLobbyChooseDeck')}</button>;
  return (
    <aside class="puzzle-details">
      <BriefingCard briefing={{ art: g.art, title: g.name, source: sourceOf(g), goal: g.wins ? roundOf(g) : opponentsLine(g.opponents.length) }}>
        {g.wins > 0 && <Track done={g.wins} total={g.opponents.length} />}
        {g.deck && <span class="ev-line deck"><span class="pips"><Pips colors={g.colors} /></span>{g.deck}</span>}
        <span class="ev-line dim">{t('lblNext')}: {g.opponents[g.wins]}</span>
        {g.deck && <button class="primary" onClick={() => actions.gauntletPlay(g.id)}>{t('lblContinue')}</button>}
        {!g.wins && change}
        {asking === 'name'
          ? <NameForm cls="shelf-rename" initial={g.name} label={t('lblGauntletName')} submit={t('lblRename')} cancel={() => setAsking(null)}
              done={to => {
                setAsking(null);
                if (to !== g.name) actions.gauntletRename(g.id, to);
              }} />
          : (
            <div class="gt-manage">
              <button onClick={() => setAsking('name')}>{t('lblRename')}</button>
              <button onClick={() => setAsking('delete')}>{t('lblDelete')}</button>
            </div>
          )}
      </BriefingCard>
      {asking === 'delete' && <Confirm title={t('lblDeleteGauntlet')} text={t('lblAreYouSuerDeleteGauntlet', g.name)} escape
        back={() => setAsking(null)} backLabel={t('lblCancel')} go={() => { setAsking(null); actions.gauntletDelete(g.id); }} goLabel={t('lblDelete')} danger />}
    </aside>
  );
}

/** The kinds of deck a quick gauntlet's opponents can have. The server says which are offered, and in what order. */
const DECK_TYPES: Partial<Record<DeckType, TextKey>> = {
  CUSTOM_DECK: 'lblCustomUserDecks', PRECONSTRUCTED_DECK: 'lblPreconstructedDecks', QUEST_OPPONENT_DECK: 'lblQuestOpponentDecks',
  THEME_DECK: 'lblRandomThemeDecks', COLOR_DECK: 'lblRandomColorDecks', STANDARD_COLOR_DECK: 'lblRandomStandardColorDecks',
  MODERN_COLOR_DECK: 'lblRandomModernColorDecks', PAUPER_COLOR_DECK: 'lblRandomPauperColorDecks',
  STANDARD_CARDGEN_DECK: 'lblRandomStandardArchetypeDecks', PIONEER_CARDGEN_DECK: 'lblRandomPioneerArchetypeDecks',
  HISTORIC_CARDGEN_DECK: 'lblRandomHistoricArchetypeDecks', MODERN_CARDGEN_DECK: 'lblRandomModernArchetypeDecks',
  LEGACY_CARDGEN_DECK: 'lblRandomLegacyArchetypeDecks', VINTAGE_CARDGEN_DECK: 'lblRandomVintageArchetypeDecks',
  PAUPER_CARDGEN_DECK: 'lblRandomPauperArchetypeDecks', COMMANDER_DECK: 'lblCommanderDecks', PRECON_COMMANDER_DECK: 'lblPreconCommanderDecks',
  RANDOM_COMMANDER_DECK: 'lblRandomCommanderDecks',
};
const typeName = (type: DeckType) => t(DECK_TYPES[type]!);
const FEWEST = 3;
const MOST = 50;

interface Quick {
  commander?: boolean;
  opponents?: number;
  types?: DeckType[];
  games?: number;
}

const formatName = (commander: boolean) => t(commander ? 'lblCommander' : 'lblConstructed');

const quickSteps = (list: GauntletList): Step<Quick>[] => [
  {
    id: 'format', label: t('lblFormat'), hint: '', fields: ['commander'], answer: v => (v.commander === undefined ? null : formatName(v.commander)),
    render: (_, set) => <div class="tiles">{[false, true].map(c => <button key={String(c)} class="tile-choice" onClick={() => set({ commander: c })}><b>{formatName(c)}</b></button>)}</div>,
  },
  {
    id: 'opponents', label: t('lblWebSetupOpponents'), hint: '', fields: ['opponents'], preset: () => ({ opponents: 7 }), keep: () => true, answer: v => (v.opponents ? String(v.opponents) : null),
    render: (v, set) => <CountStep from={v.opponents ?? FEWEST} done={opponents => set({ opponents })} />,
  },
  {
    id: 'types', label: t('lblAllowedDeckTypes'), hint: '', fields: ['types'],
    answer: v => v.types?.map(type => typeName(type)).join(', ') ?? null,
    render: (v, set) => <TypesStep offered={v.commander ? list.commanderTypes : list.quickTypes}
      from={v.types ?? (v.commander ? ['PRECON_COMMANDER_DECK', 'RANDOM_COMMANDER_DECK'] : ['PRECONSTRUCTED_DECK', 'THEME_DECK'])} done={chosen => set({ types: chosen })} />,
  },
  {
    id: 'games', label: t('lblWebTourneyEachMatch'), hint: t('lblWebTourneyHintEachMatch'), fields: ['games'], answer: v => (v.games ? gamesLabel(v.games) : null),
    render: (_, set) => <div class="tiles">{GAMES.map(n => <button key={n} class="tile-choice" onClick={() => set({ games: n })}><b>{gamesLabel(n)}</b></button>)}</div>,
  },
];

function CountStep({ from, done }: { from: number; done: (count: number) => void }) {
  const [typed, setTyped] = useState(String(from));
  const count = Number(typed);
  return (
    <form class="gt-count" onSubmit={e => { e.preventDefault(); done(count); }}>
      <input type="number" min={FEWEST} max={MOST} required value={typed} aria-label={t('lblWebSetupOpponents')} onInput={e => setTyped(e.currentTarget.value)} />
      <span class="hint">{t('lblWebSetupRange', FEWEST, MOST)}</span>
      <button class="primary" type="submit">{t('lblContinue')}</button>
    </form>
  );
}

function TypesStep({ offered, from, done }: { offered: DeckType[]; from: DeckType[]; done: (types: DeckType[]) => void }) {
  const [on, setOn] = useState(from);
  return (
    <>
      <div class="tiles gt-types">
        {offered.map(type => (
          <button key={type} class="tile-choice" aria-pressed={on.includes(type)} onClick={() => setOn(on.includes(type) ? on.filter(x => x !== type) : [...on, type])}><b>{typeName(type)}</b></button>
        ))}
      </div>
      <div class="gt-done"><button class="primary" disabled={!on.length} onClick={() => done(on)}>{t('lblDone')}</button></div>
    </>
  );
}

function QuickForm({ list, model, actions, choose }: { list: GauntletList; model: Model; actions: Actions; choose: (c: Choosing) => void }) {
  useTop();
  const [value, setValue] = useState<Quick>({});
  const [busy, setBusy] = useState(false);
  useEffect(() => { if (model.error) setBusy(false); }, [model.error]);
  const steps = quickSteps(list);
  return (
    <div class="setup">
      <StepForm steps={steps} value={value} onChange={setValue} busy={busy} action={t('lblWebLobbyChooseDeck')}
        submit={() => choose({ commander: value.commander!, take: deck => { setBusy(true); actions.gauntletQuick(value.commander!, value.opponents!, value.types!, value.games!, deck); } })}
        ticket={{ kicker: t('lblGauntlet'), title: t('lblQuickGauntlet'), note: '', rows: v => steps.map(s => [s.label, s.answer(v)]) }} />
    </div>
  );
}

/** The open gauntlet: the next opponent, or how the run ended, beside the opponents still to come and those beaten. */
function Run({ tourney, run, actions, choose, close }: { tourney: TourneyState; run: TourneyGauntlet; actions: Actions; choose: (c: Choosing) => void; close: () => void }) {
  useTop();
  // The computer plays under names of its own, but this page knows each opponent by their deck
  const view = { ...tourney.view, entrants: tourney.view.entrants.map((e, i) => (i === YOU ? e : { ...e, name: run.opponents[i - 1].name })) };
  const [moment] = useMoment({ ...tourney, view });
  const total = run.opponents.length;
  const played = view.schedule.map(round => round[0]);
  const beaten = played.filter(m => winnerOf(m) === YOU).length;
  const won = beaten === total;
  const lost = view.over && !won;
  const at = won ? total - 1 : beaten;
  const match = played[at];
  const rows = (cls: string, from: number, to: number) => (
    <ol class={`gt-bands ${cls}`}>
      {run.opponents.slice(from, to).map((o, k) => {
        const m = played[from + k];
        return (
          <li key={from + k}>
            {cls === 'todo' && <Picture art={o.art} />}
            <span class="n">{cls === 'won' ? <Icon d={ICONS.check} /> : from + k + 1}</span>
            <b>{o.name}</b>
            {cls === 'won' && <small>{m.games[0]}–{m.games[1]}</small>}
          </li>
        );
      })}
    </ol>
  );
  return (
    <>
      <div class="gt-progress"><span>{t('lblWebGauntletsBeatenOf', beaten, total)}</span><Track done={beaten} total={total} /></div>
      <div class="tourney gt-split">
        <section class={won ? 'gt-panel won' : lost ? 'gt-panel lost' : 'gt-panel'}>
          <div class="gt-pic"><Picture art={run.opponents[at].art} />{won && <Icon d={ICONS.trophy} cls="gt-cup" />}</div>
          <div class="gt-words">
            <span class="kicker">{won ? t('lblWebTourneyOver') : lost ? t('lblWebTourneyRunEnded', at + 1, total) : t('lblWebTourneyRoundOf', at + 1, total)}</span>
            <h2>{won ? (total === 1 ? t('lblWebTourneyRunWonOne') : t('lblWebTourneyRunWon', total)) : lost ? beatLine(view, match) : run.opponents[at].name}</h2>
            <span class="ev-line"><span class="pips"><Pips colors={run.colors} /></span>{run.deck} <span class="muted">· {gamesLabel(view.settings.games)}</span></span>
            {won ? <button class="primary" onClick={close}>{t('lblDone')}</button>
              : lost ? <>
                <button class="primary" onClick={() => actions.gauntletPlay(run.name)}>{t('lblTryAgain')}</button>
                <button onClick={() => choose({ commander: run.commander, take: deck => actions.gauntletPlay(run.name, deck) })}>{t('lblWebLobbyChooseDeck')}</button>
              </>
              : <button class="primary" disabled={match.state !== 'WAITING'} onClick={() => actions.tourneyReady()}>{t('lblPlay')}</button>}
          </div>
        </section>
        <div>
          {rows('todo', at + 1, total)}
          {beaten > 0 && <h3 class="puzzle-group">{t('lblWebGauntletsBeaten', beaten)}</h3>}
          {rows('won', 0, beaten)}
        </div>
      </div>
      {moment}
    </>
  );
}
