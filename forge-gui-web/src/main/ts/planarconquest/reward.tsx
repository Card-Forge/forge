// The reward steps only Conquest has: the Chaos Wheel and the packs from a chaos battle

import { useEffect, useRef, useState } from 'preact/hooks';
import { skinIconUrl } from '../images';
import { CHAOS_MARK, mountWheel, spotFor, type Wheel } from './wheel';
import { PackStop, Reveal, type StopProps } from '../campaign/reward';
import type { RevealProps } from '../campaign/campaign';
import type { ChaosWheelOutcome } from '../protocol';
import { t, formatNumber } from '../text';
import { useOkKey } from '../hooks';
import { ui } from '../ui';

export const wheelLabels = (): Record<ChaosWheelOutcome, string> => ({
  CHAOS: t('lblChaos'), BOOSTER: t('lblWebCampaignWheelBooster'), DOUBLE_BOOSTER: t('lblWebCampaignWheelBoosters'),
  SHARDS: t('lblWebCampaignWheelShards'), DOUBLE_SHARDS: t('lblWebCampaignWheelDoubleShards'), PLANESWALK: t('lblWebCampaignWheelEmblems'),
});

const STOPS = { WHEEL: WheelStop, CHAOS_BOOSTER: ChaosPack };

export function ConquestReveal(props: RevealProps) {
  return (
    <Reveal {...props} stops={STOPS} duplicates={n => <DuplicateShards n={n} />} done={() => {
      // The server forgets a queued Chaos Wheel result once a won battle has used it
      ui.conquestWheel = '';
      props.done();
    }} />
  );
}

/** The wheel, under the emblems of a first conquest when it has them. */
function WheelStop({ step, next }: StopProps) {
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
    <div class="cq-wheel-stop">
      {step.icon && step.amount > 0 && <p class="cq-wheel-first"><img alt="" src={skinIconUrl(step.icon)} />{step.title}</p>}
      <div class="cq-wheel-host" ref={host} />
      {/* The name fades in under the dial once it stops (planarconquest.css) */}
      <p class="cq-wheel-name">{phase === 'stopped' ? wheelLabels()[step.outcome!] : ''}</p>
      <div class="camp-reveal-foot">
        {phase === 'stopped'
          ? <button class="primary camp-big" onClick={next}>{t('lblGreat')} <kbd>{key}</kbd></button>
          : <button class="primary camp-big" disabled={phase === 'spinning'} onClick={spin}>{t('lblWebCampaignSpin')} <kbd>{key}</kbd></button>}
      </div>
    </div>
  );
}

/** Every chaos battle's pack has the same wrapper: the chaos symbol, over the name of the world its cards come from. */
function ChaosPack(props: StopProps) {
  return <PackStop {...props} wrapper={{ title: t('lblChaos'), strip: props.step.pack!.name, mark: CHAOS_MARK }} />;
}

/** The shards paid for the duplicates among a reward's cards. */
function DuplicateShards({ n }: { n: number }) {
  return <span class="cq-dup-line">{t('lblReceivedAetherShardsForDuplicateCards')}<img alt="" src={skinIconUrl('IMG_AETHER_SHARD')} /><b>{formatNumber(n)}</b></span>;
}
