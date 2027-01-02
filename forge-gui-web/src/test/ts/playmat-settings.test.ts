// @vitest-environment happy-dom
import { beforeEach, describe, expect, it } from 'vitest';
import {
  CUSTOM_PLAYMATS_KEY, PLAYMAT_COLOR_KEY, PLAYMAT_FALLBACK_KEY, PLAYMAT_HISTORY_KEY, customPlaymatRef,
  deleteCustomPlaymat,
} from '../../main/ts/playmats';
import { choosePlaymat, initSettings, set, setting } from '../../main/ts/settings';
import type { CustomPlaymat } from '../../main/ts/playmats';

const id = (n: number): string => n.toString(16).padStart(32, '0');
const entry = (n: number, url = `https://images.example/${n}.jpg`): CustomPlaymat =>
  ({ id: id(n), url, addedAt: n });

const root = document.documentElement;
const json = (key: string): unknown => JSON.parse(localStorage.getItem(key) ?? 'null');

function store(entries: CustomPlaymat[]): void {
  localStorage.setItem(CUSTOM_PLAYMATS_KEY, JSON.stringify(entries));
}

function boot(settings: Record<string, unknown> = {}): void {
  localStorage.setItem('forge.settings', JSON.stringify(settings));
  initSettings(() => {}, () => {});
}

beforeEach(() => {
  localStorage.clear();
  root.removeAttribute('data-playmat');
  root.removeAttribute('data-playmat-kind');
  root.removeAttribute('data-playmat-source');
  root.removeAttribute('style');
  document.querySelector('#custom-css')?.remove();
});

