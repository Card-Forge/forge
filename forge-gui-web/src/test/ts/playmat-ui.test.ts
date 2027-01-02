// @vitest-environment happy-dom
import { h, render } from 'preact';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { PlaymatChoice } from '../../main/ts/options';
import {
  CUSTOM_PLAYMATS_KEY, PLAYMAT_COLOR_KEY, applyPlaymatUrl, cancelPlaymatProbe, customPlaymatRef, type CustomPlaymat,
} from '../../main/ts/playmats';
import { initSettings, setting } from '../../main/ts/settings';

const id = (n: number): string => n.toString(16).padStart(32, '0');
const entry = (n: number): CustomPlaymat => ({ id: id(n), url: `https://images.example/${n}.jpg`, addedAt: n });

let container: HTMLDivElement;

function boot(entries: CustomPlaymat[], selected: string, color?: string): void {
  localStorage.clear();
  localStorage.setItem(CUSTOM_PLAYMATS_KEY, JSON.stringify(entries));
  localStorage.setItem('forge.settings', JSON.stringify({ playmat: selected }));
  if (color) localStorage.setItem(PLAYMAT_COLOR_KEY, JSON.stringify(color));
  initSettings(() => {}, () => {});
  render(h(PlaymatChoice, {}), container);
}

function press(button: Element): void {
  button.dispatchEvent(new MouseEvent('click', { bubbles: true }));
}

const tile = (n: number): HTMLButtonElement => container.querySelectorAll<HTMLButtonElement>('.playmat-custom-select')[n];
const remove = (n: number): HTMLButtonElement => container.querySelectorAll<HTMLButtonElement>('.playmat-remove')[n];

beforeEach(() => {
  document.body.innerHTML = '';
  container = document.createElement('div');
  document.body.append(container);
  const root = document.documentElement;
  root.removeAttribute('style');
  root.removeAttribute('data-playmat');
  root.removeAttribute('data-playmat-kind');
  root.removeAttribute('data-playmat-source');
});

afterEach(() => {
  cancelPlaymatProbe();
  render(null, container);
  container.remove();
  vi.unstubAllGlobals();
});

describe('custom playmat delete focus', () => {
  it('moves focus to the next surviving tile', () => {
    const a = entry(1), b = entry(2), c = entry(3);
    boot([a, b, c], customPlaymatRef(a.id));
    press(remove(1));
    expect(document.activeElement).toBe(tile(2));
  });

  it('moves focus to the previous tile when the last one is deleted', () => {
    const a = entry(1), b = entry(2), c = entry(3);
    boot([a, b, c], customPlaymatRef(a.id));
    press(remove(2));
    expect(document.activeElement).toBe(tile(1));
  });

  it('moves focus to the URL field when no custom tile remains', () => {
    const a = entry(1);
    boot([a], customPlaymatRef(a.id));
    press(remove(0));
    expect(document.activeElement).toBe(container.querySelector('.playmat-url'));
  });

  it('moves focus to Cancel when deleting the only tile while the URL field is disabled', () => {
    class PendingImage {
      naturalWidth = 0;
      naturalHeight = 0;
      onload: (() => void) | null = null;
      onerror: (() => void) | null = null;
      src = '';
      removeAttribute(): void { this.src = ''; }
    }
    vi.stubGlobal('Image', PendingImage);
    const a = entry(1);
    boot([a], customPlaymatRef(a.id));
    applyPlaymatUrl('https://images.example/new.jpg');
    // The redraw callback is inert in this focused test; mount the newly pending state again
    render(null, container);
    render(h(PlaymatChoice, {}), container);
    expect(container.querySelector<HTMLInputElement>('.playmat-url')?.disabled).toBe(true);
    press(remove(0));
    expect(document.activeElement).toBe(container.querySelector('.playmat-cancel'));
  });
});

describe('solid colour default tile', () => {
  it('replaces None as the last default tile without a separate colour row', () => {
    boot([], 'waves');
    const tiles = [...container.querySelectorAll<HTMLButtonElement>('.mats .mat')];
    expect(tiles).toHaveLength(13);
    expect(tiles.at(-1)?.textContent).toBe('Solid colour');
    expect(tiles.map(tile => tile.textContent)).not.toContain('None');
    expect(tiles.at(-1)?.querySelector('.pic.playmat-swatch')).not.toBeNull();
    expect(container.querySelector('.playmat-colour-tile .playmat-colour-edit')).not.toBeNull();
    expect(container.querySelector('.playmat-colour-row')).toBeNull();
  });

  it('selects the remembered colour and applies a colour edit immediately', () => {
    boot([], 'waves', '#123456');
    const tiles = container.querySelectorAll<HTMLButtonElement>('.mats .mat');
    press(tiles[tiles.length - 1]);
    expect(setting('playmat')).toBe('#123456');
    expect(document.documentElement.dataset.playmatKind).toBe('color');

    const input = container.querySelector<HTMLInputElement>('.playmat-colour-edit')!;
    input.value = '#336699';
    input.dispatchEvent(new Event('input', { bubbles: true }));
    expect(setting('playmat')).toBe('#336699');
    expect(JSON.parse(localStorage.getItem(PLAYMAT_COLOR_KEY) ?? 'null')).toBe('#336699');
    expect(document.documentElement.style.getPropertyValue('--playmat-color')).toBe('#336699');
  });
});
