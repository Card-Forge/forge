# How to customize your Forge Sealed Deck game with fantasy blocks

You can define your own dream block for sealed deck games by choosing the exact sets you want to include in the game - and even easily spice up your sealed deck experience with special booster packs that generate cards based on several different sets, the full cardpool or your customized cube.

To do this, create a text file called "fantasyblocks.txt" in the `custom/blockdata` folder of your Forge user directory. You may need to create this folder yourself. The user directory is `%appdata%/Forge/` on Windows, `~/Library/Application Support/Forge/` on macOS and `~/.forge/` on Linux, unless you have changed it. Your blocks are added to the sample blocks that come with Forge, which are in the "fantasyblocks.txt" file in the res/blockdata folder of the Forge installation. A block with the same name as a sample block replaces it. Notice that there is also a "blocks.txt" file in the res/blockdata folder - it contains the predefined official MtG blocks (better leave it alone). You can still edit the file in res/blockdata instead, but an update can overwrite your changes. You can have as many fantasy blocks as you like.

When you are finished, just save the fantasyblocks.txt file and relaunch Forge. If have made errors when editing the fantasyblocks.txt file, Forge ignores the whole file in your user directory. (If your blocks are missing, check your logfile to see what went wrong.)

# What is a block file made of?

A block definition file (fantasyblocks.txt or blocks.txt) contains block definitions that are parsed when the game launches and then used internally when the game is running. One block definition per line. Let's look at a sample line:

`Alpha, 3/6/LEA, LEA`

This is the first line in the official blocks.txt file. It has three parts that are separated with commas: `Name, DraftPacks/SealedPacks/LandSetCode, Sets`. Here's what they mean:

* Name: This is the name that is displayed in the block selection dialog box.
* DraftPacks: How many boosters you get when Drafting this block.
* SealedPacks: How many boosters you get when playing Sealed Deck games with this block. Note that the current version of Forge supports 3-9 booster pack SD games but if you give the players (for example) only 4 booster packs and your block contains more than four sets, you will be able to choose from the first four sets only. Thus, this number should always be at least as great as the number of different sets in the block if you want to be able to use them all. But it can, of course, be higher than number of sets in a sealed deck game. If your block has more than one set, 7 boosters need 4 sets or at least 7, 8 boosters need at least 8, and 9 boosters need 9. Otherwise you get 6 boosters. In this particular example, all players get 6 booster packs but, since the only set included in the block is Alpha, all 6 will be Alpha boosters.
* LandSetCode: Which edition basic lands are used when playing Draft/Sealed Deck games with this block. Again, if necessary, you can look up the set code in the res/editions folder. Note that if your block contains a core set, it is usually a good idea to use that edition's code here or may get basic lands from different editions and they will not show up properly in the deck editor.
* Sets: These are the 3-letter codes for MtG sets, separated with spaces. "LEA" value means that one of the sets included in this block is Alpha. A sealed deck game can use as many as 9 different sets. Hint: If you don't know the 3-letter code for a set you want, you can look it up in the "Code=" line of the set's file in the res/editions folder.

Let's try another fairly straightforward example, this time from fantasyblocks.txt:

`(9) MtG Encyclopedia, 3/9/2ED, 2ED ATQ ARN DRK LEG FEM ICE HML ALL`

This block contains 9 different sets, basically everything from the birth of the game to Alliances. Hence, the name "MtG Encyclopedia" - theoretically, any card from the old printed book Magic the Gathering: Official Encyclopedia ("godbook") would be included here (except the promo cards). (The "(9)" in front of the name is simply a clue to give you an idea how many sets there are in the block.) Unlimited lands are used here. Draft players get only 3 different booster packs, so this block is poorly suited to Draft games (they can only use 3 of the 9 sets). In Sealed Deck games, however, you can get 9 different boosters if you select this block.

But the fun doesn't stop here...

# MetaSets: What are they, why should I care, and how do I use them?

Even 9 different sets may seem limiting sometimes. Or maybe you would have booster based your special, customized fantasy card list? MetaSets are have been added to allow you do exactly that: create a special booster pack that wouldn't be possible in real life.

Here is a MetaSet sample from fantasyblocks.txt:

`(3) Metaset Sample, 3/6/2ED, Meta-Cube(ArabianExtended)ARAB Meta-JoinedSet(ISD DKA AVR M13)M13-ISD Meta-Full()`

To define a MetaSet, you write it in the list of sets, just like you would write a set code.

The main difference lies in the values that a MetaSet can have. First we have:

`Meta-Cube(ArabianExtended)ARAB`

A MetaSet has 3 values, written as `Meta-Type(data)Name`. The first value is the MetaSet type, in this case, a Cube. The first value must be one of the types listed at the end of this guide. Any other value will cause an error.
The other two values are data and display name (they behave differently for the different MetaSet types). For a cube, the second value must be the file name of the cube's .sealed file, without the extension. If Forge cannot find this cube (defined in `custom/sealed` in your user directory, or in res/sealed/), it will give you an error when you try to use it. The last name can't contain spaces. It is simply a visual name that is displayed when you choose the set distribution for your sealed deck game. For a cube, "(Cube)" is always automatically appended.

Next we have:

`Meta-JoinedSet(ISD DKA AVR M13)M13-ISD`

This is a genuine 'meta' MetaSet - i.e., a set of sets, a block within a block. The first value is the type (JoinedSet) and the last value is the display name (M13-ISD), just like in the cube example. For this type, "(Joined set)" is added to indicate that it is really a sub-block within the block.
The second value is the interesting part. It is a space-separated list of sets that are combined to make the cardpool for this booster, in this case the whole Innistrad block and M13 core set. (Again, look up the codes in the res/editions folder if you don't know them.) And here's the cool part: you can list any number of sets you like in the list!

The final MetaSet in this sample block is:

`Meta-Full()`

This one is pretty straightforward. It simply indicates that the boosters for this 'set' are based on the full cardpool available in Forge. Values 2 and 3 are not important for the full cardpool MetaSet type, but the parentheses must be there (otherwise the line won't parse correctly). Value 2 is not used at all, and "(All cards)" is always added to its display name.

So, effectively, the above "Metaset Sample" block can generate boosters based on the "Arabian Extended" cube, a sub-block consisting of the Innistrad block + M13, and/or full cardpool.

Finally, note that you can mix-and-match regular sets and MetaSets in a block - just be sure to count both when you set the SealedPacks parameter. For example, if your block contains 3 regular sets and 2 MetaSets, the value will need to be at least 5. (The regular 6 would work nicely, too.)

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
