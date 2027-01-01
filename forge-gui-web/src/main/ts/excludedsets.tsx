// The Excluded Sets picker, opened from the host's options. It works as desktop's and mobile's do, and saves when it closes

import type { ComponentChildren } from 'preact';
import { useEffect, useRef, useState } from 'preact/hooks';
import type { Actions } from './actions';
import type { Model } from './model';
import type { ExcludedSets, ExclusionSet } from './protocol';
import { OptionsDialog } from './options';
import { setExcludedSetCount } from './settings';
import { useTwoPress } from './hooks';
import { isPortrait } from './form';
import { ICONS, Icon } from './icons';
import { t, tNodes } from './text';

interface Marks {
  tags: Set<string>;
  ticked: Set<string>;
  /** Sets with only their tagged prints excluded. A set is shown so only while a ticked category covers it in part. */
  partly: Set<string>;
}

export function ExcludedSetsDialog({ model, actions, close }: { model: Model; actions: Actions; close: () => void }) {
  // A list from an earlier opening may be out of date, so the picker waits for the one it asks for
  const [stale] = useState(model.excludedSets);
  const data = model.excludedSets !== stale ? model.excludedSets : null;
  const [marks, setMarks] = useState<Marks | null>(null);
  const [find, setFind] = useState('');
  const [helpOpen, setHelpOpen] = useState(false);
  const [armed, clearPress] = useTwoPress();
  const saved = useRef<Marks | null>(null);
  saved.current = marks;
  useEffect(() => {
    actions.askExcludedSets();
    // Escape and the backdrop close the dialog without its close button, so the marks are saved when it goes
    return () => {
      const m = saved.current;
      if (!m) return;
      actions.setExcludedSets([...m.ticked], [...m.partly].filter(code => !m.ticked.has(code)), [...m.tags]);
      setExcludedSetCount(m.ticked.size);
    };
  }, []);
  useEffect(() => {
    if (data && !marks) setMarks({ tags: new Set(data.tags.filter(tg => tg.excluded).map(tg => tg.id)), ticked: new Set(data.ticked), partly: new Set(data.partly) });
  }, [data]);
  const narrow = isPortrait();
  const help = <p class="hint">{t('lblExcludedSetsHelp')}</p>;
  return (
    <OptionsDialog title={t('lblExcludedSets')} kind="excluded-dialog" close={close} footer={shut => <>
      <span class="excluded-count">{tNodes('lblExcludedSetsCount', <b>{marks?.ticked.size ?? 0}</b>)}</span>
      <button class="primary" onClick={shut}>{t('lblDone')}</button>
    </>}>
      {narrow && (
        <button class={helpOpen ? 'help-toggle open' : 'help-toggle'} aria-expanded={helpOpen} onClick={() => setHelpOpen(!helpOpen)}>
          <Icon d={ICONS.next} />{t(helpOpen ? 'lblHideHelp' : 'lblShowHelp')}
        </button>
      )}
      {(!narrow || helpOpen) && help}
      {!data || !marks ? <p class="hint">{t('lblLoadingEllipsis')}</p> : <>
        <div class="excluded-tags" role="group">
          {data.tags.map(tg => (
            <Check key={tg.id} state={marks.tags.has(tg.id) ? 'true' : 'false'} onClick={() => setMarks(toggleTag(data, marks, tg.id))}>
              <span class="xs-name">{t('lblExcludeTag', tg.name)}</span>
            </Check>
          ))}
        </div>
        <div class="excluded-tools">
          <input type="search" placeholder={t('lblSearch')} aria-label={t('lblSearch')} value={find} onInput={e => setFind(e.currentTarget.value)} />
          <button class={armed ? 'clear-all armed' : 'clear-all'} disabled={!marks.tags.size && !marks.ticked.size && !marks.partly.size}
            onClick={clearPress(() => setMarks({ tags: new Set(), ticked: new Set(), partly: new Set() }))}>
            {t(armed ? 'lblWebExcludedSetsClearAgain' : 'lblClearSelection')}
          </button>
        </div>
        <SetList data={data} marks={marks} find={find} toggle={set => setMarks(toggleSet(data, marks, set))} />
      </>}
    </OptionsDialog>
  );
}

