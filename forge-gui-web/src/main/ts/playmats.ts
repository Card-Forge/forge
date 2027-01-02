// The player's own playmat library. It lives only in this browser; URLs are never sent to Forge or put in game state

import { randomHexId } from './ids';
import { storeJson, storedJson } from './storage';

export const CUSTOM_PLAYMATS_KEY = 'forge.customPlaymats';
export const PLAYMAT_FALLBACK_KEY = 'forge.playmatFallback';
export const PLAYMAT_HISTORY_KEY = 'forge.playmatCustomHistory';
export const PLAYMAT_COLOR_KEY = 'forge.playmatColor';

export const MAX_CUSTOM_PLAYMATS = 8;
const MAX_URL_LENGTH = 8192;
const MAX_IMAGE_SIDE = 4096;
const MAX_IMAGE_PIXELS = 9_000_000;
const PROBE_TIMEOUT_MS = 60_000;
const PLAYMAT_ID = /^[0-9a-f]{32}$/;

export const DEFAULT_PLAYMAT = 'waves';
export const DEFAULT_PLAYMAT_COLOR = '#1a202c';
/** The old None choice, replaced by the remembered solid colour. */
const LEGACY_NONE_PLAYMAT = 'table';

export interface CustomPlaymat {
  /** Opaque id used by the selected-playmat setting. */
  id: string;
  /** A normalised direct http(s) URL. */
  url: string;
  addedAt: number;
}

export type PlaymatError = 'invalid' | 'failed' | 'timeout' | 'tooLarge' | 'limit' | 'save';

export type PlaymatProbeResult =
  | { ok: true; width: number; height: number }
  | { ok: false; reason: 'failed' | 'timeout' | 'tooLarge' | 'cancelled' };

export interface PlaymatProbe {
  promise: Promise<PlaymatProbeResult>;
  cancel(): void;
}

export type PlaymatProbeFactory = (url: string) => PlaymatProbe;

export interface PlaymatLibraryHost {
  isDefaultPlaymat(id: string): boolean;
  currentPlaymat(): string;
  /** Applies and saves a choice. Explicit choices invalidate a pending add's permission to select. */
  selectPlaymat(value: string, explicit: boolean): void;
  redraw(): void;
}

interface PendingAdd {
  op: number;
  url: string;
  /** The selection generation when the probe started. */
  generation: number;
}

export interface DeletePlaymatResult {
  ok: boolean;
  focusId: string | null;
}

let host: PlaymatLibraryHost | null = null;
let probeFactory: PlaymatProbeFactory = probePlaymatImage;
let library: CustomPlaymat[] = [];
let pending: PendingAdd | null = null;
let activeProbe: PlaymatProbe | null = null;
let error: PlaymatError | null = null;
let draft = '';
let generation = 0;
let nextOp = 1;

/** Only http(s) links, without credentials, are accepted. HTTP is rejected on an HTTPS page for predictable mixed-content behaviour. */
export function normalizePlaymatUrl(input: string, pageProtocol = typeof location === 'undefined' ? 'http:' : location.protocol): string | null {
  const trimmed = input.trim();
  if (!trimmed || trimmed.length > MAX_URL_LENGTH) return null;
  let url: URL;
  try {
    url = new URL(trimmed);
  } catch {
    return null;
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return null;
  if (url.protocol === 'http:' && pageProtocol === 'https:') return null;
  if (url.username || url.password) return null;
  return url.href.length <= MAX_URL_LENGTH ? url.href : null;
}

export function normalizePlaymatColor(input: unknown): string | null {
  return typeof input === 'string' && /^#[0-9a-f]{6}$/i.test(input) ? input.toLowerCase() : null;
}

/** A reference to a custom library entry, or null if it is not a syntactically valid reference. */
export function normalizeCustomPlaymatRef(input: unknown): string | null {
  if (typeof input !== 'string' || !input.startsWith('custom:')) return null;
  const id = input.slice('custom:'.length);
  return PLAYMAT_ID.test(id) ? input : null;
}

export function customPlaymatId(input: unknown): string | null {
  const ref = normalizeCustomPlaymatRef(input);
  return ref ? ref.slice('custom:'.length) : null;
}

export function customPlaymatRef(id: string): string {
  return `custom:${id}`;
}

export function playmatHost(url: string): string {
  try {
    return new URL(url).hostname;
  } catch {
    return '';
  }
}

/** Escapes a validated URL for use inside CSS url("..."). */
export function escapeCssUrl(url: string): string {
  return url.replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\n/g, '\\a ').replace(/\r/g, '\\d ').replace(/\f/g, '\\c ');
}

