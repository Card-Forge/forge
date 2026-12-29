// A tournament's matches as boxes: the bracket tree, and a round robin's schedule

import { useLayoutEffect, useRef, useState } from 'preact/hooks';
import type { Match, TournamentView } from '../protocol';
import { t } from '../text';
import { hasYou, live, nameOf, winnerOf, YOU, youTag } from './tourneyview';

/** Whether the match is on the player's gold path, which ends at the match that put them out. */
const yourPath = (m?: Match) => !!m && hasYou(m) && (winnerOf(m) ?? YOU) === YOU;

/**
 * A match as a box of two lines, the winner in bold and the loser dimmed.
 * just is set when the match has only now finished, as the style that staggers its animation. arrive holds the players who have only now
 * won their way into this match, each with its stagger.
 */
function MatchBox({ m, view, dim, just, arrive }: { m?: Match; view: TournamentView; dim?: boolean; just?: string; arrive?: Map<number, string> }) {
  if (!m) return <div class="ty-box empty" />;
  const cls = ['ty-box', yourPath(m) ? 'you' : '', live(m) ? 'running' : '', dim ? 'future' : '', just ? 'just' : ''].filter(Boolean).join(' ');
  if (m.decided === 'BYE' || m.players.length === 1) {
    return <div class={cls}><div><span>{nameOf(view, m.players[0])}{youTag(m.players[0])}</span><span class="ty-tag">{t('lblWebTourneyBye')}</span></div></div>;
  }
  return (
    <div class={cls} style={just}>
      {m.players.map((p, i) => {
        const state = m.state === 'DONE' ? (m.winner === i ? 'w' : 'l') : '';
        const score = m.state === 'DONE' || live(m) ? String(m.games[i] ?? 0) : m.state === 'NEXT' ? (i === 0 ? t('lblNext') : '') : '';
        const cls = [state, arrive?.has(p) ? 'arrive' : ''].filter(Boolean).join(' ');
        return <div key={p} class={cls || undefined} style={arrive?.get(p) ?? just}><span>{nameOf(view, p)}{youTag(p)}</span><span class="g">{score}</span></div>;
      })}
    </div>
  );
}

/** One column a round. Rounds still to come are dimmed. */
export function Columns({ view }: { view: TournamentView }) {
  return (
    <div class="ty-columns">
      {view.schedule.map((matches, i) => {
        const r = i + 1;
        const future = !view.over && r > view.round;
        return (
          <div key={r} class={future ? 'ty-col future' : r === view.round && !view.over ? 'ty-col now' : 'ty-col'}>
            <span class="kicker">{t('lblWebTourneyRoundN', r)}</span>
            {matches.map((m, k) => <MatchBox key={k} m={m} view={view} dim={future} />)}
          </div>
        );
      })}
    </div>
  );
}

/** A result first drawn this recently moves along the bracket. */
const FRESH_MS = 2600;

/**
 * When each finished match of the bracket last drawn was first drawn, by round/slot. A match is played off this page, so this
 * outlives it.
 */
let drawn: { id: string; results?: Map<string, number> } = { id: '' };

/** The bracket's matches finished since it was last drawn, as round/slot. A bracket drawn for the first time, as when loaded, has none. */
function freshResults(id: string, view: TournamentView): string[] {
  const now = Date.now();
  if (drawn.id !== id) drawn = { id };
  const known = !!drawn.results;
  const seen = drawn.results ??= new Map();
  const fresh: string[] = [];
  view.schedule.forEach((ms, r) => ms.forEach((m, k) => {
    if (m.state !== 'DONE') return;
    const at = `${r}/${k}`;
    if (!seen.has(at)) seen.set(at, known ? now : 0);
    if (now - seen.get(at)! < FRESH_MS) fresh.push(at);
  }));
  return fresh;
}

/** The line from a round's slot to the slot its winner plays next. */
type Link = { d: string; round: number; slot: number };

