import type { ComponentChildren } from 'preact';
import { artUrl } from '../sleeves';
import { imageUrl } from '../images';
import { Pip, Pips } from '../symbols';
import { t } from '../text';
import { CardGroup, Curve } from '../deck/deckview';
import type { DeckDetails } from '../protocol';

/** A commander, planeswalker or deck in a list. A click shows it in the panel, and a double click makes it the one in use. */
export function Plate({ name, image, colors, selected, pressed, pick, choose, lines, tag }: {
  name: string; image?: string | null; colors: string; selected: boolean; pressed: boolean; pick: () => void; choose: () => void; lines: ComponentChildren[];
  tag?: string;
}) {
  return (
    <button class={selected ? 'camp-cmd in-use' : 'camp-cmd'} aria-pressed={pressed} onClick={pick} onDblClick={() => { if (!selected) choose(); }}>
      <div class="a" style={{ backgroundImage: image ? `url("${artUrl(image)}")` : undefined }} />
      {selected && <span class="camp-chip brass tag">{tag ?? t('lblSelected')}</span>}
      <div class="t">
        <b>{name}</b>
        <span class="l"><span class="pips">{colors ? <Pips colors={colors} /> : <Pip letter="C" />}</span>{lines[0]}</span>
        {lines[1] && <span class="l">{lines[1]}</span>}
      </div>
    </button>
  );
}

/** A deck's curve and its main deck, for DeckPanel's details. */
export function DeckList({ deck }: { deck: DeckDetails }) {
  return <>
    <Curve curve={deck.stats.curve} spells={deck.stats.spells} px={44} />
    <div class="dk-cards" data-list>{deck.main.map(g => <CardGroup key={g.heading} heading={g.heading} cards={g.cards} />)}</div>
  </>;
}

export function DeckPanel({ image, title, chips, problem, details, children }: {
  image?: string | null; title: string; chips: ComponentChildren; problem?: string | null; details?: ComponentChildren; children: ComponentChildren;
}) {
  return (
    <aside class="camp-side">
      <div class="camp-cmd-detail">
        <div class="camp-cmd-top">
          {image && <img class="camp-card" alt={title} src={imageUrl(image)} data-image={image} />}
          <div class="camp-cmd-about">
            <h3>{title}</h3>
            <div class="camp-chips">{chips}</div>
            {problem && <p class="camp-warn">{problem}</p>}
          </div>
        </div>
        {details}
      </div>
      <div class="camp-foot">{children}</div>
    </aside>
  );
}