export function sanitizeCustomPlaymats(value: unknown): CustomPlaymat[] {
  if (!Array.isArray(value)) return [];
  const out: CustomPlaymat[] = [];
  const ids = new Set<string>();
  const urls = new Set<string>();
  for (const raw of value) {
    if (!raw || typeof raw !== 'object') continue;
    const { id, url, addedAt } = raw as Partial<CustomPlaymat>;
    if (typeof id !== 'string' || !PLAYMAT_ID.test(id) || ids.has(id)) continue;
    if (typeof url !== 'string') continue;
    const normalized = normalizePlaymatUrl(url);
    if (!normalized || urls.has(normalized)) continue;
    if (typeof addedAt !== 'number' || !Number.isFinite(addedAt)) continue;
    ids.add(id);
    urls.add(normalized);
    out.push({ id, url: normalized, addedAt });
    if (out.length === MAX_CUSTOM_PLAYMATS) break;
  }
  return out;
}

export function loadCustomPlaymats(): CustomPlaymat[] {
  return sanitizeCustomPlaymats(storedJson<unknown>(CUSTOM_PLAYMATS_KEY, []));
}

export function customPlaymats(): CustomPlaymat[] {
  return library;
}

export function customPlaymatById(id: string): CustomPlaymat | undefined {
  return library.find(entry => entry.id === id);
}

/** The remembered fallback is always a valid default id or colour. */
export function playmatFallback(): string {
  const stored = storedJson<unknown>(PLAYMAT_FALLBACK_KEY, null);
  if (typeof stored === 'string') {
    const value = upgradePlaymatChoice(stored);
    const color = normalizePlaymatColor(value);
    if (color) return color;
    if (host?.isDefaultPlaymat(value)) return value;
  }
  return DEFAULT_PLAYMAT;
}

export function rememberPlaymatFallback(value: string): void {
  const upgraded = upgradePlaymatChoice(value);
  const color = normalizePlaymatColor(upgraded);
  if (!color && !host?.isDefaultPlaymat(upgraded)) return;
  storeJson(PLAYMAT_FALLBACK_KEY, color ?? upgraded);
}

/** Maps the removed None choice to the solid colour that replaced it. */
export function upgradePlaymatChoice(value: string): string {
  return value === LEGACY_NONE_PLAYMAT ? rememberedPlaymatColor() : value;
}

/** The custom mats the player selected before the current one, most recent first. */
function playmatHistory(): string[] {
  const stored = storedJson<unknown>(PLAYMAT_HISTORY_KEY, []);
  if (!Array.isArray(stored)) return [];
  const out: string[] = [];
  const seen = new Set<string>();
  for (const value of stored) {
    const ref = normalizeCustomPlaymatRef(value);
    const id = customPlaymatId(ref);
    if (!ref || !id || seen.has(ref) || !library.some(entry => entry.id === id)) continue;
    seen.add(ref);
    out.push(ref);
    if (out.length === MAX_CUSTOM_PLAYMATS) break;
  }
  return out;
}

