// The editor's right half. It shows the deck as the deck finder does, but editable

import type { ComponentChildren } from 'preact';
import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks';
import { flyingFor, land } from '../flight';
import { drawHand, drawOneMore, headingText, regroup, type GroupBy } from './decklist';
import { artUrl, hideBroken, imageUrl, smallImage } from '../images';
import { Curve, useDeckView } from './deckview';
import { Pip, Pips, SymbolText } from '../symbols';
import type { Actions } from '../actions';
import type { CardHandlers } from './drag';
import type { DeckSection, Edition, EditorCard, EditorSection, EditorState } from '../protocol';
import { store, stored } from '../storage';
import { t, tCap, tSentence } from '../text';
import { Backdrop, Dropdown } from '../dialog';
import { reducedMotion } from '../dom';
import { useDismiss } from '../hooks';
import { Select } from '../select';
import type { Marks } from './removals';

const GROUP_KEY = 'forge.groupBy';
const HAND = 7;

/**
 * marks, for a run's deck, are the copies chosen for removal. A click on a main deck card then chooses a copy, and nothing else takes cards out.
 * tools sit after the main deck's count, where a run's deck has its menu.
 */
export function DeckHalf({ actions, state, handlers, check, tools, adding, addTo, marks, mark }: {
  actions: Actions; state: EditorState; handlers: CardHandlers; check?: ComponentChildren; tools?: ComponentChildren;
  adding: DeckSection | null; addTo: (section: DeckSection | null) => void; marks?: Marks; mark: (card: EditorCard) => void;
}) {
  const [by, setBy] = useState<GroupBy>(storedGroup);
  const [cards, view] = useDeckView();
  const [hand, setHand] = useState<EditorCard[] | null>(null);
  const hasCommander = state.commanders.length > 0 || state.commanderWanted;
  const half = Math.ceil(state.sideboard.length / 2);
  const groups = regroup(state, by);
  // A deck that is only the wrong size has no flagged card to show
  const flaggedCards = flaggedOnce([...state.commanders, ...state.main.flatMap(g => g.cards), ...state.sideboard]);
  const flagged = flaggedCards.length > 0;
  // A pool or a collection fixes its cards by its own rules, so its verdict stays in the heading
  const strip = !!state.verdict && !state.limited && !state.collection;
  const [problemsOpen, setProblemsOpen] = useState(false);
  useEffect(() => { if (!flagged) setProblemsOpen(false); }, [flagged]);
  // A double-click on a card removes one copy. A pool's cards cannot leave the pool, so in limited mode the copy moves to the other section
  const takeOut = (name: string, zone: 'Main' | 'Sideboard') => (state.limited
    ? actions.edit({ op: 'move', name, from: zone, to: zone === 'Main' ? 'Sideboard' : 'Main', count: 1 })
    : actions.edit({ op: 'remove', name, from: zone, count: 1 }));
  // A card added from the catalogue animates to its line once the deck shows it there
  useLayoutEffect(() => {
    const key = flyingFor();
    if (!key || !state.landed || key.slice(key.indexOf(':') + 1) !== state.landed) return;
    const zone = key.slice(0, key.indexOf(':'));
    const place = document.querySelector<HTMLElement>(`.deck-half [data-from="${zone}"][data-card="${CSS.escape(state.landed)}"]`);
    land(place, place?.closest('.zone-body'), place?.closest('.zone')?.querySelector('h4'));
  }, [state]);
  const [across, setAcross] = useState(0);
  const mainBody = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    const body = mainBody.current;
    if (!body || !cards) return;
    const watch = new ResizeObserver(() => setAcross(Math.floor((body.clientWidth + PILE_GAP) / (PILE_WIDTH + PILE_GAP))));
    watch.observe(body);
    return () => watch.disconnect();
  }, [cards]);
  const group = (g: typeof groups[number], pile = g.cards, part = 0) => (
    <div key={`${g.heading}:${part}`} class={part ? 'group more' : 'group'}>
      <h4 aria-hidden={part ? true : undefined}><span class="hn" title={headingText(g.heading)}>{headingText(g.heading)}</span><span>{g.cards.reduce((n, c) => n + c.count, 0)}</span></h4>
      {pile.map(c => cards
        ? <Stack key={c.name} card={c} zone="Main" takeOut={() => takeOut(c.name, 'Main')} landed={state.landed === c.name} handlers={handlers}
          marked={marks?.get(c.name)} mark={marks && (() => mark(c))} />
        : <Line key={c.name} card={c} zone="Main" takeOut={() => takeOut(c.name, 'Main')} landed={state.landed === c.name} actions={actions} handlers={handlers}
          mainOnly={!!state.collection} marked={marks?.get(c.name)} mark={marks && (() => mark(c))} />)}
    </div>
  );
  return (
    <section class="deck-half" data-list>
      {/* A card dropped anywhere on the heading becomes the commander */}
      <div class={hasCommander ? 'deck-head with-commander' : 'deck-head'} data-zone={hasCommander && !!!state.collection ? 'Commander' : undefined}>
        {hasCommander && <Commanders actions={actions} state={state} handlers={handlers} />}
        <div class="deck-about">
          <h3>{state.name} <span class="pips"><Pips colors={state.identity} /></span></h3>
          <p class="sizes">{state.limited
            ? t('lblWebEditorSizesLimited', state.stats.total, state.stats.lands, state.stats.sideboard)
            : !!state.collection ? t('lblWebFinderSizesNoSideboard', state.stats.main, state.stats.lands)
            : t('lblWebEditorSizes', state.stats.total, state.stats.sideboard, state.stats.lands)}</p>
          {!state.verdict ? <p class="verdict yes">{t('lblWebEditorLegalFor', state.check)}</p>
            : !strip && <p class="verdict no">{state.verdict} {flagged && <button class="link" onClick={showProblems}>{t('lblWebEditorShowThem')}</button>}</p>}
          {state.commanders.filter(c => c.problem).map(c => <p key={c.name} class="flag">! {c.problem}</p>)}
          {check && <div class="deck-check">{check}</div>}
          <button class="small" disabled={!state.stats.main} onClick={() => setHand(drawHand(state, HAND))}>{tSentence('lblSampleHand')}</button>
        </div>
        <div class="deck-numbers">
          <Curve curve={state.stats.curve} spells={state.stats.spells} average={state.stats.averageMana} px={34} />
          <Breakdown title={t('lblWebEditorManaSymbols')} counts={state.stats.symbols} />
        </div>
      </div>
      {strip && <Problems state={state} cards={flaggedCards} open={problemsOpen} setOpen={setProblemsOpen} actions={actions} />}
      <div class="zone main-zone" data-zone="Main">
        <h4>
          <span class="zn">{t('lblMainDeck')}</span>
          <span class="count">{state.stats.main}</span>
          {tools}
          <span class="seg view-seg" role="group" aria-label={t('lblWebEditorShowDeckAs')}>
            <button aria-pressed={cards} onClick={() => view(true)}>{t('lblCards')}</button>
            <button aria-pressed={!cards} onClick={() => view(false)}>{t('lblWebDraftList')}</button>
          </span>
          <Select<GroupBy> label={tCap('lblGroupby')} prefix={tCap('lblGroupby')} value={by} change={next => {
            setBy(next);
            store(GROUP_KEY, next);
          }} choices={[{ value: 'type', label: t('lblType') }, { value: 'mv', label: t('lblCMC') },
            { value: 'colour', label: t('lblColor') }]} />
        </h4>
        <div ref={mainBody} class={cards ? 'zone-body deck-cols' : 'zone-body cols'}>
          {state.main.length === 0 && <p class="none">{state.commanderWanted ? t('lblWebEditorChooseCommanderFirst') : t('lblWebEditorClickToAdd')}</p>}
          {cards
            ? piles(groups, across).map(([g, pile, part]) => group(g, pile, part))
            : twoColumns(groups).map((column, i) => <div key={i}>{column.map(g => group(g))}</div>)}
        </div>
      </div>
      {!state.limited && !!!state.collection && <div class="zone side-zone" data-zone="Sideboard">
        <h4><span class="zn">{t('lblSideboard')}</span><span class="count">{state.stats.sideboard}</span></h4>
        {cards
          ? (
            <div class="zone-body deck-cols">
              <div class="group">{state.sideboard.map(c => <Stack key={c.name} card={c} zone="Sideboard" takeOut={() => takeOut(c.name, 'Sideboard')} landed={state.landed === c.name} handlers={handlers} />)}</div>
            </div>
          )
          : (
            <div class="zone-body cols">
              {[state.sideboard.slice(0, half), state.sideboard.slice(half)].map((column, i) => (
                <div key={i}>{column.map(c => <Line key={c.name} card={c} zone="Sideboard" takeOut={() => takeOut(c.name, 'Sideboard')} landed={state.landed === c.name} actions={actions} handlers={handlers} />)}</div>
              ))}
            </div>
          )}
      </div>}
      {state.sections.length > 0 && (
        <div class="extras">
          <div class="extra-zones">
            {state.sections.filter(s => s.cards.length || s.section === adding).map(s => (
              <ExtraZone key={s.section} section={s} cards={cards} adding={s.section === adding} landed={state.landed}
                addTo={addTo} actions={actions} />
            ))}
          </div>
          <AddSection sections={state.sections.filter(s => !s.cards.length && s.section !== adding)} addTo={addTo} />
        </div>
      )}
      <div class="land-row" role="group" aria-label={t('lblWebEditorBasicLands')}>
        <span class="band-lab">{t(state.removals ? 'lblWebRogueBasicLandsFree' : 'lblWebEditorBasicLands')}</span>
        {/* A land the deck may not hold, or outside the commander's colours, is listed only while the deck holds some, so it can be taken out */}
        {state.lands.filter(l => l.allowed || l.count).map(l => (
          <span key={l.name} class={(l.allowed ? 'land' : 'land off') + (l.count ? '' : ' zero')} title={l.allowed ? undefined : t('lblWebEditorOutsideColours', l.name)}>
            <span class="land-card" data-image={l.image}>
              <img alt={l.name} draggable={false} src={smallImage(imageUrl(l.image))} onError={hideBroken} />
            </span>
            <span class="land-step">
              <button class="step" disabled={!l.allowed} aria-label={t('lblWebEditorOneMore', l.name)}
                onClick={() => actions.edit({ op: 'lands', count: 0, lands: [{ name: l.name, count: l.count + 1 }] })}>+</button>
              <span class="n">{l.count}</span>
              <button class="step" disabled={!l.count} aria-label={t('lblWebEditorOneFewer', l.name)}
                onClick={() => actions.edit({ op: 'lands', count: 0, lands: [{ name: l.name, count: l.count - 1 }] })}>&minus;</button>
            </span>
          </span>
        ))}
        {state.landSets.length > 0 && <span class="land-tail">
          <LandSetPicker sets={state.landSets} chosen={state.landSet} choose={code => actions.edit({ op: 'landSet', name: code, count: 0 })} />
          <button class="small" title={t('lblWebEditorSuggestLandsTip')}
            onClick={() => actions.edit({ op: 'suggestLands', count: 0 })}>{t('lblWebEditorSuggestLands')}</button>
        </span>}
      </div>
      {hand && <SampleHand hand={hand} again={() => setHand(drawHand(state, HAND))}
        more={() => setHand(drawOneMore(state, hand))} close={() => setHand(null)} />}
    </section>
  );
}

