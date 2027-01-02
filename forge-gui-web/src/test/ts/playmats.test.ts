// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  CUSTOM_PLAYMATS_KEY, PLAYMAT_FALLBACK_KEY, PLAYMAT_COLOR_KEY, PLAYMAT_HISTORY_KEY, MAX_CUSTOM_PLAYMATS,
  applyPlaymatUrl, cancelPlaymatProbe, customPlaymatRef, customPlaymats, deleteCustomPlaymat,
  escapeCssUrl, initPlaymatLibrary, invalidatePendingPlaymatChoice, loadCustomPlaymats, normalizePlaymatColor,
  normalizeCustomPlaymatRef, normalizePlaymatUrl, playmatDraft, playmatError, playmatFallback, playmatHost,
  playmatPending, playmatReplacement, probePlaymatImage, rememberPlaymatColor, rememberedPlaymatColor,
  repairPlaymatSelection, sanitizeCustomPlaymats, setPlaymatDraft, type CustomPlaymat, type PlaymatLibraryHost,
  type PlaymatProbe, type PlaymatProbeResult,
} from '../../main/ts/playmats';

const DEFAULTS = ['waves', 'sunset', 'boros'];
const id = (n: number): string => n.toString(16).padStart(32, '0');
const entry = (n: number, url = `https://images.example/${n}.jpg`, addedAt = n): CustomPlaymat =>
  ({ id: id(n), url: new URL(url).href, addedAt });

let selected = 'waves';
let choices: { value: string; explicit: boolean }[] = [];
let redraws = 0;

const host: PlaymatLibraryHost = {
  isDefaultPlaymat: value => DEFAULTS.includes(value),
  currentPlaymat: () => selected,
  selectPlaymat: (value, explicit) => {
    if (explicit) invalidatePendingPlaymatChoice();
    selected = value;
    choices.push({ value, explicit });
  },
  redraw: () => { redraws++; },
};

const succeed = (): PlaymatProbe => ({
  promise: Promise.resolve({ ok: true, width: 640, height: 480 }),
  cancel: () => {},
});

function deferred(): {
  handle: PlaymatProbe;
  resolve(result: PlaymatProbeResult): void;
  wasCancelled(): boolean;
} {
  let done!: (result: PlaymatProbeResult) => void;
  let cancelled = false;
  return {
    handle: {
      promise: new Promise<PlaymatProbeResult>(resolve => { done = resolve; }),
      cancel: () => { cancelled = true; },
    },
    resolve: result => done(result),
    wasCancelled: () => cancelled,
  };
}

const flush = async (): Promise<void> => {
  await Promise.resolve();
  await Promise.resolve();
};

function store(entries: CustomPlaymat[]): void {
  localStorage.setItem(CUSTOM_PLAYMATS_KEY, JSON.stringify(entries));
}

function stored(): CustomPlaymat[] {
  return JSON.parse(localStorage.getItem(CUSTOM_PLAYMATS_KEY) ?? '[]') as CustomPlaymat[];
}

function start(probe: (url: string) => PlaymatProbe = succeed): void {
  initPlaymatLibrary(host, probe);
  repairPlaymatSelection();
}

beforeEach(() => {
  localStorage.clear();
  selected = 'waves';
  choices = [];
  redraws = 0;
});