/** Records the custom mat being left so deleting the active mat can return to it. A default or colour starts a new chain. */
export function rememberPlaymatHistory(previous: string, chosen: string): void {
  const chosenRef = normalizeCustomPlaymatRef(chosen);
  if (!chosenRef) {
    storeJson(PLAYMAT_HISTORY_KEY, []);
    return;
  }
  const previousRef = normalizeCustomPlaymatRef(previous);
  const history = (previousRef ? playmatHistory() : []).filter(ref => ref !== chosenRef);
  const previousId = customPlaymatId(previousRef);
  if (previousRef && previousRef !== chosenRef && previousId && customPlaymatById(previousId)) {
    history.unshift(previousRef);
  }
  storeJson(PLAYMAT_HISTORY_KEY, history.slice(0, MAX_CUSTOM_PLAYMATS));
}

/** The most recent surviving custom mat from the history, or the validated default/colour fallback. */
export function playmatReplacement(excludedRef: string): string {
  return playmatHistory().find(ref => ref !== excludedRef) ?? playmatFallback();
}

export function rememberedPlaymatColor(): string {
  return normalizePlaymatColor(storedJson<unknown>(PLAYMAT_COLOR_KEY, null)) ?? DEFAULT_PLAYMAT_COLOR;
}

export function rememberPlaymatColor(value: string): void {
  const color = normalizePlaymatColor(value);
  if (color) storeJson(PLAYMAT_COLOR_KEY, color);
}

export function playmatDraft(): string {
  return draft;
}

export function playmatError(): PlaymatError | null {
  return error;
}

/** The URL being checked, or null when no probe is pending. */
export function playmatPending(): { url: string } | null {
  return pending ? { url: pending.url } : null;
}

/** Initialises the library with settings callbacks. It does not repair the selected value; settings calls repairPlaymatSelection before its first apply. */
export function initPlaymatLibrary(nextHost: PlaymatLibraryHost, probe: PlaymatProbeFactory = probePlaymatImage): void {
  activeProbe?.cancel();
  host = nextHost;
  probeFactory = probe;
  library = loadCustomPlaymats();
  pending = null;
  activeProbe = null;
  error = null;
  draft = '';
  generation = 0;
}

/** A missing selection becomes the most recent surviving custom mat, then the validated fallback. This is not an explicit choice. */
export function repairPlaymatSelection(): void {
  const current = host?.currentPlaymat() ?? '';
  const id = customPlaymatId(current);
  if (id && !library.some(entry => entry.id === id)) {
    host?.selectPlaymat(playmatReplacement(current), false);
  }
}

/** Re-reads storage before a mutation and repairs a selection whose entry another tab removed. */
function freshLibrary(): CustomPlaymat[] {
  library = loadCustomPlaymats();
  repairPlaymatSelection();
  return library;
}

export function invalidatePendingPlaymatChoice(): void {
  generation++;
}

/** Editing the field clears a retained error. The field is disabled while a probe is pending, so that edits are guarded here too. */
export function setPlaymatDraft(value: string): void {
  if (pending) return;
  draft = value;
  if (error) {
    error = null;
    host?.redraw();
  }
}

function newPlaymatId(entries: CustomPlaymat[]): string {
  let id = randomHexId();
  while (entries.some(entry => entry.id === id)) id = randomHexId();
  return id;
}

export function applyPlaymatUrl(input: string): void {
  if (pending) return;
  const trimmed = input.trim();
  const url = normalizePlaymatUrl(trimmed);
  if (!url) {
    draft = trimmed;
    error = 'invalid';
    host?.redraw();
    return;
  }

  draft = url;
  error = null;
  const latest = freshLibrary();
  const existing = latest.find(entry => entry.url === url);
  if (existing) {
    draft = '';
    host?.selectPlaymat(customPlaymatRef(existing.id), true);
    host?.redraw();
    return;
  }
  if (latest.length >= MAX_CUSTOM_PLAYMATS) {
    error = 'limit';
    host?.redraw();
    return;
  }

  const op = nextOp++;
  pending = { op, url, generation };
  let probe: PlaymatProbe;
  try {
    probe = probeFactory(url);
  } catch {
    pending = null;
    error = 'failed';
    host?.redraw();
    return;
  }
  activeProbe = probe;
  host?.redraw();
  void probe.promise.then(
    result => finishProbe(op, result),
    () => finishProbe(op, { ok: false, reason: 'failed' }),
  );
}

