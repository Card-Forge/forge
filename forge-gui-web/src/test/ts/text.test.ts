import { describe, expect, it } from 'vitest';
import { format } from '../../main/ts/text';
import { createNameSplitter } from '../../main/ts/match/logtint';

describe('a pattern from the language files', () => {
  it('is filled as MessageFormat fills it: two quotes are one, and a quoted run is taken as it stands', () => {
    expect(format("{0} can''t pay {1}", ['Alice', 1200]).join('')).toBe("Alice can't pay 1,200");
    expect(format('\'{0}\' is literal', ['x']).join('')).toBe('{0} is literal');
    expect(format('Play {0} now', [{ card: 1 }])).toEqual(['Play ', { card: 1 }, ' now']);
  });
});

describe('player names in log text', () => {
  const tinted = (text: string, names: string[]) =>
    createNameSplitter(names)(text).filter(run => run.name !== null).map(run => run.name);

  it('tints a name only as a whole name', () => {
    expect(tinted("n's turn", ['n'])).toEqual(['n']);
    expect(tinted('n使用了Forest', ['n'])).toEqual(['n']);
  });

  it('prefers the longest name', () => {
    expect(tinted('Forge AI 2 draws', ['Forge AI', 'Forge AI 2'])).toEqual(['Forge AI 2']);
  });
});