function SetList({ data, marks, find, toggle }: { data: ExcludedSets; marks: Marks; find: string; toggle: (set: ExclusionSet) => void }) {
  const names = new Map(data.tags.map(tg => [tg.id, tg.name]));
  const words = find.trim().toLowerCase();
  const list = useRef<HTMLDivElement>(null);
  useEffect(() => { list.current!.scrollTop = 0; }, [words]);
  const groups = data.groups.map(g => ({
    name: g.name,
    sets: g.sets.map(set => {
      const note = partialNote(data, marks.tags, set);
      const ticked = marks.ticked.has(set.code);
      const partly = !ticked && !!note && marks.partly.has(set.code);
      return { set, ticked, note: partly ? note : null, tags: set.tags.map(tag => names.get(tag) ?? tag).join(', ') };
    }).filter(r => !words || r.set.name.toLowerCase().includes(words) || r.set.code.toLowerCase() === words
      || r.tags.toLowerCase().includes(words) || !!r.note?.toLowerCase().includes(words)),
  })).filter(g => g.sets.length);
  return (
    <div class="excluded-list" ref={list}>
      {!groups.length && <p class="hint">{t('lblWebExcludedSetsNoMatch')}</p>}
      {groups.map(g => (
        <section key={g.name} class="excluded-group" aria-label={g.name}>
          <h4>{g.name}</h4>
          {g.sets.map(r => (
            <Check key={r.set.code} state={r.ticked ? 'true' : r.note ? 'mixed' : 'false'} onClick={() => toggle(r.set)}>
              <span class="xs-name">{r.set.name}</span>
              <span class="xs-tags">{r.tags}</span>
              <span class="xs-code">{r.set.code}</span>
              {r.note && <span class="xs-note">{r.note}</span>}
            </Check>
          ))}
        </section>
      ))}
    </div>
  );
}

function Check({ state, onClick, children }: { state: 'true' | 'false' | 'mixed'; onClick: () => void; children: ComponentChildren }) {
  return <button class="xs-check" role="checkbox" aria-checked={state} onClick={onClick}><i class="xs-box" />{children}</button>;
}

/** The note for a set that ticked categories cover only in part, or null when none of its prints is in one or one covers it whole. */
function partialNote(data: ExcludedSets, tags: Set<string>, set: ExclusionSet): string | null {
  if (set.tags.some(tag => tags.has(tag))) return null;
  const names = data.tags.filter(tg => tags.has(tg.id) && set.printTags.includes(tg.id)).map(tg => tg.name);
  return names.length ? t('lblOnlyTagPrintsExcluded', names.join(', ')) : null;
}

/** Ticks or unticks a category, with the sets it covers. A set the player ticked whole stays ticked while a category still covers it in part. */
function toggleTag(data: ExcludedSets, marks: Marks, id: string): Marks {
  const tags = new Set(marks.tags);
  if (!tags.delete(id)) tags.add(id);
  const ticked = new Set(marks.ticked);
  const partly = new Set(marks.partly);
  for (const set of data.groups.flatMap(g => g.sets)) {
    if (!set.tags.includes(id) && !set.printTags.includes(id)) continue;
    const tickedWhole = !!partialNote(data, marks.tags, set) && marks.ticked.has(set.code);
    const isPartial = !!partialNote(data, tags, set);
    const tick = set.tags.some(tag => tags.has(tag)) || (isPartial && tickedWhole);
    if (tick) ticked.add(set.code);
    else ticked.delete(set.code);
    if (isPartial && !tick) partly.add(set.code);
    else partly.delete(set.code);
  }
  return { tags, ticked, partly };
}

/** A set that ticked categories cover in part cycles from partly ticked to ticked to unticked. Any other set is ticked or unticked. */
function toggleSet(data: ExcludedSets, marks: Marks, set: ExclusionSet): Marks {
  const ticked = new Set(marks.ticked);
  const partly = new Set(marks.partly);
  if (!partialNote(data, marks.tags, set)) {
    if (!ticked.delete(set.code)) ticked.add(set.code);
  } else if (partly.delete(set.code)) {
    ticked.add(set.code);
  } else if (!ticked.delete(set.code)) {
    partly.add(set.code);
  }
  return { tags: marks.tags, ticked, partly };
}