afterEach(() => {
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('playmat URLs, colours and stored records', () => {
  it('normalises http(s) links and keeps links without image extensions', () => {
    expect(normalizePlaymatUrl('  https://Example.COM/a b.jpg  ', 'http:')).toBe('https://example.com/a%20b.jpg');
    expect(normalizePlaymatUrl('http://images.example/art', 'http:')).toBe('http://images.example/art');
    expect(normalizePlaymatUrl('https://images.example/art', 'https:')).toBe('https://images.example/art');
  });

  it('rejects bad schemes, mixed content, credentials and excessive length', () => {
    for (const bad of ['', '   ', 'data:image/png;base64,AAAA', 'blob:https://x/y', 'file:///x.jpg', 'javascript:alert(1)', 'not a url']) {
      expect(normalizePlaymatUrl(bad, 'http:'), bad).toBeNull();
    }
    expect(normalizePlaymatUrl('http://images.example/a.jpg', 'https:')).toBeNull();
    expect(normalizePlaymatUrl('https://user:secret@images.example/a.jpg', 'https:')).toBeNull();
    expect(normalizePlaymatUrl(`https://images.example/${'a'.repeat(8192)}`, 'https:')).toBeNull();
  });

  it('normalises colours and custom references', () => {
    expect(normalizePlaymatColor('#Aa00Ff')).toBe('#aa00ff');
    expect(normalizePlaymatColor('#abc')).toBeNull();
    expect(normalizePlaymatColor('#12345678')).toBeNull();
    const ref = customPlaymatRef(id(7));
    expect(normalizeCustomPlaymatRef(ref)).toBe(ref);
    expect(normalizeCustomPlaymatRef('custom:abc')).toBeNull();
    expect(normalizeCustomPlaymatRef('waves')).toBeNull();
  });

  it('sanitises corrupt, duplicate and over-limit records, keeping the first valid entries', () => {
    const records: unknown[] = [
      entry(1, 'https://EXAMPLE.com/a.jpg', 1),
      null,
      { id: 'bad', url: 'https://images.example/b.jpg', addedAt: 2 },
      { ...entry(2), addedAt: 'today' },
      { ...entry(3), id: id(1) },
      entry(4, 'https://example.com/a.jpg', 4),
      entry(5, 'javascript:alert(1)', 5),
      ...Array.from({ length: 10 }, (_, n) => entry(10 + n)),
    ];
    const clean = sanitizeCustomPlaymats(records);
    expect(clean).toHaveLength(MAX_CUSTOM_PLAYMATS);
    expect(clean[0]).toMatchObject({ id: id(1), url: 'https://example.com/a.jpg', addedAt: 1 });
    expect(clean.slice(1).map(item => item.id)).toEqual(Array.from({ length: 7 }, (_, n) => id(10 + n)));
    expect(new Set(clean.map(item => item.url)).size).toBe(clean.length);
  });

  it('returns an empty library for corrupt storage and reads fallback and colour safely', () => {
    localStorage.setItem(CUSTOM_PLAYMATS_KEY, '{bad json');
    expect(loadCustomPlaymats()).toEqual([]);
    start();
    expect(playmatFallback()).toBe('waves');
    expect(rememberedPlaymatColor()).toBe('#1a202c');
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('not-a-mat'));
    localStorage.setItem(PLAYMAT_COLOR_KEY, JSON.stringify('red'));
    expect(playmatFallback()).toBe('waves');
    expect(rememberedPlaymatColor()).toBe('#1a202c');
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('#AABBCC'));
    expect(playmatFallback()).toBe('#aabbcc');
    rememberPlaymatColor('#DDEeff');
    expect(rememberedPlaymatColor()).toBe('#ddeeff');
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('table'));
    expect(playmatFallback()).toBe('#ddeeff');
  });

  it('escapes CSS string metacharacters', () => {
    expect(escapeCssUrl('https://x.example/a\\b"c\nd')).toBe('https://x.example/a\\\\b\\"c\\a d');
  });

  it('uses the most recent surviving custom mat from history, then the fallback', () => {
    const a = entry(1), b = entry(2);
    store([a, b]);
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('boros'));
    localStorage.setItem(PLAYMAT_HISTORY_KEY, JSON.stringify([
      customPlaymatRef(id(9)), customPlaymatRef(b.id), 'bad', customPlaymatRef(a.id), customPlaymatRef(b.id),
    ]));
    start();
    expect(playmatReplacement(customPlaymatRef(b.id))).toBe(customPlaymatRef(a.id));
    expect(playmatReplacement(customPlaymatRef(a.id))).toBe(customPlaymatRef(b.id));

    localStorage.setItem(PLAYMAT_HISTORY_KEY, JSON.stringify([customPlaymatRef(id(8))]));
    expect(playmatReplacement(customPlaymatRef(a.id))).toBe('boros');
    localStorage.setItem(PLAYMAT_HISTORY_KEY, '{bad json');
    expect(playmatReplacement(customPlaymatRef(a.id))).toBe('boros');
  });
});