/** A section other than the main deck, such as planes or schemes. While the section is chosen, the catalogue adds cards to it. */
function ExtraZone({ section, cards, adding, landed, addTo, actions }: {
  section: EditorSection; cards: boolean; adding: boolean; landed?: string | null; addTo: (section: DeckSection | null) => void; actions: Actions;
}) {
  const from = section.section;
  const remove = (name: string) => actions.edit({ op: 'remove', name, from, count: 1 });
  return (
    <div class={adding ? 'zone extra-zone adding' : 'zone extra-zone'} data-sideways={from === 'Planes' ? '' : undefined}>
      <h4>
        <span class="zn">{section.name}</span><span class="count">{section.cards.reduce((n, c) => n + c.count, 0)}</span>
        <button class="small" aria-pressed={adding} onClick={() => addTo(adding ? null : from)}>
          {adding ? t('lblWebEditorAddingHere') : t('lblWebEditorAddCards')}</button>
      </h4>
      <div class={cards ? 'zone-body deck-cols' : 'zone-body'}>
        {!section.cards.length && <p class="none">{t('lblWebEditorSectionEmpty')}</p>}
        {cards
          ? <div class="group">{section.cards.map(c => (
              <div key={c.name} class={landed === c.name ? 'deck-stack landed' : 'deck-stack'} data-image={c.image} data-card={c.name} data-from={from}
                onDblClick={() => remove(c.name)}>
                <img alt={c.name} src={smallImage(imageUrl(c.image))} draggable={false} />
                {c.count > 1 && <span class="deck-count">×{c.count}</span>}
              </div>
            ))}</div>
          : section.cards.map(c => (
              <div key={c.name} class={landed === c.name ? 'dk-line ed-line landed' : 'dk-line ed-line'} data-image={c.image} data-card={c.name} data-from={from}>
                <span class="n">{c.count}</span>
                <span class="nm">{c.name}</span>
                <span class="ra">
                  <button aria-label={t('lblWebEditorOneFewer', c.name)} onClick={() => remove(c.name)}>&minus;</button>
                  <button aria-label={t('lblWebEditorOneMore', c.name)} onClick={() => actions.edit({ op: 'add', name: c.name, to: from, count: 1 })}>+</button>
                </span>
              </div>
            ))}
      </div>
    </div>
  );
}

