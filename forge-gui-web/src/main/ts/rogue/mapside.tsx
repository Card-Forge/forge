// The panel of the node chosen on the map, with the buttons that enter it and reroll its plane. On a phone it is a bar under the trail,
// and a sheet that opens from the bar

import { useState } from 'preact/hooks';
import { SidePanel, explained } from '../campaign/campaign';
import { artUrl, hideBroken, imageUrl } from '../images';
import { avatarUrl } from '../avatarsleeves';
import { changeUi } from '../ui';
import { t } from '../text';
import { Sprite, barGlyph, glyph, ringClass, sealGlyph } from './kit';
import { enterable, explains, mapLocked, shownNode, sideIcon } from './map';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { MapNode, RogueMap } from '../protocol';


/**
 * What the buttons under the panel do with the node shown. Only the current node is entered, and only its plane rerolled.
 * A folded question disables both. why says why the plane cannot be rerolled, written out because a touch screen shows no tooltip.
 */
function useNode(model: Model, actions: Actions) {
  const map = model.rogueMap!;
  const snapshot = model.rogueHome!.snapshot;
  const n = shownNode(map);
  const current = n.index === map.selected && enterable(n);
  const locked = mapLocked(model);
  const reroll = current && n.kind === 'PLANEBOUND' && map.rerolls > 0 ? () => actions.rogueReroll(snapshot, n.index) : undefined;
  return {
    map, n, reroll,
    enter: current && !locked ? () => actions.rogueEnter(snapshot, n.index) : undefined,
    rerollOff: locked || !!map.rerollReason,
    why: reroll && map.rerollReason,
  };
}

function Chips({ map, n, cls }: { map: RogueMap; n: MapNode; cls: string }) {
  const chip = (c: string) => (cls ? `${cls} ${c}`.trim() : undefined);
  return <>
    <span class={chip('')}>{glyph('heart')}{` ${t('lblNLife', n.life)}`}</span>
    {n.elite && <span class={chip('brass')}>{glyph('star')}{` ${t('lblElite')}`}</span>}
    {n.boss && <span class={chip('brass')}>{glyph('crown')}{` ${t('lblRogueBoss')}`}</span>}
    {n.wrathful > 0 && <span class={chip('')} {...explains(map.terms.WRATHFUL)}>{glyph('flame')}{` ${map.terms.WRATHFUL?.text}`}</span>}
    {n.cursed > 0 && <span class={chip('')} {...explains(map.terms.CURSED)}>{glyph('curse')}{` ${map.terms.CURSED?.text}`}</span>}
  </>;
}

/** Gold and Echoes of the node's kind, and the card reward every plane but the boss's gives. */
function Loot({ map, n }: { map: RogueMap; n: MapNode }) {
  return <>
    {n.gold > 0 && <span {...explains(map.terms.GOLD)}><Sprite k="coin" />{n.gold}</span>}
    <span {...explains(map.terms.ECHOES)}><Sprite k="shards" />{n.echoes}</span>
    {!n.boss && <span {...explains(map.terms.CARD_REWARD)}>{glyph('deck')}{` ${map.terms.CARD_REWARD?.text}`}</span>}
    {!n.boss && <span>{glyph('star')}{` ${t('lblMythic')}`}</span>}
  </>;
}

const paragraphs = (text?: string) => (text ?? '').split('\n').filter(Boolean);

/** The commander's panel above the node's, as Adventure stacks the player's panel: face, name, the run's balances, and the deck's size. */
function Commander({ model, zoom }: { model: Model; zoom: (image: string) => void }) {
  const run = model.rogueHome!.run!;
  const bar = model.rogueMap!.bar.bar;
  return (
    <div class="kit-cmd">
      <div class="kc-top">
        <button class="kc-face" aria-label={run.commander} data-image={run.image} style={{ backgroundImage: `url("${artUrl(run.image)}")` }} onClick={() => zoom(run.image)} />
        <div class="kc-id"><b>{bar.name}</b>{bar.line && <span {...explained(bar.line, model.rogueMap!.bar.tip)}>{bar.line}</span>}</div>
      </div>
      <div class="kc-stats">
        {bar.balances.map(b => <span key={b.icon} class="kc-stat" title={b.term ? undefined : b.label} {...explained(b.label, b.term)}>{b.glyph && barGlyph(b.glyph, 32)}<b>{b.text ?? b.amount}</b></span>)}
      </div>
      <div class="kc-deck">
        <span>{`${t('lblDeck')}: ${t('lblWebNCards', run.cards)}`}</span>
      </div>
    </div>
  );
}

