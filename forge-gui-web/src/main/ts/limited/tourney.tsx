// A tournament's page: the round, every match's state, the structure, the standings and the event log

import type { JSX } from 'preact';
import { useEffect, useState } from 'preact/hooks';
import { Backdrop, Confirm } from '../dialog';
import { HeadControls, PageHeader, SetupHead } from '../header';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { Decided, LogLine, Mark, Match, MatchAction, TournamentView, TourneyState } from '../protocol';
import { ICONS, Icon } from '../icons';
import { t, type TextKey } from '../text';
import { reducedMotion } from '../dom';
import { isPortrait } from '../form';
import { easedLocal } from '../ui';
import { Bracket, Columns } from './tourneybracket';
import { choiceName, gamesLabel, SHAPES, structureLabel, STRUCTURES } from './tourneychoices';
import { Moment, Motes } from './tourneymoment';
import { beatLine, hasYou, live, nameOf, winnerOf, YOU, youTag } from './tourneyview';

const DECIDED: Record<Decided, TextKey> = {
  PLAYED: 'lblWebTourneyPlayed', SIMULATED: 'lblTourneySimulated', WEIGHTED: 'lblWebTourneyTagWeighted',
  BYE: 'lblWebTourneyBye', FORFEIT: 'lblWebTourneyForfeit',
};

const record = (view: TournamentView, entrant: number) => {
  const s = view.standings.find(x => x.entrant === entrant);
  return s ? `${s.wins}–${s.losses}` : '0–0';
};
/** An AI match nobody has asked to be played yet. */
const unasked = (m: Match) => !hasYou(m) && (m.state === 'WAITING' || m.state === 'STOPPED');

/** The buttons for the round's AI matches that have not been asked for. A tournament with weighted results only decides them. The others simulate them, or skip that. */
function RoundButtons({ view, actions, main }: { view: TournamentView; actions: Actions; main?: boolean }) {
  if (view.settings.ai === 'WEIGHTED') {
    return <button class={main ? 'primary' : undefined} title={t('lblWebTourneySkipSimsSay')} onClick={() => actions.tourneyWeighted()}>{t('lblWebTourneyDecideAi')}</button>;
  }
  return <>
    <button title={t('lblWebTourneySkipSimsSay')} onClick={() => actions.tourneyWeighted()}>{t('lblWebTourneySkipSims')}</button>
    <button class={main ? 'ty-sim-all primary' : 'ty-sim-all'} onClick={() => actions.tourneySimulateAll()}><Icon d={ICONS.autoPass} />{t('lblWebTourneySimulateAll')}</button>
  </>;
}

/** The page of a tournament started or loaded from a table. */
export function TableTourneyPage({ model, actions }: { model: Model; actions: Actions }) {
  // A pool's tournament stays open until the table's own has started
  const tourney = model.tourney?.pool ? null : model.tourney;
  const trail = [{ label: t('lblStart') }, { label: t('lblConstructed') }, { label: t('lblTournament') }];
  return (
    <div class="limited-page">
      <PageHeader class="limited-head"><div class="head-right"><HeadControls /></div></PageHeader>
      <SetupHead trail={trail} title={tourney ? t('lblWebTourneyTableTitle', tourney.view.name) : t('lblTournament')} />
      {model.error && <ErrorDialog text={model.error} close={() => actions.dismissError()} />}
      {tourney && <Tourney key={tourney.id} tourney={tourney} actions={actions} quits edit={() => actions.tourneyEdit()} />}
    </div>
  );
}

/** A refusal from the server, such as a deck change Between rounds does not allow, shown over the tournament until dismissed. */
export function ErrorDialog({ text, close }: { text: string; close: () => void }) {
  return (
    <Backdrop cls="ty-error" dismiss={close} escape>
      <div class="dialog" role="alertdialog" aria-label={text}>
        <p class="hint">{text}</p>
        <div class="actions"><button class="primary" onClick={close}>{t('lblOK')}</button></div>
      </div>
    </Backdrop>
  );
}

type Tab = 'bracket' | 'matches' | 'schedule' | 'standings' | 'log';

