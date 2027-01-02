// A campaign's card lists and the trade between them. Every price shown comes from the server

import type { ComponentChildren } from 'preact';
import { useEffect, useRef, useState } from 'preact/hooks';
import { imageUrl, skinIconUrl, hideBroken } from '../images';
import { ColourToggles, toggled } from '../symbols';
import { useDebounced } from '../hooks';
import { showNotice } from '../notices';
import type { Actions } from '../actions';
import { useCataloguePages } from '../deck/catalogue';
import type { Model } from '../model';
import type { CatalogueRow } from '../protocol';
import { t, formatNumber, type TextKey } from '../text';
import { Backdrop } from '../dialog';
import { reducedMotion } from '../dom';
import { balance, holdBalance, flyCoin } from './campaign';
import { Select } from '../select';

/** A mode's name for one of its lists, and the text it shows for trading from that list. */
export interface TradeWords {
  label: string;
  /** The selection bar's label for n cards picked. The price follows it. */
  verb: (n: number) => string;
  /** The confirm dialog's title for n cards picked. Without it the dialog uses verb. */
  title?: (n: number) => string;
  /** The orders this list offers, the first being its default. Without them the list is in name order. */
  sorts?: [string, TextKey][];
  /** The text under a card: what it costs or pays in this list. The token marks where the currency symbol goes. */
  row: (price: string) => string;
  /** The confirm dialog's sentence for n cards at this total. The token marks where the symbol goes. */
  confirm: (n: number, total: string) => string;
  /** The badge on a card with the number of copies its list holds, for a list that counts copies. */
  count?: (n: number) => string;
  /** Whether a trade from this list pays the player. Its cards then fade out and their price flies to the balance. */
  pays?: boolean;
  /** Why a purchase short of the balance by n cannot be made. */
  short?: (n: number) => string;
}

/** A picked card printing or product, with the key a trade uses for it and the number picked. */
export interface Pick { key: string; name: string; value: number; count: number; most: number; note?: string }

/** What a page's own parts pick with. */
export interface Picking {
  picked: Map<string, Pick>;
  /** Picks an item, or takes its pick back. */
  toggle: (pick: Pick) => void;
  /** Picks exactly these and asks to confirm the trade. */
  askAbout: (picks: Pick[]) => void;
  /** The search text. */
  text: string;
}

/** Makes a pick from a row, of one copy by default. most is the number its list holds. */
export const pickOf = (row: CatalogueRow, count = 1): Pick => ({ key: row.image, name: row.name, value: row.value ?? 0, count, most: row.count ?? 1, note: row.note ?? undefined });

const RARITIES: [string, TextKey][] = [['common', 'lblCommon'], ['uncommon', 'lblUncommon'], ['rare', 'lblRare'], ['mythic', 'lblMythic']];

/** A button with a price on it. plain drops the gold, for a button that is not a purchase. */
export function PricedButton({ label, icon, iconLabel, size, cost, have, disabled, cls, plain, onClick }: {
  label: string; icon: string; iconLabel: string; size: number; cost: number; have: number; disabled?: boolean; cls?: string; plain?: boolean; onClick: () => void;
}) {
  return (
    <button class={[!plain && 'primary', cls].filter(Boolean).join(' ') || undefined} disabled={disabled || cost > have} onClick={onClick}>
      {label}<span class="camp-sep">·</span><img class="camp-shard" alt={iconLabel} style={{ width: `${size}px`, height: `${size}px` }} src={skinIconUrl(icon)} />{formatNumber(cost)}
    </button>
  );
}

function Owned({ n }: { n: number }) {
  return (
    <span class="camp-owned" title={t('lblWebTradeOwned', n)}>
      {[1, 2, 3, 4].map(i => <i key={i} class={i <= n ? 'on' : undefined} />)}
      <span>{t('lblWebTradeOwned', n)}</span>
    </span>
  );
}

