## Contents
- [Overview](#overview)
- [Where Format Files Go](#where-format-files-go)
- [File Structure](#file-structure)
- [Parameters](#parameters)
    - [Identity and listing](#identity-and-listing)
    - [Card pool](#card-pool)
    - [Deck rules](#deck-rules)
    - [Commander rules](#commander-rules)
    - [Rules for Forge's own modes](#rules-for-forges-own-modes)
- [Inheritance](#inheritance)
    - [Extends](#extends)
    - [CardPool](#cardpool)
    - [Replacing a built-in format](#replacing-a-built-in-format)
- [Examples](#examples)
- [Current Limits](#current-limits)

# Custom Formats

## Overview
Each deck format is a text file that sets the legal cards and the deck rules. To add a format, add a file.

## Where Format Files Go
Built-in formats are in `res/formats`, in subfolders by type. Custom formats go in the `custom/formats` folder of the user data folder:

| Platform | Folder |
|---|---|
| Windows | `%APPDATA%/Forge/custom/formats/` |
| macOS | `~/Library/Application Support/Forge/custom/formats/` |
| Linux | `~/.forge/custom/formats/` |
| Mobile | `custom/formats/` in the folder shown under Files > Storage Locations > Data Location |

If the user data folder has been moved, the folder is in the new location. See [User data migration](User-Guide.md#user-data-migration).

Files must end in `.txt`, and may sit in subfolders. Custom formats always load. Archived formats load only when **Load Archived Formats** is on, and their subfolder names become headings in the archived format list.

## File Structure
A format file has one `[format]` section. Each line under it is a `Key:Value` pair. Keys are not case sensitive. A line starting with `#` is a comment.

```
[format]
Name:Premodern
Type:Casual
Order:106
Sets:4ED, ICE, CHR, HML, ALL, MIR, VIS, 5ED, WTH, TMP, STH, EXO, USG, ULG, 6ED, UDS, MMQ, NMS, PCY, INV, PLS, 7ED, APC, ODY, TOR, JUD, ONS, LGN, SCG
Banned:Amulet of Quoz; Balance; Brainstorm; Bronze Tablet; Channel
```

Two separators are used in lists:
- Set codes and rarities are separated by a comma and a space: `4ED, ICE, CHR`.
- Card names are separated by a semicolon and a space: `Balance; Brainstorm; Channel`.

Card names must match Forge's card names exactly.

## Parameters

### Identity and listing
These keys describe the format itself. A format never inherits them.

| Key | Value | Meaning |
|---|---|---|
| `Name` | text | The format's name, shown in every list. Required. Names are compared without regard to case or spaces, so `Duel Commander` and `duelcommander` are the same format. A second file with a matching name is ignored. |
| `Type` | `Sanctioned`, `Casual`, `Archived`, `Digital`, `Custom` or `Internal` | The group the format is listed under. A missing or unknown value means `Custom`. `Internal` is reserved for Forge's own files (see [Rules for Forge's own modes](#rules-for-forges-own-modes)). |
| `Subtype` | `Block`, `Standard`, `Extended`, `Pauper`, `Pioneer`, `Modern`, `Legacy`, `Vintage`, `Commander`, `Planechase`, `Videogame`, `MTGO`, `Arena` or `Custom` | Groups the format in lists. A missing or unknown value means `Custom`. `Arena` also allows Alchemy rebalanced cards, which every other format with a card pool excludes. `Commander` plays no part in the deck rules. |
| `Effective` | date, `YYYY-MM-DD` | The date the format's lists took effect. Archived formats are sorted by it, newest first. Defaults to `1990-01-01`. |
| `Order` | number | Breaks ties when archived formats share an `Effective` date. |
| `Extends` | format name | The format this file inherits from. See [Inheritance](#inheritance). |

### Card pool
These keys decide which cards are legal. A format that declares none of them allows every card.

| Key | Value | Meaning |
|---|---|---|
| `Sets` | set codes | A card is legal if it was printed in any of these sets. Without `Sets`, every set is allowed. An unknown code is reported in the log and skipped. |
| `Rarities` | rarities, such as `L, C` | A card is legal only if it was printed at one of these rarities in any set. `L` is basic land, `C` common, `U` uncommon, `R` rare, `M` mythic rare, `S` special. |
| `Banned` | card names | These cards are not legal. |
| `Restricted` | card names | A deck may hold at most one copy of each of these cards, counting the sideboard. |
| `RestrictedLegendary` | `true` or `false` | When `true`, a deck may hold at most one copy of each legendary card that is not a planeswalker. Used by early Standard and Vintage lists. |
| `Additional` | card names | These cards are legal whatever `Sets`, `Rarities` and `Banned` say. `MaxManaValue` still applies to them. |
| `Points` | `Card Name=N` entries, separated by `; ` | The points each listed card costs. A card's points count once for each copy. Different printings of a card count as the same card. |
| `MaxPoints` | number | The most points a deck may spend. Checked only when `Points` lists at least one card. |
| `CardPool` | format name | Takes another format's card pool and adds this file's `Banned` and `Additional` to it. See [CardPool](#cardpool). |

### Deck rules
These keys decide how a deck is built. A format that does not declare them inherits them, in the end from Constructed: at least 60 cards, a sideboard of up to 15, and four copies of each card.

| Key | Value | Meaning |
|---|---|---|
| `DeckSize` | `N`, `N+` or `N-M` | The number of cards in the main deck: exactly `N`, at least `N`, or from `N` to `M`. In a commander format the commander is not counted. |
| `Sideboard` | `N`, `N+` or `N-M` | The number of cards in the sideboard. An empty sideboard is always allowed. `0` forbids a sideboard, and `0+` leaves it unchecked. |
| `MaxCopies` | number or `any` | The most copies of one card a deck may hold, counting the sideboard. Basic lands, and cards that say a deck may have any number of them, are exempt. Cards such as Seven Dwarves keep their own limit. |
| `Sections` | section names, separated by `,` | The sections the deck is built from, for decks that have no main deck. Values: `Planes`, `Schemes`, `Avatar`, `Conspiracy`, `Dungeon`, `Attractions`, `Contraptions`, `Stickers`. Without it, the deck has a main deck, a sideboard when `Sideboard` allows one, and a commander when `CommandZone` is `true`. |
| `MinDeckSize` | number | Older form of `DeckSize:N+`. Ignored when `DeckSize` is present. |
| `Singleton` | `true` or `false` | Older form of `MaxCopies:1`. Ignored when `MaxCopies` is present. |

### Commander rules
These keys build commander formats. Commander formats normally declare `Extends:Commander`, which supplies `CommandZone:true`, `DeckSize:99`, `Sideboard:0-10` and `MaxCopies:1`.

| Key | Value | Meaning |
|---|---|---|
| `CommandZone` | `true` or `false` | The deck has a commander. Forge checks that the commander may lead a deck, that every card fits its color identity, and that two commanders may partner. With two commanders the deck size drops by one. |
| `PlaneswalkerCommanders` | `true` or `false` | Any legendary planeswalker may be a commander, as well as legendary creatures. |
| `SignatureSpell` | `true` or `false` | The deck has an oathbreaker and a signature spell in place of a commander, as in Oathbreaker. Partner commanders are not allowed. |
| `MaxManaValue` | number | No card may have a mana value above this. Each half of a split card is checked on its own. Applies to commanders too. |
| `BannedAsCommander` | card names | These cards are legal in the deck but may not be its commander. |
| `SideboardCompanionOnly` | `true` or `false` | The sideboard may hold only companions, as in Duel Commander. |
| `BannedAsCompanion` | card names | These companions may not be in the sideboard. Used with `SideboardCompanionOnly`. |

### Rules for Forge's own modes
These keys exist for the deck rules of Forge's game modes. A player format seldom needs them.

| Key | Value | Meaning |
|---|---|---|
| `DraftedExtraSections` | `true` or `false` | Drafted Attractions and Contraptions may be played in any number, as in Limited. |
| `DraftedCommanders` | `true` or `false` | Commander Draft rules: commanders from a draft may partner as their set allows, and the sideboard holds the rest of the drafted pool without a color identity check. |
| `AllowCustomCards` | `true` or `false` | Custom cards are legal whatever the custom card preference says. Used by Adventure. |

The formats in `res/formats/Internal` are marked `Type:Internal`: Constructed, Limited, QuestDeck, CommanderDraft, RogueCommander, PlanarConquest, Adventure, AdventureCommander, Puzzle, Planechase, Archenemy and Vanguard. They always load, they appear in no format list, and a custom format cannot use their names.

## Inheritance
A format file declares only what differs from the format it builds on. Every key in the [Card pool](#card-pool), [Deck rules](#deck-rules), [Commander rules](#commander-rules) and [Rules for Forge's own modes](#rules-for-forges-own-modes) tables is inherited. The keys in [Identity and listing](#identity-and-listing) are not.

### Extends
`Extends:<format>` inherits every key the file leaves out. A key the file declares replaces the parent's value: a file that declares `Banned` replaces the whole ban list, and does not add to it.

A file without `Extends` extends Constructed. Inheritance chains, so a format can extend a format that extends another.

`MinDeckSize` counts as `DeckSize`, and `Singleton` counts as `MaxCopies`. A file that declares `MinDeckSize` does not inherit its parent's `DeckSize`.

If the parent does not exist, or the `Extends` chain loops back to the file, Forge writes a message to the log and the file extends Constructed.

### CardPool
`CardPool:<format>` takes another format's legal sets, rarities, ban list and additional cards, then adds the file's own `Banned` and `Additional` to them. Canadian Highlander uses it to start from Vintage's card pool and add its points list.

The difference from `Extends` is that `CardPool` adds to the other format's lists, while `Extends` replaces them. A file uses `Extends` or `CardPool`, not both. A file that declares both extends Constructed.

### Replacing a built-in format
A custom format with the same `Name` as a built-in format replaces it, and inherits every key it leaves out. This file changes only the Commander ban list:

```
[format]
Name:Commander
Type:Casual
Subtype:Commander
Banned:Black Lotus; Mox Emerald; Mox Jet
```

## Examples
A constructed format with its own set list and a singleton rule:

```
[format]
Name:Old School Highlander
Type:Custom
Sets:LEA, LEB, 2ED, ARN, ATQ, 3ED, LEG, DRK, FEM
MaxCopies:1
Banned:Chaos Orb; Falling Star
```

Tiny Leaders, a commander format with a 49-card deck, a mana value cap and planeswalker commanders:

```
[format]
Name:Tiny Leaders
Type:Casual
Subtype:Commander
Extends:Commander
DeckSize:49
MaxManaValue:3
PlaneswalkerCommanders:true
Banned:Ancestral Recall; Balance; Black Lotus; Black Vise; Channel
BannedAsCommander:Derevi, Empyrial Tactician; Erayo, Soratami Ascendant; Rofellos, Llanowar Emissary
```

A points format built on another format's card pool:

```
[format]
Name:Canadian Highlander
Type:Casual
CardPool:Vintage
MaxCopies:1
DeckSize:100+
MaxPoints:10
Points:Ancestral Recall=8; Black Lotus=7; Demonic Tutor=3; Balance=1
```

## Current Limits
- A new constructed format works from a file alone. It appears in the lobby and deck editor format lists.
- A new commander format loads and checks decks, but the lobby, the desktop deck editor and the mobile Deck Manager still offer only the built-in commander formats. Until that changes, a commander format added as a file cannot be picked to play.
- Game rules beyond deck building, such as starting life total and commander damage, are not set by format files yet.