/** The sections the deck does not have yet. Choosing one shows it empty and switches the catalogue to its cards. */
function AddSection({ sections, addTo }: { sections: EditorSection[]; addTo: (section: DeckSection) => void }) {
  if (!sections.length) return null;
  return (
    <Dropdown cls="menu-anchor add-section" block button={(open, toggle) => (
      <button class="small" aria-expanded={open} onClick={toggle}>{t('lblWebEditorAddSection')}</button>
    )}>
      {close => (
        <div class="deck-menu" role="menu">
          {sections.map(s => (
            <button key={s.section} role="menuitem" onClick={() => {
              close();
              addTo(s.section);
            }}><span>{s.name}</span></button>
          ))}
        </div>
      )}
    </Dropdown>
  );
}

/** The commanders' cards at the start of the deck's heading, or an empty outline until one is chosen. */
function Commanders({ actions, state, handlers }: { actions: Actions; state: EditorState; handlers: CardHandlers }) {
  // A collection's deck keeps the commander it was made for. It cannot be dragged out or changed
  const kept = !!state.collection;
  if (!state.commanders.length) {
    return <span class="card-outline cmd-card" title={t('lblWebEditorChooseCommanderHint')}>{t('lblCommander')}</span>;
  }
  return (
    <div class="cmd-cards">
      {state.commanders.map(c => (
        <div key={c.name} class={c.problem ? 'cmd-card bad' : 'cmd-card'} title={c.problem ?? undefined}>
          <div class="cmd-art" data-image={c.image} data-card={c.name} data-from="Commander" {...(kept ? {} : handlers(c.name, 'Commander', c.image, 1))}>
            <img alt={c.name} src={smallImage(imageUrl(c.image))} draggable={false} />
            <span class="cmd-tag">{t('lblCommander')}</span>
          </div>
          {!kept && <button class="link" onClick={() => actions.edit({ op: 'move', name: c.name, from: 'Commander', to: 'Main', count: 1 })}>{t('lblWebMenuChange')}</button>}
        </div>
      ))}
    </div>
  );
}

