package forge.util.xml;

import org.testng.annotations.Test;
import org.w3c.dom.Document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNotNull;
import static org.testng.Assert.assertSame;
import static org.testng.Assert.assertTrue;

public class XmlSerializerTest {
    public enum Kind { ONE, TWO }
    private enum UnlistedKind { ONE }

    public interface Effect { }

    public static class Plain implements Effect {
        int x = 1;
        String my_name = "a_b$c";
    }

    public static class Derived extends Plain {
        int x = 2;
        List<String> tags = new ArrayList<>();
    }

    @XmlAlias("holder")
    public static class Holder {
        List<Effect> effects = new ArrayList<>();
        Map<String, Integer> map = new HashMap<>();
        Map<Kind, Integer> kinds = new EnumMap<>(Kind.class);
        SortedSet<String> sorted = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        Plain[] array;
        Kind kind = Kind.TWO;
        Object any = "text";
        Plain shared;
        Plain sharedAgain;
        @XmlAsAttribute int level = 3;
        @XmlOmitField String skipped = "secret";
        String empty = "";
    }

    private static XmlSerializer serializer() {
        return new XmlSerializer().allowTypesByWildcard(XmlSerializerTest.class.getPackage().getName() + ".*")
                .allowTypeHierarchy(Effect.class).allowTypeHierarchy(Holder.class).allowTypeHierarchy(Kind.class)
                .processAnnotations(Holder.class);
    }

    private static <T> T read(final XmlSerializer s, final String xml, final Class<T> type) throws IOException {
        return s.fromXml(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), type);
    }

    @Test
    public void roundTrip() throws IOException {
        final Holder h = new Holder();
        h.effects.add(new Plain());
        final Derived d = new Derived();
        d.tags.add("p");
        h.effects.add(d);
        h.map.put("k", 3);
        h.kinds.put(Kind.ONE, 1);
        h.sorted.add("Zed");
        h.sorted.add("alpha");
        h.array = new Plain[] {new Plain(), null, d};
        h.level = 9;

        final XmlSerializer s = serializer();
        final StringWriter w = new StringWriter();
        s.toXml(h, w);
        assertTrue(w.toString().startsWith("<holder level=\"9\">"), w.toString());
        assertTrue(!w.toString().contains("secret"));

        final Holder r = read(s, w.toString(), Holder.class);
        assertEquals(r.level, 9);
        assertEquals(r.skipped, null);
        assertEquals(r.empty, "");
        assertEquals(r.kind, Kind.TWO);
        assertEquals(r.any, "text");
        assertEquals(r.effects.size(), 2);
        assertEquals(((Plain) r.effects.get(0)).my_name, "a_b$c");
        assertEquals(((Derived) r.effects.get(1)).x, 2);
        assertEquals(((Plain) r.effects.get(1)).x, 1); // shadowed field of the super class
        assertEquals(((Derived) r.effects.get(1)).tags.get(0), "p");
        assertEquals(r.map.get("k"), Integer.valueOf(3));
        assertEquals(r.kinds.get(Kind.ONE), Integer.valueOf(1));
        assertEquals(new ArrayList<>(r.sorted).toString(), "[alpha, Zed]");
        assertEquals(r.array.length, 3);
        assertEquals(r.array[1], null);

        final StringWriter again = new StringWriter();
        s.toXml(r, again);
        assertEquals(again.toString(), w.toString());
    }

    /** Layout as written by the XStream based versions: references, defined-in, encoded names, class attributes. */
    @Test
    public void readsXStreamLayout() throws IOException {
        final String xml = "<forge.util.xml.XmlSerializerTest_-Holder>\n"
                + "  <effects>\n"
                + "    <forge.util.xml.XmlSerializerTest_-Derived>\n"
                + "      <x defined-in=\"forge.util.xml.XmlSerializerTest$Plain\">1</x>\n"
                + "      <my__name>n</my__name>\n"
                + "      <x>2</x>\n"
                + "    </forge.util.xml.XmlSerializerTest_-Derived>\n"
                + "  </effects>\n"
                + "  <kinds class=\"enum-map\" enum-type=\"forge.util.xml.XmlSerializerTest$Kind\">\n"
                + "    <entry><forge.util.xml.XmlSerializerTest_-Kind>TWO</forge.util.xml.XmlSerializerTest_-Kind><int>5</int></entry>\n"
                + "  </kinds>\n"
                + "  <any class=\"string\">hello</any>\n"
                + "  <shared><x>7</x></shared>\n"
                + "  <sharedAgain reference=\"../shared\"/>\n"
                + "  <unknownElement>ignored</unknownElement>\n"
                + "</forge.util.xml.XmlSerializerTest_-Holder>";
        final XmlSerializer s = new XmlSerializer().allowTypesByWildcard(XmlSerializerTest.class.getPackage().getName() + ".*");
        final Holder r = read(s, xml, Holder.class);
        final Derived d = (Derived) r.effects.get(0);
        assertEquals(d.x, 2);
        assertEquals(((Plain) d).my_name, "n");
        assertEquals(r.kinds.get(Kind.TWO), Integer.valueOf(5));
        assertEquals(r.any, "hello");
        assertNotNull(r.shared);
        assertSame(r.sharedAgain, r.shared);
    }

    @Test(expectedExceptions = XmlException.class)
    public void rejectsTypesThatAreNotAllowed() throws IOException {
        final String xml = "<holder><any class=\"java.lang.ProcessBuilder\"/></holder>";
        read(new XmlSerializer().processAnnotations(Holder.class), xml, Holder.class);
    }

    @Test(expectedExceptions = XmlException.class)
    public void rejectsEnumsThatAreNotAllowed() throws IOException {
        final String xml = "<holder><kinds class=\"enum-map\" enum-type=\"forge.util.xml.XmlSerializerTest$UnlistedKind\"/></holder>";
        read(new XmlSerializer().processAnnotations(Holder.class).allowTypeHierarchy(Holder.class), xml, Holder.class);
    }

    @Test
    public void acceptsExplicitlyAllowedEnums() throws IOException {
        final String xml = "<holder><kinds class=\"enum-map\" enum-type=\"forge.util.xml.XmlSerializerTest$Kind\"/></holder>";
        final XmlSerializer s = new XmlSerializer().processAnnotations(Holder.class)
                .allowTypeHierarchy(Holder.class).allowTypeHierarchy(Kind.class);
        final Holder loaded = read(s, xml, Holder.class);
        assertNotNull(loaded.kinds);
    }

    @Test
    public void externalEntitiesAreNeverResolved() throws IOException {
        final Path secretFile = Files.createTempFile("xml-xxe-", ".txt");
        final String secret = "external-entity-content-must-not-be-read";
        try {
            Files.write(secretFile, secret.getBytes(StandardCharsets.UTF_8));
            final String xml = "<!DOCTYPE holder [<!ENTITY xxe SYSTEM \"" + secretFile.toUri()
                    + "\">]><holder>&xxe;</holder>";
            try {
                final Document document = XmlSerializer.parse(
                        new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
                assertTrue(!XmlSerializer.text(document.getDocumentElement()).contains(secret),
                        "External entity content must never be expanded into the document");
            } catch (final IOException expectedWhenDoctypeIsRejected) {
                // Parsers that reject the DOCTYPE entirely are secure as well.
            }
        } finally {
            Files.deleteIfExists(secretFile);
        }
    }
}
