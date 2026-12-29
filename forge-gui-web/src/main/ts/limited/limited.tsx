// The Limited pages for play against the computer: saved events, the setup form, and the opponents a pool's deck plays

import { useEffect, useState } from 'preact/hooks';
import { Shelf } from '../shelf';
import { StepForm } from '../stepform';
import { draftCombo, draftSteps, draftTicket, packCount, sealedAction, sealedProduct, sealedSteps, sealedTicket, type DraftValue, type SealedValue } from './setup';
import { expectSealedIntro, sealedIntro } from './packintro';
import { BackButton, backStep, HeadControls, PageHeader, PhoneHead, SetupHead, WAY_NAMES } from '../header';
import { isPortrait } from '../form';
import { COLOUR_NAMES, Pips } from '../symbols';
import { changeUi } from '../ui';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { PoolPlayMode, PoolRow, TourneyState } from '../protocol';
import { t, tNodes, shortDay } from '../text';
import { ErrorDialog, Tourney } from './tourney';
import { choiceName, GAMES, gamesLabel, STRUCTURES } from './tourneychoices';
import { PlannedTourney, tourneyOf, TourneySetup } from './tourneysetup';

/** A limited deck needs at least forty cards, as on desktop. */
const DECK_SIZE = 40;

export function Limited({ model, actions }: { model: Model; actions: Actions }) {
  const [creating, setCreating] = useState(false);
  const draft = model.eventKind === 'BOOSTER_DRAFT';
  const pools = (draft ? model.limitedPools?.draft : model.limitedPools?.sealed) ?? [];
  const pool = model.eventPool ? pools.find(p => p.name === model.eventPool) : undefined;
  const tourney = model.tourney?.kind === model.eventKind ? model.tourney : null;
  const tourneyHere = pool && tourney?.pool === pool.name ? tourney : null;
  const kind = draft ? t('lblDraft') : t('lblSealed');
  const toEvents = pool ? () => actions.poolClose() : creating ? () => setCreating(false) : undefined;
  const trail = [
    { label: t('lblStart'), go: () => { changeUi(u => { u.menuChoice = null; }); actions.limitedLeave(); } },
    { label: WAY_NAMES.play, go: () => { changeUi(u => { u.menuChoice = 'play'; }); actions.limitedLeave(); } },
    { label: kind, go: toEvents },
    ...(pool ? [{ label: pool.name }] : creating ? [{ label: t('lblWebEventNewEvent') }] : []),
  ];
  const title = pool ? pool.name
    : creating ? (draft ? t('lblWebLimitedNewBoosterDraft') : t('lblWebEventNewSealedEvent'))
    : draft ? t('lblWebLimitedYourDrafts') : t('lblWebLimitedYourSealedEvents');
  const phone = isPortrait();
  return (
    <div class="limited-page">
      {/* On a phone the trail's last earlier step is the back button, so the page header is left out */}
      {phone
        ? <PhoneHead back={backStep(trail)} title={title} />
        : (
          <PageHeader class="limited-head">
            <div class="head-right">
              <HeadControls />
              <BackButton trail={trail} />
            </div>
          </PageHeader>
        )}
      {pool
        ? <SetupHead trail={trail} title={title} aside={<YourDeck pool={pool} actions={actions} />}
            sub={pool.opponents.length === 1 ? t(draft ? 'lblWebLimitedDraftSubOne' : 'lblWebLimitedSealedSubOne')
              : t(draft ? 'lblWebLimitedDraftSub' : 'lblWebLimitedSealedSub', pool.opponents.length)} />
        : creating
          ? <SetupHead trail={trail} title={title} />
          : <SetupHead trail={trail} title={title} sub={draft ? t('lblWebLimitedDraftsIntro') : t('lblWebLimitedSealedIntro')} />}
      {model.error && (tourneyHere ? <ErrorDialog text={model.error} close={() => actions.dismissError()} /> : <p class="limited-error">{model.error}</p>)}
      {pool
        ? tourneyHere ? <Tourney key={tourneyHere.id} tourney={tourneyHere} actions={actions} />
          : <Opponents pool={pool} draft={draft} actions={actions} />
        : creating
          ? (draft ? <DraftSetup model={model} actions={actions} /> : <SealedSetup model={model} actions={actions} />)
          : <Events pools={pools} draft={draft} actions={actions} create={() => setCreating(true)} tourney={tourney} />}
    </div>
  );
}

/**
 * The saved pools on the shelf. A pool with a deck can be played. A pool without one must be built first.
 * A pool's tournament is the open one, or the unfinished one saved for it, which the server loads with the pool's page.
 */
