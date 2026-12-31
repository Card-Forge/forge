// The choices a tournament is set up from, as the draft and sealed forms, a pool's setup dialog and the table's tournament bar offer them, and the text that names them

import type { AiMatches, BetweenRounds, GauntletLoss, MatchShape, Settings, Structure, StructureChoice, TourneyChoices } from '../protocol';
import { t, type TextKey } from '../text';

/** A choice's id, its name, the sentence that explains it, and what the table adds about its own controls. */
export type Choice<T extends string> = [id: T, name: TextKey, say: TextKey, atTable?: TextKey];

export const STRUCTURES: Choice<Structure>[] = [
  ['GAUNTLET', 'lblGauntlet', 'lblTourneyGauntletSay'],
  ['SINGLE_ELIMINATION', 'lblTourneySingleElimination', 'lblTourneyEliminationSay'],
  ['ROUND_ROBIN', 'lblTourneyRoundRobin', 'lblTourneyRoundRobinSay'],
  ['SWISS', 'lblTourneySwiss', 'lblTourneySwissSay'],
];
export const AI: Choice<AiMatches>[] = [
  ['SIMULATED', 'lblTourneySimulated', 'lblTourneySimulatedSay'],
  ['WEIGHTED', 'lblTourneyWeighted', 'lblTourneyWeightedSay'],
];
export const BETWEEN: Choice<BetweenRounds>[] = [
  ['SIDEBOARD', 'lblTourneySideboardOnly', 'lblTourneySideboardSay'],
  ['FREE', 'lblTourneyFreeChanges', 'lblTourneyFreeSay'],
  ['LOCKED', 'lblTourneyLocked', 'lblTourneyLockedSay'],
];
/** What a new tournament starts with. The server says it in its hello. */
export let newTourney: Settings;
export const setNewTourney = (settings: Settings): void => { newTourney = settings; };
/** What losing a match does in a gauntlet. */
export const LOSS: Choice<GauntletLoss>[] = [
  ['ENDS', 'lblTourneyLossEnds', 'lblTourneyLossEndsSay'],
  ['REPLAYS', 'lblTourneyLossReplays', 'lblTourneyLossReplaysSay'],
];
export const SHAPES: Choice<MatchShape>[] = [
  ['ONE_V_ONE', 'lblTourneyOneVOne', 'lblTourneyOneVOneSay'],
  ['TWO_V_TWO', 'lblTourneyTwoVTwo', 'lblTourneyTwoVTwoSay', 'lblWebTourneyPickPartners'],
  ['TWO_HEADED_GIANT', 'lblTwoHeadedGiant', 'lblTourneyTwoHeadedGiantSay'],
];
/** The games in a match. */
export const GAMES = [1, 3, 5];

export const choiceName = <T extends string>(choices: Choice<T>[], id: T): string => t(choices.find(c => c[0] === id)![1]);

export const structureChoice = (choices: TourneyChoices, s: Structure): StructureChoice => choices.structures.find(c => c.structure === s)!;

/** A structure's name with its length: "Swiss · 3 rounds", or "Gauntlet · 7 matches". */
export function structureLabel(s: Structure, rounds: number): string {
  const name = choiceName(STRUCTURES, s);
  if (s === 'GAUNTLET') return rounds === 1 ? t('lblWebTourneyNameOneMatch', name) : t('lblWebTourneyNameMatches', name, rounds);
  return rounds === 1 ? t('lblWebTourneyNameOneRound', name) : t('lblWebTourneyNameRounds', name, rounds);
}

export const gamesLabel = (n: number) => (n === 1 ? t('lblWebLimitedOneGame') : t('lblWebLimitedBestOf', n));
