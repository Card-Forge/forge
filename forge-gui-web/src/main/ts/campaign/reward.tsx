// The reward is already in the save and the server sets its steps. This file only shows the steps and tells the bar what is not shown yet

import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks';
import { skinIconUrl, imageUrl } from '../images';
import { mountPack, type Pack } from './rewardpack';
import { mountWheel, spotFor, type Wheel } from './rewardwheel';
import { pendingAmounts } from './rewardpending';
import type { ChaosWheelOutcome, RewardStep } from '../protocol';
import { t, formatNumber } from '../text';
import { byId } from '../dom';
import { Backdrop } from '../dialog';
import { boundKeys } from '../settings';
import { keyName } from '../keys';
import { flyShards, type RevealProps } from './campaign';

export const wheelLabels = (): Record<ChaosWheelOutcome, string> => ({
  CHAOS: t('lblChaos'), BOOSTER: t('lblWebCampaignWheelBooster'), DOUBLE_BOOSTER: t('lblWebCampaignWheelBoosters'),
  SHARDS: t('lblWebCampaignWheelShards'), DOUBLE_SHARDS: t('lblWebCampaignWheelDoubleShards'), PLANESWALK: t('lblWebCampaignWheelEmblems'),
});

/** A step with nothing of its own to show. The packs before it have already shown the shards their duplicates became. */
const silent = (step: RewardStep): boolean => step.kind === 'DUPLICATE_SHARDS';

export function Reveal({ reward, onOwed, done }: RevealProps) {
  const steps = reward.steps;
  // A first conquest's emblems are shown above the wheel that follows, so the two steps are shown as one
  const first = steps[0]?.kind === 'CONQUER_EMBLEMS' && steps[1]?.kind === 'WHEEL' ? 1 : 0;
  const [at, setAt] = useState(first);
  /** The shards from the current pack's duplicates that have reached the bar. */
  const [released, setReleased] = useState(0);
  const [zoom, setZoom] = useState<string | null>(null);
  const finished = useRef(false);
  const step = steps[at];

  const next = () => {
    let i = at + 1;
    while (i < steps.length && silent(steps[i])) i++;
    setReleased(0);
    setAt(i);
    // Tell the server at once, not after the next paint. A reload in between would be sent the same reward again
    if (i >= steps.length) finish();
  };
  const finish = () => {
    if (!finished.current) {
      finished.current = true;
      done();
    }
  };
  // A reward with nothing to show ends as soon as it arrives
  useEffect(() => { if (at >= steps.length) finish(); }, []);
  // Every card the reward shows is loaded now, so each card has its picture by the time a pack lets it out
  useEffect(() => { for (const s of steps) for (const c of s.cards ?? []) new Image().src = imageUrl(c.image); }, []);
  // The dock is outside the campaign page, so the reveal makes the dock inert itself while the reveal is open
  useEffect(() => {
    const dock = byId('dock');
    dock.inert = true;
    return () => { dock.inert = false; };
  }, []);

  // The current step's amount counts as shown. A pack is the exception, because its shards are added card by card
  const packShards = step?.kind === 'BOOSTER' ? (step.cards ?? []).reduce((sum, c) => sum + c.shards, 0) : 0;
  const owed = pendingAmounts(steps, at + 1);
  if (step?.kind === 'BOOSTER' && step.icon) owed[step.icon] = (owed[step.icon] ?? 0) + packShards - released;
  // Runs before the first paint. Otherwise the bar would show, for one frame, everything the reveal is about to give
  useLayoutEffect(() => onOwed(owed), [JSON.stringify(owed)]);

  if (!step) return null;
  return (
    <Backdrop cls="camp-reveal">
      {step.kind === 'WHEEL' && <WheelStop key={at} step={step} emblem={first === 1 && at === 1 ? steps[0].amount : 0} next={next} />}
      {step.kind === 'BOOSTER' && <PackStop key={at} step={step} release={n => setReleased(r => r + n)} next={next} />}
      {step.kind === 'CONQUER_EMBLEMS' && <Gift icon="IMG_PW_BADGE_COMMON" amount={step.amount} title={t('lblWebConquestFirstConquest')} button={t('lblGreat')} next={next} />}
      {step.kind === 'SHARDS' && <Gift icon="IMG_AETHER_SHARD" amount={step.amount} title={t('lblReceivedAetherShards')} button={t('lblGreat')} next={next} />}
      {step.kind === 'EMBLEMS' && <Gift icon="IMG_PW_BADGE_COMMON" amount={step.amount} title={t('lblReceivedBonusPlaneswalkEmblems')} button={t('lblGreat')} next={next} />}
      {step.kind === 'ALL_PLANES_UNLOCKED' && <Gift icon="IMG_PW_BADGE_COMMON" title={t('lblAllPlanesUnlocked')} text={t('lblAllPlanesUnlockedNotify')} button={t('lblOK')} next={next} />}
      {step.kind === 'CHAOS_BATTLE' && <Gift icon="IMG_MULTIVERSE" title={t('lblChaosApproaching')} text={t('lblWebCampaignNoRefusal')} button={t('lblOK')} next={next} />}
      {step.kind === 'REGION_COMMANDER' && <CardsStop key={at} step={step} zoom={setZoom} next={next} />}
      {zoom && <div class="backdrop camp-zoom-layer" onClick={e => { e.stopPropagation(); setZoom(null); }}><img class="camp-zoom" alt="" src={imageUrl(zoom)} /></div>}
    </Backdrop>
  );
}