/** Each group in the card view is a pile, and a pile is as wide as the narrowest column .deck-cols allows. */
const PILE_WIDTH = 104;
const PILE_GAP = 10;
/** A pile this short is not split further. */
const SHORT_PILE = 4;

/** The groups as piles, filling the columns that fit across. The tallest group gets the next spare column, and its cards are shared out between its piles. */
function piles<G extends { cards: EditorCard[] }>(groups: G[], across: number): [G, EditorCard[], number][] {
  const split = groups.map(() => 1);
  for (let spare = across - groups.length; spare > 0; spare--) {
    const height = (i: number) => Math.ceil(groups[i].cards.length / split[i]);
    const tallest = groups.reduce((best, _, i) => (height(i) > height(best) ? i : best), 0);
    if (!groups.length || height(tallest) <= SHORT_PILE) break;
    split[tallest]++;
  }
  return groups.flatMap((g, i) => {
    const per = Math.ceil(g.cards.length / split[i]);
    return Array.from({ length: Math.ceil(g.cards.length / per) || 1 }, (_, part): [G, EditorCard[], number] => [g, g.cards.slice(part * per, (part + 1) * per), part]);
  });
}

/** Splits the groups into two columns of about equal height, keeping their order. A heading counts as two lines. */
function twoColumns<G extends { cards: unknown[] }>(groups: G[]): [G[], G[]] {
  const lines = (g: G) => g.cards.length + 2;
  const total = groups.reduce((n, g) => n + lines(g), 0);
  let split = 0;
  let shortest = Infinity;
  let left = 0;
  for (let i = 0; i <= groups.length; i++) {
    const taller = Math.max(left, total - left);
    if (taller < shortest) {
      shortest = taller;
      split = i;
    }
    if (i < groups.length) left += lines(groups[i]);
  }
  return [groups.slice(0, split), groups.slice(split)];
}

