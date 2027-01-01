// What the tournament page and its bracket both read from a tournament

import type { LogLine, Match, TournamentView } from '../protocol';
import { t } from '../text';

/** The player's entrant. */
export const YOU = 0;

export const nameOf = (view: TournamentView, entrant: number) => view.entrants[entrant]?.name ?? '';
export const youTag = (entrant: number) => (entrant === YOU ? <span class="ty-you">{t('lblWebTourneyYouTag')}</span> : null);
export const hasYou = (m: Match | LogLine) => m.players.includes(YOU);
export const live = (m: Match) => m.state === 'PLAYING' || m.state === 'SIMULATING';
/** Who beat whom, and the games each won. */
export const beatLine = (view: TournamentView, m: Match | LogLine) => {
  const w = m.winner, l = 1 - m.winner;
  return t('lblWebTourneyBeat', nameOf(view, m.players[w]), nameOf(view, m.players[l]), m.games[w] ?? 0, m.games[l] ?? 0);
};
/** The entrant who won a match, once it is decided. */
export const winnerOf = (m?: Match) => (m?.state === 'DONE' ? m.players[m.winner] : undefined);
