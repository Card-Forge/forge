// A question Forge asks the host outside a match. It is drawn over whatever page is open

// The engine thread waits for the host's answer, so cancelling sends an empty choice instead of nothing

import { useEffect, useRef, useState } from 'preact/hooks';
import { artUrl, imageUrl, hideBroken } from './images';
import { normalize } from './search';
import { GeneratedBadge } from './quest/badge';
import { t } from './text';
import type { Actions } from './actions';
import type { HostChoice as Question, HostOption } from './protocol';

type Answer = (value: number[]) => void;

/** One option drawn by what it is. A click only marks it, so a stray click chooses nothing. A double click chooses it at once. */
function Tile({ look, option, on, choose, take }: { look: Question['look']; option: HostOption; on: boolean; choose: () => void; take: () => void }) {
  const marks = { 'aria-pressed': on, onClick: choose, onDblClick: take };
  if (look === 'world') {
    return (
      <button class="host-world" {...marks}>
        <span class="a">{option.images.map(key => <img key={key} alt="" loading="lazy" src={artUrl(key)} onError={hideBroken} />)}</span>
        <b>{option.name} {option.generated && <GeneratedBadge />}</b>
        <span class="l">{option.line}</span>
      </button>
    );
  }
  if (look === 'format') {
    return (
      <button class="host-picture host-format" {...marks}>
        <span class="host-fan">{option.images.map(key => <img key={key} alt="" src={imageUrl(key)} onError={hideBroken} />)}</span>
        <b>{option.name}</b>
        <span class="l">{option.line}</span>
      </button>
    );
  }
  return (
    <button class="host-picture" title={option.name} {...marks}>
      <img alt="" loading="lazy" src={imageUrl(option.images[0])} onError={hideBroken} />
      <span>{option.name}</span>
    </button>
  );
}

/** A choice of cards, set packs, formats or quest worlds, drawn as pictures and confirmed with a button. */
function Pictured({ question, answer }: { question: Question; answer: Answer }) {
  const { look, options } = question;
  const travel = look === 'world';
  // Travel replaces the opponents and discards open challenges, so the player must pick a world first
  const [chosen, setChosen] = useState(question.chosen ?? (travel ? null : 0));
  const [find, setFind] = useState('');
  const ok = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    ok.current?.focus();
  }, []);
  const words = normalize(find).trim();
  const matches = (o: HostOption) => !words || [o.name, ...o.sets].some(name => normalize(name).includes(words));
  const picked = chosen === null ? null : options[chosen];
  return (
    <div class="host-back">
      <div class={`host-choice pictured of-${look}`}>
        <div class="host-head">
          <h2>{question.title || question.message || t('lblChoose')}</h2>
          {travel && <input type="search" placeholder={t('lblSearch')} aria-label={t('lblSearch')} value={find} onInput={e => setFind(e.currentTarget.value)} />}
        </div>
        {question.title && question.message && <p class="host-message">{question.message}</p>}
        <div class="host-pictures">
          {options.map((o, i) => matches(o) && <Tile key={i} look={look} option={o} on={i === chosen} choose={() => setChosen(i)} take={() => answer([i])} />)}
        </div>
        <footer>
          {travel && <p class="host-picked">{picked && <><b>{picked.name}</b>{picked.sets.map(s => ` \u00b7 ${s}`)}</>}</p>}
          {question.min === 0 && <button class="host-cancel" onClick={() => answer([])}>{t('lblCancel')}</button>}
          <button ref={ok} class="primary" disabled={chosen === null} onClick={() => answer([chosen!])}>{t(travel ? 'btnTravel' : 'lblOK')}</button>
        </footer>
      </div>
    </div>
  );
}

export function HostChoice({ question, actions }: { question: Question; actions: Actions }) {
  const first = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    first.current?.focus();
  }, []);
  const answer: Answer = value => actions.answerHostChoice(question.id, value);
  if (question.look !== 'text') return <Pictured question={question} answer={answer} />;
  // Matches desktop's dialog with a few buttons: the title, the message line by line, and the buttons in a row
  if (question.kind === 'confirm') {
    const standard = question.chosen ?? 0;
    return (
      <div class="host-back">
        <div class="host-choice confirm" role="alertdialog" aria-label={question.title ?? question.message ?? ''}>
          <h2>{question.title || question.message}</h2>
          {question.title && question.message && <p class="host-message">{question.message}</p>}
          <footer>
            {question.options.map(({ name }, i) => (
              <button key={i} ref={i === standard ? first : undefined} class={i === standard ? 'primary' : ''} onClick={() => answer([i])}>{name}</button>
            ))}
          </footer>
        </div>
      </div>
    );
  }
  return (
    <div class="host-back">
      <div class="host-choice">
        <h2>{question.message || t('lblChoose')}</h2>
        <div class="host-options">
          {question.options.map(({ name }, i) => (
            <button key={i} ref={i === 0 ? first : undefined} class="host-option" onClick={() => answer([i])}>{name}</button>
          ))}
        </div>
        {question.min === 0 && <footer><button class="host-cancel" onClick={() => answer([])}>{t('lblCancel')}</button></footer>}
      </div>
    </div>
  );
}
