// A random choice, rolled through the options on show before it settles

import { useEffect, useRef, useState } from 'preact/hooks';
import { loadImage } from './boosterprint';
import { reducedMotion } from './dom';

export const anyOf = <T,>(shown: T[]) => shown[Math.floor(Math.random() * shown.length)];

/** A slow picture stops holding the roll after this long. */
const ART_WAIT_MS = 1500;
const ROLLS = 12;

/**
 * Random rolls through the shown choices in its own box, slowing down, then picks one. A second click stops on the pick at once.
 * face is the choice the box shows, and under is the one before it, which the new face fades in over.
 * With art, each face waits for its picture, so a name never shows before it.
 */
export function useRoll<T>(shown: T[], pick: (face: T) => void, art?: (face: T) => string) {
  const [faces, setFaces] = useState<{ face: T | null; under: T | null }>({ face: null, under: null });
  // A roll stops when this number moves on: on a second click, at its end, or when the box closes
  const run = useRef(0);
  const stop = useRef<(() => void) | null>(null);
  useEffect(() => () => { run.current++; }, []);
  const show = (face: T) => setFaces(f => ({ face, under: f.face }));
  const roll = () => {
    if (stop.current) {
      stop.current();
      return;
    }
    const choice = anyOf(shown);
    if (reducedMotion() || shown.length < 2) {
      pick(choice);
      return;
    }
    const id = ++run.current;
    stop.current = () => {
      run.current++;
      stop.current = null;
      show(choice);
      pick(choice);
    };
    const from = shown.indexOf(choice) + 1;
    const sequence = Array.from({ length: ROLLS }, (_, i) => (i === ROLLS - 1 ? choice : shown[(from + i) % shown.length]));
    const ready = sequence.map(face => (art ? loadImage(art(face), ART_WAIT_MS) : undefined));
    void (async () => {
      for (let i = 0; i < ROLLS; i++) {
        await ready[i];
        if (run.current !== id) return;
        show(sequence[i]);
        await new Promise(next => setTimeout(next, 40 * 1.15 ** i));
        if (run.current !== id) return;
      }
      stop.current?.();
    })();
  };
  return { ...faces, roll };
}