/** The bracket tree. Each round's column holds half the boxes of the one before, centred between the two that feed it. */
export function Bracket({ view, id }: { view: TournamentView; id: string }) {
  const first = view.schedule[0]?.length ?? 0;
  const fresh = freshResults(id, view);
  // Results that land together move one after another
  const stagger = (at: string) => (fresh.includes(at) ? `--d: ${(fresh.indexOf(at) * .15).toFixed(2)}s` : undefined);
  const final = view.schedule.length ? `${view.schedule.length - 1}/0` : '';
  const champion = view.over && view.champion >= 0 ? nameOf(view, view.champion) : null;
  const youWon = view.over && view.champion === YOU;
  /** A slot of round i: its match, or before that is paired, the winners known so far of the two matches that feed it. */
  const slot = (i: number, k: number) => {
    const feeders = i ? [view.schedule[i - 1][2 * k], view.schedule[i - 1][2 * k + 1]] : [];
    const arrive = new Map<number, string>();
    feeders.forEach((f, j) => {
      const w = winnerOf(f), at = `${i - 1}/${2 * k + j}`;
      if (w !== undefined && fresh.includes(at)) arrive.set(w, stagger(at)!);
    });
    const m = view.schedule[i][k];
    const ahead = feeders.map(winnerOf);
    if (!m && ahead.some(w => w !== undefined)) {
      return (
        <div class="ty-box future">
          {ahead.map((w, j) => <div key={j} class={w !== undefined && arrive.has(w) ? 'arrive' : undefined} style={w === undefined ? undefined : arrive.get(w)}>
            <span>{w === undefined ? '\u00a0' : <>{nameOf(view, w)}{youTag(w)}</>}</span></div>)}
        </div>
      );
    }
    return <MatchBox m={m} view={view} just={stagger(`${i}/${k}`)} arrive={arrive} />;
  };
  const yours = ({ round, slot: k }: Link) => {
    const next = view.schedule[round + 1];
    return yourPath(view.schedule[round]?.[k]) && (next ? yourPath(next[k >> 1]) : youWon);
  };
  const ref = useRef<HTMLDivElement>(null);
  const [links, setLinks] = useState<Link[]>([]);
  // Joins each match to the one its winner plays next: slot k of a round feeds slot k/2 of the next.
  useLayoutEffect(() => {
    const el = ref.current;
    if (!el) return;
    const draw = () => {
      const o = el.getBoundingClientRect();
      const x = (v: number) => v - o.left + el.scrollLeft;
      const y = (r: DOMRect) => r.top + r.height / 2 - o.top;
      const cols = [...el.querySelectorAll('.ty-bcol')].map(c => [...c.querySelectorAll('.ty-box, .ty-champ')]);
      const paths: Link[] = [];
      cols.forEach((col, i) => col.forEach((from, k) => {
        const to = cols[i + 1]?.[k >> 1];
        if (!to) return;
        const a = from.getBoundingClientRect(), z = to.getBoundingClientRect();
        const mid = (x(a.right) + x(z.left)) / 2;
        paths.push({ d: `M${x(a.right)},${y(a)} H${mid} V${y(z)} H${x(z.left)}`, round: i, slot: k });
      }));
      setLinks(paths);
    };
    draw();
    const watch = new ResizeObserver(draw);
    watch.observe(el);
    return () => watch.disconnect();
  }, [view]);
  return (
    <div class="ty-bracket" ref={ref}>
      <svg class="ty-links" aria-hidden="true">
        {/* The two lines into a match share their last stretch, so the gold ones are drawn last, on top */}
        {[...links].sort((a, b) => Number(yours(a)) - Number(yours(b))).map(link => {
          const { d, round, slot: k } = link;
          const just = stagger(`${round}/${k}`);
          return <path key={`${round}/${k}`} d={d} pathLength={1} class={[yours(link) ? 'you' : '', just ? 'just' : ''].filter(Boolean).join(' ') || undefined} style={just} />;
        })}
      </svg>
      {view.schedule.map((matches, i) => {
        const slots = Math.max(1, first >> i);
        return (
          <div key={i} class="ty-bcol">
            <span class="kicker">{roundName(i + 1, view.rounds)}</span>
            <div class="ty-bslots">
              {Array.from({ length: slots }, (_, k) => <div key={k} class="ty-bslot">{slot(i, k)}</div>)}
            </div>
          </div>
        );
      })}
      <div class="ty-bcol">
        <span class="kicker">{t('lblWebTourneyChampionCol')}</span>
        <div class="ty-bslots">
          <div class="ty-bslot">
            <div class={['ty-champ', champion ? 'won' : '', champion && fresh.includes(final) ? 'arrive' : '']
              .filter(Boolean).join(' ')} style={stagger(final)}><span>{champion}</span></div>
          </div>
        </div>
      </div>
    </div>
  );
}

function roundName(r: number, rounds: number): string {
  const fromEnd = rounds - r;
  if (fromEnd === 0) return t('lblFinalMatch');
  if (fromEnd === 1) return t('lblSemifinals');
  if (fromEnd === 2) return t('lblQuarterfinals');
  return t('lblWebTourneyRoundN', r);
}
