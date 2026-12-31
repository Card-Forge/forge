// Finds the card sizes for one seat's permanents. It reads no page element, so a test can call it with plain numbers

/** Below this size the art is too small to be useful. A board that needs smaller cards scrolls instead. */
export const MIN_FIT = 0.42;
/** Cards on an empty board start at this size and shrink as the board fills, as in Arena. */
const MAX_FIT = 1.4;
const STEP = 0.02;
/** A zone splits onto a second line only when its cards grow by this much. This stops one card added or removed from switching it back and forth. */
const TWO_LINE_GAIN = 0.08;
export const TWO_LINE_BELOW = 0.72;
/** The creature row changes between beside the portrait and above it only for a layout this much better. Sizes are compared as logarithms, so this is about 3% of the average card. */
const KEEP_PLACE = 0.03;

export interface GroupStats {
  slots: number;
  /** Cards fanned behind the group's slots, counting both attachments and pile copies. */
  steps: number;
  /** The most cards behind any one slot. */
  depth: number;
  /** Battles. They are drawn sideways, so they are wider than a normal slot. */
  battles: number;
  /** The lines the group is on now. */
  lines: number;
}

/** A zone's size and line count. raw is the size before the minimum is applied. It is below the minimum when the zone overflows. */
export interface Sized { fit: number; lines: number; raw: number; }

/** What the page measured. Lengths are in pixels. The lands' edge is the board's bottom for your seat and its top for a seat across the table. */
export interface Space {
  cardW: number;
  cardH: number;
  /** A slot's width at size 1. */
  slotW: number;
  fan: number;
  glow: number;
  supportIndent: number;
  rowGaps: number[];
  minFit: number;
  width: number;
  /** The height for both rows at a seat size, with the rows' own spare space taken off. */
  height: (fit: number) => number;
  /** The portrait and piles drawn over the board's left edge: how far each reaches from the lands' edge, and the width it takes. */
  parts: { far: number; right: number }[];
  /** From the board's edge to the lands, and from the lands to the creatures. */
  landsAt: number;
  rowsApart: number;
  /** Whether the creature row is above the portrait now. */
  lifted: boolean;
}

export interface Fitted { cap: number; sizes: Sized[][]; blocks: number[]; lift: number; fits: boolean; }

export function groupUnit(space: Space, g: GroupStats, lines: number): number {
  const total = g.slots * space.slotW + g.steps * space.cardW * space.fan + g.battles * (space.cardH - space.cardW);
  // Two lines need at most half the total width plus the widest slot, because the second line holds what does not fit on the first
  return lines === 1 ? total : total / 2 + space.slotW + g.depth * space.cardW * space.fan + (g.battles ? space.cardH - space.cardW : 0);
}

/** The gap between a group's two lines leaves room for an attacker on the back line to move forward, with its chevron. */
const lineGap = (space: Space, fit: number) => 14 + (space.cardH - space.cardW * 0.9) / 2 * fit;

export function fitBoard(space: Space, rows: GroupStats[][]): Fitted {
  const best = search(space, rows, MAX_FIT);
  const [creatures, support] = [best.sizes[1][0].fit, best.sizes[0][1].fit];
  // A few artifacts would otherwise outgrow the creatures and lands around them
  return rows[1][0].slots && rows[0][1].slots && support > creatures + STEP ? search(space, rows, creatures) : best;
}

