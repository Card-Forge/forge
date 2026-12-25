// Splits log text at whole-word occurrences of player names so the log can tint them.
// Matching is purely textual, so a tinted word is not necessarily a reference to a player.

/** A run of log text, either plain prose or one whole player name. */
export interface NameRun {
  text: string;
  /** The matched player name, or null when this run is plain text. */
  name: string | null;
}

// Unicode letters, numbers and combining marks, plus underscore, make up a word for boundary checks
const WORD = '[\\p{L}\\p{N}\\p{M}_]';

/**
 * Builds a reusable splitter for one player list.
 * Splits text into plain runs and runs that exactly match one of the player names.
 * Joining every run's text gives back the input. Empty text gives no runs, and empty names are ignored.
 *
 * Matching rules:
 * - case-sensitive, because the log writes names as the players chose them;
 * - a match must not touch a Unicode letter, number, combining mark or underscore on either side. Anything else,
 *   including spaces, punctuation, brackets, apostrophes and hyphens, separates words ("X's turn", "[X]");
 * - names may contain spaces, punctuation or regex characters;
 * - the text is scanned left to right and matches never overlap. Where several names match at the same position,
 *   the longest wins ("Forge AI 2" over "Forge AI"). Where they overlap from different positions, the earlier one
 *   wins, even if it is shorter ("Big Al" over "Al Smith" in "Big Al Smith").
 *
 * Limitations:
 * - a name that is also an ordinary word, a card name or part of a longer name is still tinted: "Will" in
 *   "Will you ...?", "Fog" in "casts Fog", "Al" in "Al Smithson" or "Al-Rashid";
 * - a name written in a different case is missed ("N" for a player named "n");
 * - a name with letters attached directly to it is missed. This matters for Chinese and Japanese, written without
 *   spaces between words, and for Korean, where particles attach to names.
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
