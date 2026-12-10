A dialog is a block of text with options for the player to choose. Options can lead to more text, run actions and depend on conditions. Dialogs are JSON.

On a map (see [Create Maps](Create-new-Maps.md)), a dialog is an object property, typed into Tiled's property editor:

| Object type | Property | Shown |
| --- | --- | --- |
| `dialog` | `dialog` | When the player walks into the object. The template `obj/dialog.tx` sets `hidden`. Set it to `false` to show the tile, or add a `sprite`. |
| `enemy` | `dialog` | When the player walks into the enemy, in place of the duel. Start the duel with `battleWithActorID`. |
| `enemy` | `defeatDialog` | After the player beats the enemy. The enemy stays unless the dialog removes it with `deleteMapObject`. |

A map dialog is an array of entries. Quest dialogs (`offerDialog`, `prologue`, `epilogue`, `failureDialog`) are a single entry. See [Create Quests](Create-Quests.md).

```json
[
	{
		"text": "A merchant waves you over.",
		"options": [
			{
				"name": "Buy a challenge coin (50 gold)",
				"condition": [ { "hasGold": 50 } ],
				"action": [ { "addGold": -50 }, { "addItem": "Challenge Coin" } ],
				"text": "'Pleasure doing business.'",
				"options": [ { "name": "(Continue)" } ]
			},
			{ "name": "Leave" }
		]
	}
]
```

# Dialog fields

| Field | Type | Description |
| --- | --- | --- |
| `text` | String | The text the player reads. |
| `name` | String | The button label, when the entry is an option. |
| `options` | Array of dialogs | The buttons under the text. |
| `action` | Array of actions | Run when the entry is shown or chosen. See [Actions](#actions). |
| `condition` | Array of conditions | The entry is available only if every condition passes. See [Conditions](#conditions). |
| `isDisabled` | Boolean | Show the button greyed out. |
| `narrator` | Boolean | Hide the speaker's portrait. |
| `voiceFile` | String | Audio to play with the text, relative to the plane folder or `common`. |
| `loctext`, `locname` | String | Localization keys for `text` and `name`. |

Every top-level entry whose conditions pass runs its actions, and the last one is shown, so make top-level conditions exclude each other. Options whose conditions fail are hidden.

An entry with no available options closes the dialog without showing its text. End a conversation with an option such as `{ "name": "(Continue)" }`.

# Actions
Fields in one action object run in a fixed order. Use separate objects when the order matters.

| Field | Value | Effect |
| --- | --- | --- |
| `addItem` | Item name | Gives the item. |
| `removeItem` | Item name | Takes the item. |
| `addGold` | Integer | Gives gold, or takes it if negative. |
| `addShards` | Integer | Gives mana shards, or takes them if negative. |
| `addLife` | Integer | Heals up to maximum life, or takes life if negative. |
| `addMapReputation` | Integer | Changes reputation at this POI, or at `POIReference` if given. |
| `grantRewards` | Array of rewards | Shows the reward screen. See [Create Rewards](Create-Rewards.md). |
| `grantRewardsChoice` | Array of rewards | The player picks one of the rewards. |
| `giveBlessing` | Effect | Replaces the player's blessing. See [Effect fields](Configure-Planes.md#effect-fields). |
| `setEffect` | Effect | Replaces the duel effect of the enemy that owns the dialog. |
| `setColorIdentity` | Colors, such as `"G"` | Changes the player's color identity. |
| `battleWithActorID` | Object ID | Starts a duel with that enemy. `-1` is the dialog's owner. |
| `deleteMapObject` | Object ID | Removes the object for good. `-1` is the dialog's owner. |
| `activateMapObject` | Object ID | Activates an `inactive` enemy, or opens or closes a portal. |
| `setQuestFlag`, `setMapFlag`, `setCharacterFlag` | `{ "key": "name", "val": 1 }` | Sets a flag. See [Flags](#flags). |
| `advanceQuestFlag`, `advanceMapFlag`, `advanceCharacterFlag` | Flag name | Adds 1 to a flag. |
| `issueQuest` | Quest ID, as a string | Gives the quest. A map dialog skips a quest the player already has. |

# Conditions
`"not": true` reverses a condition object. Put one test in each object.

| Field | Value | Passes when |
| --- | --- | --- |
| `item` | Item name | The player has the item. |
| `hasGold` | Integer | The player has at least this much gold. |
| `hasShards` | Integer | The player has at least this many mana shards. |
| `hasLife` | Integer | The player has more than this much life. |
| `hasMapReputation` | Integer | The player has more than this much reputation at this POI. |
| `hasBlessing` | Blessing name | The player has this blessing. |
| `actorID` | Object ID | The object is still on the map. |
| `checkQuestFlag`, `checkMapFlag`, `checkCharacterFlag` | Flag name | The flag is set. |
| `getQuestFlag`, `getMapFlag`, `getCharacterFlag` | `{ "key": "name", "op": ">=", "val": 2 }` | The flag compares true against `val`. `op` is `=`, `!=`, `<`, `>`, `<=` or `>=`. |

A `get` condition fails on an unset flag, even with `not`. Test for an unset flag with `check` and `not`. A numeric test of 0 is skipped, except `hasMapReputation`.

# Flags
Flags are named numbers from -128 to 127 that record what the player has done.

| Kind | Scope | Cleared by |
| --- | --- | --- |
| Quest flag | The whole save. | New Game+ and `resetQuests`. |
| Map flag | One map. Each dungeon floor has its own. | `resetMapQuests`, on that map. |
| Character flag | The whole save. | Nothing. Survives New Game+. |

Setting a quest or character flag to 0 clears it. A map flag set to 0 still counts as set. Quest stages waiting on a flag update when a dialog sets or advances it.
