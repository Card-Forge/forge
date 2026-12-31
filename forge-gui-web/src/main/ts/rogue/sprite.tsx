/** The side of each sprite's square, in its own pixels. The pictures are Adventure's, copied to web/rogue/icons. */
export const SPRITES = {
  life: 16, coin: 16, shards: 16, deck: 16, refresh: 16, menu: 16, star: 16, rune: 16, toolbox: 16, blood: 16, status: 16, award: 16, skull: 16,
  xmark: 16, spark: 16, dmap: 16, vs: 16, spellbook: 16, logbook: 16, fire: 16, event: 16, chest: 16, sanctum: 32, bazaar: 32,
} as const;
export type SpriteName = keyof typeof SPRITES;

/** A sprite at a whole multiple of its own size nearest px, and never above twice it, so one texel is one size across the screen. */
export function Sprite({ k, px = 16, cls, alt = '' }: { k: SpriteName; px?: number; cls?: string; alt?: string }) {
  const n = SPRITES[k];
  const s = n * Math.min(2, Math.max(1, Math.round(px / n)));
  return <img class={cls ? `ks ks-${k} ${cls}` : `ks ks-${k}`} alt={alt} width={s} height={s} style={{ width: `${s}px`, height: `${s}px` }}
    src={`rogue/icons/${k}.png`} />;
}