/** Runs the step's default button when the OK key is pressed, as the wheel's spin does. null turns the key off. */
function useOkKey(run: (() => void) | null): string {
  const key = boundKeys().ok;
  useEffect(() => {
    if (!run) return;
    const onKey = (e: KeyboardEvent) => {
      // A held key would run through every step. A zoomed card takes the key first
      if (e.key !== key || e.repeat || e.ctrlKey || e.altKey || e.metaKey || e.target instanceof HTMLInputElement || document.querySelector('.camp-zoom-layer')) return;
      // Space would also press a focused button, so the button is not pressed twice
      e.preventDefault();
      run();
    };
    addEventListener('keydown', onKey);
    return () => removeEventListener('keydown', onKey);
  }, [run, key]);
  return keyName(key);
}

/** One of the wheel's simple outcomes, or a notice, shown as a small dialog with one layout. */
function Gift({ icon, amount, title, text, button, next }: {
  icon: string; amount?: number; title: string; text?: string; button: string; next: () => void;
}) {
  return (
    <div class="dialog camp-gift">
      <h3>{title}</h3>
      <div class="camp-gift-what"><img alt="" src={skinIconUrl(icon)} />{amount !== undefined && <b>{formatNumber(amount)}</b>}</div>
      {text && <p>{text}</p>}
      <button class="primary" onClick={next}>{button} <kbd>{useOkKey(next)}</kbd></button>
    </div>
  );
}

function CardsStop({ step, zoom, next }: { step: RewardStep; zoom: (image: string) => void; next: () => void }) {
  const cards = step.cards ?? [];
  const duplicates = cards.reduce((sum, c) => sum + c.shards, 0);
  // Few cards are drawn large. The rows and columns let the stylesheet size the cards to fit the screen
  const rows = cards.length <= 5 ? 1 : cards.length <= 12 ? 2 : 3;
  return (
    <div class="camp-pack-stop">
      <h3>{step.title}</h3>
      <div class="camp-cards" style={{ '--rows': rows, '--cols': Math.ceil(cards.length / rows) }}>
        {cards.map((c, i) => (
          <button key={i} class="camp-cards-card" aria-label={c.name} data-image={c.image} onClick={() => zoom(c.image)}><img alt={c.name} src={imageUrl(c.image)} /></button>
        ))}
      </div>
      <div class="camp-reveal-foot">
        {duplicates > 0 && (
          <DuplicateShards n={duplicates} />
        )}
        <button class="primary camp-big" onClick={next}>{t('lblOK')} <kbd>{useOkKey(next)}</kbd></button>
      </div>
    </div>
  );
}