const TAB_NAMES: Record<Tab, TextKey> = {
  bracket: 'lblBracket', matches: 'lblWebTourneyMatches', schedule: 'lblWebTourneySchedule',
  standings: 'lblWebTourneyStandings', log: 'lblWebTourneyLog',
};

/** Whether nobody is eliminated, so the standings show where the tournament stands, as a bracket does for an elimination. */
const byStandings = (view: TournamentView) => view.settings.structure === 'ROUND_ROBIN' || view.settings.structure === 'SWISS';

/** The first tab, which the page opens on, shows where the tournament stands. */
const tabsOf = (view: TournamentView): Tab[] =>
  (view.settings.structure === 'ROUND_ROBIN' ? ['standings', 'matches', 'schedule', 'log']
    : byStandings(view) ? ['standings', 'matches', 'log'] : ['bracket', 'matches', 'standings', 'log']);

/** How long a finished round stays before the page moves on to the next. */
const ROUND_HOLD_MS = 1600;

/** The round this page last drew, and whether the player had won or was out. A match is played off this page, so this outlives it. */
let drawn = { id: '', round: 0, won: false, out: false };
/** The tournament whose win or elimination a match's end screen has shown. Its page then does not announce it again. */
let announced = '';
export const announcedInMatch = (id: string): void => { announced = id; };

/**
 * The moment shown when the player wins or is out, or null. It is shown only for a change seen on this page, so a tournament loaded already
 * won or lost has none. fresh is true once the page has shown it, or a match's end screen has.
 */
export function useMoment({ id, view, avatar }: TourneyState): [moment: JSX.Element | null, fresh: boolean] {
  const [moment, setMoment] = useState<'won' | 'out' | null>(null);
  const [fresh, setFresh] = useState(false);
  const won = view.over && view.champion === YOU;
  const out = !!view.entrants[YOU]?.out;
  useEffect(() => {
    const news = drawn.id !== id ? null : won && !drawn.won ? 'won' : out && !drawn.out ? 'out' : null;
    if (news && announced === id) setFresh(true);
    else if (news) setMoment(news);
    announced = '';
    drawn = { ...drawn, id, won, out };
  }, [id, won, out]);
  const lost = lostMatch(view);
  return [moment && (
    <Moment face={avatar} won={moment === 'won'} kicker={moment === 'won' ? t('lblWebTourneyOver') : lost ? t('lblWebTourneyYourMatch', lost.round) : ''}
      title={moment === 'won' ? t('lblWebTourneyChampion', nameOf(view, YOU)) : t('lblWebTourneyEliminated')}
      line={moment === 'won' ? structureLabel(view.settings.structure, view.rounds) : lost ? beatLine(view, lost) : ''}
      done={() => { setMoment(null); setFresh(true); }} />
  ), fresh];
}

/**
 * A table's tournament quits from beside its title, and its save can be loaded again. A pool's is ended from its tabs, which deletes
 * it. Both ask first. edit opens the player's deck between rounds.
 */
