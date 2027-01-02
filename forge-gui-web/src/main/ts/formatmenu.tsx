// The Format menu's list: every game and legality format under its group. The lobby, the deck finder and the deck editor offer the same entries

import type { ComponentChildren } from 'preact';
import { useState } from 'preact/hooks';
import { t } from './text';
import type { Format, GameType } from './protocol';

/** A game's deck size in a few words: "60+ cards", "100 cards", or "no deck" when the deck is dealt. */
function deckMark(format: Format): string {
  return format.deckCards == null ? t('lblNoDeck') : t('lblWebNCards', `${format.deckCards}${format.deckAtLeast ? '+' : ''}`);
}

/** The deck size as a fact: "60+ cards", "100 cards, one of each", or no deck to build. Draft and Sealed state theirs in their own facts. */
function deckFact(format: Format): string | null {
  if ('kind' in format) return null;
  if (format.deckCards == null) return t('lblWebFactDeckNone');
  return t(format.deckAtLeast ? 'lblWebFactDeckAtLeast' : 'lblWebFactDeckSingleton', format.deckCards);
}

const CONSTRUCTED_ICON = <svg viewBox="0 0 16 16"><rect x="3" y="2" width="9" height="12" rx="1.5" /><path d="M5 4.5v10.5h8V5" opacity=".6" /></svg>;

const ICONS: Record<'constructed' | 'commander' | 'dealt' | 'limited', ComponentChildren> = {
  constructed: CONSTRUCTED_ICON,
  commander: <svg viewBox="0 0 16 16"><path d="M2 12 L3 5 L6 8 L8 3 L10 8 L13 5 L14 12 Z" /></svg>,
  dealt: <svg viewBox="0 0 16 16"><rect x="2.5" y="2.5" width="11" height="11" rx="2.5" /><circle cx="5.7" cy="5.7" r="1.3" fill="currentColor" stroke="none" />
    <circle cx="8" cy="8" r="1.3" fill="currentColor" stroke="none" /><circle cx="10.3" cy="10.3" r="1.3" fill="currentColor" stroke="none" /></svg>,
  limited: <svg viewBox="0 0 16 16"><path d="M4 2h8l1 3v9H3V5z" /><path d="M3 5h10" /></svg>,
};

const NONE_ICON = <svg viewBox="0 0 16 16"><path d="M4 4l8 8M12 4l-8 8" /></svg>;

/** A legality format, which the server plays as Constructed with that format as its card pool. */
export function isCardPool(f: Format): boolean {
  return f.pool != null;
}

/** The formats a deck can be built for: Constructed and the Commander family, in the Format menu's order. */
export function deckFormats(formats: readonly Format[]): Format[] {
  return formats.filter(f => !isCardPool(f) && f.deckCards != null);
}

/** The game a format is played as: its own game type, or Constructed for a legality format. */
export function gameOf(f: Format): GameType {
  return isCardPool(f) ? 'Constructed' : f.id as GameType;
}

/** Draft and Sealed carry their kind of event. A game with no deck size deals its decks, as Momir Basic does */
function iconOf(f: Format): ComponentChildren {
  if ('kind' in f) return ICONS.limited;
  if (f.deckCards == null) return ICONS.dealt;
  return f.commander ? ICONS.commander : ICONS.constructed;
}

/** Formats under their heading, in the order the server lists them. */
export function groupsOf(formats: readonly Format[]): [string, Format[]][] {
  const groups = new Map<string, Format[]>();
  for (const f of formats) groups.set(f.heading, [...(groups.get(f.heading) ?? []), f]);
  return [...groups];
}

/** How a deck fares in a format: shown in place of the deck size, with a note under the explanation. */
export interface FormatStatus {
  legal: boolean;
  text: string;
  note?: string;
}

/**
 * The groups of formats as a list of picks. With explain, a card beside the list explains the chosen format or the one last under the pointer. none adds a last pick for no format.
 * status, when it knows a format, replaces the deck size with how a deck fares there. The explanation already states the size.
 */
export function FormatMenu({ groups, chosen, pick, blocked, explain, none, status }: {
  groups: [string, Format[]][]; chosen: Format | undefined; pick: (f: Format) => void; blocked?: (f: Format) => boolean; explain?: boolean;
  none?: { label: string; on: boolean; pick: () => void }; status?: (f: Format) => FormatStatus | undefined;
}) {
  const [pointed, setPointed] = useState<Format | null>(null);
  const shown = pointed ?? chosen ?? null;
  const choices = (
    <div class="game-choices">
      {groups.map(([group, formats]) => (
        <div key={group} class="game-group">
          <span class="game-group-name">{group}</span>
          {formats.map(f => {
            const fares = status?.(f);
            return (
            <button key={f.id} class="game-choice" aria-pressed={f === chosen} disabled={blocked?.(f)}
              onPointerEnter={e => { if (explain && e.pointerType === 'mouse') setPointed(f); }} onFocus={() => explain && setPointed(f)}
              onClick={() => { setPointed(null); pick(f); }}>
              <i class="game-icon" aria-hidden="true">{iconOf(f)}</i>
              <span class="game-name">{f.name}</span>
              {fares ? <span class={fares.legal ? 'game-status ok' : 'game-status no'}>{fares.legal ? '\u2713' : '\u2717'} {fares.text}</span>
                : <span class="game-size">{deckMark(f)}</span>}
            </button>
            );
          })}
        </div>
      ))}
      {none && (
        <div class="game-group">
          <span class="game-group-name">{t('lblNone')}</span>
          <button class="game-choice" aria-pressed={none.on} onClick={() => { setPointed(null); none.pick(); }}>
            <i class="game-icon" aria-hidden="true">{NONE_ICON}</i>
            <span class="game-name">{none.label}</span>
          </button>
        </div>
      )}
    </div>
  );
  if (!explain) return choices;
  return (
    <div class="game-menu-list">
      {choices}
      {shown && (
        <div class="game-card">
          <h5>{shown.name}</h5>
          <p class="desc">{shown.desc}</p>
          <div class="facts">{[deckFact(shown), ...shown.facts].filter(x => x != null).map(x => <span key={x} class="fact">{x}</span>)}</div>
          {status?.(shown)?.note && <p class="format-status">{status(shown)!.note}</p>}
        </div>
      )}
    </div>
  );
}
