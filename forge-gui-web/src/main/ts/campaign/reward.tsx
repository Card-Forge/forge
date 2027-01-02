// The reward is already in the save and the server sets its steps. This file only shows the steps and tells the bar what is not shown yet

import type { ComponentChildren, FunctionComponent } from 'preact';
import { useEffect, useLayoutEffect, useRef, useState } from 'preact/hooks';
import { skinIconUrl, imageUrl } from '../images';
import { mountPack, type Pack } from './rewardpack';
import { artUrl } from '../sleeves';
import type { PackPrint } from '../boosterprint';
import { pendingAmounts } from './rewardpending';
import type { RewardStep } from '../protocol';
import { t, formatNumber } from '../text';
import { byId, easeOut, reducedMotion } from '../dom';
import { Backdrop } from '../dialog';
import { useOkKey } from '../hooks';
import { flyCoin, flyShares, pulseBalance, shareOf, type RevealProps } from './campaign';

/** What draws one kind of step. release adds an amount to the bar as it is shown, for a step that does not pay all at once. */
export interface StopProps {
  step: RewardStep;
  release: (n: number) => void;
  zoom: (image: string) => void;
  next: () => void;
  /** Says what the step's duplicate cards were turned into. */
  duplicates?: (amount: number) => ComponentChildren;
}

type Stops = Partial<Record<RewardStep['kind'], FunctionComponent<StopProps>>>;

/** What a mode adds to the reveal: the stops for its own kinds of step, and the line for duplicate cards. */
interface ModeStops {
  stops?: Stops;
  duplicates?: StopProps['duplicates'];
}

const STOPS: Stops = { AMOUNT: Notice, MESSAGE: Notice, CARDS: CardsStop, LOST_CARDS: CardsStop, BOOSTER: PackStop };

const paidByCards = (step: RewardStep): number => (step.cards ?? []).reduce((sum, c) => sum + c.paid, 0);

