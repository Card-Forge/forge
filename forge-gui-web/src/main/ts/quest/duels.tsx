import { useState } from 'preact/hooks';
import { SidePanel } from '../campaign/campaign';
import { Pips } from '../symbols';
import type { Actions } from '../actions';
import type { QuestDuels } from '../protocol';
import { t } from '../text';
import { Brings, Difficulty, EventList, EventTile } from './events';

export function Duels({ page, actions }: { page: QuestDuels; actions: Actions }) {
  const [chosen, setChosen] = useState(0);
  const [zoom, setZoom] = useState<string | null>(null);
  // The list is new after every match, so a choice past its end falls back to the last duel
  const duel = page.duels[Math.min(chosen, page.duels.length - 1)];
  return (
    <div class="camp-map">
      <EventList duels={page} prompt={t('lblSelectNextDuel')} actions={actions}
        status={<>
          <span class="camp-chip"><b>{page.wins}</b> {t('lblWins')}</span>
          <span class="camp-chip"><b>{page.losses}</b> {t('lblLosses')}</span>
          <span class="camp-chip">{t('lblWinStreak')}: <b>{page.streak}</b> ({t('lblBest')}: {page.bestStreak})</span>
          {page.nextChallenge && <span>{page.nextChallenge}</span>}
        </>}>
        {page.duels.map(d => <EventTile key={d.index} title={d.title} face={d.face} unknown={d.random} description={d.description}
          marks={d.difficulty > 0 && <Difficulty n={d.difficulty} />} foot={d.colors && <span class="pips"><Pips colors={d.colors} /></span>}
          chosen={d === duel} choose={() => setChosen(d.index)} />)}
      </EventList>
      {duel && (
        <SidePanel kicker={t('lblWebQuestDuel')} where={duel.colors ? <span class="pips"><Pips colors={duel.colors} /></span> : undefined}
          title={duel.title} art={duel.face} zoom={zoom} setZoom={setZoom}
          foot={<Brings page={page} actions={actions} zoom={setZoom} start={() => actions.questDuel(duel.index)} label={t('lblWebQuestStartDuel')} />}>
          {duel.difficulty > 0 && <div class="camp-chips"><Difficulty n={duel.difficulty} /></div>}
          {duel.description && <p class="camp-desc">{duel.description}</p>}
        </SidePanel>
      )}
    </div>
  );
}
