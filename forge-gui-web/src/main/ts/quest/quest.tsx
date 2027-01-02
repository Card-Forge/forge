import { useEffect } from 'preact/hooks';
import { ui } from '../ui';
import type { QuestTab } from './register';
import { CampaignPages, CampaignShelf, CampaignShell, Purse, Saves, Stats, slideTab } from '../campaign/campaign';
import { Reveal } from '../campaign/reward';
import { Duels } from './duels';
import { Decks } from './decks';
import { Collection, Shop } from './shop';
import { Challenges } from './challenges';
import { Bazaar } from './bazaar';
import { Tournaments } from './tournaments';
import { NewQuest } from './new';
import { CREDITS, LIFE } from './credits';
import { forgetWorld, openWorld } from './portal';
import { artUrl } from '../sleeves';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { QuestSave } from '../protocol';
import { t, type TextKey } from '../text';

const TABS: [QuestTab, TextKey][] = [['duels', 'lblDuels'], ['challenges', 'lblChallenges'], ['tournaments', 'lblTournaments'], ['decks', 'lblQuestDecks'],
  ['collection', 'lblCollection'], ['shop', 'lblSpellShop'], ['bazaar', 'lblBazaar'], ['stats', 'lblStatistics']];

export function Quest({ model, actions }: { model: Model; actions: Actions }) {
  const saves = model.questSaves;
  useEffect(() => openWorld(model.questDuels), [model.questDuels]);
  useEffect(() => { if (model.error) forgetWorld(); }, [model.error]);
  return (
    <CampaignShell model={model} actions={actions} icons={[CREDITS, LIFE]}
      shelf={(creating, setCreating) => (
        <CampaignShelf model={model} actions={actions} creating={creating} setCreating={setCreating}
          words={{ mode: t('lblQuestMode'), new: t('lblWebQuestNew'), yours: t('lblWebQuestYours'), reading: t('lblLoadingExistingQuests') }}
          form={<NewQuest model={model} actions={actions} />}
          saves={saves && <Shelf saves={saves.saves} current={saves.current} actions={actions} create={() => setCreating(true)} />} />
      )}
      open={() => <Campaign model={model} actions={actions} />} />
  );
}

function Shelf({ saves, current, actions, create }: { saves: QuestSave[]; current?: string; actions: Actions; create: () => void }) {
  return (
    <Saves rows={saves} current={current} cls="qu-save" actions={actions} create={{ title: t('lblWebQuestNew'), line: t('lblWebQuestNewLine'), go: create }}
      art={s => <div class="qu-save-art" style={{ '--art': s.art ? `url("${artUrl(s.art)}")` : 'none' }}><span>{s.world}</span></div>}
      sub={s => [s.mode, s.difficulty].filter(Boolean).join(' · ')}
      mid={s => <>
        <span class="ev-line">{s.rank}</span>
        <span class="ev-line dim">
          <b class="pct">{t('lblXWinOfYLost', s.wins, s.losses)}</b>
          <span class="sp" />
          {t('lblWebNCards', s.cards)}
          <Purse icon={CREDITS} n={s.credits} label={t('lblCredits')} />
        </span>
      </>}
      words={{ name: t('TitQuestNewName'), ask: s => `${t('lblConfirmDelete')} '${s.name}'?` }} />
  );
}

function Campaign({ model, actions }: { model: Model; actions: Actions }) {
  if (!model.campaignBar || !model.questDuels || !model.questDecks) return <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>;
  const { fantasy } = model.questDuels;
  const tabs = fantasy ? TABS : TABS.filter(([id]) => id !== 'bazaar');
  return (
    <CampaignPages model={model} actions={actions} tabs={tabs} tab={ui.questTab}
      setTab={tab => slideTab(tabs, ui.questTab, tab, u => { u.questTab = tab; })} Reveal={Reveal}
      page={key => <Page key={key} tab={ui.questTab} fantasy={fantasy} model={model} actions={actions} />} />
  );
}

function Page({ tab, fantasy, model, actions }: { tab: QuestTab; fantasy: boolean; model: Model; actions: Actions }) {
  switch (tab) {
    case 'decks': return <Decks page={model.questDecks!} model={model} actions={actions} />;
    case 'shop': return <Shop model={model} actions={actions} />;
    case 'collection': return <Collection model={model} actions={actions} />;
    case 'stats': return <Stats model={model} actions={actions} />;
    case 'tournaments': return <Tournaments model={model} page={model.questTournaments} actions={actions} />;
    case 'challenges': return <Challenges page={model.questChallenges} duels={model.questDuels!} actions={actions} />;
    case 'bazaar': return fantasy ? <Bazaar model={model} actions={actions} /> : <Duels page={model.questDuels!} actions={actions} />;
    default: return <Duels page={model.questDuels!} actions={actions} />;
  }
}
