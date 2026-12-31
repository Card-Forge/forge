/*
 * Forge: Play Magic: the Gathering.
 * Copyright (C) 2011  Forge Team
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 * 
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 * 
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package forge.gamemodes.limited;

import forge.card.CardEdition;
import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckBase;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.item.SealedTemplate;
import forge.model.FModel;
import forge.util.FileSection;
import forge.util.FileUtil;
import forge.util.ItemPool;
import forge.util.TextUtil;
import forge.util.storage.IStorage;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.apache.commons.lang3.tuple.Pair;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * <p>
 * CustomDraft class.
 * </p>
 * 
 * @author Forge
 * @version $Id$
 */
public class CustomLimited extends DeckBase {
    private final SealedTemplate tpl;

    /**
     * TODO: Write javadoc for Constructor.
     *
     * @param name0 the name0
     * @param slots slots
     */
    public CustomLimited(final String name0, List<Pair<String, Integer>> slots) {
        super(name0);
        CardEdition edition = CardEdition.Predicates.getRandomSetWithAllBasicLands(FModel.getMagicDb().getEditions());
        if(edition!=null)//can be null on lazy loading, probably does not work correctly then
            landSetCode=edition.getCode();
        tpl = new SealedTemplate(slots);
    }

    private static final long serialVersionUID = 7435640939026612173L;

    /** The Num packs. */
    private int numPacks = 3;

    private int numPlayers = 8;

    private transient ItemPool<PaperCard> cardPool;

    /** The Land set code. */
    private String landSetCode = null;

    private boolean singleton;

    /** Name of the file containing custom card rankings. */
    private String customRankingsFile = "";


    /*
     * (non-Javadoc)
     * 
     * @see java.lang.Object#toString()
     */
    @Override
    public String toString() {
        return this.getName();
    }

    @Override
    public String getItemType() {
        return "Limited deck";
    }

    /**
     * Reads every definition in the game's folder and the user's. A user definition replaces a stock one of the same name.
     */
    public static List<CustomLimited> loadAll(final File directory, final File userDirectory, final String extension, final IStorage<Deck> cubes) {
        if (!directory.isDirectory()) {
            throw new RuntimeException("CustomLimited : folder not found -- folder is " + directory.getAbsolutePath());
        }
        final List<CustomLimited> custom = loadFolder(userDirectory, extension, cubes);
        final Set<String> customNames = custom.stream().map(CustomLimited::getName).collect(Collectors.toSet());
        final List<CustomLimited> result = loadFolder(directory, extension, cubes);
        result.removeIf(c -> customNames.contains(c.getName()));
        result.addAll(custom);
        return result;
    }

    private static List<CustomLimited> loadFolder(final File directory, final String extension, final IStorage<Deck> cubes) {
        final File[] files = directory.listFiles((dir, name) -> name.endsWith(extension));
        if (files == null) {
            return new ArrayList<>();
        }
        return Arrays.stream(files).parallel().map(file -> {
            try {
                return parse(FileUtil.readFile(file), cubes);
            } catch (final RuntimeException ex) {
                System.err.println("Could not load " + file.getPath());
                ex.printStackTrace();
                return null;
            }
        }).filter(Objects::nonNull).collect(Collectors.toCollection(ArrayList::new));
    }

    /**
     * Parses the.
     *
     * @param dfData the df data
     * @param cubes  the cubes
     * @return the custom limited
     */
    public static CustomLimited parse(final List<String> dfData, final IStorage<Deck> cubes) {
        final FileSection data = FileSection.parse(dfData, FileSection.COLON_KV_SEPARATOR);

        List<Pair<String, Integer>> slots = new ArrayList<>();
        String boosterData = data.get("Booster");
        if (StringUtils.isNotEmpty(boosterData)) {
            final String[] booster = TextUtil.splitWithParenthesis(boosterData, ',');
            for (String slotDesc : booster) {
                String[] kv = TextUtil.splitWithParenthesis(slotDesc, ' ', 2);
                slots.add(ImmutablePair.of(kv[1], Integer.parseInt(kv[0])));
            }
        } else
            slots = SealedTemplate.genericDraftBooster.getSlots();

        final CustomLimited cd = new CustomLimited(data.get("Name"), slots);
        cd.landSetCode = data.get("LandSetCode");
        cd.numPacks = data.getInt("NumPacks");
        cd.singleton = data.getBoolean("Singleton");
        cd.numPlayers = data.getInt("NumPlayers");
        cd.customRankingsFile = data.get("CustomRankings", "rankings_cubecobra.txt");
        final Deck deckCube = cubes.get(data.get("DeckFile"));
        if (deckCube == null) {
            cd.cardPool = ItemPool.createFrom(FModel.getMagicDb().getCommonCards().getUniqueCards(), PaperCard.class);
        } else {
            // Include conspiracy cards (e.g. Backup Plan) in the draft pool alongside regular cards
            // A deck reads its cards on first use, and definitions loading in parallel can share a cube
            synchronized (deckCube) {
                CardPool pool = new CardPool(deckCube.getMain());
                if (deckCube.has(DeckSection.Conspiracy)) {
                    pool.addAll(deckCube.get(DeckSection.Conspiracy));
                }
                cd.cardPool = pool;
            }
        }

        return cd;
    }

    /**
     * Gets the num packs.
     * 
     * @return the numPacks
     */
    public int getNumPacks() {
        return this.numPacks;
    }

    /**
     * Sets the num packs.
     * 
     * @param numPacksIn
     *            the numPacks to set
     */
    public void setNumPacks(final int numPacksIn) {
        this.numPacks = numPacksIn;
    }

    /**
     * Gets the num players.
     * 
     * @return the numPlayers
     */
    public int getNumPlayers() {
        return this.numPlayers;
    }

    /**
     * Sets the num players.
     * 
     * @param numPlayersIn
     *            the numPlayers to set
     */
    public void setNumPlayers(final int numPlayersIn) {
        this.numPlayers = numPlayersIn;
    }

    /**
     * Gets the land set code.
     * 
     * @return the landSetCode
     */
    public String getLandSetCode() {
        return this.landSetCode;
    }

    /*
     * (non-Javadoc)
     * 
     * @see forge.item.CardCollectionBase#getCardPool()
     */
    public ItemPool<PaperCard> getCardPool() {
        return this.cardPool;
    }

    /**
     * Sets the card pool.
     *
     * @param cardPoolIn
     *            the cardPool to set
     */
    public void setCardPool(CardPool cardPoolIn) { this.cardPool = cardPoolIn; }

    /*
     * (non-Javadoc)
     * 
     * @see forge.deck.DeckBase#getInstance(java.lang.String)
     */
    @Override
    protected DeckBase newInstance(final String name0) {
        return new CustomLimited(name0, tpl.getSlots());
    }

    /**
     * TODO: Write javadoc for this method.
     * @return SealedTemplate
     */
    public SealedTemplate getSealedProductTemplate() {
        return tpl;
    }

    public boolean isSingleton() {
        return singleton;
    }

    public void setSingleton(boolean bIn) { this.singleton = bIn; }

    public String getCustomRankingsFileName() {
        return customRankingsFile;
    }

    public void setCustomRankingsFile(String fileName) {
        if (fileName == null) {
            // Default to a known fileName if none is specified
            fileName = "rankings_cubecobra.txt";
        }
        this.customRankingsFile = fileName;
    }

    @Override
    public boolean isEmpty() {
        return cardPool.isEmpty();
    }

    @Override
    public String getImageKey(boolean altState) {
        return null;
    }

    @Override
    public Deck getHumanDeck() {
        return null;
    }
}