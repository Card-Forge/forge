// The bar above the seats. It shows what is played and by how many players, as labelled fields that each open their own control

import type { ComponentChildren } from 'preact';
import { useEffect, useState } from 'preact/hooks';
import { BackButton, HeadControls, PageHeader, type SetupStep } from '../header';
import { isPortrait } from '../form';
import { Chevron, ICONS, Icon } from '../icons';
import type { Actions } from '../actions';
import type { Model } from '../model';
import { Dropdown } from '../dialog';
import { FormatMenu, gameOf, groupsOf, isCardPool } from '../formatmenu';
import { AI, BETWEEN, choiceName, GAMES, LOSS, newTourney, SHAPES, STRUCTURES, structureChoice, type Choice } from '../limited/tourneychoices';
import { Shelf } from '../shelf';
import { shortDay, t } from '../text';
import { changeUi } from '../ui';
import type { Address, EventFormat, Format, LobbyTable, TableTourney, TableTourneyState, TourneySave } from '../protocol';

/** Moves a popup left when it would run past the page's right edge. */
function fitWidth(popup: HTMLElement | null): void {
  const over = popup ? popup.getBoundingClientRect().right - (document.documentElement.clientWidth - 12) : 0;
  if (over > 0) popup!.style.marginLeft = `${-over}px`;
}

/** name is the button's accessible name, for a label with no words. cls replaces the button's classes. */
function Popup({ label, name, cls, disabled, children, wide, onOpen }: {
  label: ComponentChildren; name?: string; cls?: string; disabled?: boolean; children: (close: () => void) => ComponentChildren; wide?: boolean; onOpen?: () => void;
}) {
  return (
    <Dropdown cls="popup-anchor" button={(open, toggle) => (
      <button class={cls ?? 'field-value menu-button'} title={name} aria-label={name} aria-expanded={open} disabled={disabled} onClick={() => {
        if (!open) onOpen?.();
        toggle();
      }}>{label}</button>
    )}>{close => <div ref={fitWidth} class={wide ? 'popup wide' : 'popup'} role="dialog">{children(close)}</div>}</Dropdown>
  );
}

/** off dims a field the table's tournament does not use. */
function Field({ name, grow, off, children }: { name: string; grow?: boolean; off?: boolean; children: ComponentChildren }) {
  return (
    <div class={['field', grow && 'grow', off && 'off'].filter(Boolean).join(' ')} title={off ? t('lblWebTourneyNotUsed') : undefined}>
      <span class="field-name">{name}</span>
      {children}
    </div>
  );
}

/** Draft and Sealed in the same shape the server uses for a format, so the menu's card shows them the same way. */
function limitedFormats(): (Format & { kind: EventFormat })[] {
  return [
    { id: 'Draft', kind: 'BOOSTER_DRAFT', name: t('lblDraft'), heading: t('lblLimited'), commander: false, desc: t('lblWebMatchBarDescDraft'),
      facts: [t('lblWebMatchBarFactPicks'), t('lblLifeHas', 20)], deckCards: 40, deckAtLeast: false },
    { id: 'Sealed', kind: 'SEALED', name: t('lblSealed'), heading: t('lblLimited'), commander: false, desc: t('lblWebMatchBarDescSealed'),
      facts: [t('lblWebMatchBarFactPool'), t('lblLifeHas', 20)], deckCards: 40, deckAtLeast: false },
  ];
}

/** The table's Format menu. Only a table offers Draft and Sealed, and only the host may change it. */
export function GameMenu({ lobby, formats, actions }: { lobby: LobbyTable; formats: Format[]; actions: Actions }) {
  const lim = lobby.limited;
  const LIMITED = limitedFormats();
  const pool = lobby.format === 'Constructed' ? lobby.cardPool : null;
  const chosen: Format | undefined = lim ? LIMITED.find(l => l.kind === lim.kind)
    : formats.find(f => (pool ? isCardPool(f) && f.id === pool : !isCardPool(f) && f.id === lobby.format));
  // A new kind of event must wait until the started one is over. Other formats must wait until the draft ends
  const drafting = lim?.phase === 'DRAFTING' && !lim.activeEventId;
  const limitedOffered = lobby.shareable || !!lim;
  const pick = (f: Format) => {
    const kind = LIMITED.find(l => l.id === f.id)?.kind;
    if (kind) {
      actions.setLimited(kind);
    } else {
      if (lim) actions.setLimited(null);
      if (isCardPool(f)) {
        if (lobby.format !== 'Constructed') actions.setFormat('Constructed');
        actions.setCardPool(f.id);
      } else {
        actions.setFormat(gameOf(f));
        if (f.id === 'Constructed' && pool) actions.setCardPool(null);
      }
    }
  };
  const blocked = (f: Format) => (LIMITED.some(l => l.id === f.id) ? !!lim?.started : drafting);
  const groups: [string, Format[]][] = [...groupsOf(formats), ...(limitedOffered ? [[t('lblLimited'), LIMITED] as [string, Format[]]] : [])];
  return (
    <Popup label={chosen?.name ?? lobby.format} disabled={!lobby.host} wide>
      {close => <FormatMenu groups={groups} chosen={chosen} blocked={blocked} explain pick={f => { pick(f); close(); }} />}
    </Popup>
  );
}