/** The mark on a card chosen for removal. A card with more copies than are chosen says how many are. */
function RemovalMark({ card, marked }: { card: EditorCard; marked?: number }) {
  if (!marked) return null;
  return <span class="rm-mark">{marked < card.count && <b>{marked}/{card.count}</b>}</span>;
}

/** One card in a section, drawn as its picture with the copy count on it. Cards in a column overlap so their names stay visible. */
function Stack({ card, zone, landed, handlers, takeOut, marked, mark }: {
  card: EditorCard; zone: 'Main' | 'Sideboard'; landed: boolean; handlers: CardHandlers; takeOut: () => void; marked?: number; mark?: () => void;
}) {
  return (
    <div class={`deck-stack${card.problem ? ' bad' : ''}${landed ? ' landed' : ''}${marked ? ' marked' : ''}`} data-image={card.image} data-card={card.name}
      data-from={zone} title={card.problem} {...handlers(card.name, zone, card.image, card.count)} onClick={mark} onDblClick={mark ? undefined : takeOut}>
      <img alt={card.name} src={smallImage(imageUrl(card.image))} draggable={false} />
      {card.count > 1 && <span class="deck-count">×{card.count}</span>}
      <RemovalMark card={card} marked={marked} />
    </div>
  );
}

function Line({ card, zone, landed, actions, handlers, mainOnly, takeOut, marked, mark }: {
  card: EditorCard; zone: 'Main' | 'Sideboard'; landed: boolean; actions: Actions; handlers: CardHandlers; mainOnly?: boolean; takeOut: () => void;
  marked?: number; mark?: () => void;
}) {
  const other: DeckSection = zone === 'Main' ? 'Sideboard' : 'Main';
  return (
    <div class={`dk-line ed-line${card.problem ? ' bad' : ''}${landed ? ' landed' : ''}${marked ? ' marked' : ''}`} data-image={card.image} data-card={card.name}
      data-from={zone} {...handlers(card.name, zone, card.image, card.count)} onClick={mark}
      // A double-click on one of the line's buttons counts only as two presses of that button
      onDblClick={e => { if (!mark && !(e.target as Element).closest('button')) takeOut(); }}>
      <span class="n">{card.count}</span>
      <span class="nm">{card.name}</span>
      {card.printings > 1 && <span class="prints">{t('lblWebEditorPrintings', card.printings)}</span>}
      {card.problem && <span class="flag">! {card.problem}</span>}
      <RemovalMark card={card} marked={marked} />
      <span class="cost"><SymbolText text={card.cost} /></span>
      {!mark && <span class="ra">
        <button aria-label={t('lblWebEditorOneFewer', card.name)} onClick={() => actions.edit({ op: 'remove', name: card.name, from: zone, count: 1 })}>&minus;</button>
        <button aria-label={t('lblWebEditorOneMore', card.name)} onClick={() => actions.edit({ op: 'add', name: card.name, to: zone, count: 1 })}>+</button>
        {!mainOnly && <button onClick={() => actions.edit({ op: 'move', name: card.name, from: zone, to: other, count: 1 })}>{other === 'Main' ? t('lblMain') : t('lblSide')}</button>}
      </span>}
    </div>
  );
}

const SHARES = ['W', 'U', 'B', 'R', 'G', 'C'];

