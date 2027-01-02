// What a match is about: its picture, goal and text. A card shows it before the match and on a page that starts one, and a panel shows it during the match

import type { ComponentChildren } from 'preact';
import { useEffect, useRef } from 'preact/hooks';
import { Backdrop } from './dialog';
import { Icon } from './icons';
import { decorArtUrl, hideBroken } from './images';
import { t } from './text';

export interface Briefing {
  /** The image key of the card whose art is shown. */
  art?: string;
  title: string;
  source?: string;
  goal: string;
  difficulty?: Difficulty;
  /** What the player must know before anything else, with one of ICONS. */
  note?: { icon: string; text: string };
  opponent?: string;
  text?: string;
}

/** A difficulty's name, and its step from 0. A difficulty that is not on the scale has no step and no pips. */
export interface Difficulty {
  name: string;
  step?: number;
}

export const DIFFICULTY_STEPS = 4;

export const Picture = ({ art }: { art?: string }) => (
  <span class="brief-pic">{art && <img key={art} loading="lazy" alt="" src={decorArtUrl(art)} onError={hideBroken} />}</span>
);

export const Level = ({ name, step }: Difficulty) => (
  <span class={step === undefined ? 'brief-level unscaled' : 'brief-level'}>
    <span>{name}</span>
    <span class="pips" aria-hidden="true">{Array.from({ length: DIFFICULTY_STEPS }, (_, i) => <i key={i} class={step !== undefined && i <= step ? 'full' : undefined} />)}</span>
  </span>
);

const Words = ({ note, opponent, text }: Briefing) => (
  <>
    {opponent && <span class="brief-opponent">{t('lblWebBriefingOpponent', opponent)}</span>}
    {note && <p class="brief-note"><Icon d={note.icon} />{note.text}</p>}
    {text && <p>{text}</p>}
  </>
);

/** The large form. children is the button that starts the match. */
export const BriefingCard = ({ briefing, children }: { briefing: Briefing; children: ComponentChildren }) => (
  <>
    <div class="brief-banner">
      <Picture art={briefing.art} />
      <div><h3>{briefing.title}</h3>{briefing.source}</div>
    </div>
    <div class="brief-body" id="brief-words">
      <div class="brief-goal"><b>{briefing.goal}</b>{briefing.difficulty && <Level {...briefing.difficulty} />}</div>
      <Words {...briefing} />
      {children}
    </div>
  </>
);

/** The compact form, for the column beside the board and the phone's menu. */
export const BriefingPanel = ({ briefing }: { briefing: Briefing }) => (
  <div class="brief-panel">
    <div class="brief-head"><Picture art={briefing.art} /><span><b>{briefing.goal}</b><small>{briefing.title}</small></span></div>
    {briefing.difficulty && <Level {...briefing.difficulty} />}
    <Words {...briefing} />
  </div>
);

export function BriefingDialog({ briefing, close }: { briefing: Briefing; close: () => void }) {
  const start = useRef<HTMLButtonElement>(null);
  useEffect(() => { start.current?.focus(); }, []);
  return (
    <Backdrop cls="briefing-layer" dismiss={close}>
      <div class="dialog briefing-card" role="dialog" aria-label={briefing.title} aria-describedby="brief-words">
        <BriefingCard briefing={briefing}><button ref={start} class="primary" onClick={close}>{t('lblStart')}</button></BriefingCard>
      </div>
    </Backdrop>
  );
}
