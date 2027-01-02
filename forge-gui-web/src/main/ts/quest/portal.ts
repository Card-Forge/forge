// The planeswalk opening for a quest: when a new quest starts in its world, and when the player travels to another world

import { planeswalk } from '../campaign/planeswalk';
import { t } from '../text';
import type { QuestDuels } from '../protocol';

/** What the next Duels page opens: a new quest, with its difficulty and credits as the line, or a journey from a world. Loading a save opens nothing. */
let pending: { begun: string } | { from: string } | null = null;

export function questBegun(line: string): void {
  pending = { begun: line };
}

export function questTravelling(from: string): void {
  pending = { from };
}

/** A refused new quest opens nothing, so a save loaded after it does not play its opening. */
export function forgetWorld(): void {
  pending = null;
}

/** Plays the opening the last answer asked for. A journey the player cancelled keeps the same world, so it opens nothing. */
export function openWorld(duels: QuestDuels | null): void {
  const was = pending;
  if (!duels || !was) return;
  pending = null;
  if (!duels.art) return;
  if ('begun' in was) planeswalk(t('lblWebQuestPortalBegins'), duels.world, was.begun, duels.art);
  else if (duels.world !== was.from) planeswalk(t('lblWebQuestPortalTravel'), duels.world, duels.sets.join(' · '), duels.art);
}
