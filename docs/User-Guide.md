# Table of Contents
- [Downloads](#downloads)
  - [Snapshots](#snapshots)
  - [Releases](#releases)
- [System Requirements](#system-requirements)
- [Install and Run](#install-and-run)
  - [Forge Launcher](#forge-launcher)
  - [Install Wizard (jar)](#install-wizard-jar)
  - [Manual Extraction (tar.bz2)](#manual-extraction-tarbz2)
- [User data migration](#user-data-migration)
  - [Import Data](#import-data)
- [Accessibility](#accessibility)
- [Starting Forge](#starting-forge)
  - [Forge Desktop](#forge-desktop)
  - [Forge Adventure](#forge-adventure)
  - [Forge Web](#forge-web)
- [Gameplay](#gameplay)
  - [Targeting Arrows](#targeting-arrows)
  - [Card Zoomer](#card-zoomer)
  - [Easier creature type selection](#easier-creature-type-selection)
  - [Auto-Target](#auto-target)
  - [Auto-Pay](#auto-pay)
  - [Auto-Pass and Yield Options](#auto-pass-and-yield-options)
  - [Auto-Yield and Trigger Decisions](#auto-yield-and-trigger-decisions)
  - [Shift Key helper](#shift-key-helper)
  - [Full Control](#full-control)
  - [Repeatable Sequences (Macros)](#repeatable-sequences-macros)
- [Desktop User Interface](#desktop-user-interface)
  - [Interface Overview](#interface-overview)
  - [Layout](#layout)
  - [Viewing Cards in Different Zones](#viewing-cards-in-different-zones)
  - [Battlefield Display](#battlefield-display)
  - [Sort Player Fields in Turn Order](#sort-player-fields-in-turn-order)

# Downloads

## Snapshots
* Snapshots are automated daily builds of the source code.
* They contain the latest bug fixes, features and cards.
* If the snapshot isn't in the location below, it's because its in the middle of uploading a new snapshot - come back later to grab it.

[***CLICK HERE FOR DOWNLOAD LINKS - Forge SNAPSHOT Version (DESKTOP/ANDROID)***](https://github.com/Card-Forge/forge/releases/tag/daily-snapshots)

* For Desktop, grab `forge-launcher.jar`. The [Forge Launcher](#forge-launcher) downloads and installs Forge for you.
  * To install without the launcher, grab the `forge-installer` file that ends in .jar or .tar.bz2 instead.
* For Android, grab the app file that ends in .apk
  &dash; Watch the screen recording if one of following steps isn't clear for you

<https://github.com/user-attachments/assets/7a0c7bb8-7cf9-4800-8091-bcc30ff2f4d8>

## Releases
* "Releases" are really intended where "99% cards implemented are working and stable".
* **They are NOT bug-free.** They are not updated after they're built, meaning you need to wait for the next release if you encounter a bug, or use the SNAPSHOT version instead.
* If you are looking for newly spoiled cards as soon as possible, grab the SNAPSHOT version instead.
* The current release mechanism is failing unexpectedly for Android. So just stick with snapshots for Android users.

[***CLICK HERE FOR DOWNLOAD LINKS - RELEASE DESKTOP***](https://github.com/Card-Forge/forge/releases/latest)

* Grab the `forge-installer` file that ends in .jar

# System Requirements
**Forge Requires Java** to run, please make sure you have Java installed on your machine prior to attempting to run.

* **Java 17** is required as minimum version and can be acquired through the Standard Edition Development Kit (JDK) or the OpenJDK. Continued development provides new features in those editions, therefore you need the Java Development Kit to have those newer editions:
  * Download - [https://jdk.java.net/](https://jdk.java.net/)
  * Source Code - [https://github.com/openjdk/jdk/](https://github.com/openjdk/jdk/)

Most people who have problems setting up Forge, do not have Java setup properly. If you are having trouble, open your terminal/command line and run `java --version`. That number should be 17 or higher.

The memory requirements for Forge have fluctuated over time. The default  setting on your computer for the Java heap space may not be enough to prevent the above problems. If you launch Forge by double-clicking the jar files directly you could eventually receive a **java heap space error**.

We have created several scripts that will launch Forge with a greater allotment of system resources. (We do this by passing `-Xmx4096m` as an argument to the Java VM.)

The [Forge Launcher](#forge-launcher) can change the maximum memory for you. Click the cog beside each client in its Play tab.

If you plan to eventually download all card images make sure you have several gigabytes of free drive space.

# Install and Run
> Warning: Do **NOT** overwrite an existing installation. Always unpack/install the package in a new folder to avoid problems! The Forge Launcher is the exception, because it can safely update an existing installation.

## Forge Launcher
The Forge Launcher installs, updates and starts Forge on Windows, Linux and macOS.

* Run/Double click `forge-launcher.jar` and follow the steps to choose what to install and where. If double clicking doesn't work, run `java -jar forge-launcher.jar` in a terminal/command line.
* Choose any of Forge Desktop, Forge Adventure and Forge Web to install. Only one is required.
* Once Forge is installed, use the launcher to play, update, repair or uninstall it, or to add and remove parts such as Adventure Mode. To update an existing installation, run it from your Forge folder.
* Custom skins, your own Adventure planes and `forge.profile.properties` are kept on updates, but other Forge files you have changed are replaced.
* To save card images before you play, use the Card Images tab. Download the image index first, then choose which cards to save images for.
* When updating Forge the launcher only downloads files which have changed since your last update.

## Install Wizard (jar)
* Run/Double click "**forge-installer**-VERSION.jar" where VERSION is the current release version and click next until the Target Path window appears. If double clicking the .jar file doesn't load the main interface you can run it via terminal/command line `java -jar FILENAME.jar` where FILENAME is the name of the installer.

* Browse to your preferred install directory and click next until installation starts.

**If you're on Windows and not running the installer as administrator, you probably won't be able to install to the program files directories.**

![image](installer.png)

* After the installation finishes, close the installer. Run the executable forge|forge-adventure|forge-web (.exe/.sh/.cmd)

### What if double-clicking doesn’t work?
Sometimes double-clicking will open the jar file in a different program.
In Windows, you may need to right-click and open the properties to change the launching program to Java.
This might be different in OSX or Linux systems (file permission related).

## Manual Extraction (tar.bz2)

### Desktop Windows
* Unpack "forge...*tar.bz2*" with any unpacking app (e.g. 7-Zip, Winrar, etc.)
  * You'll end up with "forge...*tar*".
* Unpack that ".tar" file once more into its own folder.
* Run Forge app/exe

### Desktop Linux/Mac
* Unpack "forge...*tar.bz2*" with any unpacking app. (Check your package repository, or app store.)
  * You'll probably end up with just a folder, and fully extracted.
  * If you do end up with a ".tar" file, unpack that file also into its own folder.
* Run Forge script:
  * Linux: Run the ".sh" file in a terminal (double clicking might work.)
  * MacOS/OSX: Run the ".command" file by double clicking in Finder, or run from the terminal.
    * If the command file doesn't appear to do anything, you'll need to [modify the permissions to be executable.](https://support.apple.com/guide/terminal/make-a-file-executable-apdd100908f-06b3-4e63-8a87-32e71241bab4/mac)
    * Additionally OSX needs to have a JRE AND a JDK installed because reasons.

### Android / iOS
* Sideload/Install "forge...apk/ipa"
* Run Forge

# User data migration
There are three defined user data directories: userDir, cacheDir, and cardPicsDir, and their locations depend on the standard paths for your operating system:

    Windows:
        userDir=%APPDATA%/Forge/
        cacheDir=%LOCALAPPDATA%/Forge/Cache/ (or %APPDATA%/Forge/Cache/ for Windows versions before the local/roaming directory split)
    OSX:
        userDir=$HOME/Library/Application Support/Forge/
        cacheDir=$HOME/Library/Caches/Forge/
    Linux:
        userDir=$HOME/.forge/
        cacheDir=$HOME/.cache/forge/

The appdata directory is hidden by default in Windows 7 and above versions. Open a Windows Explorer window (or double-click on My Computer) and in the address field type "%appdata%/forge/" (without the quotes).

cardPicsDir is defined as <cacheDir>/pics/cards/ by default.  If you wish to use a non-default directory, please see the forge.profile.properties.example file located in the Forge installation directory root.  You can use this file to, for example, share the card pics directory with another program, such as Magic Workstation.

If you are using the Mac OS X version of Forge then you will find the forge.profile.properties.example file by right clicking or control clicking on the Forge.app icon. Select "Show Package Contents" from the contextual menu. A Finder window will open and will display a folder named Contents. Navigate to the folder:
/Contents/Resources/Java/
and you will find the file.

The userDir's location may be changed by setting the environment variable "FORGE_USER_DIR" to the desired path. Likewise, the cache dir can be changed using the
"FORGE_CACHE_DIR" environment variable.

## Import Data
If you have a directory full of deck files, you can use the Import Data dialog to copy or move them to the appropriate directory. The dialog gives you a full listing of all file copy/move operations, so you can see what will happen before you click 'Start Import'.

# Accessibility
We know some people are colorblind and may not be able to differentiate between colors of the default theme. Forge does have access to other [Skins](Skins.md), which use other color palettes that might be more suitable for you.

# Starting Forge
Forge comes with three user interfaces. Install the ones you want with the [Forge Launcher](#forge-launcher).

## Forge Desktop
* In the Forge Launcher, click Play beside Forge Desktop.
* Without the launcher, run the Forge EXE or Script in the Folder you extracted.

## Forge Adventure
* In the Forge Launcher, click Play beside Forge Adventure. If it is not listed, add Forge Adventure in the Installer tab.
* Without the launcher, run the Adventure Mode EXE or Script in the Folder you extracted.
* The game will start with an option for Adventure or Classic Mobile UI.
* Android/Mobile builds are built as the Adventure Mode or Mobile UI and nothing special is needed.
  * If adventure mode option does not show up;
    * check you're up to date with your version.
    * check in the settings that the "Selector Mode" is set to `Default`

## Forge Web
* In the Forge Launcher, click Play beside Forge Web.
* Without the launcher, run the forge-web EXE or Script in the Folder you extracted.
* The game opens in your browser and a server window opens beside it. Closing that window quits Forge.
* To play with friends, click **Copy link** in the server window and send them the link. They join from their own browser with nothing to install. See [Network Play](Network-Play.md) to play over the Internet.
* Forge also quits when all players have left, unless you untick **Close Forge when all players leave server** in the server window.
* Forge Web can host a game but cannot yet join one hosted on Forge Desktop or Forge Adventure. To play with someone using either of those, host the game in Forge Web.

# Gameplay

## Targeting Arrows
When hovering over items on the stack, arrows will be displayed between that item and all of its targets (both cards and players).
The arrow will be red if the spell/ability's activator is an opponent of the target or its controller, and blue if targeting an ally of the target or its controller.

## Card Zoomer
You can gaze at your HQ images in all their glory with just a flick of the mousewheel, holding the middle mouse button down, or holding the left and right mouse buttons down at the same time. This feature will also increase the size of low quality pics up to the size used for high quality pics, but the image will not be very clear.

Instructions:
- Works on any card image in the Deck Editor or Duel screen.
- Move your mouse over the card you want to zoom and mouse-wheel forward.
- Mouse-wheel back, mouse click or pressing ESC closes the zoomed image.

Split cards (name contains "//") are rotated 90 degrees for easier viewing.

If a card is a flip or double-sided card then you can easily view the alternate image using flick wheel forward or tap CTRL key.

The standard flip graphic (the two rotated arrows) is displayed if the card can be flipped or transformed.

Forge supports showing XLHQ (extra large high quality) card pictures when zooming in on a card if these pictures are available. Forge will look for XLHQ card art in the "XLHQ" subfolder of the "pics/cards" folder in Forge cache. XLHQ pictures should have the ".xlhq.jpg" extension instead of the ".full.jpg" one (CCGHQ XLHQ releases comply with this naming scheme).  
Please note that XLHQ versions of cards are *only* showed in the zoom view, regular card pictures are still used (LQ/HQ, depending on what you're using) on the battlefield and elsewhere in the game because XLHQ art is significantly more taxing in memory consumption  (and in addition to that, XLHQ card borders are not cropped the way Forge expects them in order to show them properly on the battlefield anyway).

XLHQ tokens are also supported, but the naming scheme for them is a little different - they are looked up in "pics/tokens/XLHQ" and have their ordinary names.

## Easier creature type selection
When prompted to select a creature type for a card like *Obelisk of Urd*, creature types present in your deck will appear on top, sorted from most to least frequent, followed by all other creature types.  
This should make it so, more often than not, you can just accept the dialog without searching.

## Auto-Target
When playing spells and abilities with the text "target opponent", if you only have one opponent, you will no longer be asked to choose the opponent to target.  
When triggered abilities have only one valid target, that target will now be auto-selected.

## Auto-Pay
When paying mana costs, you can press Enter/Spacebar or click the Auto button in the Prompt to automatically pay the mana cost using available mana sources if possible.
- The button will be disabled if you cannot pay the mana cost at that time, in which case Enter/Spacebar will cancel the spell/ability instead.
- Uses the same logic the AI uses to pay mana costs. This means it will try to use mana in your pool before mana sources in play, using colorless mana to pay the colorless part of the cost if any is available.
- You can still manually pay the cost by clicking mana sources in play (e.g. lands) or clicking symbols in your mana pool, which might be a good idea if you want to save specific mana sources for a later play that turn.
- you'll still be prompted when paying Sunburst or cards that care what colors are spent to cast it (ex. Firespout).

## Auto-Pass and Yield Options
**Yielding** lets you hand priority to Forge so it passes on your behalf instead of you needing to click through every priority pass. This helps you get to your desired phase of action quickly.

Forge offers several yield options depending on how long you want to skip prompts:

- **Yield to stack / Resolve entire stack** — auto-pass while the stack resolves. Right-click a stack item to choose: **Yield to stack** auto-passes until the stack empties or an interrupt fires (for example, an opponent casts another spell); **Resolve entire stack** keeps auto-passing until the whole stack is empty even if opponents cast more spells.
- **End Turn** — auto-pass through the rest of the current turn, bypassing any phase stops. Triggered by the End Turn dock button.
- **Yield markers** — auto-pass until a specific phase is reached. Right-click (or long-press) a phase indicator to set one; a fast-forward symbol marks the active cell.
- **Auto-Pass** — a persistent toggle that automatically yields priority when you have no playable actions. Available on **Desktop** via the Auto-Pass dock icon and the **P** hotkey, or on **Mobile** from the in-match Game menu.

> [!NOTE]
> For more information and configuration options — including interrupt conditions, automatic yield suggestions, and speed settings — see [Advanced Yield Options](Advanced-Yield-Options.md).

## Individual Yields and Trigger Decisions
When a spell or an ability appears on the stack you can right-click it to decide if you want to always accept (Always Yes) or always decline it (Always No). For abilities marked "(OPTIONAL)" the same right-click lets you set an auto-yield so you don't get prompted on subsequent activations.

The granularity and lifetime of these decisions are controlled by the **Auto Yield/Trigger Mode** setting under Settings → Preferences:

- **Per Card (Each Game)** — decisions are tied to a specific card instance and cleared at the end of each game. You'll need to set them again in the next game of the match. (For example, auto-yielding one Hellrider does not affect another copy of Hellrider.)
- **Per Ability (Each Match)** — decisions apply to every copy of the ability and persist across games within the current match, then clear when you start a new match.
- **Per Ability (Each Session)** — decisions persist across matches until you close Forge.
- **Per Ability (Each Install)** — decisions are saved to disk and persist across Forge restarts.

Pick a longer-lived scope when you want recurring triggers (e.g. routine ETBs, upkeep optional triggers) to stay yielded across many games; pick a shorter scope when you want a clean slate each game.

The current list of active auto-yields and Always Yes / Always No trigger decisions is visible from the menu *Game → Auto-Yields and Triggers*, where individual entries can be cleared.

## Shift Key helper
* When you mouse over a flip, transform or Morph (controlled by you) card in battlefield, hold SHIFT to see other state of that card at the side panel that displays card picture and details.
* Hold SHIFT when clicking on mana pool icons to use as much of that mana type as possible towards the cost.
* Tap all lands in a stack using Shift+click on any in the stack.
* Attack with all creatures in a stack using Shift+click on any in the stack.

## Full Control
Right click/long tap on your player avatar:  
This feature lets you skip different helpers that streamline gameplay by avoiding somewhat annoying GUI interactions and instead use AI logic to make reasonable decisions for beginners. Useful for certain corner cases or if you want to challenge yourself with the Comprehensive Rules:  
e.g. the opposite cost order is needed if activating an animated "Halo Fountain" that's also tapped.

## Repeatable Sequences (Macros)
Macros let advanced users record and replay a short sequence of match actions. They are mainly useful for deterministic combo loops where the same prompts, priority passes, targets, mana choices, and stack-order decisions repeat several times.

On desktop, use the macro buttons in the match dock or the configurable keyboard shortcuts:

- **Record Macro** defaults to Shift+R. Press it once to start recording, then take the actions you want to repeat. Press it again to stop recording and choose how many times to repeat the recorded sequence.
- **Play Macro Once** defaults to Shift+2. This replays the next recorded sequence once.
- **Repeat Macro** defaults to Shift+3. This asks for a repeat count and replays the recorded sequence that many times.

Recorded macros can include common match choices such as selecting cards or players, activating abilities, passing priority, paying mana from the pool, choosing colors or mana combinations, choosing modes, confirming prompts, ordering simultaneous abilities, and resolving scry choices.

Macro replay is prompt-aware: Forge attempts each recorded action only when the current game prompt can accept it. If the game state diverges from the recording, playback stops instead of blindly clicking through unrelated prompts. Macros are best suited for predictable loops. If a card changes zones, a target becomes illegal, or an opponent interrupts the loop, you may need to stop and record a new sequence.

For troubleshooting, macro replay logging can be enabled from the command line with `-Dforge.macro.debug=true`.

# Desktop User Interface

## Interface Overview
The match screen is divided into resizable panels. The numbers below identify each major component in the default layout.

![Interface overview](interface-overview.png)

1. **Forge menu** — application menu including layout, theme, gameplay, and audio options.
2. **Game state tabs** — pending stack, combat assignments, action log, and effect dependencies.
3. **Player field tabs** — switch between opponents' fields in multiplayer; the (N new) indicator highlights cards that have changed since you last viewed that field. See [Sort Player Fields in Turn Order](#sort-player-fields-in-turn-order) for ordering options.
4. **Card Detail** — selected card's text and metadata.
5. **Opponent's field** — same layout as your own field (items 6-10 describe its components).
6. **Avatar and life total** — left-click to target the player, hover to see more info including Commander damage and, when a Commander bracket cap is active, estimated Commander bracket.
7. **Zone buttons** — hand, library, graveyard, exile, command, and sideboard with live counts; click to view, right-click for display options. See [Viewing cards in different zones](#viewing-cards-in-different-zones) for details.
8. **Turn Phases** — click any pip to toggle a priority stop in that phase; right-click to yield to that phase.
9. **Mana pool** — floating mana; click a symbol to spend it during cost payment.
10. **Battlefield** — see [Battlefield Display](#battlefield-display) for stacking and grouping options. (In this example, **Group all permanents** is enabled).
11. **Card Picture** — selected card's full art.
12. **Player Hand** — click a card to play it, right click for other options.
13. **Prompt panel** — respond to the current priority prompt or skip to end of turn.

## Layout
The match screen is built from draggable, resizable cells. Each cell contains one or more tabbed panels (e.g. battlefield, hand, log, stack, card detail, etc). 

The layout is highly customisable and can be re-arranged to suit your preferences.

- **Move a single tab:** Click and drag a tab's label to another cell (it becomes a new tab there) or to the edge of a cell (splitting it to create a new cell).
- **Move an entire cell:** Click and drag the handle on the left side of a cell's header to move all its tabs as a unit.
- **Drop zones:** Dragging to the left, right, top, or bottom edge of a target cell splits it in that direction. Dragging to the centre adds the panel as a tab. A visual preview shows where the panel will land.

Layouts are saved as XML files and adapt to different window sizes and resolutions.
- **Save/Load:** Use **Layout > File** in the menu bar to save, open, or revert layouts.
- **Default layouts** ship with Forge and are restored when you select **Revert to Default Layout**.
- **User layouts** are stored in your Forge user data directory under `preferences/` (e.g., `%APPDATA%/Forge/preferences/match.xml` on Windows).
- **Tab visibility:** Toggle panel tabs on or off via **Layout > View > Show Panel Tabs**.

## Viewing cards in different zones
Underneath each player's battlefield portrait are zone buttons (hand, library, graveyard, exile, flashback, command, sideboard) with card counts. Clicking a zone button opens that zone's contents for viewing.

**Display modes:** Right-click a zone button to toggle how it opens:

- **Open in Window** — Opens a floating window that can be moved and resized independently. Right-click the window's title bar to toggle alphabetical sorting.
- **Add Tab to Hand Panel** — Docks the zone as a tab alongside your hand panel, integrated into the main layout.

Your preference is saved per zone and remembered separately for your own zones and opponent zones.

**Drag-to-dock:** A floating zone window can also be docked by dragging its title bar over any cell's tab bar — a blue highlight shows where it will land. Once docked, right-click the tab for an option to undock it back to a floating window.

> [!TIP]
> Enable the Layout->View->New card count menu option to display a delta number in the tab header which may help you more quickly identify changes in complex boardstates.

## Battlefield Display

### Stacking and Grouping Cards
You can customise how identical cards are displayed on the battlefield through the **Game > Stack/Group Permanents** submenu.

| Mode                                                                                                                                                                                                                                 | Example                                      |
|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------|
| **Default** <br> Identical creatures are shown individually. Lands, tokens, artifacts, and enchantments are stacked with a fan-out.                                                                                                  | <img src="stacking-default.png" width="450"> |
| **Stack Creatures** <br> Same as Default, but identical creatures are also stacked.                                                                                                                                                  | <img src="stacking-stack.png" width="450">   |
| **Group Creatures/Tokens**<br> Identical creatures and tokens collapse into a single compact pile with a count badge on top. <br><br> **Group All Permanents** <br> Every kind of identical permanent is grouped with a count badge. | <img src="stacking-group.png" width="450">  |

You can control the maximum number of cards included in a stack through the **Max stack depth** preference in the Preferences menu (default 4).

**What counts as identical for grouping:** name, power/toughness, counters, abilities, tapped state, damage, and the absence of attachments must all match. The moment any of these change for one card — it gets tapped, takes damage, gains a counter — that card splits out into its own pile. During combat, attackers and blockers with different combat assignments are also kept in separate piles so the targeting arrows are easier to follow.

**Interacting with a group:** the count badge and individual cards in a group respond to the following inputs.

| Action                                       | Effect                                                                                                        |
|----------------------------------------------|---------------------------------------------------------------------------------------------------------------|
| Left-click the badge                         | Selects every card in the group (e.g. tap all lands for mana)                                                 |
| Left-click the badge on a tapped group       | Undoes the last action for each card (e.g. reverse a batched mana tap)                                        |
| Left-click an individual card in a group     | Splits it out for individual selection or targeting; click again to merge it back                             |
| Right-click the badge                        | Prompts for a count — declare N attackers/blockers, remove N from combat, or select N for targeting |

> [!NOTE]
> Grouping is a display feature only. The game engine still processes each permanent individually, so prompts that require per-card decisions (such as picking a mana colour when sacrificing a stack of Treasure tokens) will still appear one card at a time.

### Tokens in Separate Row
Toggle **Game > Tokens in Separate Row** to render tokens in a dedicated row below your non-token creatures, so a wide token board doesn't crowd out your other creatures.

### Separating Combatants
Toggle **Game > Separate Combatants from Stacks** to spread stacked creatures apart while they are attacking or blocking, so combat arrows stay easy to follow.

## Sort Player Fields in Turn Order
By default additional player fields in 3+ player games are added as tabs to existing panels without regard to turn order.

Forge can automatically arrange opponent battlefield panels in turn order via *Layout > View > Sort Multiplayer Fields** during a match.

**When enabled, two additional settings become available in the Layout > View menu:**

| Setting | Options | Description                                                                                                                    |
|---------|---------|--------------------------------------------------------------------------------------------------------------------------------|
| **Multiplayer Field Layout** | Grid, Rows | **Grid** distributes opponents across both top and bottom rows. **Rows** stacks all opponents in the top row above the player. |
| **Multiplayer Field Panels** | Tabbed, Split | **Tabbed** groups multiple fields as tabs in the same panel. **Split** gives each field its own side-by-side panel.            |

All settings can be changed mid-game and take effect immediately. The feature only activates when 3+ players are in the match — standard two-player games are unaffected.
