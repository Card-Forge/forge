// The parts the puzzles and the gauntlets pages share: the page's head, its progress, and a list of rows with the chosen one's details

import type { ComponentChildren } from 'preact';
import { useLayoutEffect, useRef } from 'preact/hooks';
import { BackButton, backStep, HeadControls, PageHeader, PhoneHead, SetupHead, WAY_NAMES } from './header';
import { isPortrait } from './form';
import { Select } from './select';
import { changeUi } from './ui';
import { t } from './text';
import type { Model } from './model';

/** A page under the challenges on the start page. leave goes back there. at is a page opened from this one, and its back returns to this one. */
export function ChallengePage({ model, title, leave, at, sub, children }: {
  model: Model; title: string; leave: () => void; at?: { title: string; back: () => void } | null; sub?: ComponentChildren; children: ComponentChildren;
}) {
  const trail = [
    { label: t('lblStart'), go: () => { changeUi(u => { u.menuChoice = null; }); leave(); } },
    { label: WAY_NAMES.play, go: () => { changeUi(u => { u.menuChoice = 'play'; }); leave(); } },
    ...(at ? [{ label: title, go: at.back }, { label: at.title }] : [{ label: title }]),
  ];
  const heading = at?.title ?? title;
  return (
    <div class="limited-page">
      {isPortrait()
        ? <PhoneHead back={backStep(trail)} title={heading} />
        : (
          <PageHeader class="limited-head">
            <div class="head-right">
              <HeadControls />
              <BackButton trail={trail} />
            </div>
          </PageHeader>
        )}
      <SetupHead trail={trail} title={heading} sub={sub} />
      {model.error && <p class="limited-error">{model.error}</p>}
      {children}
    </div>
  );
}

export const Progress = ({ done, total, text }: { done: number; total: number; text: string }) => (
  <span class="puzzle-progress">
    <span class="track" aria-hidden="true"><i style={{ width: `${(100 * done) / total}%` }} /></span>
    {text}
  </span>
);

/** A filter's menu. Its first choice, any, narrows nothing. */
export const Narrow = <T extends string>({ value, label, any, choices, change }: {
  value: T | ''; label: string; any: string; choices: { value: T; label: string }[]; change: (value: T | '') => void;
}) => (
  <Select<T | ''> value={value} label={label} cls={value ? 'on' : undefined} change={change} choices={[{ value: '', label: any }, ...choices]} />
);

export const Ribbon = ({ text }: { text: string }) => <span class="puzzle-ribbon">{text}</span>;

/** The rows, of which the one with aria-pressed is chosen. The arrow keys choose the next or previous one. open is the chosen row's id once the player has chosen one. */
export function Rows({ open, children }: { open: string | null; children: ComponentChildren }) {
  const root = useRef<HTMLDivElement>(null);
  const arrived = useRef(false);
  useLayoutEffect(() => {
    // After a match, the page returns to the row it was started from. On a phone, closing the details above a row moves that row
    if (open) root.current?.querySelector('.puzzle-row[aria-pressed="true"]')?.scrollIntoView({ block: arrived.current ? 'nearest' : 'center' });
    arrived.current = true;
  }, [open]);
  const step = (e: KeyboardEvent & { currentTarget: HTMLElement }) => {
    if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
    const buttons = [...e.currentTarget.querySelectorAll<HTMLButtonElement>('.puzzle-row')];
    const at = buttons.indexOf(document.activeElement as HTMLButtonElement);
    const next = at < 0 ? undefined : buttons[at + (e.key === 'ArrowDown' ? 1 : -1)];
    if (!next) return;
    e.preventDefault();
    next.focus();
    next.click();
  };
  return <div ref={root} onKeyDown={step}>{children}</div>;
}
