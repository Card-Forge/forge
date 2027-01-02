import { useEffect, useState } from 'preact/hooks';
import { SidePanel } from '../campaign/campaign';
import { Brings, Difficulty, EventList, EventTile } from './events';
import type { Actions } from '../actions';
import type { QuestChallenges, QuestDuels } from '../protocol';
import { t } from '../text';
import { Price } from './credits';

/** Names of cards a side starts with in play, as chips. */
function Starting({ title, cards }: { title: string; cards: string[] }) {
  if (!cards.length) return null;
  return (
    <div>
      <span class="camp-kicker">{title}</span>
      <div class="camp-chips">{cards.map((c, i) => <span key={i} class="camp-chip">{c}</span>)}</div>
    </div>
  );
}

export function Challenges({ page, duels, actions }: { page: QuestChallenges | null; duels: QuestDuels; actions: Actions }) {
  const [chosen, setChosen] = useState<string | null>(null);
  const [zoom, setZoom] = useState<string | null>(null);
  useEffect(() => { actions.questChallenges(); }, []);
  if (!page) return <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>;
  const challenge = page.challenges.find(c => c.id === chosen) ?? page.challenges[0];
  return (
    <div class="camp-map">
      <EventList duels={duels} prompt={t('lblWhichChallenge')} actions={actions}
        buttons={page.zeppelin && <button disabled={page.zeppelinUsed} onClick={() => actions.questZeppelin()}>{t('cbLaunchZeppelin')}</button>}
        status={<>
          <span class="camp-chip">{t('lblWebQuestOpenOf', page.challenges.length, page.max)}</span>
          {page.nextIn && <span>{page.nextIn}</span>}
        </>}>
        {page.challenges.map(c => <EventTile key={c.id} title={c.title} face={c.face} description={c.description}
          marks={<>
            {c.difficulty > 0 && <Difficulty n={c.difficulty} />}
            {c.repeatable && <span class="camp-chip">{t('lblWebQuestRepeatable')}</span>}
          </>}
          foot={<><Price n={c.credits} />{c.cardReward > 0 && <span>{t('lblWebNCards', c.cardReward)}</span>}</>}
          chosen={c === challenge} choose={() => setChosen(c.id)} />)}
      </EventList>
      {challenge && (
        <SidePanel kicker={t('lblWebQuestChallenge')} title={challenge.title} art={challenge.face} zoom={zoom} setZoom={setZoom}
          foot={<Brings page={duels} actions={actions} zoom={setZoom} start={() => actions.questChallenge(challenge.id)} label={t('lblWebQuestStartChallenge')}
            fixedDeck={challenge.fixedDeck} noPets={!challenge.useBazaar} />}>
          {challenge.difficulty > 0 && <div class="camp-chips"><Difficulty n={challenge.difficulty} /></div>}
          {challenge.description && <p class="camp-desc">{challenge.description}</p>}
          <dl class="qu-facts">
            <dt>{t('lblWebQuestOpponentLife')}</dt><dd>{challenge.aiLife}</dd>
            {challenge.humanLife != null && <><dt>{t('lblWebQuestYourLife')}</dt><dd>{challenge.humanLife}</dd></>}
            <dt>{t('lblWebQuestBounty')}</dt><dd><Price n={challenge.credits} /></dd>
          </dl>
          <Starting title={t('lblWebQuestYouStartWith')} cards={challenge.humanCards} />
          <Starting title={t('lblWebQuestOpponentStartsWith')} cards={challenge.aiCards} />
        </SidePanel>
      )}
    </div>
  );
}
