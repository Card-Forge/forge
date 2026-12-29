// The questions that set up a pool's tournament: its structure, its matches, and what may change between rounds. An event's setup asks them, and so does a saved pool's page

import type { ComponentChildren } from 'preact';
import { useState } from 'preact/hooks';
import { Backdrop, CloseButton } from '../dialog';
import { StepForm, type Step } from '../stepform';
import type { Actions } from '../actions';
import type { AiMatches, BetweenRounds, GauntletLoss, PoolRow, Settings, Structure, TourneyChoices } from '../protocol';
import { t } from '../text';
import { AI, BETWEEN, choiceName, GAMES, gamesLabel, LOSS, newTourney, STRUCTURES, structureChoice, structureLabel, type Choice } from './tourneychoices';

export interface TourneyValue {
  /** The players in the event, at a table its seats. The seats its people leave empty get AI players. */
  podSize?: number;
  structure?: Structure | 'NONE';
  rounds?: number;
  games?: number;
  ai?: AiMatches;
  between?: BetweenRounds;
  loss?: GauntletLoss;
}

const played = (v: TourneyValue) => !!v.structure && v.structure !== 'NONE';

function explained<T extends string>(choices: Choice<T>[], now: T | undefined, pick: (id: T) => void): ComponentChildren {
  return choices.map(([id, name, say]) => <button key={id} class="tile-choice" aria-pressed={id === now} onClick={() => pick(id)}><b>{t(name)}</b><span>{t(say)}</span></button>);
}

const counted = (counts: number[], now: number | undefined, label: (n: number) => string, pick: (n: number) => void) => (
  <div class="tiles ty-tiles">
    {counts.map(n => <button key={n} class="tile-choice" aria-pressed={n === now} onClick={() => pick(n)}><b>{label(n)}</b></button>)}
  </div>
);

/** The structure's name with the rounds to be played: the ones chosen, or else the structure's own. */
function structureName(choices: TourneyChoices, structure: Structure | 'NONE', rounds?: number): string {
  return structure === 'NONE' ? t('lblWebTourneyNone')
    : structureLabel(structure, rounds || structureChoice(choices, structure).rounds);
}

/** The tournament's questions, for the players chosen so far. Once the structure is chosen, the others start with the usual answers. */
export function tourneySteps(choicesFor: (v: TourneyValue) => TourneyChoices | undefined): Step<TourneyValue>[] {
  const roundsLabel = (n: number) => t('lblWebTourneyRoundsCount', n);
  return [
    {
      id: 'structure', label: t('lblWebTourneyStructure'), hint: t('lblWebTourneyHintStructure'), fields: ['structure'],
      // Until the number of players is known again, nothing rules the structure out
      keep: v => {
        const choices = choicesFor(v);
        return !choices || !v.structure || v.structure === 'NONE' || !structureChoice(choices, v.structure).blocked;
      },
      answer: v => {
        const choices = choicesFor(v);
        return v.structure && choices ? structureName(choices, v.structure, v.rounds) : null;
      },
      render: (v, set) => (
        <div class="tiles">
          <button class="tile-choice" aria-pressed={v.structure === 'NONE'} onClick={() => set({ structure: 'NONE' })}>
            <b>{t('lblWebTourneyNone')}</b><span>{t('lblWebTourneyNoneSay')}</span>
          </button>
          {STRUCTURES.map(([id, , say]) => {
            const { rounds, blocked } = structureChoice(choicesFor(v)!, id);
            return (
              <button key={id} class="tile-choice" aria-pressed={v.structure === id} disabled={!!blocked} onClick={() => set({ structure: id })}>
                <b>{structureLabel(id, rounds)}</b><span>{blocked ?? t(say)}</span>
              </button>
            );
          })}
        </div>
      ),
    },
    {
      id: 'rounds', label: t('lblWebTourneyRounds'), hint: t('lblWebTourneyHintRounds'), fields: ['rounds'],
      applies: v => v.structure === 'SWISS',
      preset: v => ({ rounds: structureChoice(choicesFor(v)!, 'SWISS').rounds }),
      keep: (v, was) => v.structure === was.structure && v.podSize === was.podSize,
      answer: v => (v.rounds ? roundsLabel(v.rounds) : null),
      render: (v, set) => counted(choicesFor(v)!.swissRounds, v.rounds, roundsLabel, rounds => set({ rounds })),
    },
    {
      id: 'games', label: t('lblWebTourneyEachMatch'), hint: t('lblWebTourneyHintEachMatch'), fields: ['games'], applies: played,
      preset: () => ({ games: newTourney.games }),
      answer: v => (v.games ? gamesLabel(v.games) : null),
      render: (v, set) => counted(GAMES, v.games, gamesLabel, games => set({ games })),
    },
    {
      id: 'loss', label: t('lblWebTourneyLoss'), hint: t('lblWebTourneyHintLoss'), fields: ['loss'],
      applies: v => v.structure === 'GAUNTLET', preset: () => ({ loss: newTourney.loss }),
      answer: v => (v.loss ? choiceName(LOSS, v.loss) : null),
      render: (v, set) => <div class="tiles">{explained(LOSS, v.loss, loss => set({ loss }))}</div>,
    },
    {
      id: 'ai', label: t('lblWebTourneyAiVsAi'), hint: t('lblWebTourneyHintAi'), fields: ['ai'],
      applies: v => played(v) && v.structure !== 'GAUNTLET', preset: () => ({ ai: newTourney.ai }),
      answer: v => (v.ai ? choiceName(AI, v.ai) : null),
      render: (v, set) => <div class="tiles">{explained(AI, v.ai, ai => set({ ai }))}<p class="hint">{t('lblWebTourneyHumanPlayed')}</p></div>,
    },
    {
      id: 'between', label: t('lblWebTourneyBetween'), hint: t('lblWebTourneyHintBetween'), fields: ['between'], applies: played,
      preset: () => ({ between: newTourney.between }),
      answer: v => (v.between ? choiceName(BETWEEN, v.between) : null),
      render: (v, set) => <div class="tiles">{explained(BETWEEN, v.between, between => set({ between }))}</div>,
    },
  ];
}

