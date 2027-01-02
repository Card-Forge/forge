// The form that starts a new save. Each mode gives its own questions, and the save's name is always the last one

import { useEffect, useState } from 'preact/hooks';
import { StepForm, type Step, type Ticket } from '../stepform';
import { ICONS, Icon } from '../icons';
import type { Model } from '../model';
import { t } from '../text';

/** complete says every question but the name is answered. The ticket's title is the typed name once there is one. */
export function NewSaveForm<V>({ model, steps, value, onChange, ticket, action, complete, name: words, create }: {
  model: Model; steps: Step<V>[]; value: V; onChange: (v: V) => void; ticket: Ticket<V>; action: string; complete: boolean;
  name: { label: string; field: string }; create: (name: string) => void;
}) {
  const [typed, setTyped] = useState('');
  // Making a save takes a moment. Until its page or an error arrives, a second click would make another
  const [busy, setBusy] = useState(false);
  // An error from before the form opened belongs to the list of saves, so this form does not show it
  const [sent, setSent] = useState(false);
  useEffect(() => { if (model.error) setBusy(false); }, [model.error]);
  const name = typed.trim();
  const ready = complete && name.length > 0;
  const start = () => {
    if (!ready || busy) return;
    setBusy(true);
    setSent(true);
    create(name);
  };
  const naming: Step<V> = {
    id: 'name', label: words.label, short: words.field, hint: '', fields: [],
    answer: () => null,
    render: () => (
      <form class="rows" onSubmit={e => { e.preventDefault(); start(); }}>
        <input type="text" placeholder={words.field} aria-label={words.field} maxLength={60} autoFocus value={typed} onInput={e => setTyped(e.currentTarget.value)} />
      </form>
    ),
  };
  return <StepForm steps={[...steps, naming]} value={value} onChange={onChange} ticket={{ ...ticket, title: v => name || (typeof ticket.title === 'string' ? ticket.title : ticket.title(v)) }} action={action}
    busy={busy} ready={ready} problem={sent && model.error ? <span class="sentence taken">{model.error}</span> : null} submit={start} />;
}

/** The ticket's button that answers every question at random. */
export function RandomAll({ disabled, pick }: { disabled?: boolean; pick: () => void }) {
  return <button class="ticket-prefs" disabled={disabled} onClick={pick}><Icon d={ICONS.dice} />{t('lblWebCampaignRandomAll')}</button>;
}
