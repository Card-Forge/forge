import { changeUi, ui } from '../ui';
import { isPortrait } from '../form';
import { ICONS, Icon } from '../icons';
import type { ConquestTab } from './register';
import { CampaignPages, CampaignShelf, CampaignShell, Purse, Saves, Stats, slideTab } from '../campaign/campaign';
import { ConquestMap } from './map';
import { Party } from './party';
import { Collection } from './collection';
import { NewConquest } from './new';
import { Aether } from './aether';
import { Planes } from './planes';
import { artUrl } from '../sleeves';
import { ConquestReveal, wheelLabels } from './reward';
import { setting } from '../settings';
import { Dropdown } from '../dialog';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { ChaosWheelOutcome, ConquestSave } from '../protocol';
import { t, type TextKey } from '../text';
import { hideBroken } from '../images';
import { Select } from '../select';

export function Conquest({ model, actions }: { model: Model; actions: Actions }) {
  const saves = model.conquestSaves;
  return (
    <CampaignShell model={model} actions={actions} icons={['IMG_AETHER_SHARD', 'IMG_PW_BADGE_COMMON']}
      shelf={(creating, setCreating) => (
        <CampaignShelf model={model} actions={actions} creating={creating} setCreating={setCreating}
          words={{ mode: t('lblPlanarConquest'), new: t('lblWebConquestNew'), yours: t('lblWebConquestYours'), reading: t('lblLoadingExistingConquests') }}
          form={<NewConquest model={model} actions={actions} />}
          saves={saves && <Shelf saves={saves.saves} current={saves.current} actions={actions} create={() => setCreating(true)} />} />
      )}
      open={() => <Campaign model={model} actions={actions} />} />
  );
}

function Shelf({ saves, current, actions, create }: { saves: ConquestSave[]; current?: string; actions: Actions; create: () => void }) {
  return (
    <Saves rows={saves} current={current} cls="cq-save" actions={actions} create={{ title: t('lblWebConquestNew'), go: create }}
      art={s => (
        <div class="cq-save-art" style={{ backgroundImage: `url("${artUrl(s.art)}")` }}>
          <img class="cq-medal" alt="" src={artUrl(s.walkerImage)} onError={hideBroken} />
        </div>
      )}
      sub={s => `${s.planeswalker} - ${s.plane}`}
      mid={s => <>
        <div class="camp-pbar"><i style={{ width: `${s.total ? 100 * s.conquered / s.total : 0}%` }} /></div>
        <span class="ev-line dim">
          <b class="pct">{s.conquered} / {s.total}</b>
          <span class="sp" />
          {t('lblWebNCards', s.cards)}
          <Purse icon="IMG_AETHER_SHARD" n={s.shards} label={t('lblAetherShards')} />
          <Purse icon="IMG_PW_BADGE_COMMON" n={s.emblems} label={t('lblPlaneswalkEmblems')} />
        </span>
      </>}
      words={{ name: t('lblConquestName'), ask: s => t('lblAreYouSuerDeleteConquest', s.name) }}
      // The server forgets a queued Chaos Wheel result when a save opens
      play={() => { ui.conquestWheel = ''; }} />
  );
}

const DEV_WHEEL: ChaosWheelOutcome[] = ['BOOSTER', 'DOUBLE_BOOSTER', 'SHARDS', 'DOUBLE_SHARDS', 'PLANESWALK', 'CHAOS'];
const TABS: [ConquestTab, TextKey][] = [['map', 'lblTheMultiverse'], ['aether', 'lblTheAether'], ['party', 'lblCommanders'],
  ['collection', 'lblCollection'], ['planes', 'lblPlaneswalk'], ['stats', 'lblStatistics']];

/**
 * Dev mode: sets where the next Chaos Wheel stops, so each reward can be tested. It is marked as a dev tool, like the match's dev menu, so it is not taken for a reward.
 * On the desktop it is an icon that names the queued result. On a phone it is a row of the header's menu, under a Dev Mode heading.
 */
function DevWheel({ actions }: { actions: Actions }) {
  const labels: Record<string, string> = wheelLabels();
  const name = (o: string) => (o ? labels[o] : t('lblRandom'));
  const choose = (o: string) => {
    changeUi(u => { u.conquestWheel = o; });
    actions.devConquestWheel((o || undefined) as ChaosWheelOutcome | undefined);
  };
  const tool = `${t('lblDevMode')} · ${t('lblWebConquestDevWheel')}`;
  if (isPortrait()) {
    return <>
      <hr class="ph-menu-sep" />
      <small class="ph-menu-head">{t('lblDevMode')}</small>
      <label class="ph-menu-row"><Icon d={ICONS.dev} />{t('lblWebConquestDevWheel')}
        <Select label={t('lblWebConquestDevWheel')} value={ui.conquestWheel} change={choose} choices={['', ...DEV_WHEEL].map(o => ({ value: o, label: name(o) }))} />
      </label>
    </>;
  }
  const queued = ui.conquestWheel ? labels[ui.conquestWheel] : '';
  return (
    <Dropdown cls="menu-anchor" block button={(open, toggle) => (
      <button class={queued ? 'camp-dev set' : 'camp-dev'} aria-expanded={open} title={tool} aria-label={queued ? `${tool}: ${queued}` : tool} onClick={toggle}>
        <Icon d={ICONS.dev} />{queued && <span>{queued}</span>}
      </button>
    )}>
      {close => (
        <div class="deck-menu" role="menu" aria-label={tool}>
          <small class="camp-dev-head">{tool}</small>
          {['', ...DEV_WHEEL].map(o => (
            <button key={o} role="menuitemradio" aria-checked={o === ui.conquestWheel} onClick={() => {
              close();
              choose(o);
            }}>{name(o)}</button>
          ))}
        </div>
      )}
    </Dropdown>
  );
}

function Page({ tab, model, actions }: { tab: ConquestTab; model: Model; actions: Actions }) {
  switch (tab) {
    case 'aether': return <Aether model={model} actions={actions} />;
    case 'party': return <Party model={model} actions={actions} />;
    case 'collection': return <Collection model={model} actions={actions} />;
    case 'planes': return <Planes model={model} actions={actions} />;
    case 'stats': return <Stats model={model} actions={actions} first={model.conquestState?.plane} />;
    default: return <ConquestMap actions={actions} state={model.conquestState!} held={!!model.reward} />;
  }
}

function Campaign({ model, actions }: { model: Model; actions: Actions }) {
  if (!model.campaignBar || !model.conquestState) return <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>;
  const plane = model.conquestState.plane;
  return (
    <CampaignPages model={model} actions={actions} tabs={TABS} tab={ui.conquestTab}
      setTab={tab => slideTab(TABS, ui.conquestTab, tab, u => { u.conquestTab = tab; })}
      Reveal={ConquestReveal} extra={setting('devMode') && <DevWheel actions={actions} />}
      page={key => <Page key={`${key} ${plane}`} tab={ui.conquestTab} model={model} actions={actions} />} />
  );
}