function finishProbe(op: number, result: PlaymatProbeResult): void {
  if (!pending || pending.op !== op) return;
  if (!result.ok && result.reason === 'cancelled') return;
  activeProbe = null;
  if (!result.ok) {
    pending = null;
    error = result.reason === 'timeout' ? 'timeout' : result.reason === 'tooLarge' ? 'tooLarge' : 'failed';
    host?.redraw();
    return;
  }

  const operation = pending;
  const latest = freshLibrary();
  let entry = latest.find(item => item.url === operation.url);
  if (!entry) {
    if (latest.length >= MAX_CUSTOM_PLAYMATS) {
      pending = null;
      error = 'limit';
      host?.redraw();
      return;
    }
    entry = { id: newPlaymatId(latest), url: operation.url, addedAt: Date.now() };
    const next = [entry, ...latest];
    if (!storeJson(CUSTOM_PLAYMATS_KEY, next)) {
      pending = null;
      error = 'save';
      host?.redraw();
      return;
    }
    library = next;
  }

  const allowedToSelect = operation.generation === generation;
  pending = null;
  error = null;
  draft = '';
  if (allowedToSelect) host?.selectPlaymat(customPlaymatRef(entry.id), false);
  host?.redraw();
}

export function cancelPlaymatProbe(): void {
  if (!pending) return;
  const probe = activeProbe;
  pending = null;
  activeProbe = null;
  error = null;
  host?.redraw();
  probe?.cancel();
}

/** Deletes immediately. The list write happens first; selection and fallback writes are best-effort. */
export function deleteCustomPlaymat(id: string): DeletePlaymatResult {
  const latest = freshLibrary();
  const index = latest.findIndex(entry => entry.id === id);
  if (index < 0) {
    host?.redraw();
    return { ok: true, focusId: null };
  }
  const next = latest.filter(entry => entry.id !== id);
  if (!storeJson(CUSTOM_PLAYMATS_KEY, next)) {
    error = 'save';
    host?.redraw();
    return { ok: false, focusId: null };
  }
  library = next;
  error = null;
  if (customPlaymatId(host?.currentPlaymat()) === id) {
    // Deleting the active mat is an explicit switch and revokes a pending add's permission to select.
    host?.selectPlaymat(playmatReplacement(customPlaymatRef(id)), true);
  } else {
    host?.redraw();
  }
  return { ok: true, focusId: next[index]?.id ?? next[index - 1]?.id ?? null };
}

/** The ordinary image load that also works cross-origin without CORS headers. */
export function probePlaymatImage(url: string): PlaymatProbe {
  const image = new Image();
  let timer: ReturnType<typeof setTimeout> | undefined;
  let settled = false;
  let resolve!: (result: PlaymatProbeResult) => void;
  const promise = new Promise<PlaymatProbeResult>(done => { resolve = done; });

  const finish = (result: PlaymatProbeResult): void => {
    if (settled) return;
    settled = true;
    if (timer !== undefined) clearTimeout(timer);
    image.onload = null;
    image.onerror = null;
    image.removeAttribute('src');
    resolve(result);
  };

  timer = setTimeout(() => finish({ ok: false, reason: 'timeout' }), PROBE_TIMEOUT_MS);
  image.onload = () => {
    const width = image.naturalWidth;
    const height = image.naturalHeight;
    if (width <= 0 || height <= 0) {
      finish({ ok: false, reason: 'failed' });
    } else if (width > MAX_IMAGE_SIDE || height > MAX_IMAGE_SIDE || width * height > MAX_IMAGE_PIXELS) {
      finish({ ok: false, reason: 'tooLarge' });
    } else {
      finish({ ok: true, width, height });
    }
  };
  image.onerror = () => finish({ ok: false, reason: 'failed' });
  image.src = url;

  return {
    promise,
    cancel: () => finish({ ok: false, reason: 'cancelled' }),
  };
}