describe('playmat settings and rendering', () => {
  it('remembers an existing player’s default before the first custom mat and restores it on delete', () => {
    const mat = entry(1);
    store([mat]);
    boot({ playmat: 'boros' });
    expect(setting('playmat')).toBe('boros');
    choosePlaymat(customPlaymatRef(mat.id));
    expect(setting('playmat')).toBe(customPlaymatRef(mat.id));
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('boros');

    const result = deleteCustomPlaymat(mat.id);
    expect(result.ok).toBe(true);
    expect(setting('playmat')).toBe('boros');
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('boros');
  });

  it('captures the previous default when selecting an already saved custom mat', () => {
    const mat = entry(1);
    store([mat]);
    boot({ playmat: 'sunset' });
    choosePlaymat(customPlaymatRef(mat.id));
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('sunset');
    choosePlaymat('waves');
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('waves');
    choosePlaymat(customPlaymatRef(mat.id));
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('waves');
  });

  it('returns to the previously displayed custom mat when deleting the active one', () => {
    const a = entry(1), b = entry(2);
    store([a, b]);
    boot({ playmat: 'sunset' });
    choosePlaymat(customPlaymatRef(a.id));
    choosePlaymat(customPlaymatRef(b.id));
    expect(json(PLAYMAT_HISTORY_KEY)).toEqual([customPlaymatRef(a.id)]);

    expect(deleteCustomPlaymat(b.id).ok).toBe(true);
    expect(setting('playmat')).toBe(customPlaymatRef(a.id));
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('sunset');
    expect(json(PLAYMAT_HISTORY_KEY)).toEqual([]);

    expect(deleteCustomPlaymat(a.id).ok).toBe(true);
    expect(setting('playmat')).toBe('sunset');
  });

  it('walks back through earlier custom mats and skips ones already deleted', () => {
    const a = entry(1), b = entry(2), c = entry(3), d = entry(4);
    store([a, b, c, d]);
    boot({ playmat: 'boros' });
    for (const mat of [a, b, c, d]) choosePlaymat(customPlaymatRef(mat.id));
    expect(json(PLAYMAT_HISTORY_KEY)).toEqual([customPlaymatRef(c.id), customPlaymatRef(b.id), customPlaymatRef(a.id)]);

    deleteCustomPlaymat(b.id);
    deleteCustomPlaymat(d.id);
    expect(setting('playmat')).toBe(customPlaymatRef(c.id));
    deleteCustomPlaymat(c.id);
    expect(setting('playmat')).toBe(customPlaymatRef(a.id));
    deleteCustomPlaymat(a.id);
    expect(setting('playmat')).toBe('boros');
  });

  it('does not return to an older custom mat after choosing a default playmat', () => {
    const a = entry(1), b = entry(2);
    store([a, b]);
    boot({ playmat: 'waves' });
    choosePlaymat(customPlaymatRef(a.id));
    choosePlaymat(customPlaymatRef(b.id));
    choosePlaymat('sunset');
    choosePlaymat(customPlaymatRef(a.id));
    deleteCustomPlaymat(a.id);
    expect(setting('playmat')).toBe('sunset');
    expect(json(PLAYMAT_FALLBACK_KEY)).toBe('sunset');
  });

  it('repairs a custom selection missing from the destination library before rendering, using the fallback colour', () => {
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('#AaBbCc'));
    boot({ playmat: customPlaymatRef(id(99)) });
    expect(setting('playmat')).toBe('#aabbcc');
    expect(root.dataset.playmatKind).toBe('color');
    expect(root.style.getPropertyValue('--playmat-color')).toBe('#aabbcc');
    expect(root.style.getPropertyValue('--playmat')).toBe('none');
  });

  it('uses Waves when a missing custom selection has no valid fallback', () => {
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('custom:' + id(77)));
    boot({ playmat: customPlaymatRef(id(99)) });
    expect(setting('playmat')).toBe('waves');
    expect(root.dataset.playmatKind).toBe('image');
    expect(root.dataset.playmatSource).toBe('default');
  });

  it('resolves default images, custom URLs and solid colours with independent brightness', () => {
    const mat = entry(1, 'https://cdn.example/aurora.jpg?token=abc');
    store([mat]);
    boot({ playmat: customPlaymatRef(mat.id), playmatBrightness: 'light' });
    expect(root.dataset.playmatKind).toBe('image');
    expect(root.dataset.playmatSource).toBe('custom');
    expect(root.dataset.playmat).toBe('light');
    expect(root.style.getPropertyValue('--playmat')).toBe('url("https://cdn.example/aurora.jpg?token=abc")');

    choosePlaymat('waves');
    expect(root.dataset.playmatKind).toBe('image');
    expect(root.dataset.playmatSource).toBe('default');
    expect(root.dataset.playmat).toBe('light');
    expect(root.style.getPropertyValue('--playmat')).toBe('url("/playmats/waves.jpg")');

    choosePlaymat('#A1B2C3');
    expect(setting('playmat')).toBe('#a1b2c3');
    expect(root.dataset.playmatKind).toBe('color');
    expect(root.dataset.playmatSource).toBeUndefined();
    expect(root.dataset.playmat).toBe('light');
    expect(root.style.getPropertyValue('--playmat')).toBe('none');
    expect(root.style.getPropertyValue('--playmat-color')).toBe('#a1b2c3');

  });

  it('treats a saved None playmat as the remembered solid colour', () => {
    localStorage.setItem(PLAYMAT_COLOR_KEY, JSON.stringify('#123456'));
    boot({ playmat: 'table', playmatBrightness: 'light' });
    expect(setting('playmat')).toBe('#123456');
    expect(root.dataset.playmatKind).toBe('color');
    expect(root.style.getPropertyValue('--playmat')).toBe('none');
    expect(root.style.getPropertyValue('--playmat-color')).toBe('#123456');
    expect(root.dataset.playmat).toBe('light');
  });

  it('renders the no-image fallback if a custom entry unexpectedly disappears after startup', () => {
    const mat = entry(1);
    store([mat]);
    boot({ playmat: customPlaymatRef(mat.id) });
    choosePlaymat(customPlaymatRef(id(55)));
    expect(root.dataset.playmatKind).toBe('none');
    expect(root.dataset.playmatSource).toBeUndefined();
    expect(root.style.getPropertyValue('--playmat')).toBe('none');
  });

  it('keeps brightness changes separate from the selected playmat', () => {
    boot({ playmat: 'waves' });
    set('playmatBrightness', 'bright');
    expect(setting('playmat')).toBe('waves');
    expect(root.dataset.playmatKind).toBe('image');
    expect(root.dataset.playmat).toBe('bright');
    localStorage.setItem(PLAYMAT_COLOR_KEY, JSON.stringify('#123456'));
    expect(json(PLAYMAT_COLOR_KEY)).toBe('#123456');
  });
});
