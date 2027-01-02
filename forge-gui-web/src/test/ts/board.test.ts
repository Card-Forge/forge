// @vitest-environment happy-dom
// What the match board shows. Card movement has its own tests in cardmotion.test.ts

import { beforeEach, expect, it } from 'vitest';
import type { Actions } from '../../main/ts/actions';
import { renderMatch, resetTable } from '../../main/ts/match/board';
import { fitBoard, type Fitted, type GroupStats, type Space } from '../../main/ts/match/boardfit';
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

const group = (slots: number, lines = 1): GroupStats => ({ slots, steps: 0, depth: 0, battles: 0, lines });
const board = (lands: number, support: number, creatures: number) => [[group(lands), group(support)], [group(creatures), group(0)]];

// Your quarter of a four-player table in a 1920x1042 window
const quarter: Space = {
  cardW: 88, cardH: 123, slotW: 116.7, fan: 0.15, glow: 10, supportIndent: 28, rowGaps: [40, 52], minFit: 0.42, width: 795,
  height: fit => 280 - Math.max(16, 88 * fit * 0.38 - 2) - 10,
  parts: [{ far: 78, right: 167 }, { far: -25, right: 253 }], landsAt: 10, rowsApart: 24, lifted: false,
};

/** The board as the next redraw finds it. */
const redrawn = (space: Space, rows: GroupStats[][], fitted: Fitted): [Space, GroupStats[][]] =>
  [{ ...space, lifted: fitted.lift > 0 }, rows.map((row, r) => row.map((g, i) => ({ ...g, lines: fitted.sizes[r][i].lines })))];

it('gives the creature row the full width above the portrait', () => {
  const { sizes, blocks } = fitBoard(quarter, board(4, 0, 9));
  expect(blocks[1]).toBe(0);
  expect(sizes[1][0].fit).toBeGreaterThan(0.7);
});

it('uses a second line before it shrinks cards to the minimum', () => {
  const { sizes } = fitBoard(quarter, board(8, 2, 15));
  expect(sizes[1][0].lines).toBe(2);
  expect(sizes[1][0].fit).toBeGreaterThan(0.55);
});

it('never draws the other permanents larger than the creatures', () => {
  for (let creatures = 1; creatures <= 30; creatures++) {
    const { sizes } = fitBoard(quarter, board(8, 2, creatures));
    expect(sizes[0][1].fit).toBeLessThanOrEqual(sizes[1][0].fit + 0.021);
  }
});

it('keeps the same layout when nothing on the board changes', () => {
  for (let creatures = 0; creatures <= 40; creatures++) {
    const rows = board(12, 3, creatures);
    const first = fitBoard(...redrawn(quarter, rows, fitBoard(quarter, rows)));
    expect(fitBoard(...redrawn(quarter, rows, first))).toEqual(first);
  }
});
