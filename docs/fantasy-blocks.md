# How to customize your Forge Sealed Deck game with fantasy blocks

You can define your own dream block for sealed deck games by choosing the exact sets you want to include in the game - and even easily spice up your sealed deck experience with special booster packs that generate cards based on several different sets, the full cardpool or your customized cube.

To do this, create a text file called "fantasyblocks.txt" in the `custom/blockdata` folder of your Forge user directory. You may need to create this folder yourself. The user directory is `%appdata%/Forge/` on Windows, `~/Library/Application Support/Forge/` on macOS and `~/.forge/` on Linux, unless you have changed it. Your blocks are added to the sample blocks that come with Forge, which are in the "fantasyblocks.txt" file in the res/blockdata folder of the Forge installation. A block with the same name as a sample block replaces it. Notice that there is also a "blocks.txt" file in the res/blockdata folder - it contains the predefined official MtG blocks (better leave it alone). You can still edit the file in res/blockdata instead, but an update can overwrite your changes. You can have as many fantasy blocks as you like.

When you are finished, just save the fantasyblocks.txt file and relaunch Forge. If have made errors when editing the fantasyblocks.txt file, Forge ignores the whole file in your user directory. (If your blocks are missing, check your logfile to see what went wrong.)

# What is a block file made of?

A block definition file (fantasyblocks.txt or blocks.txt) contains block definitions that are parsed when the game launches and then used internally when the game is running. One block definition per line. Let's look at a sample line:

`(3) Dark Empires, 3/6/3ED, DRK FEM HML`

It has three parts, separated by commas:

* `(3) Dark Empires` is the name that is displayed in the block selection dialog box. The "(3)" is simply a clue to how many sets there are in the block.
* `3/6/3ED` is the number of boosters each player gets in a draft, the number of boosters in a sealed deck game, and the code of the set that basic lands come from.
* `DRK FEM HML` are the codes of the sets in the block, separated by spaces. You can find a set's code in its file in the res/editions folder.

If you want to be able to use every set in a sealed deck game, the number of sealed boosters should be at least as great as the number of sets in the block. It can be higher.

Lines that start with # are ignored.

But the fun doesn't stop here...

# MetaSets: What are they, why should I care, and how do I use them?

Even 9 different sets may seem limiting sometimes. Or maybe you would have booster based your special, customized fantasy card list? MetaSets are have been added to allow you do exactly that: create a special booster pack that wouldn't be possible in real life.

Here is a MetaSet sample from fantasyblocks.txt:

`(3) Metaset Sample, 3/6/2ED, Meta-Cube(ArabianExtended)ARAB Meta-JoinedSet(ISD DKA AVR M13)M13-ISD Meta-Full()`

A MetaSet takes the place of a set code. It is written as `Meta-Type(data)Name`, where the name is what is displayed when you choose the sets for your game. The name can't contain spaces.

* `Meta-Cube(ArabianExtended)ARAB` makes boosters from a cube. The data is the file name of the cube's .sealed file, without the extension. Forge looks for it in `custom/sealed` in your user directory, then in res/sealed. If Forge cannot find this cube, you get an error when you use the block.
* `Meta-JoinedSet(ISD DKA AVR M13)M13-ISD` makes boosters from the combined cards of several sets, in this case the whole Innistrad block and the M13 core set. You can list any number of set codes, separated by spaces.
* `Meta-Full()` makes boosters from all cards in Forge.

Finally, note that you can mix-and-match regular sets and MetaSets in a block - just be sure to count both when you set the number of sealed boosters. For example, if your block contains 3 regular sets and 2 MetaSets, the value will need to be at least 5. (The regular 6 would work nicely, too.)

# MetaSets: The Next Level

`Meta-Choose(S(RTR Prerelease Azorius Guild)Azorius guild;S(RTR Prerelease Selesnya Guild)Selesnya guild;S(RTR Prerelease Izzet Guild)Izzet guild;S(RTR Prerelease Rakdos Guild)Rakdos guild;S(RTR Prerelease Golgari Guild)Golgari guild)Guild`

Forge has these MetaSet types:

* Full("F") - All cards
* Cube("C") - Cube
* JoinedSet("J") - Joined set.. ex: J(ICE ALL HML CSP)Ice_Age_Block_Extended
* Choose("Select") - Choose from a list of nested metasets
* Random("Any") - Randomly select one of nested metasets
* Combo("All") - Combined booster means all nested sets will be selected
* Booster("B") - a common booster, associated with card edition... ex: B(DKA)
* SpecialBooster("S") - Special booster defined to support special events, that is not linked to any edition, see note below.
* Pack("T") - Tournament pack or Starter, valid only for editions where it was avaliable

* You may use either name or a shorter alias to denote a meta set. They are case insensitive now
* There is a new meta type "SpecialBooster" (added during 1.3.16 development), it's used to refer to special boosters declared in res\blockdata\boosters-special.txt . These boosters are used to hold RTR block sealed events, and may be used for MBS faction booster generation (if anyone would like to build a themed sealed game)