function search(space: Space, rows: GroupStats[][], supportCap: number): Fitted {
  const { minFit, parts } = space;
  const blockFrom = (start: number) => Math.max(0, ...parts.filter(p => p.far > start).map(p => p.right));
  const height = (s: Sized) => s.lines * space.cardH * s.fit + (s.lines - 1) * lineGap(space, s.fit);
  // An empty row is still 60% of a card's height (.row's min-height)
  const rowHeight = (r: number, sizes: Sized[], cap: number) =>
    Math.max(0, ...rows[r].map((g, i) => (g.slots ? height(sizes[i]) : 0))) || 0.6 * space.cardH * cap;

  // Each group gets the width it needs, up to an equal share of the row. So the widest group shrinks first
  const layRow = (r: number, cap: number, lines: number[], block: number): Sized[] => {
    const row = rows[r];
    const shown = row.filter(g => g.slots).length;
    // The support group is indented from the row's end (board.css)
    const room = space.width - block - space.rowGaps[r] * Math.max(0, shown - 1) - (r === 0 && row[1].slots ? space.supportIndent : 0);
    const unit = row.map((g, i) => (g.slots ? groupUnit(space, g, lines[i]) : 0));
    const caps = [cap, r === 0 ? Math.min(cap, supportCap) : cap];
    const clamp = (i: number, share: number) => Math.max(unit[i] * minFit, Math.min(unit[i] * caps[i], share));
    const first = clamp(0, room - clamp(1, room / 2));
    const taken = [first, clamp(1, room - first)];
    // Groups too wide for the row even at the minimum size are sized for the width there is. Their raw size then shows the overflow
    const over = Math.min(1, room / Math.max(1, unit.reduce((n, u) => n + u * minFit, 0)));
    return row.map((g, i) => {
      const raw = g.slots ? Math.min(caps[i], taken[i] * over / unit[i]) : cap;
      return { fit: Math.max(minFit, raw), lines: lines[i], raw };
    });
  };
  // Every choice of one or two lines for a row's groups. A group takes two lines only as TWO_LINE_GAIN allows, against the same row with that group on one line
  const choices = (r: number, cap: number, block: number): Sized[][] => {
    const row = rows[r];
    const laid = new Map<string, Sized[]>();
    const lay = (lines: number[]) => {
      const key = lines.join();
      if (!laid.has(key)) laid.set(key, layRow(r, cap, lines, block));
      return laid.get(key)!;
    };
    return [[1, 1], [2, 1], [1, 2], [2, 2]].filter(lines => lines.every((n, i) => {
      if (n === 1) return true;
      if (row[i].slots < 3) return false;
      const split = lay(lines)[i].raw;
      const one = lay(lines.map((m, j) => (j === i ? 1 : m)))[i].raw;
      return row[i].lines === 2 ? split > one : split >= one + TWO_LINE_GAIN && one < TWO_LINE_BELOW;
    })).map(lay);
  };
  const landBlock = blockFrom(space.landsAt);
  // The creature row fits beside the portrait, or is lifted past it. 4px of the gap between the rows is kept clear of the portrait
  const spots = (lands: Sized[], cap: number) => {
    const start = space.landsAt + rowHeight(0, lands, cap) + space.rowsApart - (rows[0].some(g => g.slots) ? 0 : 16) - 4;
    const block = blockFrom(start);
    return block ? [{ block, lift: 0 }, { block: 0, lift: Math.max(...parts.map(p => p.far)) - start }] : [{ block, lift: 0 }];
  };
  // A layout is worth the average size of its cards, taken as logarithms. So it is better when the cards that grow gain more, in percent, than the others lose.
  // Sizes are taken before the minimum is applied, so less overflow wins
  const cards = rows.flat().reduce((n, g) => n + g.slots, 0);
  const worth = (sizes: Sized[][], lift: number) => sizes.flat().reduce((n, s, i) => n + rows.flat()[i].slots * Math.log(Math.max(0.01, s.raw)), 0) / Math.max(1, cards)
    + ((lift > 0) === space.lifted ? KEEP_PLACE : 0);
  let best: (Fitted & { worth: number; split: number }) | undefined;
  for (let cap = MAX_FIT; cap >= minFit - 1e-9; cap -= STEP) {
    for (const a of choices(0, cap, landBlock)) {
      for (const { block, lift } of spots(a, cap)) {
        for (const b of choices(1, cap, block)) {
          if (rowHeight(0, a, cap) + rowHeight(1, b, cap) + lift > space.height(cap)) continue;
          const sizes = [a, b];
          const t = { cap, sizes, blocks: [landBlock, block], lift, fits: true, worth: worth(sizes, lift), split: sizes.flat().filter(s => s.lines === 2).length };
          // Equal layouts differ only in rows that never reach the cap. Then fewer split groups win, and then the smaller cap, which leaves less empty space between the rows
          if (!best || t.worth > best.worth + 1e-6 || (t.worth > best.worth - 1e-6 && t.split <= best.split)) best = t;
        }
      }
    }
  }
  if (best) return best;
  // When nothing fits at the minimum size, use the minimum size with two lines where allowed. The board scrolls instead of shrinking further
  const lands = choices(0, minFit, landBlock).at(-1)!;
  const { block } = spots(lands, minFit)[0];
  return { cap: minFit, sizes: [lands, choices(1, minFit, block).at(-1)!], blocks: [landBlock, block], lift: 0, fits: false };
}