/** The keys of words are the lists, in that order. Each key is also the source used to request that list's cards. */
export function TradePage({ model, actions, icon, iconLabel, token, words, types, groupLabel, blocked, rarities, top, side, goesTo }: {
  model: Model; actions: Actions;
  /** The currency's skin icon, its name as alt text, and the token that marks where a sentence names it. */
  icon: string; iconLabel: string; token: string;
  words: Record<string, TradeWords>; types: [string, TextKey][];
  /** The label of the group filter and of its option that filters by no group. Only modes with groups set it. */
  groupLabel?: string;
  /** The badge on a card that cannot be picked. */
  blocked?: string;
  /** Whether the lists can be filtered by rarity. */
  rarities?: boolean;
  /** What the page shows above its cards. */
  top?: (picking: Picking) => ComponentChildren;
  /** What the page shows beside its cards. */
  side?: (picking: Picking) => ComponentChildren;
  /** The campaign tab that holds what a purchase gets, for a page with one list. Its cards fly to that tab instead of to the other list's. */
  goesTo?: string;
}) {
  const info = model.trading;
  const [source, setSource] = useState(Object.keys(words)[0]);
  const [typed, setTyped] = useState('');
  const text = useDebounced(typed);
  const [colours, setColours] = useState<Set<string>>(() => new Set());
  const [type, setType] = useState('any');
  const [group, setGroup] = useState('');
  const [rarity, setRarity] = useState('');
  const firstSort = (list: string) => words[list].sorts?.[0][0] ?? 'name';
  const [sort, setSort] = useState(() => firstSort(source));
  /** The picks by key. A card's key is its image key, which names the printing. */
  const [picked, setPicked] = useState<Map<string, Pick>>(() => new Map());
  const [asking, setAsking] = useState(false);
  const query = { text, colours: [...colours].join(''), type, filters: rarity ? `r:${rarity}` : '', sort, showAll: true, source, group: group || undefined };
  const sizes = info?.lists.map(l => l.count).join(',');
  const sizeOf = (list: string) => {
    const size = info?.lists.find(l => l.source === list)?.count;
    return size !== undefined && ` (${formatNumber(size)})`;
  };
  const priced = (sentence: string) => {
    const [before, after] = sentence.split(token);
    return <>{before}<img class="camp-shard" alt={iconLabel} src={skinIconUrl(icon)} />{after}</>;
  };

  useEffect(() => { actions.trading(); }, []);
  // The catalogue is shared with the deck editor and the other lists. The page it holds may still belong to one of them
  const page = model.catalogue?.source === source ? model.catalogue : null;
  const rows = page?.rows ?? [];
  // A trade changes the lists. Their sizes show the change, so the sizes are a dependency
  const more = useCataloguePages(actions, query, page, [text, query.colours, type, group, rarity, sort, source, sizes]);
  useEffect(() => { setPicked(new Map()); setAsking(false); }, [source, sizes]);
  useEffect(() => setSort(firstSort(source)), [source]);
  /** The fades of the cards a trade took. The next page of cards ends them, because a card with copies left stays in it. */
  const leaving = useRef<Animation[]>([]);
  useEffect(() => {
    leaving.current.forEach(a => a.cancel());
    leaving.current = [];
  }, [page]);
  const toggle = (pick: Pick) => {
    const next = new Map(picked);
    if (!next.delete(pick.key)) next.set(pick.key, pick);
    setPicked(next);
  };
  const recount = (pick: Pick, by: number) => {
    const count = Math.min(Math.max(1, pick.count + by), pick.most);
    setPicked(new Map(picked).set(pick.key, { ...pick, count }));
  };
  const askAbout = (picks: Pick[]) => {
    setPicked(new Map(picks.map(p => [p.key, p])));
    if (picks.length) setAsking(true);
  };
  const picking: Picking = { picked, toggle, askAbout, text };
  const chosen = [...picked.values()];
  const n = chosen.reduce((sum, c) => sum + c.count, 0);
  const total = chosen.reduce((sum, c) => sum + c.value * c.count, 0);
  const said = words[source];
  const title = said.verb(n);
  const have = balance(model.campaignBar, icon);
  const short = said.pays ? 0 : total - have;
  // A purchase sends its cards to the other list's tab, which pulses as they reach it
  const sendOff = () => {
    const to = document.querySelector(goesTo ? `.camp-tab[data-tab="${goesTo}"]` : '.camp-coll-bar .seg button[aria-pressed="false"]');
    if (!to || reducedMotion()) return;
    const end = to.getBoundingClientRect();
    chosen.forEach((c, i) => {
      const el = document.querySelector(`[data-pick="${CSS.escape(c.key)}"]`);
      const pic = el?.querySelector<HTMLElement>('[data-flies]') ?? null;
      if (!pic) return;
      const r = pic.getBoundingClientRect();
      const ghost = pic.cloneNode(true) as HTMLElement;
      ghost.classList.add('camp-ghost');
      Object.assign(ghost.style, { left: `${r.left}px`, top: `${r.top}px`, width: `${r.width}px`, height: `${r.height}px` });
      document.body.append(ghost);
      const dx = end.left + end.width / 2 - (r.left + r.width / 2), dy = end.top + end.height / 2 - (r.top + r.height / 2);
      ghost.animate([{ transform: 'none', opacity: 1 }, { transform: `translate(${dx}px, ${dy}px) scale(.12)`, opacity: .4 }],
        { duration: 550, delay: i * 60, easing: 'cubic-bezier(.5,0,.3,1)' }).finished.then(() => ghost.remove(), () => ghost.remove());
    });
    to.animate([{}, { transform: 'scale(1.1)', boxShadow: '0 0 0 2px var(--accent-2)' }, {}], { duration: 350, delay: 550 + (chosen.length - 1) * 60 });
  };
  // The bar keeps the old balance and counts each card's price as it arrives
  const payOut = () => {
    const land = holdBalance(icon, have, chosen.length);
    chosen.forEach((c, i) => {
      const el = document.querySelector<HTMLElement>(`.camp-coll-grid .camp-cc[data-pick="${CSS.escape(c.key)}"]`);
      const amount = c.value * c.count;
      if (!el || reducedMotion()) {
        land(amount);
        return;
      }
      const rect = el.getBoundingClientRect();
      leaving.current.push(el.animate([{ opacity: 1, scale: 1 }, { opacity: 0, scale: .85 }], { duration: 350, delay: i * 70, easing: 'ease-in', fill: 'forwards' }));
      setTimeout(() => flyCoin(rect, () => land(amount), icon), 150 + i * 70);
    });
  };
  const complete = () => {
    if (said.pays) payOut();
    else sendOff();
    actions.trade(source, chosen.map(c => ({ key: c.key, count: c.count })));
    // A second click would otherwise buy more copies of a card the shop has several of
    setPicked(new Map());
  };
  return (
    <div class="camp-coll">
      <div class="camp-coll-bar">
        {/* A page with one list names it instead of offering a switch */}
        {Object.keys(words).length > 1 ? (
          <span class="seg" role="group">
            {Object.entries(words).map(([id, w]) => <button key={id} aria-pressed={id === source} onClick={() => setSource(id)}>{w.label}{sizeOf(id)}</button>)}
          </span>
        ) : <h2>{said.label}{sizeOf(source)}</h2>}
        <input class="find" type="search" placeholder={t('lblSearch')} autocomplete="off" value={typed} onInput={e => setTyped(e.currentTarget.value)} />
        <ColourToggles label={t('lblColors')} colourless pressed={c => colours.has(c)} toggle={c => setColours(toggled(colours, c))} />
        <Select label={t('lblCardType')} value={type} change={setType} choices={types.map(([id, name]) => ({ value: id, label: t(name) }))} />
        {rarities && (
          <Select label={t('lblRarity')} value={rarity} change={setRarity} choices={[{ value: '', label: t('lblWebTradeAnyRarity') }, ...RARITIES.map(([id, name]) => ({ value: id, label: t(name) }))]} />
        )}
        {groupLabel && (
          <Select label={groupLabel} value={group} change={setGroup} choices={[{ value: '', label: groupLabel }, ...(info?.groups ?? []).map(g => ({ value: g, label: g }))]} />
        )}
        {said.sorts && (
          <Select cls="sort-by" label={t('lblSort')} value={sort} change={setSort} choices={said.sorts.map(([id, name]) => ({ value: id, label: t('lblWebSortBy', t(name)) }))} />
        )}
        {/* What selling pays matters only on a list that pays */}
        {info && said.pays && <span class="camp-coll-note">{info.note}</span>}
      </div>
      {top?.(picking)}
      <div class="camp-coll-main">
        <div class="camp-coll-grid" onScroll={more}>
          {page && page.total === 0 && <p class="none-found">{t('lblWebCatalogueNoMatchHint')}</p>}
          {rows.map(row => {
            const pick = picked.get(row.image);
            // A card dearer than the whole balance cannot be bought, so it is greyed out and cannot be picked
            const dear = !said.pays && !pick && (row.value ?? 0) > have;
            const card = (
                <button key={row.image} class={`camp-cc${pick ? ' sel' : ''}${row.problem ? ' used' : ''}${dear ? ' dear' : ''}`} data-pick={row.image} title={row.problem} data-image={row.image} data-act={t('lblChoose')}
                  aria-pressed={!!pick} aria-disabled={!!row.problem || dear}
                  onClick={() => (row.problem ? showNotice({ t: 'notice', title: row.problem, error: false }) : dear ? undefined : toggle(pickOf(row)))}>
                  <span class="camp-pic" data-flies><span class="nm">{row.name}</span><img loading="lazy" alt="" src={imageUrl(row.image)} onError={hideBroken} /></span>
                  {row.isNew && <span class="new-card">{t('lblNew')}</span>}
                  {row.problem && <span class="inuse">{blocked}</span>}
                  {said.count && row.count != null && <span class="camp-stock">{said.count(row.count)}</span>}
                  <span class="val">{priced(said.row(formatNumber(row.value ?? 0)))}{row.owned != null && <Owned n={row.owned} />}{row.note && <span class="camp-cc-note">{row.note}</span>}</span>
                </button>
            );
            // In a list that counts copies, a pick gets a count stepper under the card. Other lists show the card alone
            if (row.count == null) return card;
            return (
              <div key={row.image} class="camp-cc-slot">
                {card}
                {pick && pick.most > 1 && (
                  <span class="camp-step">
                    <button aria-label={t('lblWebEditorOneFewer', row.name)} disabled={pick.count <= 1} onClick={() => recount(pick, -1)}>&minus;</button>
                    <b>{t('lblWebNOfM', pick.count, pick.most)}</b>
                    <button aria-label={t('lblWebEditorOneMore', row.name)} disabled={pick.count >= pick.most} onClick={() => recount(pick, 1)}>+</button>
                  </span>
                )}
              </div>
            );
          })}
        </div>
        {side?.(picking)}
      </div>
      {chosen.length > 0 && (
        <div class="camp-sel-bar">
          <button onClick={() => setPicked(new Map())}>{t('lblCancel')}</button>
          {/* A purchase shows its total on the button and goes through at once. A sale asks first, because it can take cards out of decks */}
          <button class="primary" disabled={short > 0} onClick={() => (said.pays ? setAsking(true) : complete())}>
            {title}<img class="camp-shard" alt={iconLabel} src={skinIconUrl(icon)} />{formatNumber(total)}
          </button>
          {!said.pays && (short > 0
            ? said.short && <span class="camp-sel-left short">{said.short(short)}</span>
            : <span class="camp-sel-left">{priced(`${token} ${t('lblWebTradeLeftAfter', formatNumber(have - total))}`)}</span>)}
        </div>
      )}
      {asking && (
        <Backdrop dismiss={() => setAsking(false)}>
          <div class="dialog camp-exile">
            <h3>{said.title?.(n) ?? title}</h3>
            <p class="camp-exile-total">{priced(said.confirm(n, formatNumber(total)))}</p>
            <ul class="camp-cards-list">
              {chosen.map(c => (
                <li key={c.key}>
                  {c.count > 1 ? `${c.name} ×${c.count}` : c.name}
                  {/* Selling a card a deck uses takes it out of that deck, so the dialog says so */}
                  {said.pays && c.note && <em class="camp-cards-warn"><svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 3 2 21h20L12 3zM12 10v5M12 18h.01" /></svg>{c.note}</em>}
                  <span>{priced(`${token} ${formatNumber(c.value * c.count)}`)}</span>
                </li>
              ))}
            </ul>
            <div class="actions">
              <button onClick={() => setAsking(false)}>{t('lblCancel')}</button>
              <button class="primary" onClick={() => { setAsking(false); complete(); }}>{t('lblOK')}</button>
            </div>
          </div>
        </Backdrop>
      )}
    </div>
  );
}