describe('custom library operations', () => {
  it('adds a new URL newest first, selects it, and clears the field', async () => {
    store([entry(1)]);
    start();
    expect(playmatPending()).toBeNull();
    applyPlaymatUrl('https://images.example/new.jpg');
    expect(playmatPending()).toEqual({ url: 'https://images.example/new.jpg' });
    await flush();
    const list = customPlaymats();
    expect(list).toHaveLength(2);
    expect(list[0].url).toBe('https://images.example/new.jpg');
    expect(stored()[0].id).toBe(list[0].id);
    expect(selected).toBe(customPlaymatRef(list[0].id));
    expect(choices.at(-1)).toEqual({ value: customPlaymatRef(list[0].id), explicit: false });
    expect(playmatDraft()).toBe('');
    expect(playmatError()).toBeNull();
    expect(playmatPending()).toBeNull();
  });

  it('checks the limit before probing, but re-applying an existing URL works at the limit', () => {
    const full = Array.from({ length: 8 }, (_, n) => entry(n + 1));
    store(full);
    const probe = vi.fn(succeed);
    start(probe);
    applyPlaymatUrl('https://images.example/ninth.jpg');
    expect(probe).not.toHaveBeenCalled();
    expect(playmatError()).toBe('limit');
    expect(playmatPending()).toBeNull();
    expect(playmatDraft()).toBe('https://images.example/ninth.jpg');
    expect(stored()).toEqual(full);

    applyPlaymatUrl(full[3].url);
    expect(probe).not.toHaveBeenCalled();
    expect(selected).toBe(customPlaymatRef(full[3].id));
    expect(choices.at(-1)?.explicit).toBe(true);
    expect(playmatDraft()).toBe('');
    expect(stored()).toEqual(full);
  });

  it('does not start a second probe and keeps the original pending operation', () => {
    const probe = deferred();
    const factory = vi.fn(() => probe.handle);
    start(factory);
    applyPlaymatUrl('https://images.example/one.jpg');
    applyPlaymatUrl('https://images.example/two.jpg');
    expect(factory).toHaveBeenCalledTimes(1);
    expect(playmatPending()).toEqual({ url: 'https://images.example/one.jpg' });
    expect(playmatDraft()).toBe('https://images.example/one.jpg');
  });

  it('keeps the field on probe failure and stores nothing', async () => {
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/broken.jpg');
    probe.resolve({ ok: false, reason: 'tooLarge' });
    await flush();
    expect(playmatError()).toBe('tooLarge');
    expect(playmatPending()).toBeNull();
    expect(playmatDraft()).toBe('https://images.example/broken.jpg');
    expect(stored()).toEqual([]);
    expect(selected).toBe('waves');
  });

  it('Cancel keeps the URL, clears the pending state, and ignores a later success', async () => {
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/slow.jpg');
    cancelPlaymatProbe();
    expect(probe.wasCancelled()).toBe(true);
    expect(playmatPending()).toBeNull();
    expect(playmatError()).toBeNull();
    expect(playmatDraft()).toBe('https://images.example/slow.jpg');
    probe.resolve({ ok: true, width: 10, height: 10 });
    await flush();
    expect(stored()).toEqual([]);
    expect(selected).toBe('waves');
    expect(playmatDraft()).toBe('https://images.example/slow.jpg');
  });

  it('clears a retained error when the field is edited or a new probe starts', () => {
    start();
    applyPlaymatUrl('ftp://images.example/a.jpg');
    expect(playmatError()).toBe('invalid');
    setPlaymatDraft('https://images.example/a.jpg');
    expect(playmatError()).toBeNull();
    expect(playmatDraft()).toBe('https://images.example/a.jpg');
  });

  it('checks duplicates and the limit again after a probe finishes', async () => {
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/same.jpg');
    const fromOtherTab = entry(9, 'https://images.example/same.jpg');
    store([fromOtherTab]);
    probe.resolve({ ok: true, width: 20, height: 20 });
    await flush();
    expect(stored()).toEqual([fromOtherTab]);
    expect(selected).toBe(customPlaymatRef(fromOtherTab.id));
    expect(playmatDraft()).toBe('');
  });

  it('reports the limit if another tab fills the last slot while probing', async () => {
    const probe = deferred();
    const seven = Array.from({ length: 7 }, (_, n) => entry(n + 1));
    store(seven);
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/last.jpg');
    const other = entry(50);
    store([other, ...seven]);
    probe.resolve({ ok: true, width: 20, height: 20 });
    await flush();
    expect(playmatError()).toBe('limit');
    expect(playmatPending()).toBeNull();
    expect(playmatDraft()).toBe('https://images.example/last.jpg');
    expect(stored()).toEqual([other, ...seven]);
    expect(selected).toBe('waves');
  });

  it('adds an entry but does not select it after a later explicit choice', async () => {
    selected = 'boros';
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/after-choice.jpg');
    host.selectPlaymat('sunset', true);
    probe.resolve({ ok: true, width: 20, height: 20 });
    await flush();
    expect(stored()).toHaveLength(1);
    expect(selected).toBe('sunset');
    expect(choices.some(choice => choice.value.startsWith('custom:'))).toBe(false);
    expect(playmatDraft()).toBe('');
  });

  it('deleting the active mat switches to the fallback and revokes a pending selection', async () => {
    const a = entry(1), b = entry(2);
    store([a, b]);
    selected = customPlaymatRef(a.id);
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('boros'));
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/new.jpg');
    const result = deleteCustomPlaymat(a.id);
    expect(result).toEqual({ ok: true, focusId: b.id });
    expect(selected).toBe('boros');
    expect(stored()).toEqual([b]);
    probe.resolve({ ok: true, width: 20, height: 20 });
    await flush();
    const list = customPlaymats();
    expect(list).toHaveLength(2);
    expect(selected).toBe('boros');
  });

  it('deleting an inactive mat keeps the selection and does not revoke a pending selection', async () => {
    const a = entry(1), b = entry(2), c = entry(3);
    store([a, b, c]);
    selected = customPlaymatRef(a.id);
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('boros'));
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/new.jpg');
    const result = deleteCustomPlaymat(b.id);
    expect(result).toEqual({ ok: true, focusId: c.id });
    expect(selected).toBe(customPlaymatRef(a.id));
    probe.resolve({ ok: true, width: 20, height: 20 });
    await flush();
    expect(selected).toBe(customPlaymatRef(customPlaymats().find(item => item.url.endsWith('/new.jpg'))!.id));
    expect(customPlaymats()).toHaveLength(3);
  });

  it('does not overwrite another tab’s list change before delete and reports the next focus target', () => {
    const a = entry(1), b = entry(2), c = entry(3), d = entry(4);
    store([a, b, c]);
    selected = customPlaymatRef(a.id);
    start();
    store([d, a, b, c]);
    expect(deleteCustomPlaymat(b.id)).toEqual({ ok: true, focusId: c.id });
    expect(stored()).toEqual([d, a, c]);
    expect(selected).toBe(customPlaymatRef(a.id));
  });

  it('repairs a missing active entry after a re-read without revoking a pending add', async () => {
    const a = entry(1), b = entry(2);
    store([a, b]);
    selected = customPlaymatRef(a.id);
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('sunset'));
    const probe = deferred();
    start(() => probe.handle);
    applyPlaymatUrl('https://images.example/new.jpg');
    // Another tab removed the active entry. This tab only has an unrelated inactive entry to delete.
    store([b]);
    deleteCustomPlaymat(b.id);
    expect(selected).toBe('sunset');
    expect(choices.at(-1)).toEqual({ value: 'sunset', explicit: false });
    probe.resolve({ ok: true, width: 20, height: 20 });
    await flush();
    expect(customPlaymats()).toHaveLength(1);
    expect(selected).toBe(customPlaymatRef(customPlaymats()[0].id));
  });

  it('reports a failed list write and leaves the entry in place', () => {
    const a = entry(1);
    store([a]);
    selected = customPlaymatRef(a.id);
    start();
    const write = vi.spyOn(localStorage, 'setItem').mockImplementation(() => { throw new Error('quota'); });
    expect(deleteCustomPlaymat(a.id)).toEqual({ ok: false, focusId: null });
    expect(playmatError()).toBe('save');
    expect(customPlaymats()).toEqual([a]);
    expect(stored()).toEqual([a]);
    expect(selected).toBe(customPlaymatRef(a.id));
    write.mockRestore();
  });

  it('repairs a selected custom id missing at startup to the validated fallback', () => {
    selected = customPlaymatRef(id(99));
    localStorage.setItem(PLAYMAT_FALLBACK_KEY, JSON.stringify('#123456'));
    start();
    expect(selected).toBe('#123456');
    expect(choices).toEqual([{ value: '#123456', explicit: false }]);
    expect(playmatHost('https://cdn.example/a.jpg?token=hidden')).toBe('cdn.example');
  });
});

