// The run's traits, each marked by where it came from, beside its carry cards

import { Icon } from '../icons';
import { hideBroken, imageUrl } from '../images';
import { avatarUrl } from '../avatarsleeves';
import { t } from '../text';
import { ROGUE_ICONS } from './icons';
import { Sprite, sealGlyph } from './kit';
import { Words } from './terms';
import type { RogueCard, Trait } from '../protocol';

/** The icon of each source drawn with one. An NPC's trait shows its face and a Descension level its number; any other source has an empty mark. */
const SEALS: Record<string, keyof typeof ROGUE_ICONS> = {
  AETHER: 'gem', CUSTOM: 'cog', EVENT: 'event', CHEST: 'chest', WOUND: 'wound', WRATHFUL: 'flame', CURSED: 'curse', ENDLESS: 'reroll',
};

/** A trait's mark. explained gives it the tooltip that says where the trait came from. */
export function Seal({ trait, explained }: { trait: Trait; explained?: boolean }) {
  const face = trait.avatar != null;
  const icon = SEALS[trait.source];
  // A Descension level's number sits on Adventure's status sprite
  const level = !face && trait.mark != null;
  return (
    <span class={face ? 'rgt-seal face' : level ? 'rgt-seal lvl' : 'rgt-seal'} style={face ? { backgroundImage: `url("${avatarUrl(trait.avatar!)}")` } : undefined}
      {...(explained ? { 'data-term': trait.term, 'data-tip': trait.tip, tabIndex: 0 } : {})}>
      {face ? null : level ? <><Sprite k="status" px={32} /><i class="ks-n">{trait.mark}</i></> : trait.source === 'TREASURE' ? <Sprite k="coin" px={32} /> : icon && sealGlyph(icon)}
    </span>
  );
}

const WoundTag = ({ trait }: { trait: Trait }) => <span class="rgt-tag">{trait.term}</span>;

/** A trait or a reward to take, drawn as a card, as a chest and a bazaar offer them. */
export function TraitCard({ trait, small }: { trait: Trait; small?: boolean }) {
  return (
    <div class={['rg-tcard', small && 'sm', trait.source === 'WOUND' && 'wound'].filter(Boolean).join(' ')}>
      <Seal trait={trait} />
      <b>{trait.name}</b>
      <small>{trait.source === 'WOUND' ? <WoundTag trait={trait} /> : trait.loot ? t('lblRogueLoot') : <><Icon d={ROGUE_ICONS.trait} cls="rg-ic" />{t('lblRogueTrait')}</>}</small>
      <p><Words parts={trait.text} /></p>
    </div>
  );
}

/** A trait as the run's Effects page lists it, its mark explaining where it came from. */
export function TraitTile({ trait }: { trait: Trait }) {
  return (
    <article class={trait.source === 'WOUND' ? 'rgt-tile wound' : 'rgt-tile'}>
      <Seal trait={trait} explained />
      <div><header><h3>{trait.name}</h3>{trait.source === 'WOUND' && <WoundTag trait={trait} />}</header><p><Words parts={trait.text} /></p></div>
    </article>
  );
}

/** Your Traits as a page of the run. */
export function TraitsPage({ traits, carry }: { traits: Trait[]; carry: RogueCard[] }) {
  return (
    <div class="rgt">
      <span class="rg-haze" />
      <div class="rgt-in">
        <section class="rgt-main">
          <header>
            <h1>{t('lblRogueYourEffects')}</h1>
            <p>{t('lblWebRogueTraitsHint')}</p>
          </header>
          <div class="rgt-tiles">
            {traits.map((trait, i) => <TraitTile key={i} trait={trait} />)}
          </div>
        </section>
        <aside class="rgt-carry">
          <header><h2>{t('lblRogueCarryCards')}</h2><p>{t('lblWebRogueCarryHint')}</p></header>
          <div class="pile">
            {carry.map((c, i) => (
              <figure key={i} style={{ '--i': i }}>
                <img onError={hideBroken} alt={c.name} data-image={c.image} src={imageUrl(c.image)} />
                <figcaption>{c.type && <Words parts={[c.type]} />}</figcaption>
              </figure>
            ))}
          </div>
        </aside>
      </div>
    </div>
  );
}