/** Shows how a count splits among the colours, as one bar and a key of the colours present. Each key entry shows its letter, so no colour depends on hue alone. */
function Breakdown({ title, counts }: { title: string; counts: number[] }) {
  const total = counts.reduce((a, b) => a + b, 0);
  if (!total) return null;
  const parts = counts.map((n, i) => ({ n, letter: SHARES[i] })).filter(p => p.n > 0);
  return (
    <div class="breakdown">
      <h4>{title} <span>{total}</span></h4>
      <div class="share-bar">{parts.map(p => <i key={p.letter} data-colour={p.letter} style={{ flexGrow: p.n }} />)}</div>
      <div class="share-key">
        {parts.map(p => <span key={p.letter}><Pip letter={p.letter} />{p.n} <small>{Math.round((p.n / total) * 100)}%</small></span>)}
      </div>
    </div>
  );
}

const FIVE_BASICS = ['Plains', 'Island', 'Swamp', 'Mountain', 'Forest'];
/** More sets than this get a search box. */
const SEARCH_FROM = 8;

/** A set's five basics side by side, art only. A set is offered only when it has all five. */
function LandStrip({ code }: { code: string }) {
  return (
    <span class="land-strip">
      {FIVE_BASICS.map(l => <span key={l}><img loading="lazy" alt="" src={`${artUrl(`c:${l}|${code}|1`)}&auto=1`} onError={hideBroken} /></span>)}
    </span>
  );
}

/** Chooses the set new basic lands come from. Each set shows its five basics, so sets are told apart by their art. */
function LandSetPicker({ sets, chosen, choose }: { sets: Edition[]; chosen?: string | null; choose: (code: string) => void }) {
  const current = sets.find(s => s.code === chosen) ?? sets[0];
  const face = (
    <>
      <LandStrip code={current.code} />
      <span class="nm">{current.code}</span>
    </>
  );
  if (sets.length === 1) return <span class="land-set">{face}</span>;
  return (
    <Dropdown cls="menu-anchor land-set-anchor" button={(open, toggle) => (
      <button class="land-set" aria-label={`${t('lblWebEditorBasicLandsFrom')} ${current.name}`} aria-expanded={open} onClick={toggle}>
        {face}<span class="caret" aria-hidden="true">&#9662;</span>
      </button>
    )}>
      {close => <LandSetMenu sets={sets} current={current.code} choose={code => { close(); if (code !== current.code) choose(code); }} />}
    </Dropdown>
  );
}

/** The open land set menu. Its search starts empty each time it opens. */
function LandSetMenu({ sets, current, choose }: { sets: Edition[]; current: string; choose: (code: string) => void }) {
  const [query, setQuery] = useState('');
  const q = query.trim().toLowerCase();
  const shown = q ? sets.filter(s => s.name.toLowerCase().includes(q) || s.code.toLowerCase().includes(q)) : sets;
  return (
    <div class="land-set-menu" role="dialog" aria-label={t('lblWebEditorBasicLandsFrom')}>
      {sets.length > SEARCH_FROM && <input type="search" autoFocus placeholder={t('lblWebEditorSearchSets')} aria-label={t('lblWebEditorSearchSets')}
        value={query} onInput={e => setQuery(e.currentTarget.value)} />}
      <div class="land-set-grid" role="listbox">
        {shown.map(s => (
          <button key={s.code} class="set-tile" role="option" aria-selected={s.code === current} onClick={() => choose(s.code)}>
            <LandStrip code={s.code} />
            <span class="meta"><span>{s.name}</span><small>{s.code}</small></span>
          </button>
        ))}
        {!shown.length && <p class="none">{t('lblWebEditorNoSetsMatch', query.trim())}</p>}
      </div>
    </div>
  );
}