describe('size checks in the real image probe', () => {
  class FakeImage {
    naturalWidth = 0;
    naturalHeight = 0;
    onload: (() => void) | null = null;
    onerror: (() => void) | null = null;
    src = '';
    removed = false;
    constructor() { lastImage = this; }
    removeAttribute(name: string): void {
      if (name !== 'src') return;
      this.src = '';
      this.removed = true;
    }
  }
  let lastImage: FakeImage;
  let fetchSpy: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    vi.useFakeTimers();
    fetchSpy = vi.fn();
    vi.stubGlobal('fetch', fetchSpy);
    vi.stubGlobal('Image', FakeImage);
  });

  it('succeeds through a plain Image load without CORS/fetch/canvas/decode and cleans up', async () => {
    const context = vi.spyOn(HTMLCanvasElement.prototype, 'getContext');
    const probe = probePlaymatImage('https://images.example/a.jpg');
    lastImage.naturalWidth = 1920;
    lastImage.naturalHeight = 1080;
    lastImage.onload?.();
    await expect(probe.promise).resolves.toEqual({ ok: true, width: 1920, height: 1080 });
    expect('crossOrigin' in lastImage).toBe(false);
    expect(lastImage.onload).toBeNull();
    expect(lastImage.onerror).toBeNull();
    expect(lastImage.removed).toBe(true);
    expect(lastImage.src).toBe('');
    expect(vi.getTimerCount()).toBe(0);
    expect(fetchSpy).not.toHaveBeenCalled();
    expect(context).not.toHaveBeenCalled();
    expect('decode' in lastImage).toBe(false);
  });

  it('turns an error event into a generic failure and cleans up', async () => {
    const probe = probePlaymatImage('https://images.example/not-an-image');
    lastImage.onerror?.();
    await expect(probe.promise).resolves.toEqual({ ok: false, reason: 'failed' });
    expect(lastImage.removed).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });

  it('rejects zero width and zero height', async () => {
    const noWidth = probePlaymatImage('https://images.example/a');
    lastImage.naturalHeight = 10;
    lastImage.onload?.();
    await expect(noWidth.promise).resolves.toEqual({ ok: false, reason: 'failed' });
    const noHeight = probePlaymatImage('https://images.example/b');
    lastImage.naturalWidth = 10;
    lastImage.naturalHeight = 0;
    lastImage.onload?.();
    await expect(noHeight.promise).resolves.toEqual({ ok: false, reason: 'failed' });
  });

  it('rejects a side over 4096 and a total over nine megapixels, but accepts 4K', async () => {
    const side = probePlaymatImage('https://images.example/wide');
    lastImage.naturalWidth = 4097;
    lastImage.naturalHeight = 100;
    lastImage.onload?.();
    await expect(side.promise).resolves.toEqual({ ok: false, reason: 'tooLarge' });
    const pixels = probePlaymatImage('https://images.example/many');
    lastImage.naturalWidth = 4000;
    lastImage.naturalHeight = 2251;
    lastImage.onload?.();
    await expect(pixels.promise).resolves.toEqual({ ok: false, reason: 'tooLarge' });
    const fourK = probePlaymatImage('https://images.example/4k');
    lastImage.naturalWidth = 4096;
    lastImage.naturalHeight = 2160;
    lastImage.onload?.();
    await expect(fourK.promise).resolves.toEqual({ ok: true, width: 4096, height: 2160 });
  });

  it('times out at sixty seconds and cancels cleanly', async () => {
    const timedOut = probePlaymatImage('https://images.example/slow');
    vi.advanceTimersByTime(59_999);
    expect(lastImage.removed).toBe(false);
    vi.advanceTimersByTime(1);
    await expect(timedOut.promise).resolves.toEqual({ ok: false, reason: 'timeout' });
    expect(lastImage.removed).toBe(true);

    const cancelled = probePlaymatImage('https://images.example/cancel');
    const second = lastImage;
    cancelled.cancel();
    await expect(cancelled.promise).resolves.toEqual({ ok: false, reason: 'cancelled' });
    expect(second.removed).toBe(true);
    expect(vi.getTimerCount()).toBe(0);
  });
});