/** Why a casual variant cannot be switched on, or null. Momir Basic and MoJhoSto bring their own avatars. */
function variantBlocked(lobby: LobbyTable, formats: Format[], id: string): string | null {
  const format = formats.find(f => f.id === lobby.format);
  return id === 'Vanguard' && format && format.deckCards == null ? t('lblWebMatchBarVanguardOff') : null;
}

function VariantsMenu({ lobby, formats, actions, off }: { lobby: LobbyTable; formats: Format[]; actions: Actions; off?: boolean }) {
  const on = lobby.casualVariants.filter(v => lobby.variantsOn.includes(gameOf(v)));
  return (
    <Popup label={on.length ? on.map(v => v.name).join(', ') : <span class="muted">{t('lblNone')}</span>} disabled={!lobby.host || off}>
      {() => (
        <div class="menu-list kind-menu variant-menu" role="menu" aria-label={t('lblVariants')}>
          {lobby.casualVariants.map(v => {
            const blocked = variantBlocked(lobby, formats, v.id);
            const checked = lobby.variantsOn.includes(gameOf(v));
            return (
              <button key={v.id} role="menuitemcheckbox" aria-checked={checked} disabled={!!blocked} onClick={() => actions.setVariant(gameOf(v), !checked)}>
                {blocked ? <Icon d={ICONS.lock} /> : checked ? <Icon d={ICONS.check} /> : <span />}<span>{v.name}</span>
                <small>{blocked ?? v.desc}</small>
              </button>
            );
          })}
        </div>
      )}
    </Popup>
  );
}

/** The seats a lower count removes, in the server's order: open seats, then computers, from the end. A person's seat is never removed. */
export function seatsLeaving(lobby: LobbyTable, count: number): Set<number> {
  const out = new Set<number>();
  let extra = lobby.seats.length - count;
  for (const type of ['OPEN', 'AI']) {
    for (let i = lobby.seats.length - 1; i >= 0 && extra > 0; i--) {
      if (!lobby.seats[i].mine && lobby.seats[i].type === type && !out.has(i)) {
        out.add(i);
        extra--;
      }
    }
  }
  return out;
}

function fewestSeats(lobby: LobbyTable): number {
  return Math.max(2, lobby.seats.filter(s => s.mine || s.type === 'LOCAL' || s.type === 'REMOTE').length);
}

export function PlayerCount({ lobby, actions, preview }: { lobby: LobbyTable; actions: Actions; preview: (count: number | null) => void }) {
  const fewest = fewestSeats(lobby);
  const counts = Array.from({ length: lobby.maxSeats - 1 }, (_, i) => i + 2);
  const drafting = lobby.limited?.phase === 'DRAFTING' && !lobby.limited.activeEventId;
  return (
    <span class="count" role="group" aria-label={t('lblPlayers')} onPointerLeave={() => preview(null)}>
      {counts.map(n => (
        <button key={n} aria-pressed={n === lobby.seats.length} disabled={!lobby.host || drafting || n < fewest || (lobby.fixedPairs && n !== lobby.seats.length)}
          title={n < fewest ? t('lblWebMatchBarFewerSeats') : ''}
          onPointerEnter={() => preview(n < lobby.seats.length ? n : null)}
          onClick={() => { preview(null); actions.setPlayerCount(n); }}>{n}</button>
      ))}
    </span>
  );
}