function Events({ pools, draft, actions, create, tourney }: {
  pools: PoolRow[]; draft: boolean; actions: Actions; create: () => void; tourney: TourneyState | null;
}) {
  /** The tournament's line on its pool's card, or null for a pool with none. */
  const tourneyLine = (p: PoolRow): string | null => {
    const view = tourney?.pool === p.name ? tourney.view : null;
    if (view?.over) return t('lblWebTourneyFinishedLine', choiceName(STRUCTURES, view.settings.structure));
    const run = view ? { structure: view.settings.structure, round: view.round, rounds: view.rounds } : p.run;
    return run ? t('lblWebTourneyUnderway', choiceName(STRUCTURES, run.structure), run.round, run.rounds) : null;
  };
  return (
    <Shelf rows={pools} cls={p => (p.built ? 'ev' : 'ev unbuilt')}
      create={{ title: draft ? t('lblWebEventNewDraft') : t('lblWebEventNewSealedEvent'), line: draft ? t('lblWebLimitedNewDraftLine') : t('lblWebLimitedNewSealedLine'), go: create }}
      sub={p => p.changed && <span class="sub">{t('lblWebLimitedSaved', shortDay(p.changed))}</span>}
      mid={p => {
        const line = tourneyLine(p);
        return <>
          <span class="ev-line deck">
            {p.built ? <><span class="pips"><Pips colors={p.colors} /></span>{t('lblWebLimitedDeckBuilt', p.deckSize)}</> : t('lblWebLimitedNoDeckYet')}
          </span>
          <span class="ev-line dim">{p.opponents.length === 1 ? t(draft ? 'lblWebLimitedOpponentsDraftOne' : 'lblWebLimitedOpponentsPacksOne')
            : t(draft ? 'lblWebLimitedOpponentsDraft' : 'lblWebLimitedOpponentsPacks', p.opponents.length)}</span>
          {line && <span class={tourney?.pool === p.name && tourney.view.over ? 'ev-line dim' : 'ev-line ty-underway'}>{line}</span>}
        </>;
      }}
      foot={p => (p.built
        ? <><button class="primary" onClick={() => actions.poolOpen(p.name)}>{tourneyLine(p) ? t('lblWebTourneyOpen') : t('lblPlay')}</button>
            <button onClick={() => actions.poolEdit(p.name)}>{t('btnEditDeck')}</button></>
        : <button class="primary" onClick={() => actions.poolEdit(p.name)}>{t('lblWebLimitedBuildDeck')}</button>)}
      remove={{ item: t('lblWebLimitedDeletePool'), ask: () => t('lblWebLimitedDeletePoolAsk'), keep: t('lblKeep'), go: p => actions.poolDelete(p.name) }} />
  );
}

function SealedSetup({ model, actions }: { model: Model; actions: Actions }) {
  const [value, setValue] = useState<SealedValue>({});
  // Opening packs takes seconds. Until the editor opens or an error or taken name comes back, a second click would open them again
  const [busy, setBusy] = useState(false);
  useEffect(() => setBusy(false), [model.error, model.nameTaken]);
  const options = model.limitedOptions;
  if (!options) return <p class="muted pools-wait">{t('lblWebLimitedReadingOpen')}</p>;
  const send = (replace: boolean) => {
    setBusy(true);
    expectSealedIntro(sealedIntro(sealedProduct(options, value) ?? t('lblSealed'), packCount(value) ?? 6));
    actions.sealedCreate({
      product: value.product!, block: value.block, combo: value.combo, edition: value.edition, template: value.template,
      cubeId: value.cubeId, packs: value.packs ?? 0, name: value.name!, replace,
      players: value.podSize!, tourney: tourneyOf(value),
    });
  };
  // The server reports a pool it would replace and waits for a yes, as desktop's sealed screen does
  const taken = model.nameTaken !== null && model.nameTaken === value.name;
  return (
    <div class="setup">
      <StepForm steps={sealedSteps(options, undefined, model.limitedPools?.sealed.map(p => p.name))} value={value} onChange={setValue} ticket={sealedTicket(options)}
        action={sealedAction} submit={() => send(false)} busy={busy}
        problem={sendable => (taken ? (
          <span class="sentence taken">
            {tNodes('lblWebLimitedPoolTaken', <b>{value.name}</b>)}
            <button class="danger" disabled={!sendable} onClick={() => send(true)}>{t('lblWebDraftReplaceIt')}</button>
          </span>
        ) : null)} />
    </div>
  );
}

function DraftSetup({ model, actions }: { model: Model; actions: Actions }) {
  const [value, setValue] = useState<DraftValue>({});
  const [busy, setBusy] = useState(false);
  useEffect(() => setBusy(false), [model.error]);
  const options = model.limitedOptions;
  if (!options) return <p class="muted pools-wait">{t('lblWebLimitedReadingDraft')}</p>;
  return (
    <div class="setup">
      <StepForm steps={draftSteps(options)} value={value} onChange={setValue} ticket={draftTicket(options)}
        action={t('lblNetworkStartDraft')} busy={busy} submit={() => {
          setBusy(true);
          actions.draftStart({ product: value.product!, block: value.block, combo: draftCombo(value), cube: value.cube,
            theme: value.theme, cubeId: value.cubeId, pickRule: value.pickRule, players: value.podSize!, tourney: tourneyOf(value) });
        }} />
    </div>
  );
}