/** The tournament's part of an event's summary. */
export function tourneyRows(v: TourneyValue, choices?: TourneyChoices): [string, string | null][] {
  const structure: [string, string | null] = [t('lblWebTourneyStructure'), v.structure && choices ? structureName(choices, v.structure, v.rounds) : null];
  if (!played(v)) return [structure];
  return [
    structure,
    [t('lblWebTourneyEachMatch'), v.games ? gamesLabel(v.games) : null],
    v.structure === 'GAUNTLET' ? [t('lblWebTourneyLoss'), v.loss ? choiceName(LOSS, v.loss) : null]
      : [t('lblWebTourneyAiVsAi'), v.ai ? choiceName(AI, v.ai) : null],
    [t('lblWebTourneyBetween'), v.between ? choiceName(BETWEEN, v.between) : null],
  ];
}

/** The answers in the form the server keeps, or undefined for no tournament. */
export function tourneyOf(v: TourneyValue): Settings | undefined {
  if (!v.structure || v.structure === 'NONE') return undefined;
  return { structure: v.structure, rounds: v.rounds ?? 0, games: v.games!, ai: v.ai ?? newTourney.ai, between: v.between!, shape: newTourney.shape,
    loss: v.loss ?? newTourney.loss };
}

/** The tournament chosen for a pool, with its Edit and Start buttons. */
export function PlannedTourney({ pool, planned, short, edit, actions }: { pool: PoolRow; planned: Settings; short: boolean; edit: () => void; actions: Actions }) {
  const [[, name], ...rest] = tourneyRows(planned, pool.choices);
  return (
    <div class="ty-card ty-mine">
      <div class="ty-mine-who">
        <span class="kicker">{t('lblWebTourneyYourTournament')}</span>
        <b>{name}</b>
        <span class="muted">{rest.map(([label, v]) => `${label}: ${v}`).join(' · ')}</span>
      </div>
      <div class="ty-mine-act">
        <button onClick={edit}>{t('lblEdit')}</button>
        <button class="primary" disabled={short} onClick={() => actions.tourneyStart(pool.name)}>{t('lblWebTourneyStart')}</button>
      </div>
    </div>
  );
}

/** Chooses the tournament a saved pool will play, starting from the one it has. */
export function TourneySetup({ pool, close, actions }: { pool: PoolRow; close: () => void; actions: Actions }) {
  const [value, setValue] = useState<TourneyValue>(pool.tourney ?? {});
  return (
    <Backdrop dismiss={close} escape>
      <div class="dialog event-setup tourney-setup" role="dialog" aria-label={t('lblWebTourneySetUpTitle')}>
        <CloseButton onClick={close} />
        <StepForm title={t('lblWebTourneySetUpTitle')} steps={tourneySteps(() => pool.choices)} value={value} onChange={setValue} action={t('lblSave')}
          ticket={{
            kicker: t('lblWebTourneyYourTournament'),
            title: pool.name,
            rows: v => [[t('lblPlayers'), t('lblWebTourneyYouAndAi', pool.opponents.length)], ...tourneyRows(v, pool.choices)],
            note: '',
          }}
          submit={() => {
            actions.poolTourney(pool.name, tourneyOf(value));
            close();
          }} />
      </div>
    </Backdrop>
  );
}