export function MapSide({ model, actions }: { model: Model; actions: Actions }) {
  const [zoom, setZoom] = useState<string | null>(null);
  const { map, n, enter, reroll, rerollOff, why } = useNode(model, actions);
  const run = model.rogueHome?.run;
  const top = run && <Commander model={model} zoom={setZoom} />;
  const foot = <>
    {reroll && <button disabled={rerollOff} title={map.rerollReason} onClick={reroll}>{glyph('reroll')}{` ${t('lblRogueRerollPlaneCount', map.rerolls)}`}</button>}
    <button class="primary rg-go" disabled={!enter} onClick={enter}>{n.enter}</button>
  </>;
  if (n.kind !== 'PLANEBOUND') {
    return (
      <SidePanel kicker={t('lblWebRogueSideNode')} title={n.name} noArt zoom={zoom} setZoom={setZoom} foot={foot} top={top}>
        <div class="rg-face" style={{ padding: '14px 0 6px' }}><span class={`pic icon${ringClass(sideIcon(n.kind))}`} style={{ width: '128px', height: '128px', fontSize: '58px' }}>{sealGlyph(sideIcon(n.kind), 64)}</span></div>
        <div class="rg-sec"><p>{n.text}</p></div>
      </SidePanel>
    );
  }
  const reward = <div class="rg-sec"><h4>{t('lblWebConquestReward')}</h4><div class="rg-loot"><Loot map={map} n={n} /></div>{why && <p>{why}</p>}</div>;
  if (n.faceDown) {
    return (
      <SidePanel title="???" face={<Portrait n={n} />} subtitle={<span class="rg-plane-name">???</span>} noArt zoom={zoom} setZoom={setZoom} foot={foot} top={top}>
        <div class="camp-chips"><Chips map={map} n={n} cls="camp-chip" /></div>
        {map.hidden && <div class="rg-lock">{glyph('wound')}<span>{map.hidden}</span></div>}
        {reward}
      </SidePanel>
    );
  }
  return (
    <SidePanel title={n.name} face={<Portrait n={n} />} subtitle={<PlaneName n={n} />} noArt zoom={zoom} setZoom={setZoom} foot={foot} top={top}>
      <PlaneStrip n={n} />
      <div class="camp-chips"><Chips map={map} n={n} cls="camp-chip" /></div>
      <div class="rg-sec">{paragraphs(n.text).map((p, i) => <p key={i}>{p}</p>)}</div>
      {reward}
    </SidePanel>
  );
}

/** The planebound's own portrait beside its name, as mobile draws it, or the unknown face for a face-down plane. */
function Portrait({ n }: { n: MapNode }) {
  return n.avatar == null ? null : <span class="rg-pb-face" style={{ backgroundImage: `url("${avatarUrl(n.avatar)}")` }} />;
}

/** A strip of the plane's art, which mobile draws at the top of the panel, and which previews the plane's card. */
function PlaneStrip({ n }: { n: MapNode }) {
  return n.planeImage ? <span class="rg-plane strip" data-sideways=""><img onError={hideBroken} alt={n.plane} data-image={n.planeImage} src={imageUrl(n.planeImage)} /></span> : null;
}

/** The plane's name under the planebound's, as mobile writes it; it previews the plane's card. */
function PlaneName({ n }: { n: MapNode }) {
  return <span class="rg-plane-name rg-cn" data-image={n.planeImage ?? undefined} data-sideways="">{n.plane}</span>;
}

/** The phone's bar under the trail: the node shown, Enter, the sheet of its plane, and the reroll. */
export function SheetBar({ model, actions }: { model: Model; actions: Actions }) {
  const { map, n, enter, reroll, rerollOff, why } = useNode(model, actions);
  const plane = n.kind === 'PLANEBOUND';
  const line = plane ? [n.plane ?? '???', `♥ ${n.life}`, n.elite && t('lblElite'), n.boss && t('lblRogueBoss'),
    n.wrathful > 0 && map.terms.WRATHFUL?.text, n.cursed > 0 && map.terms.CURSED?.text].filter(Boolean).join(' · ') : n.text;
  return (
    <div class="rg-sheetbar">
      <div class="top">
        {n.art && <i style={{ backgroundImage: `url("${artUrl(n.art)}")` }} />}
        <div class="t"><b>{n.faceDown ? '???' : n.name}</b><span>{line}</span></div>
      </div>
      <div class="go">
        <button class="primary" disabled={!enter} onClick={enter}>{n.enter}</button>
        {plane && <button onClick={() => changeUi(u => { u.rogueSheet = true; })}>{t('lblPlane')}</button>}
        {reroll && <button disabled={rerollOff} title={map.rerollReason} aria-label={t('lblRogueRerollPlane')} onClick={reroll}>{glyph('reroll')}{` ${map.rerolls}`}</button>}
      </div>
      {why && <small class="rg-why">{why}</small>}
    </div>
  );
}

/** The phone's sheet of the plane shown: its planebound, plane, text and reward. */
export function PlaneSheet({ model, actions }: { model: Model; actions: Actions }) {
  const { map, n, enter, reroll, rerollOff, why } = useNode(model, actions);
  const close = () => changeUi(u => { u.rogueSheet = false; });
  return (
    <div class="rg-psheet" onClick={e => { if (e.target === e.currentTarget) close(); }}>
      <div class="box">
        <i class="grab" />
        <div class="bd">
          <PlaneStrip n={n} />
          <div class="camp-titled"><Portrait n={n} /><div><h3>{n.faceDown ? '???' : n.name}</h3>{n.faceDown ? <span class="rg-plane-name">???</span> : <PlaneName n={n} />}</div></div>
          <div class="ln"><Chips map={map} n={n} cls="" /></div>
          {n.faceDown && map.hidden && <p>{map.hidden}</p>}
          {paragraphs(n.text).map((p, i) => <p key={i}>{p}</p>)}
          <div class="camp-kicker">{t('lblWebConquestReward')}</div>
          <div class="ln"><Loot map={map} n={n} /></div>
          {why && <small class="rg-why">{why}</small>}
        </div>
        <div class="ft2">
          {reroll && <button disabled={rerollOff} title={map.rerollReason} onClick={reroll}>{glyph('reroll')}{` ${t('lblRogueRerollPlane')}`}</button>}
          <button class="primary" disabled={!enter} onClick={() => { close(); enter?.(); }}>{n.enter}</button>
        </div>
      </div>
    </div>
  );
}