function WheelStop({ step, emblem, next }: { step: RewardStep; emblem: number; next: () => void }) {
  const host = useRef<HTMLDivElement>(null);
  const wheel = useRef<Wheel | null>(null);
  const spot = useRef(spotFor(step.outcome!));
  const [phase, setPhase] = useState<'ready' | 'spinning' | 'stopped'>('ready');
  useEffect(() => { wheel.current = mountWheel(host.current!, wheelLabels()); }, []);
  const spin = () => {
    setPhase('spinning');
    void wheel.current!.spin(spot.current).then(() => setPhase('stopped'));
  };
  const key = useOkKey(phase === 'ready' ? spin : phase === 'stopped' ? next : null);
  return (
    <div class="camp-wheel-stop">
      {emblem > 0 && <p class="camp-wheel-first"><img alt="" src={skinIconUrl('IMG_PW_BADGE_COMMON')} />{t('lblWebConquestFirstConquest')}</p>}
      <div class="camp-wheel-host" ref={host} />
      {/* The name fades in under the dial once it stops (campaign.css) */}
      <p class="camp-wheel-name">{phase === 'stopped' ? wheelLabels()[step.outcome!] : ''}</p>
      <div class="camp-reveal-foot">
        {phase === 'stopped'
          ? <button class="primary camp-big" onClick={next}>{t('lblGreat')} <kbd>{key}</kbd></button>
          : <button class="primary camp-big" disabled={phase === 'spinning'} onClick={spin}>{t('lblWebCampaignSpin')} <kbd>{key}</kbd></button>}
      </div>
    </div>
  );
}

function PackStop({ step, release, next }: { step: RewardStep; release: (shards: number) => void; next: () => void }) {
  const host = useRef<HTMLDivElement>(null);
  const pack = useRef<Pack | null>(null);
  const [phase, setPhase] = useState<'sealed' | 'opening' | 'shown'>('sealed');
  // Shards still in flight when the pack closes are already counted. They must not count toward the next pack
  const here = useRef(true);
  useEffect(() => () => { here.current = false; }, []);
  const cards = step.cards ?? [];
  const duplicates = cards.reduce((sum, c) => sum + c.shards, 0);
  useEffect(() => {
    pack.current = mountPack(host.current!, {
      name: step.chaos ? t('lblChaos') : step.pack ?? '', sub: step.chaos ? step.pack ?? '' : t('lblBoosterPack'),
      art: step.chaos ? null : step.art ?? null, chaos: step.chaos, cards, hint: t('lblWebCampaignClickToOpen'),
    }, {
      flipped: (card, rect) => { if (card.shards) flyShards(rect, () => { if (here.current) release(card.shards); }, 'IMG_AETHER_SHARD'); },
      opening: () => setPhase('opening'),
      shown: () => setPhase('shown'),
    });
  }, []);
  const key = useOkKey(phase === 'shown' ? next : null);
  const title = step.total > 1 ? t('lblReceivedBoosterPackNOfTotal', step.number, step.total).replace('\n', ' ') : t('lblReceivedBoosterPack');
  return (
    // A click anywhere while the cards are moving or flipping shows them all at once
    <div class="camp-pack-stop" onClick={() => { if (phase === 'opening') pack.current?.finish(); }}>
      <h3>{title}</h3>
      {step.pack && !step.chaos && <p class="camp-pack-name">{step.pack}</p>}
      <div class="camp-pack-host" ref={host} />
      <div class="camp-reveal-foot">
        {phase === 'shown' && duplicates > 0 && (
          <DuplicateShards n={duplicates} />
        )}
        {phase === 'shown'
          ? <button class="primary camp-big" onClick={e => { e.stopPropagation(); next(); }}>{t('lblOK')} <kbd>{key}</kbd></button>
          : <button onClick={e => { e.stopPropagation(); pack.current?.finish(); }}>{t('lblSkip')}</button>}
      </div>
    </div>
  );
}

/** The shards paid for the duplicates among a reward's cards. */
function DuplicateShards({ n }: { n: number }) {
  return <span class="camp-dup-line">{t('lblReceivedAetherShardsForDuplicateCards')}<img alt="" src={skinIconUrl('IMG_AETHER_SHARD')} /><b>{formatNumber(n)}</b></span>;
}
