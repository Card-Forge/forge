import { expect, test } from 'vitest';
import { isFolded } from '../../main/ts/planarconquest/layout';
import type { CellState, ConquestCell } from '../../main/ts/protocol';

const region = (conquered = 0) => ({ name: '', art: '', colors: '', conquered, total: 9 });

const cells = (states: CellState[]): ConquestCell[] => states.map((state, region) => ({ region, row: 0, col: 0, state, wins: 0, losses: 0 }));
const world = { regions: [region(9), region(2), region()], cells: cells(['won', 'open', 'fog']) };

// Fails if a finished or unreached region is open by default, or a region in play is folded
test('finished and unreached regions fold', () => {
  expect([0, 1, 2].map(r => isFolded(world, r, {}, new Set()))).toEqual([true, false, true]);
});

// Fails if a region the marker is in or moves through is folded. A folded region would draw its events over the next region's
test('a region the marker is in or passes through is open', () => {
  expect(isFolded(world, 0, {}, new Set([0]))).toBe(false);
  expect(isFolded(world, 0, { 0: false }, new Set([0]))).toBe(false);
});