export function Reveal({ reward, onOwed, done, stops, duplicates }: RevealProps & ModeStops) {
  const steps = reward.steps;
  const [at, setAt] = useState(0);
  /** How much of the current step has reached the bar, for a step that pays bit by bit. */
  const [released, setReleased] = useState(0);
  const [zoom, setZoom] = useState<string | null>(null);
  const finished = useRef(false);
  const step = steps[at];

  const next = () => {
    setReleased(0);
    setAt(at + 1);
    // Tell the server at once, not after the next paint. A reload in between would be sent the same reward again
    if (at + 1 >= steps.length) finish();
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

  // The current step's amount counts as shown. A pack pays card by card, and a message once its lines have counted up
  const owed = pendingAmounts(steps, at + 1);
  const pays = step?.pack ? step.icon : step?.message?.balance;
  if (step && pays) owed[pays] = (owed[pays] ?? 0) + (step.pack ? paidByCards(step) : step.amount) - released;
  // Runs before the first paint. Otherwise the bar would show, for one frame, everything the reveal is about to give
  useLayoutEffect(() => onOwed(owed), [JSON.stringify(owed)]);

  const Stop = step && (stops?.[step.kind] ?? STOPS[step.kind]);
  if (!Stop) return null;
  return (
    <Backdrop cls="camp-reveal">
      <Stop key={at} step={step} release={n => setReleased(r => r + n)} zoom={setZoom} next={next} duplicates={duplicates} />
      {zoom && <div class="backdrop camp-zoom-layer" onClick={e => { e.stopPropagation(); setZoom(null); }}><img class="camp-zoom" alt="" src={imageUrl(zoom)} /></div>}
    </Backdrop>
  );
}

/** When a breakdown's first line appears, and the time between lines. The stylesheet staggers the lines by the same times. */
const LINE_START_MS = 300;
const LINE_GAP_MS = 250;
const COUNT_MS = 380;

/** An amount that counts up from zero after a delay. */
function CountUp({ n, delay }: { n: number; delay: number }) {
  const [shown, setShown] = useState(reducedMotion() ? n : 0);
  useEffect(() => {
    if (reducedMotion()) return;
    let frame = 0;
    const timer = setTimeout(() => {
      const start = performance.now();
      const step = (now: number) => {
        const k = Math.min(1, (now - start) / COUNT_MS);
        setShown(Math.round(n * easeOut(k)));
        if (k < 1) frame = requestAnimationFrame(step);
      };
      frame = requestAnimationFrame(step);
    }, delay);
    return () => { clearTimeout(timer); cancelAnimationFrame(frame); };
  }, []);
  return <>{shown}</>;
}

/**
 * An amount or a message, shown as a small dialog with one layout. Several lines are a breakdown, and one is the message's text.
 * Once the lines have counted up, coins carry what a message paid from the last line to the bar.
 */
function Notice({ step: { icon, amount, title, message }, release, next }: StopProps) {
  const root = useRef<HTMLDivElement>(null);
  const lines = message?.lines ?? [];
  const balance = message?.balance;
  const tally = lines.length > 1;
  useEffect(() => {
    if (!balance) return;
    let here = true;
    const land = (n: number) => {
      if (!here) return;
      release(n);
      pulseBalance(balance, amount > 0);
    };
    const shares = Math.max(3, Math.min(8, Math.round(Math.abs(amount) / 10)));
    // A gain flies from the total once the lines have counted up. A loss leaves the balance in steps, with no coins
    const timers = [window.setTimeout(() => {
      const source = root.current?.querySelector('li:last-child') ?? root.current;
      if (amount > 0 && source) timers.push(...flyShares(source.getBoundingClientRect(), amount, shares, balance, land));
      else for (let c = 0; c < shares; c++) timers.push(window.setTimeout(() => land(shareOf(amount, shares, c)), c * 140));
    }, amount > 0 ? LINE_START_MS + (tally ? lines.length : 0) * LINE_GAP_MS + COUNT_MS : LINE_START_MS * 2)];
    return () => { here = false; timers.forEach(clearTimeout); };
  }, []);
  const gain = !message;
  return (
    <div class={tally ? 'dialog camp-gift tally' : 'dialog camp-gift'} ref={root}>
      <h3>{title}</h3>
      {icon && <div class="camp-gift-what"><img alt="" src={skinIconUrl(icon)} />{gain && <b>{formatNumber(amount)}</b>}</div>}
      {lines.length === 1 && <p>{lines[0].text}</p>}
      {tally && (
        <ul class="camp-gift-lines">
          {lines.map((line, i) => (
            <li key={i} style={{ '--i': i }}>
              <span>{line.text}</span>{line.amount !== undefined && <b><CountUp n={line.amount} delay={LINE_START_MS + i * LINE_GAP_MS} /></b>}
            </li>
          ))}
        </ul>
      )}
      <button class="primary" onClick={next}>{t(gain ? 'lblGreat' : 'lblOK')} <kbd>{useOkKey(next)}</kbd></button>
    </div>
  );
}

function CardsStop({ step, zoom, next, duplicates }: StopProps) {
  const cards = step.cards ?? [];
  const paid = paidByCards(step);
  // Few cards are drawn large. The rows and columns let the stylesheet size the cards to fit the screen
  const rows = cards.length <= 5 ? 1 : cards.length <= 12 ? 2 : 3;
  return (
    <div class="camp-pack-stop">
      <h3>{step.title}</h3>
      <div class={step.kind === 'LOST_CARDS' ? 'camp-cards lost' : 'camp-cards'} style={{ '--rows': rows, '--cols': Math.ceil(cards.length / rows) }}>
        {cards.map((c, i) => (
          <button key={i} class="camp-cards-card" aria-label={c.name} data-image={c.image} onClick={() => zoom(c.image)}><img alt={c.name} src={imageUrl(c.image)} /></button>
        ))}
      </div>
      <div class="camp-reveal-foot">
        {paid > 0 && duplicates?.(paid)}
        <button class="primary camp-big" onClick={next}>{t('lblOK')} <kbd>{useOkKey(next)}</kbd></button>
      </div>
    </div>
  );
}

/** wrapper is what a mode prints on a pack of its own, in place of the pack's name and art. */
export function PackStop({ step, release, next, duplicates, wrapper }: StopProps & { wrapper?: PackPrint }) {
  const host = useRef<HTMLDivElement>(null);
  const pack = useRef<Pack | null>(null);
  const [phase, setPhase] = useState<'sealed' | 'opening' | 'shown'>('sealed');
  // Payments still in flight when the pack closes are already counted. They must not count toward the next pack
  const here = useRef(true);
  useEffect(() => () => { here.current = false; }, []);
  const cards = step.cards ?? [];
  const given = step.pack!;
  const paid = paidByCards(step);
  useEffect(() => {
    pack.current = mountPack(host.current!, {
      wrapper: wrapper ?? { title: given.name, art: given.art && artUrl(given.art), booster: given.image }, balance: step.icon,
      cards, hint: t('lblWebCampaignClickToOpen'),
    }, {
      flipped: (card, rect) => { if (card.paid && step.icon) flyCoin(rect, () => { if (here.current) release(card.paid); }, step.icon); },
      opening: () => setPhase('opening'),
      shown: () => setPhase('shown'),
    });
  }, []);
  const key = useOkKey(phase === 'shown' ? next : null);
  const title = given.total > 1 ? t('lblReceivedBoosterPackNOfTotal', given.number, given.total).replace('\n', ' ') : t('lblReceivedBoosterPack');
  return (
    // A click anywhere while the cards are moving or flipping shows them all at once
    <div class="camp-pack-stop" onClick={() => { if (phase === 'opening') pack.current?.finish(); }}>
      <h3>{title}</h3>
      {!wrapper && <p class="camp-pack-name">{given.name}</p>}
      <div class="camp-pack-host" ref={host} />
      <div class="camp-reveal-foot">
        {phase === 'shown' && paid > 0 && duplicates?.(paid)}
        {phase === 'shown'
          ? <button class="primary camp-big" onClick={e => { e.stopPropagation(); next(); }}>{t('lblOK')} <kbd>{key}</kbd></button>
          : <button onClick={e => { e.stopPropagation(); pack.current?.finish(); }}>{t('lblSkip')}</button>}
      </div>
    </div>
  );
}