/** The highest Commander bracket the table plays at, stored in the host's own preferences. 5 means any. Only the host may change it. */
function MaxBracket({ lobby, actions }: { lobby: LobbyTable; actions: Actions }) {
  return (
    <span class="count" role="group" aria-label={t('lblBracket')}>
      {[1, 2, 3, 4, 5].map(n => (
        <button key={n} aria-pressed={n === lobby.maxBracket} disabled={!lobby.host} title={n < 5 ? t('lblWebMatchBarBracketTip', n) : ''}
          onClick={() => actions.setMaxBracket(n)}>{n < 5 ? n : t('lblAny')}</button>
      ))}
    </span>
  );
}

/** Free-for-all, or the seats split into teams. A guest can only read it. Only the host has choices to pick from. */
function Teams({ lobby, actions, off }: { lobby: LobbyTable; actions: Actions; off?: boolean }) {
  const name = (n: number) => (n ? t('lblWebMatchBarNTeams', n) : t('lblWebMatchBarFreeForAll'));
  return (
    <Popup label={name(lobby.teams)} disabled={!lobby.teamChoices.length || off}>
      {close => (
        <div class="menu-list" role="menu">
          {[0, ...lobby.teamChoices].map(n => (
            <button key={n} role="menuitemradio" aria-checked={n === lobby.teams} onClick={() => { close(); actions.setTeams(n); }}>{name(n)}</button>
          ))}
        </div>
      )}
    </Popup>
  );
}

/** Best-of-one, three or five, stored in the host's own preferences. Only the host may change it. */
function MatchLength({ lobby, actions }: { lobby: LobbyTable; actions: Actions }) {
  return (
    <span class="count" role="group" aria-label={t('lblMatch')}>
      {GAMES.map(n => (
        <button key={n} aria-pressed={n === lobby.gamesPerMatch} disabled={!lobby.host} title={t('lblWebLimitedBestOf', n)}
          onClick={() => actions.setMatchLength(n)}>{t('lblWebMatchBarBestOfShort', n)}</button>
      ))}
    </span>
  );
}

/** The heading of the table's settings, and the menu that chooses what they set up: one match, or a tournament between the seats. */
function PlayHead({ on, saves, saved, actions }: { on: boolean; saves: TourneySave[]; saved: boolean; actions: Actions }) {
  const kinds = [
    { icon: ICONS.swords, name: t('lblSingleMatch'), tourney: false },
    { icon: ICONS.trophy, name: t('lblTournament'), tourney: true },
  ];
  const { icon, name } = kinds[on ? 1 : 0];
  const { games: _, ...pick } = newTourney;
  return (
    <h3 class="play-head">
      <Popup cls="play-kind" label={<><Icon d={icon} />{name}<Chevron /></>}>
        {close => (
          <div class="menu-list kind-menu" role="menu">
            {kinds.map(k => (
              <button key={k.name} role="menuitemradio" aria-checked={k.tourney === on} onClick={() => {
                close();
                if (k.tourney !== on) actions.setTableTourney(k.tourney ? pick : null);
              }}><Icon d={k.icon} /><span>{k.name}</span></button>
            ))}
          </div>
        )}
      </Popup>
      {on && saves.length > 0 && (
        <span class="count" role="group" aria-label={t('lblTournament')}>
          <button aria-pressed={!saved} onClick={() => changeUi(u => { u.savedTourneys = false; })}>{t('lblNew')}</button>
          <button aria-pressed={saved} onClick={() => changeUi(u => { u.savedTourneys = true; })}>{t('lblWebTourneySaved')}</button>
        </span>
      )}
    </h3>
  );
}

/**
 * A menu of named choices, each with its sentence under it, as the Variants menu lists variants. blocked gives the reason a
 * choice cannot be picked, shown in place of its sentence. Blocked choices come last.
 */
function ChoiceMenu<T extends string>({ label, choices, value, pick, blocked }: {
  label: string; choices: Choice<T>[]; value: T; pick: (v: T) => void; blocked?: (v: T) => string | null;
}) {
  return (
    <Popup label={choiceName(choices, value)}>
      {close => (
        <div class="menu-list kind-menu variant-menu" role="menu" aria-label={label}>
          {[...choices].sort(([a], [b]) => Number(!!blocked?.(a)) - Number(!!blocked?.(b))).map(([id, name, say, atTable]) => {
            const why = blocked?.(id);
            return (
              <button key={id} role="menuitemradio" aria-checked={id === value} disabled={!!why} onClick={() => { pick(id); close(); }}>
                {why ? <Icon d={ICONS.lock} /> : id === value ? <Icon d={ICONS.check} /> : <span />}<span>{t(name)}</span>
                <small>{why ?? (atTable ? `${t(say)} ${t(atTable)}` : t(say))}</small>
              </button>
            );
          })}
        </div>
      )}
    </Popup>
  );
}

