// The campaign modes the page has. Each adds itself here, and register.tsx joins them into the campaigns' hooks

import type { FunctionComponent, VNode } from 'preact';
import type { Actions } from '../actions';
import type { CampaignDraft } from '../campaigns';
import type { Model } from '../model';
import type { Hello, Send, ServerMessage } from '../protocol';
import type { TextKey } from '../text';
import type { UiState } from '../ui';

/** What a mode adds. The hooks with the names of CampaignHooks' do the same for this mode alone. */
export interface CampaignModeHooks {
  /** The name the server uses for the mode. */
  mode: string;
  fields(): Partial<Model>;
  hello(model: Model, msg: Hello): void;
  /** The messages that are only stored in the mode's field of the same name. */
  stored: string[];
  /** Takes a message of the mode's own that is not simply stored, such as one added to a queue. Returns false for any other message. */
  message?(model: Model, msg: ServerMessage): boolean;
  actions(send: Send, model: Model, schedule: () => void): object;
  Page: FunctionComponent<{ model: Model; actions: Actions }>;
  /** The start page's entry. art is the card picture behind it. */
  tile: { icon: VNode; art: string; name: TextKey; blurb: TextKey };
  /** The mode's drafts, for a mode that has them. */
  draft?: CampaignDraft;
  /** The choices the number keys pick from in the scene the mode shows, empty when the OK key only continues it, or null when no scene takes keys. */
  sceneKeys?(model: Model, ui: UiState): { enabled: boolean }[] | null;
}

const registered: CampaignModeHooks[] = [];

export function registerMode(m: CampaignModeHooks): void {
  registered.push(m);
}

export function modes(): CampaignModeHooks[] {
  return registered;
}
