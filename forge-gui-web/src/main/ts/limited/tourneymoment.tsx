// The moment shown when the player wins a tournament or is eliminated

import { useEffect, useState } from 'preact/hooks';
import { avatarUrl } from '../avatarsleeves';
import { useOkKey } from '../hooks';
import { t } from '../text';

const MOMENT_MS = { won: 4200, out: 3400 };
/** How long the moment takes to fade out (limited.css). */
const MOMENT_OUT_MS = 480;
const MOTES = 24;

/** The player's portrait over the dimmed page when they win the tournament or are eliminated. It closes by itself, on a click, or on the OK key, Escape or Enter. */
export function Moment({ face, won, kicker, title, line, done }: { face: number; won: boolean; kicker: string; title: string; line: string; done: () => void }) {
  const [leaving, setLeaving] = useState(false);
  const close = () => setLeaving(true);
  const key = useOkKey(close);
  useEffect(() => {
    const timer = window.setTimeout(close, won ? MOMENT_MS.won : MOMENT_MS.out);
    return () => window.clearTimeout(timer);
  }, []);
  useEffect(() => {
    if (!leaving) return;
    const timer = window.setTimeout(done, MOMENT_OUT_MS);
    return () => window.clearTimeout(timer);
  }, [leaving]);
  useEffect(() => {
    const press = (e: KeyboardEvent) => {
      if (e.key === 'Escape' || e.key === 'Enter') close();
    };
    window.addEventListener('keydown', press);
    return () => window.removeEventListener('keydown', press);
  }, []);
  return (
    <div role="status" class={['ty-moment', won ? 'won' : 'out', leaving ? 'leaving' : ''].filter(Boolean).join(' ')} onClick={close}>
      <div class="ty-moment-stage">
        {won && <span class="win-rays" />}
        <div class="ty-moment-face" style={{ backgroundImage: `url("${avatarUrl(face)}")` }} />
        <span class="kicker">{kicker}</span>
        <h1>{title}</h1>
        <p>{line}</p>
        {won && <Motes count={MOTES} spread={200} />}
      </div>
      <button class="primary camp-big ty-moment-go">{t('lblContinue')} <kbd>{key}</kbd></button>
    </div>
  );
}

/** Sparks that rise from the middle of their parent, each from a random place and after a random wait. */
export function Motes({ count, spread }: { count: number; spread: number }) {
  const [motes] = useState(() => Array.from({ length: count }, () =>
    `--x: ${((Math.random() - .5) * spread).toFixed(0)}px; --drift: ${((Math.random() - .5) * 80).toFixed(0)}px; --wait: ${(.3 + Math.random() * 1.2).toFixed(2)}s`));
  return <span class="ty-motes" aria-hidden="true">{motes.map((s, i) => <i key={i} style={s} />)}</span>;
}