/** The settings of the tournament the table starts in place of a match. The table's own settings are in the bar under them. */
function TourneyBar({ state, actions }: { state: TableTourneyState; actions: Actions }) {
  const { pick: tourney, choices, rounds } = state;
  const set = (change: Partial<TableTourney>) => actions.setTableTourney({ ...tourney, ...change });
  return (
    <div class="match-bar" role="group" aria-label={t('lblTournament')}>
      <div class="fields">
        <Field name={t('lblWebTourneyStructure')}>
          <ChoiceMenu label={t('lblWebTourneyStructure')} choices={STRUCTURES} value={tourney.structure} pick={s => set({ structure: s, rounds: 0 })}
            blocked={s => structureChoice(choices, s).blocked ?? null} />
        </Field>
        <Field name={t('lblWebTourneyMatchType')}>
          <ChoiceMenu label={t('lblWebTourneyMatchType')} choices={SHAPES} value={tourney.shape} pick={shape => set({ shape, rounds: 0 })}
            blocked={s => choices.shapes.find(c => c.shape === s)!.blocked ?? null} />
        </Field>
        <Field name={t('lblWebTourneyRounds')}>
          {tourney.structure === 'SWISS'
            ? (
              <span class="count" role="group" aria-label={t('lblWebTourneyRounds')}>
                {choices.swissRounds.map(n => <button key={n} aria-pressed={n === rounds} onClick={() => set({ rounds: n })}>{n}</button>)}
              </span>
            )
            : <span class="field-value">{rounds}</span>}
        </Field>
        {tourney.structure === 'GAUNTLET'
          ? <Field name={t('lblWebTourneyLoss')}><ChoiceMenu label={t('lblWebTourneyLoss')} choices={LOSS} value={tourney.loss} pick={loss => set({ loss })} /></Field>
          : <Field name={t('lblWebTourneyAiVsAi')}><ChoiceMenu label={t('lblWebTourneyAiVsAi')} choices={AI} value={tourney.ai} pick={ai => set({ ai })} /></Field>}
        <Field name={t('lblWebTourneyBetween')} grow>
          <ChoiceMenu label={t('lblWebTourneyBetween')} choices={BETWEEN} value={tourney.between} pick={between => set({ between })} />
        </Field>
      </div>
    </div>
  );
}

/** A gauntlet that was lost can still be first in its standings, so its place does not show a win. */
const wonTourney = (s: TourneySave): boolean => s.over && (s.structure === 'GAUNTLET' ? s.wins === s.rounds : s.place === 1);

/** The table's saved tournaments, the running ones first. Open and Continue leave the table for the tournament's page. */
function SavedTourneys({ saves, actions }: { saves: TourneySave[]; actions: Actions }) {
  const part = (title: string, rows: TourneySave[]) => rows.length > 0 && (
    <section>
      <h4>{title}</h4>
      <Shelf rows={rows} cls={s => (s.over ? 'ev ty-save' : 'ev ty-save active')}
        art={s => (
          <div class="ty-save-band">
            {s.over ? s.structure === 'GAUNTLET' ? t('lblWebTourneyYouScore', s.wins, s.losses) : t('lblWebTourneyYourPlace', s.place)
              : t('lblWebTourneyRoundOf', s.round, s.rounds)}
            {!s.over && <span aria-label={t('lblWebTourneyYouScore', s.wins, s.losses)} role="img">{s.wins}–{s.losses}</span>}
            {wonTourney(s) && <span><Icon d={ICONS.trophy} /></span>}
          </div>
        )}
        sub={s => <span class="sub">{t('lblWebLimitedSaved', shortDay(s.saved))}</span>}
        mid={s => <>
          <span class="ev-line dim">{choiceName(STRUCTURES, s.structure)}</span>
          {!s.over && (
            <span class="ty-save-rounds" aria-hidden="true">
              {Array.from({ length: s.rounds }, (_, i) => <i key={i} class={i + 1 < s.round ? 'done' : i + 1 === s.round ? 'now' : undefined} />)}
            </span>
          )}
        </>}
        foot={s => <button class={s.over ? '' : 'primary'} onClick={() => actions.tourneyLoad(s.id)}>{t(s.over ? 'lblOpen' : 'lblContinue')}</button>}
        rename={{ field: t('lblRename'), go: (s, to) => actions.tourneyRename(s.id, to) }}
        remove={{ item: t('lblWebTourneyDelete'), ask: () => t('lblWebTourneyDeleteAsk'), keep: t('lblKeep'), go: s => actions.tourneyDelete(s.id) }} />
    </section>
  );
  return (
    <>
      {part(t('lblWebTourneyActive'), saves.filter(s => !s.over))}
      {part(t('lblWebTourneyFinished'), saves.filter(s => s.over))}
    </>
  );
}

