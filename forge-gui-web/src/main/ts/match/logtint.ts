/** A run of log text, either plain prose or one whole player name. */
export interface NameRun {
  text: string;
  /** The matched player name, or null when this run is plain text. */
  name: string | null;
}

// A word character for boundary checks: a Unicode letter, number, combining mark or underscore. Chinese, Japanese and Korean characters don't count
const WORD = '(?![\\p{scx=Han}\\p{scx=Hira}\\p{scx=Kana}\\p{scx=Hang}])[\\p{L}\\p{N}\\p{M}_]';

/**
 * Returns a reusable function that splits log text into plain runs and player-name runs.
 * The runs join back into the original text. Empty names are ignored.
 *
 * Matching is case-sensitive, left to right and non-overlapping; at the same position, the longest name wins.
 * A name must not touch a letter, number, combining mark or underscore. Chinese, Japanese and Korean
 * characters are exempt.
 *
 * Limitations:
 * - ordinary words, card names and parts of longer names can match ("Will", "Fog", "Al" in "Al-Rashid");
 * - in Chinese, Japanese or Korean text, a name can also match inside a longer word.
 */
export function createNameSplitter(names: readonly string[]): (text: string) => NameRun[] {
  const unique = [...new Set(names.filter(name => name.length > 0))].sort((a, b) => b.length - a.length);
  // An empty alternation would match at every boundary, so no names means no pattern
  const pattern = unique.length
    ? new RegExp(`(?<!${WORD})(?:${unique.map(escape).join('|')})(?!${WORD})`, 'gu')
    : null;

  return text => {
    const runs: NameRun[] = [];
    let at = 0;
    // matchAll works on a copy of the regex, so reusing the pattern carries no state between calls
    for (const match of pattern ? text.matchAll(pattern) : []) {
      if (match.index > at) runs.push({ text: text.slice(at, match.index), name: null });
      runs.push({ text: match[0], name: match[0] });
      at = match.index + match[0].length;
    }
    if (at < text.length) runs.push({ text: text.slice(at), name: null });
    return runs;
  };
}

function escape(name: string): string {
  return name.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}