/** Cards dealt into a sample hand slide in from the left one after another; one drawn more slides in alone. */
function SampleHand({ hand, again, more, close }: { hand: EditorCard[]; again: () => void; more: () => void; close: () => void }) {
  const row = useRef<HTMLDivElement>(null);
  const shown = useRef<EditorCard[]>([]);
  useLayoutEffect(() => {
    const before = shown.current;
    shown.current = hand;
    if (reducedMotion()) return;
    const drawnOne = hand.length === before.length + 1 && before.every((c, i) => c === hand[i]);
    const from = drawnOne ? before.length : 0;
    ([...row.current!.children] as HTMLElement[]).slice(from).forEach((card, i) => card.animate(
      [{ transform: 'translateX(-48px) rotate(-6deg)', opacity: 0 }, { transform: 'none', opacity: 1 }],
      { duration: 320, delay: i * 70, easing: 'cubic-bezier(.215, .61, .355, 1)', fill: 'backwards' }));
  }, [hand]);
  return (
    <Backdrop dismiss={close}>
      <div class="dialog sample-hand">
        <h3>{tSentence('lblSampleHand')}</h3>
        <p class="hint">{t('lblWebEditorSampleHandHint')}</p>
        <div class="hand-cards" ref={row}>{hand.map((c, i) => <img key={i} alt={c.name} title={c.name} src={imageUrl(c.image)} />)}</div>
        <div class="actions">
          <button onClick={more}>{t('lblWebEditorDrawOneMore')}</button>
          <button onClick={again}>{t('lblWebEditorNewHand')}</button>
          <button class="primary" onClick={close}>{t('lblClose')}</button>
        </div>
      </div>
    </Backdrop>
  );
}

/** Each flagged card once, though it may be in more than one section. */
function flaggedOnce(cards: EditorCard[]): EditorCard[] {
  const seen = new Map<string, EditorCard>();
  for (const card of cards) if (card.problem && !seen.has(card.name)) seen.set(card.name, card);
  return [...seen.values()];
}

/**
 * A strip above the main deck that says why the deck is not legal. When the check flags cards it names them, and opens downwards into a sheet with a fix for each.
 * Otherwise it shows the engine's verdict, such as a deck that is too small.
 */
function Problems({ state, cards, open, setOpen, actions }: {
  state: EditorState; cards: EditorCard[]; open: boolean; setOpen: (open: boolean) => void; actions: Actions;
}) {
  const root = useRef<HTMLDivElement>(null);
  useDismiss(open, root, () => setOpen(false));
  const warn = <svg class="problems-warn" viewBox="0 0 16 16" aria-hidden="true"><path d="M8 1.5 15 14H1z" /><path d="M8 6v4M8 11.6v.4" /></svg>;
  const heading = <b>{tCap('lblWebLegalityNotLegalIn', state.cardPool ?? state.check)}</b>;
  if (!cards.length) {
    return <div class="problems"><p class="problems-bar">{warn}{heading}<span class="problems-names">{state.verdict}</span></p></div>;
  }
  const count = cards.length === 1 ? t('lblWebEditorProblemsOne') : t('lblWebEditorProblems', cards.length);
  return (
    <div ref={root} class={open ? 'problems open' : 'problems'}>
      <button class="problems-bar" aria-expanded={open} onClick={() => setOpen(!open)}>
        {warn}
        {heading}
        <span class="problems-names">{cards.map(c => c.name).join(', ')}</span>
        <span class="problems-toggle">{open ? `${t('lblWebStackHide')} \u25B4` : `${count} \u25BE`}</span>
      </button>
      {open && (
        <div class="problems-sheet">
          {cards.map(c => (
            <div key={c.name} class="problem">
              <img alt="" src={smallImage(imageUrl(c.image))} draggable={false} onError={hideBroken} />
              <span class="problem-name">{c.name}</span>
              <span class="problem-why">{c.most != null ? t('lblWebEditorTooManyCopies', c.problem!) : capitalised(c.problem!)}</span>
              <button class="small" onClick={() => actions.edit({ op: 'fix', name: c.name, count: 0 })}>
                {c.most != null ? t('lblWebEditorCutTo', c.most) : t('lblRemove')}
              </button>
            </div>
          ))}
        </div>
      )}
    </div>
  );
}

function capitalised(text: string): string {
  return text.charAt(0).toUpperCase() + text.slice(1);
}

function showProblems(): void {
  document.querySelector('.editor-page .ed-line.bad, .editor-page .deck-head .flag')?.scrollIntoView({ block: 'center', behavior: 'smooth' });
}

function storedGroup(): GroupBy {
  const saved = stored(GROUP_KEY);
  return saved === 'mv' || saved === 'colour' ? saved : 'type';
}
