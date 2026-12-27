# UI Guidelines

Forge is a volunteer project and creativity is encouraged! This page is not a hard rule-book — the guidelines below are intended to give some direction to contributors submitting UI changes and help maintain a consistent UI approach across the project.

## Contents

- [UI Design Principles](#ui-design-principles)
  - [Mobile](#mobile)
  - [Web](#web)
- [Where Should a New Setting or Option Live?](#where-should-a-new-setting-or-option-live)
  - [Desktop](#desktop)
    - [Game Menu](#game-menu)
    - [Dock Panel](#dock-panel)
    - [Preferences Menu](#preferences-menu)
  - [Mobile](#mobile-1)
    - [Game Menu](#game-menu-1)
    - [Settings](#settings)
  - [Web](#web-1)
    - [Point of Use](#point-of-use)
    - [Game Menu](#game-menu-2)
    - [Options Menu](#options-menu)

---

## UI Design Principles

These principles apply generally to every Forge user interface:

- Aim to be intuitive and user-friendly.
- Involve a good mix of dynamic and static elements.
- Use reasonable, context-driven default options.
- User-facing elements should always use localisation keys, not hard-coded strings.
- UI elements should be compatible with theme skinning — prefer skin-aware components and colours over hard-coded styles.
- The default Forge skin should favour accessibility.
- Never carry meaning by colour alone, especially red against green. Pair colour with a shape, icon or difference in brightness.
- UI text should say what a control does, in plain words.

### Mobile

In addition to the general principles above:

- Screen space is limited on phones and tablets, so UI has to be as economical as possible.
- UI elements must support both portrait and landscape modes.

### Web

In addition to the general principles above:

- The Web UI is intended to be elegant and accessible, especially for new players.
- Keep complexity out of the way and avoid overwhelming users with options. Put expert settings where experienced users will know to look for them.
- UI options should be context-sensitive and dynamic. Present an option where it takes effect, such as hand settings on a cog beside the hand, not a long list of settings in the options menu.
- Support mouse and keyboard, and touch controls. Never rely on hover alone: anything shown on hover must also be reachable by tap.
- Show a choice with a visual effect using an icon or picture where possible.
- Include appropriate animations to emphasise key gameplay or UI moments, but don't be too gaudy or overwhelming.
- The Web UI has its own identity and is not just a clone of MTG Arena.

---

## Where Should a New Setting or Option Live?

### Desktop

#### Game Menu

- **Purpose:** detailed in-match configuration options.
- **Heuristic:** if it affects in-match gameplay or display and the user might want to change it mid-match, it should live in the Game menu for easy access.

The in-match menu bar is divided into the following top-level submenus:

- **Game** — how the user interacts with game state (e.g. yield options, auto yields and triggers, concede).
- **Layout** — visual UI and layout (e.g. XML layout files, theme selection, UI panel options).
- **Display** — how game state is displayed to the user (e.g. card overlays, targeting arcs, stack/group token options, separate combatants toggle).
- **Audio** — sound and music settings.

Conventions:

- If a new feature involves suboptions (not just a single checkbox), group them together in a submenu.
- Avoid nesting menu items more than 3 levels deep (e.g. `Forge > Game > Stack/Group options` is as deep as we want to go).

#### Dock Panel

- **Purpose:** quick shortcuts and toggles for the most commonly used gameplay functions.
- **Heuristic:** if the user would need to navigate the game menu multiple times per match to change a setting, it should have a button here.
- The dock is only ever a mirror of a setting or option — never the exclusive entry point.

#### Preferences Menu

- **Purpose:** comprehensive access to all available user preferences and options.
- The search filter makes this menu cheap to add to — don't be overly concerned about menu length.

### Mobile

#### Game Menu

Physical space is at a premium on mobile, so only the most essential settings a user needs to access in-match should appear in the game menu. Generally these will be settings that involve interacting with game state, not just display options.

#### Settings

- **Purpose:** comprehensive access to all available user preferences and options.
- The search filter makes this menu cheap to add to — don't be overly concerned about menu length.

### Web

#### Point of Use

- **Purpose:** settings that change one part of the screen, set from a control on that part (e.g. hand layout and size from the cog beside the hand).
- **Heuristic:** if a player would look for the setting while looking at the thing it changes, put the control there.
- Keep each panel short. A setting that needs a long explanation probably belongs in the Options menu.

#### Game Menu

- **Purpose:** actions and settings for the match in progress (e.g. concede, offer a draw, yields and stops, saved trigger decisions, playmat).
- **Heuristic:** if it changes how the current match plays and the player may want to change it mid-match, it belongs here. Display-only settings belong at their point of use instead.

#### Options Menu

- **Purpose:** settings with no natural point of use, settings the host sets for the whole table, and tools such as keyboard shortcuts, backups and logs.
- Unlike Desktop and Mobile, the Options menu does not need to list every setting. A setting surfaced at its point of use or in the Game menu may also appear here, and often should: a point-of-use control cannot always be reached, for example on a touch screen or in a portrait layout.
- Settings that affect every player at the table (e.g. mulligan rule, AI profile) are host-only.