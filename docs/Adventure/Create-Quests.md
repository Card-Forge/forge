Quests are stored in `res/adventure/<plane>/world/quests.json`. The file is an array of quests. Each plane needs its own complete file, because the game does not merge it with another plane's.

A quest is a list of stages. A stage becomes active once the stages in its `prerequisiteIDs` are complete, and the quest is complete when every stage is. The quest journal lists active quests, and the navigation arrow points at the target of the tracked quest's active stage.

A quest reaches the player in one of two ways:
- **Job board.** A `quest` object on a town map (see [Create Maps](Create-new-Maps.md#quest)) offers a random side quest whose `questSourceTags` contain the board's `questtype`. A board makes one offer a day, and the player can hold five quests from boards at once.
- **Dialog.** An `issueQuest` action gives the quest with that ID. See [Create Dialogs](Create-Dialogs.md).

# Quest fields

| Field | Type | Description |
| --- | --- | --- |
| `id` | Integer | Unique within the file. |
| `isTemplate` | Boolean | Must be `true`. |
| `name` | String | Shown in the journal. Can use [tokens](#tokens). |
| `description` | String | Shown under the name in the journal. Can use tokens. |
| `storyQuest` | Boolean | `true` files the quest under Story in the journal, keeps it off job boards and hides its Abandon button. |
| `questSourceTags` | Array of strings | The `questtype` of each job board that can offer the quest. With no list, only a dialog gives it. |
| `autoTrack` | Boolean | Track the quest as soon as the player gets it. |
| `offerDialog` | Dialog | Shown by a job board. The accepting option needs an `issueQuest` action with this quest's `id`. |
| `prologue` | Dialog | Shown when the player gets the quest. |
| `epilogue` | Dialog | Shown when the quest is complete. |
| `failureDialog` | Dialog | Shown when the quest fails. |
| `stages` | Array of stages | See [Stage fields](#stage-fields). |

Existing files also contain `reward`, `rewardDescription`, `declinedDialog` and `synopsis`, which the game does not read. Give rewards with a `grantRewards` action in an epilogue. See [Create Rewards](Create-Rewards.md).

# Stage fields

| Field | Type | Description |
| --- | --- | --- |
| `id` | Integer | Unique within the quest. |
| `name` | String | Shown in the journal. Can use tokens. |
| `description` | String | Shown under the stage name. Can use tokens. |
| `objective` | String | See [Objectives](#objectives). |
| `prerequisiteIDs` | Array of integers | Stages that must be complete first. With none, the stage is active from the start. |
| `prologue`, `epilogue`, `failureDialog` | Dialog | Shown when the stage becomes active, completes or fails. |
| `count1` to `count4` | Integer | Meaning depends on the objective. |
| `mapFlag`, `mapFlagValue` | String, integer | Flag name and value for the flag objectives. |
| `enemyTags`, `enemyExcludeTags` | Array of strings | Enemies whose `questTags` contain every tag in `enemyTags` and none in `enemyExcludeTags`. For `Defeat` and `Hunt`. |
| `mixedEnemies` | Boolean | For `Defeat`. `true` counts every matching enemy. `false` picks one matching enemy type. |
| `itemNames` | Array of strings | Items, for `Fetch`. |

## Target fields
Most objectives happen at one point of interest (POI), which the game picks when the quest starts.

| Field | Type | Description |
| --- | --- | --- |
| `POITags` | Array of strings | Candidates are POIs whose `questTags` in `points_of_interest.json` contain every tag. |
| `count1`, `count2` | Integer | Pick a candidate by distance, as a percentage of the candidates sorted nearest first. `count2` adds a random spread either side. Both 0 picks the nearest. |
| `POIToken` | String | Use an earlier stage's target, written `$(poi_<stage id>)`. |
| `here` | Boolean | Use the POI the player is in when they get the quest. |
| `anyPOI` | Boolean | Any POI matching `POITags` counts. |
| `allowInactivePOI` | Boolean | Include POIs that are not on the map yet. |
| `worldMapOK` | Boolean | No target. Events on the overworld count. |

If no POI matches `POITags`, the stage has no target.

A POI in `points_of_interest.json` can list `questFlagsToActivate`, for example `[{ "key": "mainQuest", "op": "!=", "val": 1 }]`. It stays off the map until every entry holds. `op` takes the same values as dialog flag conditions and defaults to `>=`.

When the player accepts a quest, the dungeons its stages target are restored, so a cleared dungeon can be done again. The map the player is in, and the target of a `Fetch` stage whose items the player holds, are left alone. A quest from a dialog does this once until it is completed.

# Objectives
An objective counts only events at the stage's target, except `Fetch`, `QuestFlag` and `CharacterFlag`. These three and `MapFlag` also complete as soon as their condition holds, even if it held before the stage became active. A count of 0 behaves like 1.

| Objective | Complete when | Fields |
| --- | --- | --- |
| `Travel` | The player reaches the target. | `count3`: events at the target. |
| `Leave` | The player leaves the target. | `count3`: times. |
| `Defeat` | The player beats matching enemies, which spawn more often meanwhile. | `count3`: wins. `count4`: losses that fail the stage, 0 for never. |
| `Hunt` | The player beats an enemy the stage spawns on the overworld. Fails if it despawns first. | `count3`: seconds it stays, at least 20. `count4`: losses that fail the stage. |
| `Clear` | The player beats the last enemy on the target map. Enemies with a `defeatDialog` do not count. | None. |
| `Fetch` | The player holds the items. | `itemNames`. `count1`: how many in total. |
| `Arena` | The player wins an arena at the target. | `count3`: wins. |
| `EventFinish` | The player finishes a draft, sealed or jumpstart event at the target. | `count3`: events. |
| `EventWin` | The player wins such an event. | `count3`: wins. `count4`: losses that fail the stage. |
| `CompleteQuest` | The player completes other quests. | `count3`: quests. Without `anyPOI`, only quests from the target's job board count. |
| `MapFlag` | A map flag at the target reaches `mapFlagValue`. | `mapFlag`, `mapFlagValue`. |
| `QuestFlag` | A quest flag reaches `mapFlagValue`. | `mapFlag`, `mapFlagValue`. |
| `CharacterFlag` | A character flag reaches `mapFlagValue`. | `mapFlag`, `mapFlagValue`. |

`Delivery` is the same as `Travel`. `HaveReputation`, `HaveReputationInCurrentLocation`, `Escort`, `EventWinMatches`, `Find`, `Gather`, `Give`, `Patrol`, `Rescue`, `Siege` and `Use` do not work.

# Tokens
Names, descriptions and quest dialog text can contain tokens, replaced when the quest starts. In a dialog action, `POIReference` accepts `$(poi_N)` too.

| Token | Replaced with |
| --- | --- |
| `$(poi_N)` | Stage N's target POI. |
| `$(biome_N)` | The biome of stage N's target. |
| `$(enemy_N)` | Stage N's target enemy. |
| `$(playername)` | The player's name. |
| `$(playerrace)` | The player's race. |
| `$(currentbiome)` | The biome the player is in. |

# Example
A bounty given and turned in at a dialog object in a town. Stage 1 points at the lair, and stage 2 points back at the town.

```json
{
	"id": 900,
	"isTemplate": true,
	"name": "The Hydra's Head",
	"description": "The town guard has posted a bounty on the hydra.",
	"stages": [
		{
			"id": 1,
			"name": "Slay the hydra",
			"description": "Defeat the hydra in its lair and take its trophy.",
			"objective": "Fetch",
			"itemNames": [ "Hydra's Trophy" ],
			"count1": 1,
			"POITags": [ "HydraLair" ],
			"allowInactivePOI": true
		},
		{
			"id": 2,
			"name": "Claim the bounty",
			"description": "Bring the trophy to the guard in $(poi_2).",
			"objective": "QuestFlag",
			"mapFlag": "hydraBountyClaimed",
			"mapFlagValue": 1,
			"here": true,
			"prerequisiteIDs": [ 1 ]
		}
	]
}
```

The guard's `dialog` property:

```json
[
	{
		"text": "A guard stands by the notice board.",
		"options": [
			{
				"name": "I have the hydra's trophy.",
				"condition": [ { "item": "Hydra's Trophy" } ],
				"text": "'The bounty is yours.'",
				"action": [
					{ "setQuestFlag": { "key": "hydraBountyClaimed", "val": 1 } },
					{ "removeItem": "Hydra's Trophy" },
					{ "grantRewards": [ { "type": "gold", "count": 2000 } ] },
					{ "deleteMapObject": -1 }
				],
				"options": [ { "name": "(Continue)" } ]
			},
			{
				"name": "Any work?",
				"text": "'There is a bounty on the hydra.'",
				"options": [
					{ "name": "I'll take it.", "action": [ { "issueQuest": "900" } ] },
					{ "name": "Not today." }
				]
			}
		]
	}
]
```

The turn-in checks only for the trophy, so it also works for a player who never took the quest.

# Testing
`give quest <id>` adds a quest. `resetQuests` clears quest flags, and `resetMapQuests` clears the current map's flags. See [Console and Cheats](Console-and-cheats.md).