export function Tourney({ tourney, actions, quits, edit }: {
  tourney: TourneyState; actions: Actions; quits?: boolean; edit?: () => void;
}) {
  const { id, view } = tourney;
  const [ending, setEnding] = useState(false);
  const [quitting, setQuitting] = useState(false);
  const [moment, fresh] = useMoment(tourney);
  const out = !!view.entrants[YOU]?.out;
  // Rounds can pass without this page, when the player goes from match to match. Only the last of them is shown
  const [at, setAt] = useState(() => (drawn.id === id ? Math.min(view.round, Math.max(drawn.round, view.round - 1)) : view.round));
  // at < view.round while the finished round stays shown
  const now = { ...view, round: at };
  const lost = lostMatch(view);
  const [tab, setTab] = useState<Tab>(() => tabsOf(view)[0]);
  useEffect(() => setTab(tabsOf(view)[0]), [view.over, view.settings.structure]);
  useEffect(() => {
    drawn.round = at;
    if (at === view.round || moment) return;
    if (at > view.round || view.over || reducedMotion()) {
      setAt(view.round);
      return;
    }
    const timer = window.setTimeout(() => easedLocal(() => setAt(view.round), (): Record<string, string> => (tab === 'matches' ? { way: 'on' } : {})), ROUND_HOLD_MS);
    return () => window.clearTimeout(timer);
  }, [at, view.round, view.over, moment, tab]);
  const gauntlet = view.settings.structure === 'GAUNTLET';
  const teamed = view.settings.shape !== 'ONE_V_ONE';
  const rivals = view.entrants.length - 1;
  const round = view.schedule[at - 1] ?? [];
  const mine = round.find(hasYou);
  // A tab change slides the page in the direction of the new tab, as the campaign pages do (dialogs.css)
  const pickTab = (to: Tab) => {
    const order = tabsOf(view);
    if (to !== tab) easedLocal(() => setTab(to), () => ({ way: order.indexOf(to) > order.indexOf(tab) ? 'on' : 'back' }));
  };
  const leave = quits ? null
    : <button class="ty-end" onClick={() => setEnding(true)}><span class="long">{t('lblWebTourneyEnd')}</span><span class="short">{t('lblWebTourneyEndShort')}</span></button>;
  return (
    <div class="tourney">
      <div class="ty-title">
        <div>
          <h2>{structureLabel(view.settings.structure, view.rounds)}</h2>
          <p class="muted">{[gauntlet || view.over ? null : t('lblWebTourneyRoundOf', at, view.rounds),
            !teamed ? t('lblWebTourneyYouAndAi', rivals) : rivals === 1 ? t('lblWebTourneyYouAndOneAiTeam') : t('lblWebTourneyYouAndAiTeams', rivals),
            teamed ? choiceName(SHAPES, view.settings.shape) : null, gamesLabel(view.settings.games),
            gauntlet ? null : t(view.settings.ai === 'SIMULATED' ? 'lblTourneySimulated' : 'lblTourneyWeighted')]
            .filter(Boolean).join(' · ')}</p>
        </div>
        {quits && <button onClick={() => setQuitting(true)}>{t('btnSaveQuit')}</button>}
      </div>
      {out && !view.over && lost && <Eliminated view={view} m={lost} fresh={fresh} />}
      {view.over ? <Finished view={view} fresh={fresh} /> : at < view.round && mine && !out ? <Played view={view} m={mine} />
        : <YourMatch view={view} mine={mine} actions={actions} edit={view.settings.between === 'LOCKED' ? undefined : edit} />}
      {gauntlet ? (
        <>
          <section class="ty-card" aria-label={choiceName(STRUCTURES, view.settings.structure)}>
            <div class="ty-card-head"><span class="kicker">{choiceName(STRUCTURES, view.settings.structure)}</span>{leave}</div>
            <Run view={now} />
          </section>
          <Log view={view} />
        </>
      ) : (
        <>
          <div class="ty-tabs" role="tablist">
            {tabsOf(view).map(x => (
              <button key={x} role="tab" aria-selected={x === tab} onClick={() => pickTab(x)}>
                {x === 'log' ? <><span class="long">{t('lblWebTourneyLog')}</span><span class="short">{t('lblLog')}</span></> : t(TAB_NAMES[x])}
                {x === 'matches' && !view.over && <span class="ty-tab-sub">{t('lblWebNOfM', round.filter(m => m.state === 'DONE').length, round.length)}</span>}
              </button>
            ))}
            {leave}
          </div>
          <div class="ty-panel">
            {tab === 'bracket' && <section class="ty-card" aria-label={t('lblBracket')}><Bracket view={view} id={id} /></section>}
            {tab === 'matches' && <Matches key={at} view={now} actions={actions} />}
            {tab === 'schedule' && <section class="ty-card"><Columns view={view} /></section>}
            {tab === 'standings' && <Standings view={view} />}
            {tab === 'log' && <Log view={view} />}
          </div>
        </>
      )}
      {moment}
      {quitting && <Confirm title={t('lblWebTourneyQuitAsk')} text={t('lblWebTourneyQuitSay')} back={() => setQuitting(false)} backLabel={t('lblWebTourneyKeep')} escape
        go={() => { setQuitting(false); actions.tourneyEnd(); }} goLabel={t('btnSaveQuit')} />}
      {ending && <Confirm title={t('lblWebTourneyEnd')} text={t('lblWebTourneyEndAsk')} back={() => setEnding(false)} backLabel={t('lblWebTourneyKeep')} escape
        go={() => { setEnding(false); actions.tourneyEnd(); }} goLabel={t('lblWebTourneyEnd')} danger />}
    </div>
  );
}

