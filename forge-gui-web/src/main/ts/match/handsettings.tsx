// The hand's settings in a small panel over the cog beside the hand, so they can be changed without opening the options

import { SETTINGS, set, setting } from '../settings';
import { t } from '../text';
import { Backdrop } from '../dialog';
import { Control } from '../options';
import { ICONS, Icon } from '../icons';

const HAND = SETTINGS.filter(def => def.hand);

const card = (x: number, tilt = 0) => <rect x={x} y={5} width={14} height={20} rx={2} transform={tilt ? `rotate(${tilt} ${x + 7} 40)` : undefined} />;

/** A small drawing of each hand layout, on its button. */
const LAYOUTS: Record<string, preact.JSX.Element> = {
  fan: <svg viewBox="0 0 64 30" aria-hidden="true">{[-16, -8, 0, 8, 16].map((tilt, i) => card(11 + i * 7, tilt))}</svg>,
  flat: <svg viewBox="0 0 64 30" aria-hidden="true">{[0, 1, 2, 3].map(i => card(2.5 + i * 15.5))}</svg>,
};

export function HandSettings({ close }: { close: () => void }) {
  return (
    <Backdrop id="hand-settings" cls="anchored" dismiss={close}>
      <div class="hand-panel" role="dialog" aria-label={t('lblWebHandSettings')}>
        <div class="hand-head"><Icon d={ICONS.cog} />{t('lblWebHandSettings')}</div>
        {HAND.map(def => {
          const value = setting(def.key);
          if (def.type === 'choice') {
            return (
              <div key={def.key} class="hand-row">
                <span>{def.label}</span>
                <span class={def.key === 'handLayout' ? 'seg pictured' : 'seg'} role="group" aria-label={def.label}>
                  {def.options.map(([id, label]) => (
                    <button key={id} type="button" aria-pressed={value === id} onClick={() => set(def.key, id)}>{def.key === 'handLayout' && LAYOUTS[id]}{label}</button>
                  ))}
                </span>
              </div>
            );
          }
          return (
            <label key={def.key} class="hand-row">
              <span>{def.label}</span>
              <Control def={def} />
            </label>
          );
        })}
      </div>
    </Backdrop>
  );
}
