import { describe, expect, it, vi } from 'vitest';
import { randomHexId } from '../../main/ts/ids';

describe('random ids', () => {
  it('uses getRandomValues and does not depend on randomUUID', () => {
    const get = vi.spyOn(crypto, 'getRandomValues');
    const id = randomHexId();
    expect(id).toMatch(/^[0-9a-f]{32}$/);
    expect(get).toHaveBeenCalledOnce();
    expect(randomHexId(4)).toMatch(/^[0-9a-f]{8}$/);
    get.mockRestore();
  });
});