/** One round's matches. The round row picks the round. */
function Matches({ view, actions }: { view: TournamentView; actions: Actions }) {
  const [shown, setShown] = useState(view.round);
  const act = (n: number, action: MatchAction) => actions.tourneyMatch(shown, n, action);
  const paired = view.schedule.reduce((last, ms, i) => (ms.length ? i + 1 : last), 1);
  const list = view.schedule[shown - 1] ?? [];
  const doneIn = (ms: Match[]) => ms.filter(m => m.state === 'DONE').length;
  const left = shown === view.round && !view.over ? list.filter(unasked).length : 0;
  const future = shown > view.round;
  return (
    <section class="ty-card" aria-label={t('lblWebTourneyRoundN', shown)}>
      <div class={view.rounds > 5 ? 'ty-rounds compact' : 'ty-rounds'}>
        <div class="ty-round-row" role="group">
          {view.schedule.map((ms, i) => {
            const r = i + 1;
            return (
              <button key={r} class={r === view.round && !view.over ? 'now' : undefined} aria-pressed={r === shown} disabled={r > paired} onClick={() => setShown(r)}>
                <b>{t('lblWebTourneyRoundN', r)}</b>
                <span>{ms.length && r <= view.round ? t('lblWebNOfM', doneIn(ms), ms.length) : '\u00a0'}</span>
              </button>
            );
          })}
        </div>
        <div class="ty-round-step">
          <button aria-label={t('lblWebTourneyRoundN', shown - 1)} disabled={shown <= 1} onClick={() => setShown(shown - 1)}>‹</button>
          <b>{t('lblWebTourneyRoundOf', shown, view.rounds)}</b>
          <button aria-label={t('lblWebTourneyRoundN', shown + 1)} disabled={shown >= paired} onClick={() => setShown(shown + 1)}>›</button>
          {!future && <span class="muted">{t('lblWebNOfM', doneIn(list), list.length)}</span>}
        </div>
      </div>
      {list.map((m, i) => <MatchRow key={i} n={i + 1} m={m} view={view} future={future} act={action => act(i, action)} />)}
      {left > 0 && (
        <div class="ty-host">
          <span class="muted">{left === 1 ? t('lblWebTourneyAiLeftInOne', shown) : t('lblWebTourneyAiLeftIn', left, shown)}</span>
          <RoundButtons view={view} actions={actions} />
        </div>
      )}
    </section>
  );
}

/** The player's last lost match, which put them out. */
function lostMatch(view: TournamentView): Match | undefined {
  return view.schedule.flat().filter(m => m.state === 'DONE' && hasYou(m) && winnerOf(m) !== YOU).pop();
}

const recordsLine = (view: TournamentView, other: number) => t('lblWebTourneyRecords', record(view, YOU), record(view, other), gamesLabel(view.settings.games));

/** Tells a player who is out of a tournament that is still being played. fresh drops it in, once the moment that announced it closes. */
function Eliminated({ view, m, fresh }: { view: TournamentView; m: Match; fresh: boolean }) {
  return (
    <div class={fresh ? 'ty-card ty-mine ty-out fresh' : 'ty-card ty-mine ty-out'}>
      <div class="ty-mine-who">
        <span class="kicker">{t('lblWebTourneyYourMatch', m.round)}</span>
        <b>{t('lblWebTourneyEliminated')}</b>
        <span class="muted">{beatLine(view, m)}</span>
      </div>
    </div>
  );
}

/** The player's match of a round that is over, until the page moves on to the next. */
function Played({ view, m }: { view: TournamentView; m: Match }) {
  const other = m.players.find(p => p !== YOU);
  return (
    <div class="ty-card ty-mine">
      <div class="ty-mine-who">
        <span class="kicker">{t('lblWebTourneyYourMatch', m.round)}</span>
        <b>{m.decided === 'BYE' ? t('lblWebTourneyHasBye', nameOf(view, YOU)) : beatLine(view, m)}</b>
        <span class="muted">{other === undefined ? '\u00a0' : recordsLine(view, other)}</span>
      </div>
    </div>
  );
}

