import { expect, test } from 'vitest';
import { pendingAmounts } from '../../main/ts/campaign/rewardpending';
import type { RewardStep } from '../../main/ts/protocol';

const SHARD = 'IMG_AETHER_SHARD', EMBLEM = 'IMG_PW_BADGE_COMMON';

const step = (kind: RewardStep['kind'], icon?: string, amount = 0, paid: number[] = []): RewardStep => ({
  kind, amount, icon, cards: paid.length ? paid.map(p => ({ name: '', image: '', rarity: 'Common', paid: p })) : undefined,
});
const steps = [step('WHEEL', EMBLEM, 1), step('BOOSTER', SHARD, 0, [0, 100, 300]), step('BOOSTER', SHARD, 0, [0, 100])];

// Fails if what a booster's duplicates paid is not counted
test('duplicates are owed from the packs', () => {
  expect(pendingAmounts(steps, 0)).toEqual({ [SHARD]: 500, [EMBLEM]: 1 });
});

// Fails if steps already shown are still kept out of the bar's balances
test('only steps still to come are owed', () => {
  expect(pendingAmounts(steps, 1)).toEqual({ [SHARD]: 500 });
  expect(pendingAmounts(steps, 2)).toEqual({ [SHARD]: 100 });
  expect(pendingAmounts(steps, 3)).toEqual({});
});

// Fails if the wheel's shards or bonus emblems are not pending until their own step
test('the wheel pays in its own step', () => {
  expect(pendingAmounts([step('WHEEL'), step('AMOUNT', SHARD, 1000)], 0)).toEqual({ [SHARD]: 1000 });
  expect(pendingAmounts([step('WHEEL'), step('AMOUNT', EMBLEM, 5)], 1)).toEqual({ [EMBLEM]: 5 });
});
