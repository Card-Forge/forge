import { t } from '../text';

/** Marks a world whose duels were generated from decks found online. It is in its own file so that the travel dialog, which any page can show, does not load the quest pages. */
export function GeneratedBadge() {
  return <span class="qu-gen" title={t('lblWebQuestGeneratedTip')}>{t('lblWebFinderSourceGenerated')}</span>;
}