function Finished({ view, fresh }: { view: TournamentView; fresh?: boolean }) {
  const gauntlet = view.settings.structure === 'GAUNTLET';
  const won = view.champion === YOU;
  const played = view.schedule.filter(r => r.some(m => m.state === 'DONE')).length;
  const line = gauntlet
    ? (won ? (view.rounds === 1 ? t('lblWebTourneyRunWonOne') : t('lblWebTourneyRunWon', view.rounds)) : t('lblWebTourneyRunEnded', played, view.rounds))
    : t('lblWebTourneyChampion', nameOf(view, view.champion));
  return (
    <div class={['ty-over', won ? 'you' : '', fresh && won ? 'fresh' : ''].filter(Boolean).join(' ')}>
      {won && (
        <span class="ty-cup">
          <span class="win-rays" />
          <Icon d={ICONS.trophy} cls="ty-cup-icon" />
          {fresh && <Motes count={14} spread={40} />}
        </span>
      )}
      <span class="kicker">{t('lblWebTourneyOver')}</span>
      <b>{line}</b>
      {fresh && won && <span class="ty-sweep" />}
    </div>
  );
}

function YourMatch({ view, mine, actions, edit }: { view: TournamentView; mine?: Match; actions: Actions; edit?: () => void }) {
  if (!mine || mine.state === 'DONE') {
    // With the player's match over, what holds the round up is its AI matches
    const round = view.schedule[view.round - 1] ?? [];
    const left = round.filter(m => !hasYou(m) && m.state !== 'DONE').length;
    const running = round.find(m => !hasYou(m) && live(m));
    return (
      <div class="ty-card ty-mine">
        <div class="ty-mine-who">
          <span class="kicker">{t('lblWebTourneyRoundN', view.round)}</span>
          <b>{left === 1 ? t('lblWebTourneyAiLeftOne') : t('lblWebTourneyAiLeft', left)}</b>
          {view.round < view.rounds && <span class="muted">{t('lblWebTourneyPairedAfter', view.round + 1)}</span>}
        </div>
        {running && (
          <div class="ty-mine-live">
            <span>{nameOf(view, running.players[0])} <span class="muted">{t('lblWebTourneyVs')}</span> {nameOf(view, running.players[1])}</span>
            <Progress m={running} view={view} />
          </div>
        )}
        {round.some(unasked) && <div class="ty-mine-act"><RoundButtons view={view} actions={actions} main /></div>}
      </div>
    );
  }
  const other = mine.players.find(p => p !== YOU)!;
  return (
    <div class="ty-card ty-mine">
      <div class="ty-mine-who">
        <span class="kicker">{t('lblWebTourneyYourMatch', mine.round)}</span>
        <b>{nameOf(view, YOU)} <span class="muted">{t('lblWebTourneyVs')}</span> {nameOf(view, other)}</b>
        <span class="muted">{recordsLine(view, other)}</span>
      </div>
      <div class="ty-mine-act">
        {mine.state === 'WAITING' && <>
          {edit && <button onClick={edit}>{t('btnEditDeck')}</button>}
          <button class="primary" onClick={() => actions.tourneyReady()}>{t('lblPlay')}</button>
        </>}
        {mine.state === 'NEXT' && <>
          <Status kind="next" label={t('lblNext')} />
          <span class="muted">{t('lblWebTourneyStartsAfter')}</span>
        </>}
        {live(mine) && <Status kind="running" label={t('lblWebTourneyYourMatchNow')} />}
      </div>
    </div>
  );
}

function Status({ kind, label, detail }: { kind: 'waiting' | 'next' | 'running' | 'done'; label: string; detail?: string }) {
  return (
    <span class={`ty-status ${kind}`}>
      {kind === 'done' ? <Icon d={ICONS.check} /> : <i aria-hidden="true" />}
      <b>{label}</b>
      {detail && <span class="muted">{detail}</span>}
    </span>
  );
}

function Tag({ decided }: { decided: Decided }) {
  return <span class="ty-tag">{t(DECIDED[decided])}</span>;
}

