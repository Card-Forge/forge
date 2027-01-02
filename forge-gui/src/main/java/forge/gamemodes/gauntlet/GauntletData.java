package forge.gamemodes.gauntlet;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.zip.GZIPInputStream;

import org.apache.commons.lang3.StringUtils;

import com.google.common.io.ByteStreams;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.converters.Converter;
import com.thoughtworks.xstream.converters.MarshallingContext;
import com.thoughtworks.xstream.converters.UnmarshallingContext;
import com.thoughtworks.xstream.io.HierarchicalStreamReader;
import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.security.NoTypePermission;
import com.thoughtworks.xstream.security.NullPermission;
import com.thoughtworks.xstream.security.PrimitiveTypePermission;

import forge.deck.CardPool;
import forge.deck.Deck;
import forge.deck.DeckSection;
import forge.item.PaperCard;
import forge.model.FModel;
import forge.util.FileUtil;
import forge.util.IHasForgeLog;
import forge.util.IgnoringXStream;

/** An old gauntlet file, which held the decks and the player's progress together. XStream sets the fields by name. */
public final class GauntletData implements IHasForgeLog {
    private static final String SUFFIX = ".dat";
    private static final String PREFIX_CONTEST = "LOCKED_";

    private int completed;
    private Deck userDeck;
    private List<Deck> decks;
    private boolean isCommanderGauntlet;

    /** Gives each old gauntlet file in dir a folder, and renames the file. One that cannot be read or renamed is logged and left as it is. */
    public static void convertOld(final File dir) {
        final File[] files = dir.listFiles((d, name) -> name.endsWith(SUFFIX));
        if (files == null) {
            return;
        }
        for (final File f : files) {
            try {
                final GauntletData old = read(f);
                if (old.decks == null || old.decks.isEmpty()) {
                    guiLog.warn("Old gauntlet {} has no decks", f);
                    continue;
                }
                final String name = GauntletIO.cleanName(StringUtils.removeStart(f.getName().substring(0, f.getName().length() - SUFFIX.length()), PREFIX_CONTEST));
                final Gauntlet gauntlet = GauntletIO.write(dir, GauntletIO.freeName(dir, name.isEmpty() ? "Gauntlet" : name), Gauntlet.Details.NONE,
                        old.decks, old.isCommanderGauntlet, old.userDeck,
                        old.completed < old.decks.size() ? old.completed : 0, f.lastModified());
                try {
                    FileUtil.moveOver(f.toPath(), new File(dir, GauntletIO.freeName(dir, f.getName() + ".bak")).toPath());
                } catch (final IOException ex) {
                    // The file would be converted again next time
                    GauntletIO.delete(gauntlet);
                    throw ex;
                }
            } catch (final IOException | RuntimeException ex) {
                guiLog.warn(ex, "Old gauntlet {} could not be converted", f);
            }
        }
    }

    private static GauntletData read(final File f) throws IOException {
        final byte[] bytes;
        try (InputStream in = new GZIPInputStream(Files.newInputStream(f.toPath()))) {
            bytes = ByteStreams.toByteArray(in);
        }
        String xml;
        try {
            xml = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (final CharacterCodingException ex) {
            // Files written on Windows with an older Java
            xml = new String(bytes, Charset.forName("windows-1252"));
        }
        return (GauntletData) getSerializer().fromXML(xml);
    }

    private static XStream getSerializer() {
        final XStream xStream = new IgnoringXStream();
        // clear out existing permissions and set our own
        xStream.addPermission(NoTypePermission.NONE);
        // allow some basics
        xStream.addPermission(NullPermission.NULL);
        xStream.addPermission(PrimitiveTypePermission.PRIMITIVES);
        xStream.allowTypeHierarchy(String.class);
        xStream.allowTypeHierarchy(EnumMap.class);
        xStream.allowTypeHierarchy(ArrayList.class);
        xStream.allowTypeHierarchy(CardPool.class);
        xStream.allowTypeHierarchy(SortedSet.class);
        xStream.allowTypeHierarchy(Deck.class);
        xStream.allowTypeHierarchy(TreeMap.class);
        xStream.allowTypeHierarchy(LinkedHashMap.class);
        xStream.allowTypeHierarchy(List.class);
        xStream.allowTypeHierarchy(DeckSection.class);
        //bypass invalid reference to allow loading earlier saves of xstream
        xStream.ignoreUnknownElements();
        xStream.setMode(XStream.NO_REFERENCES);
        xStream.omitField(Deck.class, "unplayableAI");
        // allow any type from the same package
        xStream.allowTypesByWildcard(new String[] {
                GauntletData.class.getPackage().getName()+".*",
                String.class.getPackage().getName()+".*"
        });
        xStream.registerConverter(new DeckSectionToXml());
        xStream.autodetectAnnotations(true);

        // Alias for renamed
        xStream.aliasPackage("forge.gauntlet", GauntletData.class.getPackage().getName());
        return xStream;
    }

    private static class DeckSectionToXml implements Converter {
        @SuppressWarnings("rawtypes")
        @Override
        public boolean canConvert(final Class clasz) {
            return clasz.equals(CardPool.class);
        }

        @Override
        public void marshal(final Object source, final HierarchicalStreamWriter writer, final MarshallingContext context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object unmarshal(final HierarchicalStreamReader reader, final UnmarshallingContext context) {
            final CardPool result = new CardPool();
            while (reader.hasMoreChildren()) {
                reader.moveDown();
                final String sCnt = reader.getAttribute("n");
                final int cnt = StringUtils.isNumeric(sCnt) ? Integer.parseInt(sCnt) : 1;
                final String nodename = reader.getNodeName();

                if ("string".equals(nodename)) {
                    result.add(FModel.getMagicDb().getCommonCards().getCard(reader.getValue()));
                } else if ("card".equals(nodename)) { // new format
                    result.add(readCardPrinted(reader), cnt);
                }
                reader.moveUp();
            }

            return result;
        }

        private static PaperCard readCardPrinted(final HierarchicalStreamReader reader) {
            final String name = reader.getAttribute("c");
            final String set = reader.getAttribute("s");
            final String sIndex = reader.getAttribute("i");
            final short index = StringUtils.isNumeric(sIndex) ? Short.parseShort(sIndex) : 0;
            final boolean foil = "1".equals(reader.getAttribute("foil"));
            PaperCard card = FModel.getMagicDb().getOrLoadCommonCard(name, set, index, foil);
            if (null == card) {
                //get same replacement card from any edition due to Edition updates/changes if it exists (ie  Ugin, the Ineffable from edition PSLD, Mana Crypt from edition FS, Timeless Lotus from edition ???).
                card = FModel.getMagicDb().getCommonCards().getCard(name);
                if (card == null) //if the card is not found, notify via log instead of crashing
                    System.err.println("Warning: Unsupported card found in gauntlet save: " + name + " from edition " + set +". It will be removed from the gauntlet save.");
                //throw new RuntimeException("Unsupported card found in gauntlet save: " + name + " from edition " + set);
            }
            return card;
        }
    }
}
