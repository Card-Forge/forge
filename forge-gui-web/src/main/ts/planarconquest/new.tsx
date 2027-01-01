// Starting a conquest. The form requests the planes, then a plane's commanders, then a commander's planeswalkers, as each choice is made

import { useEffect, useState } from 'preact/hooks';
import { artUrl } from '../sleeves';
import { imageUrl, hideBroken } from '../images';
import { Pip, Pips } from '../symbols';
import type { Step, Ticket } from '../stepform';
import { anyOf, useRoll } from '../roll';
import { NewSaveForm, RandomAll } from '../campaign/newsave';
import { Prefs } from '../campaign/campaign';
import { ICONS, Icon } from '../icons';
import { endPlaneswalk, planeswalk } from '../campaign/planeswalk';
import type { Actions } from '../actions';
import type { Model } from '../model';
import type { ConquestCardOption, ConquestOptions, ConquestPlaneOption } from '../protocol';
import { t, formatNumber } from '../text';

interface NewValue { plane?: string; commander?: string; planeswalker?: string }

export function NewConquest({ model, actions }: { model: Model; actions: Actions }) {
  const [value, setValue] = useState<NewValue>({});
  const [prefs, setPrefs] = useState(false);
  // Randomize all picks a plane, then a commander and a planeswalker as each list arrives from the server
  const [luck, setLuck] = useState(false);
  useEffect(() => { actions.conquestOptions(value.plane, value.commander); }, [value.plane, value.commander]);
  // A refused conquest has no map to open on, so its opening ends and the form shows why
  useEffect(() => { if (model.error) endPlaneswalk(); }, [model.error]);
  const options = model.conquestOptions;
  // Each list belongs to the plane or commander it was requested for. A list for an older choice is not shown for a newer one
  const commanders = options && options.plane === value.plane ? options.commanders ?? null : null;
  const walkers = options && options.plane === value.plane && options.commander === value.commander ? options.planeswalkers ?? null : null;
  useEffect(() => {
    if (!luck || !options) return;
    if (!value.plane) setValue({ plane: anyOf(options.planes).name });
    else if (!value.commander) { if (commanders?.length) setValue(v => ({ ...v, commander: anyOf(commanders).name })); }
    else if (!value.planeswalker) { if (walkers?.length) setValue(v => ({ ...v, planeswalker: anyOf(walkers).name })); }
    else setLuck(false);
  });
  if (!options) return <p class="muted pools-wait">{t('lblLoadingEllipsis')}</p>;
  const create = (name: string) => {
    const chosen = options.planes.find(p => p.name === value.plane);
    if (chosen) planeswalk(t('lblWebConquestPlaneswalkTo'), chosen.name, t('lblWebConquestEventsLeft', chosen.events), chosen.art);
    actions.conquestCreate({ name, plane: value.plane!, commander: value.commander!, planeswalker: value.planeswalker! });
  };
  const steps: Step<NewValue>[] = [
    {
      id: 'plane', label: t('lblWebConquestStartingPlane'), short: t('lblPlane'), hint: '', fields: ['plane'],
      answer: v => v.plane ?? null,
      render: (_, set) => <PlaneTiles planes={options.planes} pick={plane => set({ plane })} />,
    },
    {
      id: 'commander', label: t('lblSelectStartingCommander'), short: t('lblCommander'), hint: '', fields: ['commander'],
      answer: v => v.commander ?? null,
      render: (_, set) => <CardPick rows={commanders} pick={commander => set({ commander })} />,
    },
    {
      id: 'planeswalker', label: t('lblSelectStartingPlaneswalker'), short: t('lblPlaneswalker'), hint: '', fields: ['planeswalker'],
      answer: v => v.planeswalker ?? null,
      render: (_, set) => <CardPick rows={walkers} pick={planeswalker => set({ planeswalker })} />,
    },
  ];
  const ticket: Ticket<NewValue> = {
    kicker: t('lblWebConquestNew'),
    title: v => v.plane || t('lblPlanarConquest'),
    picture: v => <Picture value={v} options={options} />,
    rows: v => [[t('lblPlane'), v.plane ?? null], [t('lblCommander'), v.commander ?? null], [t('lblPlaneswalker'), v.planeswalker ?? null],
      [t('lblStartingShards'), formatNumber(options.startShards)]],
    note: '',
    extra: <>
      <RandomAll disabled={luck} pick={() => { setValue({}); setLuck(true); }} />
      <button class="ticket-prefs" onClick={() => setPrefs(true)}><Icon d={ICONS.sliders} />{t('Preferences')}</button>
    </>,
  };
  return (
    <div class="setup full-ticket cq-new">
      <NewSaveForm model={model} steps={steps} value={value} onChange={setValue} ticket={ticket} action={t('lblStart')} complete={!!value.planeswalker}
        name={{ label: t('lblHistoriiansWillRecallYourConquestAs'), field: t('lblConquestName') }} create={create} />
      {/* The starting shards are a preference, so the ticket asks for them again when the dialog closes */}
      {prefs && <Prefs model={model} actions={actions} close={() => { setPrefs(false); actions.conquestOptions(value.plane, value.commander); }} />}
    </div>
  );
}