/** How many opponents a free-for-all can seat. A match holds at most eight players, and a pool has only so many decks. */
function severalCap(opponents: number): number {
  return Math.min(7, opponents);
}

function colourName(colors: string): string {
  const names = [...colors].map(c => COLOUR_NAMES[c]).filter(Boolean).map(key => t(key));
  if (!names.length) return t('lblColorless');
  if (names.length > 3) return names.length === 5 ? t('lblWebLimitedAllFiveColours') : t('lblWebLimitedFourColours');
  return names.join('–');
}

function YourDeck({ pool, actions }: { pool: PoolRow; actions: Actions }) {
  return (
    <span class="your-deck">
      {pool.built && <span class="pips"><Pips colors={pool.colors} /></span>}
      <span><b>{t('lblWebSetupYourDeck')}</b> <span class="muted">{t(pool.deckSize === 1 ? 'lblWebLimitedDotOneCard' : 'lblWebLimitedDotCards', pool.deckSize)}</span></span>
      <button onClick={() => actions.poolEdit(pool.name)}>{t('btnEditDeck')}</button>
    </span>
  );
}

/**
 * The opponents as one numbered list, in the order a gauntlet meets them. A pool with a tournament chosen starts it here. Any other is
 * played one opponent at a time, or as a draft's free-for-all, which picks its opponents from this list at random.
 */
function Opponents({ pool, draft, actions }: { pool: PoolRow; draft: boolean; actions: Actions }) {
  const [settingUp, setSettingUp] = useState(false);
  const cap = severalCap(pool.opponents.length);
  const [count, setCount] = useState(Math.min(3, cap));
  const [games, setGames] = useState(3);
  const short = pool.deckSize < DECK_SIZE;
  const several = draft && cap >= 2;
  const play = (mode: PoolPlayMode, opponent = 0) => actions.poolPlay(pool.name, mode, opponent, count, games);
  const planned = pool.tourney;
  return (
    <div class="pool-page">
      {planned && <PlannedTourney pool={pool} planned={planned} short={short} edit={() => setSettingUp(true)} actions={actions} />}
      <div class="opponents">
        <div class="opp-head">
          <span class="kicker">{t('lblWebSetupOpponents')}</span>
          {!planned && <>
            <span class="kicker">{t('lblWebLimitedGames')}</span>
            <span class="count" role="group" aria-label={t('lblGamesInMatch')}>
              {GAMES.map(n => <button key={n} aria-pressed={games === n} onClick={() => setGames(n)}>
                {gamesLabel(n)}</button>)}
            </span>
          </>}
        </div>
        {short && <p class="opp-short">{t(pool.deckSize === 1 ? 'lblWebLimitedShortOne' : 'lblWebLimitedShortMany', pool.deckSize, DECK_SIZE)}</p>}
        <ol class="opp-list">
          {pool.opponents.map((o, i) => (
            <li key={o.name} class="opp-row">
              <span class="n">{i + 1}</span>
              <span class="pips"><Pips colors={o.colors} /></span>
              <span class="opp-name">{o.name} <span class="muted">· {colourName(o.colors)}</span></span>
              {!planned && <button class="opp-play" onClick={() => play('one', i)} aria-label={t('lblWebLimitedPlayOpponent', o.name)}>{t('lblPlay')}</button>}
            </li>
          ))}
        </ol>
        {several && !planned && (
          <div class="opp-foot">
            <span class="say">{tNodes('lblWebLimitedFreeForAllSay', <b>{t('lblWebMatchBarFreeForAll')}</b>)}</span>
            <span class="stepper">
              <button class="step" disabled={count <= 2} aria-label={t('lblWebLimitedOneOpponentFewer')} onClick={() => setCount(count - 1)}>&minus;</button>
              <span class="n">{count}</span>
              <button class="step" disabled={count >= cap} aria-label={t('lblWebLimitedOneOpponentMore')} onClick={() => setCount(count + 1)}>+</button>
            </span>
            <button class="outline" onClick={() => play('several')}>{t('lblWebLimitedPlayNOpponents', count)}</button>
          </div>
        )}
        {!planned && (
          <div class="opp-foot">
            <span class="say">{tNodes('lblWebTourneySay', <b>{t('lblTournament')}</b>, pool.opponents.length + 1)}</span>
            <button class="outline" onClick={() => setSettingUp(true)}>{t('lblWebTourneySetUpButton')}</button>
          </div>
        )}
      </div>
      {settingUp && <TourneySetup pool={pool} close={() => setSettingUp(false)} actions={actions} />}
    </div>
  );
}