/** How far a match being played has got. */
function Progress({ m, view }: { m: Match; view: TournamentView }) {
  return (
    <div class="ty-live">
      <Status kind="running" label={t(m.state === 'SIMULATING' ? 'lblWebTourneySimulating' : 'lblWebTourneyPlayingNow')}
        detail={m.turn ? t('lblWebTourneyGameProgress', m.game, m.turn, m.games[0] ?? 0, m.games[1] ?? 0)
          : t('lblWebTourneyGameScore', m.game, m.games[0] ?? 0, m.games[1] ?? 0)} />
      {/* The bar moves when a game ends, so a match of one game has none */}
      {view.settings.games > 1 && <span class="ty-bar"><i style={{ width: `${Math.min(100, ((m.game - 1) / view.settings.games) * 100)}%` }} /></span>}
    </div>
  );
}

/** future is a round not yet reached, whose matches have no state to show. */
function MatchRow({ n, m, view, future, act }: { n: number; m: Match; view: TournamentView; future?: boolean; act: (a: MatchAction) => void }) {
  const [a, b] = m.players;
  const who = (p: number | undefined) => p === undefined ? null
    : <span class={p === YOU ? 'you' : undefined}>{nameOf(view, p)}{youTag(p)} <span class="rec">{record(view, p)}</span></span>;
  let status;
  if (future) {
    status = null;
  } else if (m.state === 'DONE') {
    status = m.decided === 'BYE'
      ? <Status kind="done" label={t('lblWebTourneyHasBye', nameOf(view, a))} />
      : <><Status kind="done" label={`${nameOf(view, m.players[m.winner])} ${m.games[m.winner]}–${m.games[1 - m.winner]}`} />{m.decided && <Tag decided={m.decided} />}</>;
  } else if (live(m)) {
    status = <Progress m={m} view={view} />;
  } else if (m.state === 'NEXT') {
    status = <Status kind="next" label={t('lblNext')} />;
  } else if (m.state === 'QUEUED') {
    status = <Status kind="next" label={t('lblWebTourneyQueued')} />;
  } else if (hasYou(m)) {
    status = <Status kind="waiting" label={t('lblWebTourneyWaitingYou')} />;
  } else {
    status = <Status kind="waiting" label={t('lblWebTourneyWaiting')} detail={m.state === 'STOPPED' ? t('lblWebTourneyStoppedForYou') : undefined} />;
  }
  let buttons = null;
  if (!future && unasked(m)) {
    buttons = <>
      <button class="sim" onClick={() => act('SIMULATE')}><Icon d={ICONS.autoPass} />{t('lblWebTourneySimulate')}</button>
      <button class="watch" onClick={() => act('WATCH')}><Icon d={ICONS.eye} />{t('lblWebTourneyWatch')}</button>
    </>;
  } else if (!future && !hasYou(m) && (m.state === 'QUEUED' || m.state === 'SIMULATING')) {
    buttons = <button class="watch" onClick={() => act('STOP')}><Icon d={ICONS.stop} />{t('lblWebTourneyStop')}</button>;
  }
  return (
    <div class={['ty-row', hasYou(m) && 'mine'].filter(Boolean).join(' ')}>
      <span class="n">{n}</span>
      <span class="who">{who(a)}{b !== undefined && <> <span class="muted">{t('lblWebTourneyVs')}</span> {who(b)}</>}</span>
      <span class="st">{status}</span>
      <span class="act">{buttons}</span>
    </div>
  );
}

/** The gauntlet as a chain of opponents: beaten, playing, and still to come. The player is first in every match. */
function Run({ view }: { view: TournamentView }) {
  return (
    <ol class="ty-run">
      {view.entrants.slice(1).map((e, i) => {
        const m = i < view.round ? view.schedule[i]?.[0] : undefined;
        const state = !m ? 'todo' : m.state === 'DONE' ? (winnerOf(m) === YOU ? 'won' : 'lost') : live(m) ? 'running' : 'next';
        const line = !m ? '' : m.state === 'DONE' ? `${m.games[0] ?? 0}–${m.games[1] ?? 0}`
          : live(m) ? t('lblWebTourneyGameScore', m.game, m.games[0] ?? 0, m.games[1] ?? 0) : t('lblNext');
        return (
          <li key={i} class={state}>
            <i aria-hidden="true" />
            <b>{e.name}</b>
            <span>{line}</span>
          </li>
        );
      })}
    </ol>
  );
}

