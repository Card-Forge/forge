import { describe, expect, it } from 'vitest';
import { createNameSplitter } from '../../main/ts/match/logtint';

function tinted(text: string, names: readonly string[]): string[] {
  return createNameSplitter(names)(text).filter(run => run.name !== null).map(run => run.text);
}

describe('player names in log text', () => {
  it('tints a one-letter name only as a whole name, never inside a word or token', () => {
    const line = "n's turn ends; n casts a spell.";
    expect(tinted(line, ['n'])).toEqual(['n', 'n']);
    expect(createNameSplitter(['n'])(line).map(run => run.text).join('')).toBe(line);
    expect(tinted('n casts n, then [n] and (n)!', ['n'])).toEqual(['n', 'n', 'n', 'n']);
    expect(tinted('damage, turn, end, until, n2, n_2, n\u0301, N', ['n'])).toEqual([]);
  });

  it('keeps matching exact case', () => {
    expect(tinted('N casts a spell. n passes.', ['n'])).toEqual(['n']);
  });

  it('uses Unicode word characters and marks as boundaries', () => {
    expect(tinted('naïve n\u0301 n中 n_2 n2', ['n'])).toEqual([]);
    expect(tinted('n, 玩家 and n.', ['n'])).toEqual(['n', 'n']);
    expect(tinted('Renée', ['Ren'])).toEqual([]);
    expect(tinted('Renée', ['Renée'])).toEqual(['Renée']);
  });

  it('handles CJK only when a separator marks the name', () => {
    expect(tinted('玩家 的回合', ['玩家'])).toEqual(['玩家']);
    expect(tinted('玩家回合', ['玩家'])).toEqual([]);
  });

  it('matches longer names first and treats regex characters as literal text', () => {
    const names = ['Forge AI', 'Forge AI 2', 'A.B', 'A+B', 'A[B]'];
    const line = "A.B casts A+B, A[B]'s effect and Forge AI 2's turn; Forge AI blocks.";
    expect(tinted(line, names)).toEqual(['A.B', 'A+B', 'A[B]', 'Forge AI 2', 'Forge AI']);
    expect(tinted('Forge AI 2 and Forge AI', ['Forge AI', '', 'Forge AI', 'Forge AI 2']))
      .toEqual(['Forge AI 2', 'Forge AI']);
  });

  it('documents false positives when a name is also an ordinary word or card name', () => {
    expect(tinted('Will you pay 1 life? Will casts Fog.', ['Will', 'Fog'])).toEqual(['Will', 'Will', 'Fog']);
  });
});
