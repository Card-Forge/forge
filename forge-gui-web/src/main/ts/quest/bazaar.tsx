import { useEffect, useRef, useState } from 'preact/hooks';
import { balance, flyShares, holdBalance, pulseBalance } from '../campaign/campaign';
import { PricedButton } from '../campaign/trade';
import { Backdrop } from '../dialog';
import { imageUrl, skinIconUrl, hideBroken } from '../images';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { QuestItemRow } from '../protocol';
import { SymbolText } from '../symbols';
import { formatNumber, t } from '../text';
import { CREDITS, LIFE, Price } from './credits';

/** The most levels drawn as squares. An item with more levels shows its level in words only. */
const MOST_SQUARES = 6;

/** The coins a sale's credits fly to the bar in. */
const SHARES = 5;

function Item({ item, stall, credits, life, actions }: { item: QuestItemRow; stall: string; credits: number; life: number; actions: Actions }) {
  const [asking, setAsking] = useState(false);
  const owned = item.level > 0;
  const maxed = item.level >= item.maxLevel;
  const next = maxed ? null : item.next;
  const short = item.pays < 0 && !maxed && item.price > credits ? t('lblWebQuestCreditsShort', formatNumber(item.price - credits)) : null;
  const buy = () => actions.questBuy(stall, item.name);
  const card = useRef<HTMLElement>(null);
  // A sale's credits fly from the Sell button to the bar, which counts them as they land, and the life it cost leaves with a dimmed pulse
  const sell = () => {
    const rect = card.current?.querySelector('.qu-item-foot button')?.getBoundingClientRect();
    if (rect && item.pays > 0) {
      const land = holdBalance(CREDITS, credits, SHARES);
      flyShares(rect, item.pays, SHARES, CREDITS, share => {
        land(share);
        pulseBalance(CREDITS, true);
      });
    }
    pulseBalance(LIFE, false);
    buy();
  };
  return (
    <article class="qu-item" ref={card}>
      <span class="qu-item-pic">
        {item.card ? <img alt="" src={imageUrl(item.card)} onError={hideBroken} />
          : item.icon ? <img alt="" src={skinIconUrl(item.icon)} /> : null}
      </span>
      <div class="qu-item-t">
        <b>{item.name}</b>
        <p>{item.now && owned ? t('lblWebQuestOwnedPet') : item.description}</p>
        {item.now && (!owned ? next && <p class="qu-item-stats"><span class="k">{t('lblWebQuestYouGet')}</span><SymbolText text={next} /> {item.name}</p>
          : <p class="qu-item-stats">
            {next && <span class="k">{t('lblWebQuestNow')}</span>}<SymbolText text={item.now} />
            {next && <><span class="arrow">→</span><span class="k">{t('lblNext')}</span><SymbolText text={next} /></>}
          </p>)}
        {item.upgrade && <p class="qu-item-next">{item.upgrade}</p>}
        {short && <p class="qu-item-why">{short}</p>}
        <div class="qu-item-foot">
          {item.maxLevel > 1 && <>
            {item.maxLevel <= MOST_SQUARES && <span class="camp-owned">{Array.from({ length: item.maxLevel }, (_, i) => <i key={i} class={i < item.level ? 'on' : undefined} />)}</span>}
            <span class="muted">{t('lblWebQuestLevelOf', item.level, item.maxLevel)}</span>
          </>}
          <span class="sp" />
          {maxed ? item.maxLevel === 1 && <span class="muted">{t('lblOwned')}</span>
            : item.pays >= 0 ? <PricedButton plain label={t('lblSell')} icon={CREDITS} iconLabel={t('lblCredits')} size={16} cost={item.pays} have={item.pays}
              disabled={item.pays === 0} onClick={() => setAsking(true)} />
            : <PricedButton label={t(owned && item.maxLevel > 1 ? 'lblRogueUpgrade' : 'lblBuy')} icon={CREDITS} iconLabel={t('lblCredits')} size={16}
              cost={item.price} have={credits} onClick={buy} />}
        </div>
      </div>
      {asking && (
        <Backdrop dismiss={() => setAsking(false)}>
          <div class="dialog camp-exile">
            <h3>{t('lblWebQuestSellTitle', item.name)}</h3>
            <p class="camp-exile-total">{t('lblWebQuestYouGet')} <Price n={item.pays} /></p>
            <p>{t('lblWebQuestFleshLife', life, life - 1)}</p>
            <div class="actions">
              <button onClick={() => setAsking(false)}>{t('lblCancel')}</button>
              <button class="primary" onClick={() => { setAsking(false); sell(); }}>{t('lblSell')}</button>
            </div>
          </div>
        </Backdrop>
      )}
    </article>
  );
}

export function Bazaar({ model, actions }: { model: Model; actions: Actions }) {
  const bazaar = model.questBazaar;
  useEffect(() => { actions.questStall(null); }, []);
  if (!bazaar) return <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>;
  const stall = bazaar.stalls.find(s => s.name === bazaar.stall);
  const credits = balance(model.campaignBar, CREDITS);
  const life = balance(model.campaignBar, LIFE);
  return (
    <div class="qu-bazaar">
      <nav class="qu-stalls">
        <span class="camp-kicker">{t('lblBazaar')}</span>
        {bazaar.stalls.map(s => (
          <button key={s.name} class="qu-stall" aria-pressed={s.name === bazaar.stall} onClick={() => actions.questStall(s.name)}>
            <img alt="" src={skinIconUrl(s.icon)} />
            <span><b>{s.displayName}</b><span class="muted">{s.name}</span></span>
          </button>
        ))}
      </nav>
      {stall && (
        <section class="qu-stall-page">
          <header class="qu-stall-head">
            <img alt="" src={skinIconUrl(stall.icon)} />
            <div><span class="camp-kicker">{stall.name}</span><h2>{stall.displayName}</h2><p>{stall.fluff}</p></div>
          </header>
          <div class="qu-items">
            {bazaar.items.map(item => <Item key={item.name} item={item} stall={stall.name} credits={credits} life={life} actions={actions} />)}
          </div>
        </section>
      )}
    </div>
  );
}