function Standings({ view }: { view: TournamentView }) {
  const strips = byStandings(view);
  const phone = isPortrait();
  return (
    <section class="ty-card ty-standings" aria-label={t('lblWebTourneyStandings')}>
      <table>
        <thead>
          <tr><th>#</th><th>{t(view.settings.shape === 'ONE_V_ONE' ? 'lblPlayer' : 'lblTeam')}</th><th>{t('lblWebTourneyWinLoss')}</th><th>{t('lblWebTourneyPoints')}</th>
            <th class="tb">{t('lblWebTourneyOmw')}</th><th class="tb">{t('lblWebTourneyGw')}</th></tr>
        </thead>
        <tbody>
          {view.standings.map((s, i) => (
            <tr key={s.entrant} class={s.entrant === YOU ? 'you' : view.entrants[s.entrant]?.out ? 'out' : undefined}>
              <td>{i + 1}</td>
              <td>{nameOf(view, s.entrant)}{youTag(s.entrant)}
                {strips && phone && <Strip view={view} s={s} />}
                <span class="ty-tb muted">{t('lblWebTourneyOmw')} {s.omw}% · {t('lblWebTourneyGw')} {s.gw}%</span>
              </td>
              <td>{s.wins}–{s.losses}{strips && !phone && <Strip view={view} s={s} />}</td><td>{s.points}</td><td class="tb">{s.omw}%</td><td class="tb">{s.gw}%</td>
            </tr>
          ))}
        </tbody>
      </table>
      <p class="hint">{t('lblWebTourneyTies')}</p>
    </section>
  );
}

/** Each standings mark's class and letter. A round with no result yet has a dash. */
const MARKS: Record<Mark, [string, TextKey | null]> = {
  NONE: ['f', null], WON: ['w', 'lblWebTourneyMarkWon'], LOST: ['l', 'lblWebTourneyMarkLost'], BYE: ['b', 'lblWebTourneyMarkBye'], PLAYING: ['f', null],
};

/** An entrant's result in each round. It is beside the record, or under the name on a phone, so the rounds line up between players. */
function Strip({ view, s }: { view: TournamentView; s: TournamentView['standings'][number] }) {
  return (
    <span class="ty-strip" aria-label={t('lblWebTourneyByRound')}>
      {s.strip.map((c, k) => {
        const [cls, letter] = MARKS[c];
        const simulating = view.schedule[k]?.some(m => m.state === 'SIMULATING' && m.players.includes(s.entrant));
        return <i key={k} class={simulating ? 'p' : cls} title={stripTitle(view, s.entrant, k + 1)}>{simulating ? null : letter ? t(letter) : '–'}</i>;
      })}
    </span>
  );
}

/** The opponent an entrant met, or meets, in a round. */
function stripTitle(view: TournamentView, entrant: number, round: number): string {
  const m = view.schedule[round - 1]?.find(x => x.players.includes(entrant));
  if (!m) return t('lblWebTourneyRoundN', round);
  const other = m.players.find(p => p !== entrant);
  return other === undefined ? `${t('lblWebTourneyRoundN', round)} · ${t('lblWebTourneyBye')}`
    : `${t('lblWebTourneyRoundN', round)} · ${t('lblWebTourneyVs')} ${nameOf(view, other)}`;
}

function Log({ view }: { view: TournamentView }) {
  const lines = [...view.log].reverse();
  return (
    <section class="ty-card ty-log" aria-label={t('lblWebTourneyLog')}>
      <div class="ty-card-head"><span class="kicker">{t('lblWebTourneyLog')}</span></div>
      <ol>
        {lines.map((l, i) => <li key={view.log.length - i} class={hasYou(l) ? 'you' : undefined}>{logText(view, l)}{l.decided && l.decided !== 'PLAYED' && <Tag decided={l.decided} />}</li>)}
      </ol>
    </section>
  );
}

function logText(view: TournamentView, l: LogLine): string {
  if (l.kind === 'PAIRED') return t('lblWebTourneyPaired', l.round);
  if (l.decided === 'BYE') return t('lblWebTourneyHasBye', nameOf(view, l.players[0]));
  return beatLine(view, l);
}
