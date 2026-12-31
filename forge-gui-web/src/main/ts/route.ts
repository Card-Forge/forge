// The page's address. A host's saved deck open in the editor has an address of its own, /decks/<format>/<folders>/<name>, which can be bookmarked

import type { EditorState, Send } from './protocol';

const DECKS = '/decks/';
const MINE = 'yours:';

/** The deck the address named when the page loaded, until a host's menu can open it. */
let pending: { format: string; path: string } | null = null;
/** The key of the deck the player opened in the editor, or null for a deck that has no address. */
let openedKey: string | null = null;

/** Reads the address once at load. The join token leaves the address bar, because the cookie now carries it and a bookmark should not. */
export function initRoute(): void {
  const { pathname } = location;
  if (pathname.startsWith(DECKS)) {
    const parts = pathname.slice(DECKS.length).split('/').filter(Boolean).map(decodeURIComponent);
    if (parts.length >= 2) pending = { format: parts[0], path: parts.slice(1).join('/') };
  }
  // The deck's address returns once its editor opens, so a deck that cannot be opened leaves the start page's address
  history.replaceState(history.state, '', '/');
}

/** Opens the deck the address named, once this browser is the host on the start page. */
export function followRoute(host: boolean, screen: string, send: Send): void {
  if (!pending || !host || screen !== 'menu') return;
  openedKey = MINE + '/' + pending.path;
  send({ t: 'editorOpenAt', format: pending.format, path: pending.path });
  pending = null;
}

/** The key the player opened the editor with. Closing the editor clears it, so a deck the server opens later has no address. */
export function openedDeck(key: string | undefined): void {
  openedKey = key ?? null;
}

/** Shows the open deck's address. Only the host's own saved decks have one, and a copy has none until it is saved. */
export function showRoute(editor: EditorState | null): void {
  let path = '/';
  if (editor && openedKey?.startsWith(MINE) && !editor.inBrowser && !editor.copyOf) {
    const folders = openedKey.slice(MINE.length, openedKey.lastIndexOf('/')).split('/').filter(Boolean);
    path = DECKS + [editor.format.toLowerCase(), ...folders, editor.name].map(encodeURIComponent).join('/');
  }
  if (location.pathname !== path) history.replaceState(history.state, '', path);
}

/** The host reset the join token. Asking for the page with the new token renews this browser's cookie. */
export function renewToken(token: string): void {
  void fetch(`/?token=${encodeURIComponent(token)}`, { credentials: 'same-origin', cache: 'no-store' });
}