/**
 * What the table plays. Only a table the host plays alone offers a tournament. The saved ones take the place of every setting.
 * The field names follow the tournament rules. A format says which cards are allowed. A match is the games played between decks.
 */
export function MatchBar({ lobby, formats, actions, preview, saves, saved }: {
  lobby: LobbyTable; formats: Format[]; actions: Actions; preview: (count: number | null) => void; saves: TourneySave[]; saved: boolean;
}) {
  const solo = lobby.host && !lobby.shareable;
  const tourney = lobby.tourney;
  const on = !!tourney;
  useEffect(() => {
    if (on) actions.tourneySaves();
    return () => changeUi(u => { u.savedTourneys = false; });
  }, [on]);
  // A variant left on by an earlier table stops the tournament, so the menu stays open to switch it off
  const noVariants = on && !lobby.casualVariants.some(v => lobby.variantsOn.includes(gameOf(v)));
  const head = solo && <PlayHead on={on} saves={saves} saved={saved} actions={actions} />;
  if (saved) return <>{head}<div class="table-saves"><SavedTourneys saves={saves} actions={actions} /></div></>;
  return (
    <>
      {head}
      {tourney && <TourneyBar state={tourney} actions={actions} />}
      <div class="match-bar">
        <div class="fields">
          <Field name={t('lblFormat')}><GameMenu lobby={lobby} formats={formats} actions={actions} /></Field>
          <Field name={t('lblPlayers')}><PlayerCount lobby={lobby} actions={actions} preview={preview} /></Field>
          {lobby.format === 'Commander' && <Field name={t('lblBracket')}><MaxBracket lobby={lobby} actions={actions} /></Field>}
          <Field name={t('lblMatch')}><MatchLength lobby={lobby} actions={actions} /></Field>
          {(lobby.teamChoices.length > 0 || lobby.teams > 0) && (
            <Field name={t('lblWebMatchBarTeams')} off={on}><Teams lobby={lobby} actions={actions} off={on} /></Field>
          )}
          <Field name={t('lblVariants')} grow off={noVariants}>
            <VariantsMenu lobby={lobby} formats={formats} actions={actions} off={noVariants} />
          </Field>
        </div>
      </div>
    </>
  );
}

/** The button that shows the addresses others join the table at. On a phone it is an icon in the header. */
export function Invite({ model }: { model: Model }) {
  const phone = isPortrait();
  return (
    <Popup label={phone ? <Icon d={ICONS.link} /> : <><Icon d={ICONS.link} />{t('lblWebMatchBarInvite')}</>} name={phone ? t('lblWebMatchBarInvite') : undefined}
      cls={phone ? 'field-value menu-button invite-button' : 'outline invite-button'}>
      {() => (
        <div class="invite">
          <b>{t('lblWebMatchBarOthersJoinAt')}</b>
          <Addresses list={model.addresses ?? []} />
        </div>
      )}
    </Popup>
  );
}

/** How others join, the sound and the options. The dock shows who is here. */
export function TableHeader({ model, lobby, trail }: { model: Model; lobby: LobbyTable; trail: SetupStep[] }) {
  const invite = lobby.shareable ? <Invite model={model} /> : undefined;
  return (
    <PageHeader brand action={invite}>
      <div class="head-right">
        {invite}
        <HeadControls />
        <BackButton trail={trail} />
      </div>
    </PageHeader>
  );
}

function Addresses({ list }: { list: Address[] }) {
  const [copied, setCopied] = useState<string | null>(null);
  if (!list.length) {
    return <p class="muted">{t('lblWebMatchBarWorkingOutAddress')}</p>;
  }
  return <>{list.map(a => (
    <button key={a.url} class="share-row" onClick={() => navigator.clipboard?.writeText(a.url).then(() => setCopied(a.url), () => {})}>
      <span class="share-label">{a.label}</span><code class="share-url">{a.url}</code>
      <span class="share-copy">{t(copied === a.url ? 'lblWebMatchBarCopied' : 'lblCopy')}</span>
    </button>
  ))}</>;
}