function Picture({ value, options }: { value: NewValue; options: ConquestOptions }) {
  const commander = options.commanders?.find(c => c.name === value.commander);
  const walker = options.planeswalkers?.find(c => c.name === value.planeswalker);
  if (commander) {
    return (
      <div class="cq-ticket-cards">
        <TicketCard card={commander} />
        {walker && <TicketCard card={walker} />}
      </div>
    );
  }
  const plane = options.planes.find(p => p.name === value.plane);
  return plane ? <div class="camp-ticket-art" style={{ backgroundImage: `url("${artUrl(plane.art)}")` }} /> : null;
}

/** A chosen card on the ticket. Its name is shown in its place until its picture loads, or if it has no picture. */
function TicketCard({ card }: { card: ConquestCardOption }) {
  return (
    <span class="camp-pic" key={card.name} data-image={card.image}>
      <span class="nm">{card.name}</span>
      <img alt="" src={imageUrl(card.image)} onError={hideBroken} />
    </span>
  );
}

function PlaneTiles({ planes, pick }: { planes: ConquestPlaneOption[]; pick: (plane: string) => void }) {
  const [looking, setLooking] = useState<ConquestPlaneOption | null>(null);
  const [typed, setTyped] = useState('');
  const words = typed.trim().toLowerCase();
  const shown = planes.filter(p => p.name.toLowerCase().includes(words));
  const { face, under, roll } = useRoll(shown, p => pick(p.name), p => artUrl(p.art));
  return (
    <div class="cq-pick">
      <input type="search" placeholder={t('lblSearch')} autocomplete="off" value={typed} onInput={e => setTyped(e.currentTarget.value)} />
      <div class="cq-plane-grid">
        {shown.length > 0 && (
          <button class="cq-plane random" onPointerEnter={() => setLooking(null)} onFocus={() => setLooking(null)} onClick={roll}>
            <div class="a roll-mark" style={under ? { backgroundImage: `url("${artUrl(under.art)}")` } : undefined}>
              {face ? <span key={face.name} class="roll-face" style={{ backgroundImage: `url("${artUrl(face.art)}")` }} /> : '?'}
            </div>
            <b>{face?.name ?? t('lblRandom')}</b>
            <span>{face ? t('lblWebConquestEvents', face.events) : t('lblWebConquestRandomPlane')}</span>
          </button>
        )}
        {shown.map(p => (
          <button key={p.name} class="cq-plane" onPointerEnter={() => setLooking(p)} onFocus={() => setLooking(p)} onClick={() => pick(p.name)}>
            <div class="a" style={{ backgroundImage: `url("${artUrl(p.art)}")` }} />
            <b>{p.name}</b>
            <span>{t('lblWebConquestEvents', p.events)}</span>
          </button>
        ))}
        {shown.length === 0 && <p class="hint">{t('lblWebSetupNothingMatches')}</p>}
      </div>
      <p class="cq-plane-desc">{looking?.description}</p>
    </div>
  );
}

/** Commanders or planeswalkers in one column, filtered by a search. Pointing at one shows its card. rows is null until the server has answered. */
function CardPick({ rows, pick }: { rows: ConquestCardOption[] | null; pick: (name: string) => void }) {
  const [typed, setTyped] = useState('');
  const words = typed.trim().toLowerCase();
  const shown = (rows ?? []).filter(r => r.name.toLowerCase().includes(words));
  const { face, under, roll } = useRoll(shown, r => pick(r.name), r => artUrl(r.image));
  if (!rows) return <p class="hint">{t('lblLoadingEllipsis')}</p>;
  return (
    <div class="cq-pick">
      <input type="search" placeholder={t('lblSearch')} autocomplete="off" value={typed} onInput={e => setTyped(e.currentTarget.value)} />
      <div class="cq-pick-list" data-list>
        {shown.length > 0 && (
          <button class="cq-pick-row random" onClick={roll}>
            <i class="roll-mark" style={under ? { backgroundImage: `url("${artUrl(under.image)}")` } : undefined}>
              {face ? <span key={face.name} class="roll-face" style={{ backgroundImage: `url("${artUrl(face.image)}")` }} /> : '?'}
            </i>
            <b>{face?.name ?? t('lblRandom')}</b>
          </button>
        )}
        {shown.map(r => (
          <button key={r.name} class="cq-pick-row" data-image={r.image} data-act={t('lblChoose')} onClick={() => pick(r.name)}>
            <i style={{ backgroundImage: `url("${artUrl(r.image)}")` }} />
            <b>{r.name}</b>
            <span class="pips">{r.colors ? <Pips colors={r.colors} /> : <Pip letter="C" />}</span>
          </button>
        ))}
        {shown.length === 0 && <p class="hint">{t('lblWebSetupNothingMatches')}</p>}
      </div>
    </div>
  );
}
