// A campaign's card lists and the trade between them. Every price shown comes from the server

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
import { balance, capBalance, flyShards } from './campaign';
import { Select } from '../select';

/** A mode's name for one of its lists, and the text it shows for trading from that list. */
export interface TradeWords {
  label: string;
  /** The selection bar's label for n cards picked. The price follows it. */
  verb: (n: number) => string;
  /** The text under a card: what it costs or pays in this list. The token marks where the currency symbol goes. */
  row: (price: string) => string;
  /** The confirm dialog's sentence for n cards at this total. The token marks where the symbol goes. */
  confirm: (n: number, total: string) => string;
  /** Whether a trade from this list pays the player. Its cards then fade out and their price flies to the balance. */
  pays?: boolean;
}

/** A picked card printing, by its image key. */
interface Pick { key: string; name: string; value: number }

const pickOf = (row: CatalogueRow): Pick => ({ key: row.image, name: row.name, value: row.value ?? 0 });

/** The keys of words are the lists, in that order. Each key is also the source used to request that list's cards. */
export function TradePage({ model, actions, icon, iconLabel, token, words, types, groupLabel, blocked }: {
  model: Model; actions: Actions;
  /** The currency's skin icon, its name as alt text, and the token that marks where a sentence names it. */
  icon: string; iconLabel: string; token: string;
  words: Record<string, TradeWords>; types: [string, TextKey][];
  /** The label of the group filter and of its option that filters by no group. */
  groupLabel: string;
  /** The badge on a card that cannot be picked. */
  blocked: string;
}) {
  const info = model.trading;
  const [source, setSource] = useState(Object.keys(words)[0]);
  const [typed, setTyped] = useState('');
  const text = useDebounced(typed);
  const [colours, setColours] = useState<Set<string>>(() => new Set());
  const [type, setType] = useState('any');
  const [group, setGroup] = useState('');
  /** The picks, by image key, which names the printing. */
  const [picked, setPicked] = useState<Map<string, Pick>>(() => new Map());
  const [asking, setAsking] = useState(false);
  const query = { text, colours: [...colours].join(''), type, filters: '', sort: 'name', showAll: true, source, group: group || undefined };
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
  const more = useCataloguePages(actions, query, page, [text, query.colours, type, group, source, sizes]);
  useEffect(() => { setPicked(new Map()); setAsking(false); }, [source, sizes]);
  /** The fades of the cards a trade took. The next page of cards ends them. */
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
  const chosen = [...picked.values()];
  const n = chosen.length;
  const total = chosen.reduce((sum, c) => sum + c.value, 0);
  const said = words[source];
  const title = said.verb(n);
  const have = balance(model.campaignBar, icon);
  const short = said.pays ? 0 : total - have;
  // A purchase sends its cards to the other list's tab, which pulses as they reach it
  const sendOff = () => {
    const to = document.querySelector('.camp-coll-bar .seg button[aria-pressed="false"]');
    if (!to || reducedMotion()) return;
    const end = to.getBoundingClientRect();
    chosen.forEach((c, i) => {
      const el = document.querySelector(`[data-pick="${CSS.escape(c.key)}"]`);
      const pic = el?.querySelector<HTMLElement>('.camp-pic') ?? null;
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
    let shown = balance(model.campaignBar, icon);
    let flying = 0;
    capBalance(icon, shown);
    const land = (amount: number) => {
      shown += amount;
      capBalance(icon, --flying ? shown : null);
    };
    chosen.forEach((c, i) => {
      const el = document.querySelector<HTMLElement>(`.camp-coll-grid .camp-cc[data-pick="${CSS.escape(c.key)}"]`);
      const amount = c.value;
      flying++;
      if (!el || reducedMotion()) {
        land(amount);
        return;
      }
      const rect = el.getBoundingClientRect();
      leaving.current.push(el.animate([{ opacity: 1, scale: 1 }, { opacity: 0, scale: .85 }], { duration: 350, delay: i * 70, easing: 'ease-in', fill: 'forwards' }));
      setTimeout(() => flyShards(rect, () => land(amount), icon), 150 + i * 70);
    });
  };
  const complete = () => {
    if (said.pays) payOut();
    else sendOff();
    actions.trade(source, chosen.map(c => c.key));
  };
  return (
    <div class="camp-coll">
      <div class="camp-coll-bar">
        <span class="seg" role="group">
          {Object.entries(words).map(([id, w]) => <button key={id} aria-pressed={id === source} onClick={() => setSource(id)}>{w.label}{sizeOf(id)}</button>)}
        </span>
        <input class="find" type="search" placeholder={t('lblSearch')} autocomplete="off" value={typed} onInput={e => setTyped(e.currentTarget.value)} />
        <ColourToggles label={t('lblColors')} colourless pressed={c => colours.has(c)} toggle={c => setColours(toggled(colours, c))} />
        <Select label={t('lblCardType')} value={type} change={setType} choices={types.map(([id, name]) => ({ value: id, label: t(name) }))} />
        <Select label={groupLabel} value={group} change={setGroup} choices={[{ value: '', label: groupLabel }, ...(info?.groups ?? []).map(g => ({ value: g, label: g }))]} />
        {/* What selling pays matters only on a list that pays */}
        {info && said.pays && <span class="camp-coll-note">{info.note}</span>}
      </div>
      <div class="camp-coll-main">
        <div class="camp-coll-grid" onScroll={more}>
          {page && page.total === 0 && <p class="none-found">{t('lblWebCatalogueNoMatchHint')}</p>}
          {rows.map(row => {
            const pick = picked.get(row.image);
            // A card dearer than the whole balance cannot be bought, so it is greyed out and cannot be picked
            const dear = !said.pays && !pick && (row.value ?? 0) > have;
            return (
              <button key={row.image} class={`camp-cc${pick ? ' sel' : ''}${row.problem ? ' used' : ''}${dear ? ' dear' : ''}`} data-pick={row.image} title={row.problem} data-image={row.image} data-act={t('lblChoose')}
                aria-pressed={!!pick} aria-disabled={!!row.problem || dear}
                onClick={() => (row.problem ? showNotice({ t: 'notice', title: row.problem, error: false }) : dear ? undefined : toggle(pickOf(row)))}>
                <span class="camp-pic"><span class="nm">{row.name}</span><img loading="lazy" alt="" src={imageUrl(row.image)} onError={hideBroken} /></span>
                {row.isNew && <span class="new-card">{t('lblNew')}</span>}
                {row.problem && <span class="inuse">{blocked}</span>}
                <span class="val">{priced(said.row(formatNumber(row.value ?? 0)))}</span>
              </button>
            );
          })}
        </div>
      </div>
      {chosen.length > 0 && (
        <div class="camp-sel-bar">
          <button onClick={() => setPicked(new Map())}>{t('lblCancel')}</button>
          {/* A purchase shows its total on the button and goes through at once. A sale asks first, because it can take cards out of decks */}
          <button class="primary" disabled={short > 0} onClick={() => (said.pays ? setAsking(true) : complete())}>
            {title}<img class="camp-shard" alt={iconLabel} src={skinIconUrl(icon)} />{formatNumber(total)}
          </button>
          {!said.pays && short <= 0 && <span class="camp-sel-left">{priced(`${token} ${t('lblWebTradeLeftAfter', formatNumber(have - total))}`)}</span>}
        </div>
      )}
      {asking && (
        <Backdrop dismiss={() => setAsking(false)}>
          <div class="dialog camp-exile">
            <h3>{title}</h3>
            <p class="camp-exile-total">{priced(said.confirm(n, formatNumber(total)))}</p>
            <ul class="camp-cards-list">
              {chosen.map(c => (
                <li key={c.key}>
                  {c.name}
                  <span>{priced(`${token} ${formatNumber(c.value)}`)}</span>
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
