// @vitest-environment happy-dom
// What the match board shows. Card movement has its own tests in cardmotion.test.ts

import { beforeEach, expect, it } from 'vitest';
import type { Actions } from '../../main/ts/actions';
import { renderMatch, resetTable } from '../../main/ts/match/board';
import { createModel, type Model } from '../../main/ts/model';
import { newGame } from './cardtable';

beforeEach(newGame);

const YOU = 2, OTHERS = [3, 4, 5];

function fourPlayers(localPlayers: number[]): Model {
  const model = createModel();
  const players = [YOU, ...OTHERS];
  model.root = 1;
  model.localPlayers = localPlayers;
  model.objects.set(1, { $key: 1, Players: players.map(ref => ({ ref })) } as never);
  for (const key of players) model.objects.set(key, { $key: key, Name: `Player ${key}` } as never);
  return model;
}

const shownSeats = () => [...document.querySelectorAll<HTMLElement>('#opponent > .seat')].filter(seat => !seat.hidden).map(seat => Number(seat.dataset.player));

// The first board of a match does not say which player is you, so all four count as opponents and share tabs
it('shows every opponent once the board says which player is you', () => {
  const actions = {} as Actions;
  renderMatch(fourPlayers([]), actions, []);
  expect(shownSeats()).toEqual([YOU]);

  resetTable();
  renderMatch(fourPlayers([YOU]), actions, []);

  expect(shownSeats()).toEqual(OTHERS);
});
