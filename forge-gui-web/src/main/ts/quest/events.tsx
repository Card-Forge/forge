// What the Duels and Challenges pages share: the world's heading, the events to choose from, and what the player brings to one

import type { ComponentChildren } from 'preact';
import { DeckRow } from '../campaign/campaign';
import { artUrl } from '../sleeves';
import type { Actions } from '../actions';
import type { QuestDuels } from '../protocol';
import { t, type TextKey } from '../text';
import { Select } from '../select';
import { changeUi } from '../ui';
import { GeneratedBadge } from './badge';

/** A duel's difficulty by its number, 1 to 5. The random opponent has none. */
const DIFFICULTY: TextKey[] = ['lblEasy', 'lblMedium', 'lblHard', 'lblExpert', 'lblWebQuestWild'];

/** How hard a duel is, as filled bars with the word beside them. The word means it can be read without colour. */
export function Difficulty({ n }: { n: number }) {
  const word = t(DIFFICULTY[n - 1]);
  return (
    <span class="qu-diff" title={word}>
      {[1, 2, 3, 4].map(i => <i key={i} class={i <= n ? 'on' : undefined} />)}
      <span>{word}</span>
    </span>
  );
}

/** The page's list: the world and its buttons, a line of status, and the events. */
export function EventList({ duels, prompt, actions, buttons, status, children }: {
  duels: QuestDuels; prompt: string; actions: Actions; buttons?: ComponentChildren; status: ComponentChildren; children: ComponentChildren;
}) {
  return (
    <div class="qu-list">
      <div class="qu-list-head">
        <h2>{duels.world}</h2>{duels.worldGenerated && <GeneratedBadge />}<p>{prompt}</p>
        <span class="sp" />
        {buttons}
        {/* Desktop has these beside the duels and the challenges too */}
        <button onClick={() => actions.questTravel()}>{t('btnTravel')}</button>
        {duels.canUnlock && <button onClick={() => actions.questUnlock()}>{t('btnUnlockSets')}</button>}
      </div>
      <div class="qu-status">{status}</div>
      <div class="qu-events">{children}</div>
    </div>
  );
}

/** An event to choose. unknown hides its picture. marks sit under its title, and foot is its last line. */
export function EventTile({ title, face, unknown, description, marks, foot, chosen, choose }: {
  title: string; face?: string; unknown?: boolean; description: string; marks: ComponentChildren; foot: ComponentChildren; chosen: boolean; choose: () => void;
}) {
  return (
    <button class="qu-ev" aria-pressed={chosen} onClick={choose}>
      {unknown
        ? <span class="a unknown"><b>?</b></span>
        : <span class="a" style={{ backgroundImage: face ? `url("${artUrl(face)}")` : undefined }} />}
      <span class="t">
        <b>{title}</b>
        {marks && <span class="l">{marks}</span>}
        {description && <p>{description}</p>}
        {foot && <span class="f">{foot}</span>}
      </span>
    </button>
  );
}

/** What the player brings to a duel or a challenge, at the foot of the panel: the deck, the pet, the plant, the match length and the start button. fixedDeck means the challenge supplies its own deck, and noPets that it allows none. */
export function Brings({ page, actions, zoom, start, label, fixedDeck, noPets }: {
  page: QuestDuels; actions: Actions; zoom: (image: string | null) => void; start: () => void; label: string; fixedDeck?: boolean; noPets?: boolean;
}) {
  const pets = noPets ? [] : page.pets;
  const plant = pets.find(p => p.slot === 0);
  const pet = pets.find(p => p.slot === 1);
  const summon = (name: string) => t('lblSummon').replace('%n', name);
  const problem = fixedDeck ? null : page.deckProblem;
  return <>
    {fixedDeck
      ? <DeckRow name={t('lblWebQuestChallengeDeck')} line="" problem={false} zoom={zoom} />
      : <DeckRow name={page.deck || t('lblWebDeckCatalogNoDeck')} line={page.deck ? t('lblCurrentDeck2') : ''} problem={!!page.deck && !!page.deckProblem} zoom={zoom}
          change={() => changeUi(u => { u.questTab = 'decks'; })} />}
    {pet && (
      <div class="qu-row">
        <span>{t('lblWebQuestPet')}</span>
        <Select label={t('lblWebQuestPet')} value={pet.chosen ?? ''} change={v => actions.questPet(1, v || null)}
          choices={[{ value: '', label: t('lblDontSummonAPet') }, ...pet.pets.map(p => ({ value: p, label: summon(`"${p}"`) }))]} />
      </div>
    )}
    {plant && (
      <div class="qu-row">
        <span>{t('lblPlant')}</span>
        <label class="qu-check">
          <input type="checkbox" checked={plant.chosen != null} onChange={e => actions.questPet(0, e.currentTarget.checked ? plant.pets[0] : null)} />
          {summon(t('lblPlant'))}
        </label>
      </div>
    )}
    {page.matchLengths.length > 1 && (
      <div class="qu-row">
        <span>{t('lblMatch')}</span>
        <span class="seg" role="group">
          {page.matchLengths.map(n => (
            <button key={n} aria-pressed={n === page.matchLength} onClick={() => actions.questMatchLength(n)}>{t('lblWebLimitedBestOf', n)}</button>
          ))}
        </span>
      </div>
    )}
    {problem && <p class="camp-warn">{problem}</p>}
    <button class="primary camp-big" disabled={!!problem} onClick={start}>{label}</button>
  </>;
}
