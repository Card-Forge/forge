package forge.util.xml;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.lang.reflect.Array;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Small reflection based object &lt;-&gt; XML mapper that replaces XStream.
 * <p>
 * It reads and writes the same XML layout XStream produced for the types Forge saves (objects as elements,
 * fields as child elements or attributes, collections, maps, arrays, enums, class aliases, package aliases,
 * <code>class</code>/<code>defined-in</code>/<code>reference</code> attributes), so existing save files keep loading.
 * Only the JDK is used: DOM for reading, a tiny writer for writing. Unknown elements and unknown fields are ignored.
 * <p>
 * Classes found in a document must be allowed explicitly (see the allow* methods), everything else is rejected.
 */
public final class XmlSerializer {

    private static final Set<String> SYSTEM_ATTRIBUTES = new HashSet<>(Arrays.asList(
            "class", "reference", "defined-in", "resolves-to", "serialization", "enum-type", "id"));

    private static final Map<String, Class<?>> BUILTIN_NAMES = new HashMap<>();
    private static final Map<Class<?>, String> BUILTIN_CLASS_NAMES = new HashMap<>();
    private static final Map<Class<?>, Class<?>> DEFAULT_IMPLEMENTATIONS = new HashMap<>();
    private static final Map<Class<?>, Class<?>> BOXES = new HashMap<>();
    private static final Map<String, Class<?>> PRIMITIVES = new HashMap<>();

    private static void builtin(final String name, final Class<?> type) {
        BUILTIN_NAMES.put(name, type);
        BUILTIN_CLASS_NAMES.put(type, name);
    }

    static {
        builtin("string", String.class);
        builtin("int", Integer.class);
        builtin("long", Long.class);
        builtin("short", Short.class);
        builtin("byte", Byte.class);
        builtin("char", Character.class);
        builtin("boolean", Boolean.class);
        builtin("float", Float.class);
        builtin("double", Double.class);
        builtin("big-int", BigInteger.class);
        builtin("big-decimal", BigDecimal.class);
        builtin("list", ArrayList.class);
        builtin("map", HashMap.class);
        builtin("set", HashSet.class);
        builtin("sorted-set", TreeSet.class);
        builtin("tree-map", TreeMap.class);
        builtin("linked-list", LinkedList.class);
        builtin("linked-hash-map", LinkedHashMap.class);
        builtin("linked-hash-set", LinkedHashSet.class);
        builtin("concurrent-hash-map", ConcurrentHashMap.class);
        builtin("vector", Vector.class);
        builtin("enum-map", EnumMap.class);
        // names only used for reading
        BUILTIN_NAMES.put("tree-set", TreeSet.class);
        BUILTIN_NAMES.put("sorted-map", TreeMap.class);
        BUILTIN_NAMES.put("object", Object.class);

        DEFAULT_IMPLEMENTATIONS.put(List.class, ArrayList.class);
        DEFAULT_IMPLEMENTATIONS.put(Collection.class, ArrayList.class);
        DEFAULT_IMPLEMENTATIONS.put(Map.class, HashMap.class);
        DEFAULT_IMPLEMENTATIONS.put(Set.class, HashSet.class);
        DEFAULT_IMPLEMENTATIONS.put(SortedSet.class, TreeSet.class);
        DEFAULT_IMPLEMENTATIONS.put(NavigableSet.class, TreeSet.class);
        DEFAULT_IMPLEMENTATIONS.put(SortedMap.class, TreeMap.class);
        DEFAULT_IMPLEMENTATIONS.put(NavigableMap.class, TreeMap.class);

        BOXES.put(int.class, Integer.class);
        BOXES.put(long.class, Long.class);
        BOXES.put(short.class, Short.class);
        BOXES.put(byte.class, Byte.class);
        BOXES.put(char.class, Character.class);
        BOXES.put(boolean.class, Boolean.class);
        BOXES.put(float.class, Float.class);
        BOXES.put(double.class, Double.class);

        PRIMITIVES.put("int", int.class);
        PRIMITIVES.put("long", long.class);
        PRIMITIVES.put("short", short.class);
        PRIMITIVES.put("byte", byte.class);
        PRIMITIVES.put("char", char.class);
        PRIMITIVES.put("boolean", boolean.class);
        PRIMITIVES.put("float", float.class);
        PRIMITIVES.put("double", double.class);
    }

    private static final String CASE_INSENSITIVE_COMPARATOR = "java.lang.String$CaseInsensitiveComparator";

    // ---------------------------------------------------------------- configuration

    private final Map<String, Class<?>> readAliases = new HashMap<>();
    private final Map<Class<?>, String> writeAliases = new HashMap<>();
    private final List<String[]> packageAliases = new ArrayList<>();
    private final List<XmlConverter<?>> converters = new ArrayList<>();
    private final List<Predicate<Class<?>>> permissions = new ArrayList<>();
    private final Set<String> omittedFields = new HashSet<>();
    private final ClassLoader loader;

    public XmlSerializer() {
        this(XmlSerializer.class.getClassLoader());
    }

    public XmlSerializer(final ClassLoader loader) {
        this.loader = loader;
    }

    /** Name used in the XML for this class (reading and writing). */
    public XmlSerializer alias(final String name, final Class<?> type) {
        readAliases.put(name, type);
        writeAliases.put(type, name);
        return this;
    }

    /** Additional name that is understood when reading (old save files). */
    public XmlSerializer readAlias(final String name, final Class<?> type) {
        readAliases.put(name, type);
        return this;
    }

    /** Classes of <code>realPackage</code> are written with the prefix <code>alias</code>; both are understood when reading. */
    public XmlSerializer aliasPackage(final String alias, final String realPackage) {
        packageAliases.add(new String[] {alias, realPackage});
        return this;
    }

    /** Registers the class level {@link XmlAlias} of the given classes so they can be found by name. */
    public XmlSerializer processAnnotations(final Class<?>... types) {
        for (final Class<?> t : types) {
            final XmlAlias a = t.getAnnotation(XmlAlias.class);
            if (a != null) {
                alias(a.value(), t);
            }
        }
        return this;
    }

    public XmlSerializer registerConverter(final XmlConverter<?> converter) {
        converters.add(converter);
        return this;
    }

    public XmlSerializer omitField(final Class<?> owner, final String fieldName) {
        omittedFields.add(owner.getName() + "#" + fieldName);
        return this;
    }

    /** Allows the type and everything that is assignable to it. */
    public XmlSerializer allowTypeHierarchy(final Class<?> type) {
        permissions.add(type::isAssignableFrom);
        return this;
    }

    public XmlSerializer allowTypes(final Class<?>... types) {
        final Set<Class<?>> set = new HashSet<>(Arrays.asList(types));
        permissions.add(set::contains);
        return this;
    }

    /** "a.b.*" allows the classes of package a.b, "a.b.**" also those of its sub packages. */
    public XmlSerializer allowTypesByWildcard(final String... patterns) {
        for (final String p : patterns) {
            final boolean deep = p.endsWith(".**");
            final String pkg = p.substring(0, p.length() - (deep ? 3 : 2));
            permissions.add(c -> {
                final String n = c.getName();
                final int dot = n.lastIndexOf('.');
                final String cp = dot < 0 ? "" : n.substring(0, dot);
                return deep ? (cp.equals(pkg) || cp.startsWith(pkg + ".")) : cp.equals(pkg);
            });
        }
        return this;
    }

    // ---------------------------------------------------------------- parsing helpers

    /** Parses a document with DOM. External entities and DTDs are not processed. */
    public static Document parse(final InputStream in) throws IOException {
        return parse(new InputSource(in));
    }

    public static Document parse(final InputSource source) throws IOException {
        try {
            final DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setNamespaceAware(false);
            f.setCoalescing(true);
            f.setIgnoringComments(true);
            f.setExpandEntityReferences(false);
            // Reject DTDs whenever the active parser exposes the standard feature. If it
            // does not, only allow the Harmony/KXml parser used by Android and RoboVM: its
            // DocumentBuilder creates KXmlParser with DTD processing disabled by default,
            // so external identifiers are never fetched and declared entities are not
            // expanded. Unknown parser implementations must fail closed instead.
            final boolean doctypeRejected = trySetFeature(
                    f, "http://apache.org/xml/features/disallow-doctype-decl", true);
            if (!doctypeRejected && !isKnownNonExpandingParser(f)) {
                throw new ParserConfigurationException(
                        "Cannot disable DTD processing for XML parser " + f.getClass().getName());
            }

            // Defence in depth. The above DTD control (or the known non-expanding KXml
            // implementation) is the security boundary. These supplementary controls and
            // secure processing are enabled when supported by the platform.
            trySetFeature(f, XMLConstants.FEATURE_SECURE_PROCESSING, true);
            trySetFeature(f, "http://xml.org/sax/features/external-general-entities", false);
            trySetFeature(f, "http://xml.org/sax/features/external-parameter-entities", false);
            trySetFeature(f, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            trySetAttribute(f, "http://javax.xml.XMLConstants/property/accessExternalDTD", "");
            trySetAttribute(f, "http://javax.xml.XMLConstants/property/accessExternalSchema", "");

            final DocumentBuilder b = f.newDocumentBuilder();
            // Extra guard for parsers that support an EntityResolver. The Harmony parser
            // does not invoke it for entity references, but its KXml backend does not fetch
            // external identifiers when DTD processing is disabled.
            b.setEntityResolver((publicId, systemId) -> {
                throw new SAXException("External XML entities are disabled");
            });
            return b.parse(source);
        } catch (final ParserConfigurationException | SAXException e) {
            throw new IOException(e);
        }
    }

    private static boolean trySetFeature(final DocumentBuilderFactory f, final String feature, final boolean value) {
        try {
            f.setFeature(feature, value);
            return f.getFeature(feature) == value;
        } catch (final ParserConfigurationException | RuntimeException ignored) {
            return false;
        }
    }

    private static boolean isKnownNonExpandingParser(final DocumentBuilderFactory f) {
        return "org.apache.harmony.xml.parsers.DocumentBuilderFactoryImpl".equals(f.getClass().getName());
    }

    private static void trySetAttribute(final DocumentBuilderFactory f, final String name, final String value) {
        try {
            f.setAttribute(name, value);
        } catch (final RuntimeException ignored) {
            // Not every supported parser implementation exposes the JAXP access attributes.
        }
    }

    /** Child elements of an element, in order. */
    public static List<Element> childElements(final Element parent) {
        final List<Element> result = new ArrayList<>();
        final NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            final Node n = nodes.item(i);
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                result.add((Element) n);
            }
        }
        return result;
    }

    /** Own text of an element (without the text of its children). */
    public static String text(final Element e) {
        final NodeList nodes = e.getChildNodes();
        StringBuilder sb = null;
        String single = null;
        for (int i = 0; i < nodes.getLength(); i++) {
            final Node n = nodes.item(i);
            final short t = n.getNodeType();
            if (t == Node.TEXT_NODE || t == Node.CDATA_SECTION_NODE) {
                final String v = n.getNodeValue();
                if (single == null && sb == null) {
                    single = v;
                } else {
                    if (sb == null) {
                        sb = new StringBuilder(single);
                    }
                    sb.append(v);
                }
            }
        }
        return sb != null ? sb.toString() : single != null ? single : "";
    }

    /** Attribute value or null when the attribute is missing (the DOM would return an empty string). */
    public static String attribute(final Element e, final String name) {
        return e.hasAttribute(name) ? e.getAttribute(name) : null;
    }

    // ---------------------------------------------------------------- writing

    public void toXml(final Object root, final OutputStream out) throws IOException {
        final Writer w = new OutputStreamWriter(out, StandardCharsets.UTF_8);
        toXml(root, w);
        w.flush();
    }

    public void toXml(final Object root, final Writer out) {
        final XmlWriter w = new XmlWriter(out);
        final Marshaller m = new Marshaller(w);
        m.marshal(nameFor(runtimeClass(root)), root, null, null);
        w.flush();
    }

    private final class Marshaller {
        private final XmlWriter w;
        private final Map<Object, Boolean> inProgress = new IdentityHashMap<>();

        Marshaller(final XmlWriter w) {
            this.w = w;
        }

        void marshal(final String nodeName, final Object value, final Class<?> declared, final Type generic) {
            Class<?> rc = runtimeClass(value);
            Object v = value;
            if (!isSimple(rc) && rc.getName().startsWith("java.") && !isKnownCollection(rc)
                    && findConverter(rc) == null) {
                // private JDK implementations (Arrays.asList, List.of, unmodifiable wrappers...) are stored as common ones
                if (value instanceof List) {
                    v = new ArrayList<>((List<?>) value);
                    rc = ArrayList.class;
                } else if (value instanceof SortedSet) {
                    v = new TreeSet<>((SortedSet<?>) value);
                    rc = TreeSet.class;
                } else if (value instanceof Set) {
                    v = new LinkedHashSet<>((Set<?>) value);
                    rc = LinkedHashSet.class;
                } else if (value instanceof SortedMap) {
                    v = new TreeMap<>((SortedMap<?, ?>) value);
                    rc = TreeMap.class;
                } else if (value instanceof Map) {
                    v = new LinkedHashMap<>((Map<?, ?>) value);
                    rc = LinkedHashMap.class;
                }
            }
            w.startNode(nodeName);
            if (declared != null && !rc.equals(effectiveType(declared))) {
                w.addAttribute("class", nameFor(rc));
            }
            body(v, rc, generic);
            w.endNode();
        }

        private void item(final Object item) {
            if (item == null) {
                w.startNode("null");
                w.endNode();
            } else {
                marshal(nameFor(runtimeClass(item)), item, null, null);
            }
        }

        @SuppressWarnings({"unchecked", "rawtypes"})
        private void body(final Object value, final Class<?> rc, final Type generic) {
            final XmlConverter converter = findConverter(rc);
            if (converter != null) {
                guard(value, () -> converter.write(value, w));
                return;
            }
            if (isSimple(rc)) {
                w.setValue(value instanceof Enum ? ((Enum<?>) value).name() : String.valueOf(value));
                return;
            }
            if (rc.isArray()) {
                final int len = Array.getLength(value);
                for (int i = 0; i < len; i++) {
                    item(Array.get(value, i));
                }
                return;
            }
            if (value instanceof EnumMap) {
                final Map<Enum<?>, Object> map = (Map<Enum<?>, Object>) value;
                Class<?> enumType = null;
                for (final Enum<?> k : map.keySet()) {
                    enumType = k.getDeclaringClass();
                    break;
                }
                if (enumType == null) {
                    enumType = enumTypeFromGeneric(generic);
                }
                if (enumType == null) {
                    throw new XmlException("Cannot determine the key type of an empty EnumMap");
                }
                w.addAttribute("enum-type", nameFor(enumType));
                guard(value, () -> writeEntries(map));
                return;
            }
            if (value instanceof Map && isKnownCollection(rc)) {
                final Map<?, ?> map = (Map<?, ?>) value;
                if (value instanceof SortedMap) {
                    writeComparator(((SortedMap<?, ?>) value).comparator());
                }
                guard(value, () -> writeEntries(map));
                return;
            }
            if (value instanceof Collection && isKnownCollection(rc)) {
                if (value instanceof SortedSet) {
                    writeComparator(((SortedSet<?>) value).comparator());
                }
                guard(value, () -> {
                    for (final Object o : (Collection<?>) value) {
                        item(o);
                    }
                });
                return;
            }
            guard(value, () -> writeFields(value, rc));
        }

        private void writeEntries(final Map<?, ?> map) {
            for (final Map.Entry<?, ?> e : map.entrySet()) {
                w.startNode("entry");
                item(e.getKey());
                item(e.getValue());
                w.endNode();
            }
        }

        private void writeComparator(final Comparator<?> c) {
            if (c == null) {
                return;
            }
            if (c == String.CASE_INSENSITIVE_ORDER) {
                w.startNode("comparator");
                w.addAttribute("class", CASE_INSENSITIVE_COMPARATOR);
                w.endNode();
            } else {
                throw new XmlException("Unsupported comparator: " + c.getClass().getName());
            }
        }

        private void guard(final Object value, final Runnable r) {
            if (inProgress.put(value, Boolean.TRUE) != null) {
                throw new XmlException("Circular reference to " + value.getClass().getName());
            }
            try {
                r.run();
            } finally {
                inProgress.remove(value);
            }
        }

        private void writeFields(final Object value, final Class<?> rc) {
            if (rc.getName().startsWith("java.") || rc.getName().startsWith("javax.") || rc.getName().startsWith("sun.")) {
                throw new XmlException("Unsupported JDK type: " + rc.getName());
            }
            final List<FieldInfo> fields = fieldsOf(rc);
            try {
                // attributes first, they have to be written before any child
                for (final FieldInfo fi : fields) {
                    if (fi.attribute && !isOmitted(fi)) {
                        final Object v = fi.field.get(value);
                        if (v != null && isSimple(runtimeClass(v))) {
                            w.addAttribute(fi.xmlName, v instanceof Enum ? ((Enum<?>) v).name() : String.valueOf(v));
                        }
                    }
                }
                for (final FieldInfo fi : fields) {
                    if (isOmitted(fi)) {
                        continue;
                    }
                    final Object v = fi.field.get(value);
                    if (v == null) {
                        continue;
                    }
                    if (fi.attribute && isSimple(runtimeClass(v))) {
                        continue;
                    }
                    marshalField(fi, v);
                }
            } catch (final IllegalAccessException e) {
                throw new XmlException("Cannot read fields of " + rc.getName(), e);
            }
        }

        private void marshalField(final FieldInfo fi, final Object v) {
            Class<?> rc = runtimeClass(v);
            // let marshal() handle everything, but add defined-in for shadowed fields
            if (fi.shadowed) {
                final String name = fi.xmlName;
                final Class<?> declared = fi.field.getType();
                final Object val = v;
                // marshal() starts the node itself, so mirror its attribute logic here
                w.startNode(name);
                if (!rc.equals(effectiveType(declared))) {
                    w.addAttribute("class", nameFor(rc));
                }
                w.addAttribute("defined-in", nameFor(fi.owner));
                body(val, rc, fi.field.getGenericType());
                w.endNode();
            } else {
                marshal(fi.xmlName, v, fi.field.getType(), fi.field.getGenericType());
            }
        }
    }

    private boolean isOmitted(final FieldInfo fi) {
        return !omittedFields.isEmpty() && omittedFields.contains(fi.owner.getName() + "#" + fi.field.getName());
    }

    private static Class<?> enumTypeFromGeneric(final Type generic) {
        if (generic instanceof ParameterizedType) {
            final Type[] args = ((ParameterizedType) generic).getActualTypeArguments();
            if (args.length > 0 && args[0] instanceof Class && ((Class<?>) args[0]).isEnum()) {
                return (Class<?>) args[0];
            }
        }
        return null;
    }

    private static Class<?> runtimeClass(final Object value) {
        if (value instanceof Enum) {
            return ((Enum<?>) value).getDeclaringClass();
        }
        return value.getClass();
    }

    private static Class<?> effectiveType(final Class<?> declared) {
        final Class<?> boxed = BOXES.get(declared);
        if (boxed != null) {
            return boxed;
        }
        final Class<?> impl = DEFAULT_IMPLEMENTATIONS.get(declared);
        return impl != null ? impl : declared;
    }

    private static boolean isSimple(final Class<?> c) {
        return c == String.class || c == Integer.class || c == Long.class || c == Short.class || c == Byte.class
                || c == Character.class || c == Boolean.class || c == Float.class || c == Double.class
                || c == BigInteger.class || c == BigDecimal.class || c.isEnum()
                || (c.isPrimitive());
    }

    private static boolean isKnownCollection(final Class<?> c) {
        return c == ArrayList.class || c == LinkedList.class || c == HashSet.class || c == LinkedHashSet.class
                || c == TreeSet.class || c == HashMap.class || c == LinkedHashMap.class || c == TreeMap.class
                || c == EnumMap.class || c == ConcurrentHashMap.class || c == Vector.class;
    }

    private XmlConverter<?> findConverter(final Class<?> type) {
        for (final XmlConverter<?> c : converters) {
            if (c.canConvert(type)) {
                return c;
            }
        }
        return null;
    }

    /** Name of a class in the XML (not yet encoded for use as element name). */
    private String nameFor(final Class<?> type) {
        final String explicit = writeAliases.get(type);
        if (explicit != null) {
            return explicit;
        }
        final XmlAlias annotation = type.getAnnotation(XmlAlias.class);
        if (annotation != null) {
            return annotation.value();
        }
        final String builtin = BUILTIN_CLASS_NAMES.get(type);
        if (builtin != null) {
            return builtin;
        }
        if (type.isArray()) {
            final Class<?> component = type.getComponentType();
            final String c = component.isPrimitive() ? component.getName() : nameFor(component);
            return c + "-array";
        }
        final String real = type.getName();
        for (final String[] pa : packageAliases) {
            if (real.startsWith(pa[1] + ".")) {
                return pa[0] + real.substring(pa[1].length());
            }
        }
        return real;
    }

    // ---------------------------------------------------------------- reading

    /**
     * Reads the object a whole document describes. The type is derived from the name of the root element.
     */
    public <T> T fromXml(final InputStream in, final Class<T> expected) throws IOException {
        return fromXml(parse(in).getDocumentElement(), expected, true);
    }

    /** Reads the object described by an element; its type is taken from the element name or its class attribute. */
    public <T> T fromXml(final Element element, final Class<T> expected) {
        return fromXml(element, expected, true);
    }

    /**
     * Reads the object described by an element, using <code>type</code> as its class unless the element says otherwise.
     * This is for sub trees whose element name does not name a class.
     */
    public <T> T fromXmlAs(final Element element, final Class<T> type) {
        return fromXml(element, type, false);
    }

    private <T> T fromXml(final Element element, final Class<T> expected, final boolean byName) {
        final Unmarshaller u = new Unmarshaller();
        final Object o = u.unmarshal(element, byName ? null : expected, null);
        if (o != null && !expected.isInstance(o)) {
            throw new XmlException("Expected " + expected.getName() + " but found " + o.getClass().getName());
        }
        return expected.cast(o);
    }

    private final class Unmarshaller {
        private final Map<Node, Object> done = new IdentityHashMap<>();

        Object unmarshal(final Element el, final Class<?> declared, final Type generic) {
            final String ref = attribute(el, "reference");
            if (ref != null) {
                final Element target = resolveReference(el, ref);
                if (!done.containsKey(target)) {
                    throw new XmlException("Unresolvable reference: " + ref);
                }
                return done.get(target);
            }
            if ("null".equals(el.getTagName()) && declared == null) {
                return null;
            }

            final String classAttr = attribute(el, "class");
            Class<?> type;
            if (classAttr != null) {
                type = classForName(classAttr);
            } else if (declared != null) {
                type = effectiveType(declared);
            } else {
                type = classForName(XmlWriter.decodeName(el.getTagName()));
            }

            Object result;
            final XmlConverter<?> converter = findConverter(type);
            if (converter != null) {
                result = converter.read(new XmlReader(el));
                done.put(el, result);
                return result;
            }
            if (isSimple(type)) {
                result = parseSimple(type, text(el));
                return result;
            }
            if (type.isArray()) {
                final List<Element> children = childElements(el);
                final Class<?> component = type.getComponentType();
                final Object array = Array.newInstance(component, children.size());
                done.put(el, array);
                int i = 0;
                for (final Element c : children) {
                    final Object item = unmarshal(c, null, null);
                    if (item != null || !component.isPrimitive()) {
                        Array.set(array, i, item);
                    }
                    i++;
                }
                return array;
            }
            if (type.getName().equals("java.util.Arrays$ArrayList")) {
                final List<Element> children = childElements(el);
                if (children.isEmpty()) {
                    result = Arrays.asList();
                } else {
                    final Object array = unmarshal(children.get(0), null, null);
                    result = Arrays.asList((Object[]) array);
                }
                done.put(el, result);
                return result;
            }
            if (Map.class.isAssignableFrom(type) && isKnownCollection(type)) {
                final Map<Object, Object> map = newMap(type, el, generic);
                done.put(el, map);
                for (final Element c : childElements(el)) {
                    final String n = c.getTagName();
                    if (n.equals("comparator") || n.equals("no-comparator")) {
                        continue;
                    }
                    final List<Element> kv = childElements(c);
                    if (kv.size() >= 2) {
                        map.put(unmarshal(kv.get(0), null, null), unmarshal(kv.get(1), null, null));
                    }
                }
                return map;
            }
            if (Collection.class.isAssignableFrom(type) && isKnownCollection(type)) {
                final Collection<Object> col = newCollection(type, el);
                done.put(el, col);
                for (final Element c : childElements(el)) {
                    final String n = c.getTagName();
                    if (n.equals("comparator") || n.equals("no-comparator")) {
                        continue;
                    }
                    col.add(unmarshal(c, null, null));
                }
                return col;
            }
            return unmarshalObject(el, type);
        }

        private Object unmarshalObject(final Element el, final Class<?> type) {
            final String name = type.getName();
            if (name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("sun.")) {
                throw new XmlException("Unsupported JDK type: " + name);
            }
            final Object instance = newInstance(type);
            done.put(el, instance);
            final List<FieldInfo> fields = fieldsOf(type);

            final NamedNodeMap attrs = el.getAttributes();
            for (int i = 0; i < attrs.getLength(); i++) {
                final Node a = attrs.item(i);
                final String an = a.getNodeName();
                if (SYSTEM_ATTRIBUTES.contains(an)) {
                    continue;
                }
                final FieldInfo fi = findField(fields, XmlWriter.decodeName(an), null);
                if (fi != null && !isOmitted(fi) && isSimple(effectiveType(fi.field.getType()))) {
                    setField(fi, instance, parseSimple(effectiveType(fi.field.getType()), a.getNodeValue()));
                }
            }
            for (final Element child : childElements(el)) {
                final String definedIn = attribute(child, "defined-in");
                final FieldInfo fi = findField(fields, XmlWriter.decodeName(child.getTagName()),
                        definedIn == null ? null : classForName(definedIn));
                if (fi == null || isOmitted(fi)) {
                    continue; // unknown or omitted: ignore
                }
                final Object value = unmarshal(child, fi.field.getType(), fi.field.getGenericType());
                if (value != null || !fi.field.getType().isPrimitive()) {
                    setField(fi, instance, value);
                }
            }
            final Object resolved = callReadResolve(type, instance);
            done.put(el, resolved);
            return resolved;
        }

        private Object callReadResolve(final Class<?> type, final Object instance) {
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                try {
                    final Method m = c.getDeclaredMethod("readResolve");
                    m.setAccessible(true);
                    final Object resolved = m.invoke(instance);
                    return resolved;
                } catch (final NoSuchMethodException e) {
                    // look further up
                } catch (final ReflectiveOperationException | RuntimeException e) {
                    throw new XmlException("readResolve failed for " + type.getName(), e);
                }
            }
            return instance;
        }
    }

    private static void setField(final FieldInfo fi, final Object instance, final Object value) {
        try {
            fi.field.set(instance, value);
        } catch (final IllegalAccessException | IllegalArgumentException e) {
            throw new XmlException("Cannot set " + fi.owner.getName() + "." + fi.field.getName(), e);
        }
    }

    private static FieldInfo findField(final List<FieldInfo> fields, final String xmlName, final Class<?> definedIn) {
        FieldInfo byRealName = null;
        // most derived field first
        for (int i = fields.size() - 1; i >= 0; i--) {
            final FieldInfo fi = fields.get(i);
            if (definedIn != null && fi.owner != definedIn) {
                continue;
            }
            if (fi.xmlName.equals(xmlName)) {
                return fi;
            }
            if (byRealName == null && fi.field.getName().equals(xmlName)) {
                byRealName = fi;
            }
        }
        return byRealName;
    }

    private Object parseSimple(final Class<?> type, final String text) {
        try {
            if (type == String.class) {
                return text;
            }
            if (type.isEnum()) {
                return parseEnum(type, text);
            }
            final String t = text.trim();
            if (type == Integer.class || type == int.class) {
                return Integer.valueOf(t);
            }
            if (type == Long.class || type == long.class) {
                return Long.valueOf(t);
            }
            if (type == Boolean.class || type == boolean.class) {
                return Boolean.valueOf(t);
            }
            if (type == Double.class || type == double.class) {
                return Double.valueOf(t);
            }
            if (type == Float.class || type == float.class) {
                return Float.valueOf(t);
            }
            if (type == Short.class || type == short.class) {
                return Short.valueOf(t);
            }
            if (type == Byte.class || type == byte.class) {
                return Byte.valueOf(t);
            }
            if (type == Character.class || type == char.class) {
                return text.isEmpty() ? Character.valueOf('\0') : Character.valueOf(text.charAt(0));
            }
            if (type == BigInteger.class) {
                return new BigInteger(t);
            }
            if (type == BigDecimal.class) {
                return new BigDecimal(t);
            }
        } catch (final NumberFormatException e) {
            throw new XmlException("Invalid " + type.getSimpleName() + " value: " + text, e);
        }
        throw new XmlException("Unsupported simple type " + type.getName());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object parseEnum(final Class<?> type, final String text) {
        try {
            return Enum.valueOf((Class<? extends Enum>) type, text);
        } catch (final IllegalArgumentException e) {
            throw new XmlException("Unknown constant " + text + " of " + type.getName(), e);
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Map<Object, Object> newMap(final Class<?> type, final Element el, final Type generic) {
        if (type == EnumMap.class) {
            final String et = attribute(el, "enum-type");
            Class<?> enumType = et != null ? classForName(et) : enumTypeFromGeneric(generic);
            if (enumType == null || !enumType.isEnum()) {
                throw new XmlException("EnumMap without a usable enum-type");
            }
            return new EnumMap(enumType);
        }
        if (type == TreeMap.class) {
            return new TreeMap<>(comparatorOf(el));
        }
        if (type == LinkedHashMap.class) {
            return new LinkedHashMap<>();
        }
        if (type == ConcurrentHashMap.class) {
            return new ConcurrentHashMap<>();
        }
        return new HashMap<>();
    }

    private Collection<Object> newCollection(final Class<?> type, final Element el) {
        if (type == TreeSet.class) {
            return new TreeSet<>(comparatorOf(el));
        }
        if (type == LinkedList.class) {
            return new LinkedList<>();
        }
        if (type == LinkedHashSet.class) {
            return new LinkedHashSet<>();
        }
        if (type == HashSet.class) {
            return new HashSet<>();
        }
        if (type == Vector.class) {
            return new Vector<>();
        }
        return new ArrayList<>();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Comparator comparatorOf(final Element el) {
        for (final Element c : childElements(el)) {
            if (c.getTagName().equals("comparator")) {
                if (CASE_INSENSITIVE_COMPARATOR.equals(attribute(c, "class"))) {
                    return String.CASE_INSENSITIVE_ORDER;
                }
                throw new XmlException("Unsupported comparator " + attribute(c, "class"));
            }
        }
        return null;
    }

    /** Resolves a name found in a document to a class and checks that the class may be used. */
    private Class<?> classForName(final String name) {
        final Class<?> type = loadClass(name);
        if (!isAllowed(type)) {
            throw new XmlException("Type not allowed: " + name);
        }
        return type;
    }

    private Class<?> loadClass(final String name) {
        Class<?> c = readAliases.get(name);
        if (c != null) {
            return c;
        }
        c = BUILTIN_NAMES.get(name);
        if (c != null) {
            return c;
        }
        if (name.endsWith("-array")) {
            final String componentName = name.substring(0, name.length() - "-array".length());
            final Class<?> primitive = PRIMITIVES.get(componentName);
            return Array.newInstance(primitive != null ? primitive : loadClass(componentName), 0).getClass();
        }
        String real = name;
        for (final String[] pa : packageAliases) {
            if (name.startsWith(pa[0] + ".")) {
                real = pa[1] + name.substring(pa[0].length());
                break;
            }
        }
        try {
            return Class.forName(real, false, loader);
        } catch (final ClassNotFoundException | LinkageError e) {
            throw new XmlException("Unknown type: " + name, e);
        }
    }

    private boolean isAllowed(final Class<?> type) {
        Class<?> t = type;
        while (t.isArray()) {
            t = t.getComponentType();
        }
        // Enums are scalar values, but their class names can still come from XML (for example
        // EnumMap's enum-type attribute). Do not let isSimple() implicitly allow every enum;
        // they must pass the same configured permissions as other application classes.
        if (t.isPrimitive() || (isSimple(t) && !t.isEnum()) || t == Object.class || isKnownCollection(t)
                || t.getName().equals("java.util.Arrays$ArrayList")) {
            return true;
        }
        if (t.getName().startsWith("java.") || t.getName().startsWith("javax.") || t.getName().startsWith("sun.")) {
            return false;
        }
        for (final XmlConverter<?> c : converters) {
            if (c.canConvert(t)) {
                return true;
            }
        }
        for (final Predicate<Class<?>> p : permissions) {
            if (p.test(t)) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- references

    /**
     * XStream wrote repeated objects as <code>reference="../path"</code> (relative, the default) or absolute paths.
     * Paths use element names as they are in the document and 1-based indexes among equally named siblings.
     */
    private static Element resolveReference(final Element from, final String path) {
        Node current;
        final String[] parts;
        if (path.startsWith("/")) {
            Node root = from;
            while (root.getParentNode() != null && root.getParentNode().getNodeType() == Node.ELEMENT_NODE) {
                root = root.getParentNode();
            }
            // first segment names the root element
            parts = path.substring(1).split("/");
            if (parts.length == 0 || !stripIndex(parts[0]).equals(((Element) root).getTagName())) {
                throw new XmlException("Bad reference path: " + path);
            }
            current = root;
            for (int i = 1; i < parts.length; i++) {
                current = step(current, parts[i], path);
            }
            return (Element) current;
        }
        current = from;
        parts = path.split("/");
        for (final String part : parts) {
            current = step(current, part, path);
        }
        return (Element) current;
    }

    private static String stripIndex(final String s) {
        final int b = s.indexOf('[');
        return b < 0 ? s : s.substring(0, b);
    }

    private static Node step(final Node current, final String part, final String fullPath) {
        if (part.isEmpty() || part.equals(".")) {
            return current;
        }
        if (part.equals("..")) {
            final Node p = current.getParentNode();
            if (p == null || p.getNodeType() != Node.ELEMENT_NODE) {
                throw new XmlException("Bad reference path: " + fullPath);
            }
            return p;
        }
        final String name = stripIndex(part);
        int index = 1;
        final int b = part.indexOf('[');
        if (b >= 0) {
            index = Integer.parseInt(part.substring(b + 1, part.indexOf(']')));
        }
        int seen = 0;
        for (Node n = current.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n.getNodeType() == Node.ELEMENT_NODE && ((Element) n).getTagName().equals(name) && ++seen == index) {
                return n;
            }
        }
        throw new XmlException("Bad reference path: " + fullPath);
    }

    // ---------------------------------------------------------------- reflection support

    private static final class FieldInfo {
        final Field field;
        final Class<?> owner;
        final String xmlName;
        final boolean attribute;
        boolean shadowed;

        FieldInfo(final Field field) {
            this.field = field;
            this.owner = field.getDeclaringClass();
            final XmlAlias alias = field.getAnnotation(XmlAlias.class);
            this.xmlName = alias != null ? alias.value() : field.getName();
            this.attribute = field.isAnnotationPresent(XmlAsAttribute.class);
        }
    }

    private static final Map<Class<?>, List<FieldInfo>> FIELD_CACHE = new ConcurrentHashMap<>();

    /** Persistent fields, fields of super classes first. */
    private static List<FieldInfo> fieldsOf(final Class<?> type) {
        return FIELD_CACHE.computeIfAbsent(type, t -> {
            final List<Class<?>> chain = new ArrayList<>();
            for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
                chain.add(0, c);
            }
            final List<FieldInfo> result = new ArrayList<>();
            for (final Class<?> c : chain) {
                for (final Field f : c.getDeclaredFields()) {
                    final int m = f.getModifiers();
                    if (Modifier.isStatic(m) || Modifier.isTransient(m) || f.isSynthetic()
                            || f.isAnnotationPresent(XmlOmitField.class)) {
                        continue;
                    }
                    try {
                        f.setAccessible(true);
                    } catch (final RuntimeException e) {
                        throw new XmlException("Cannot access field " + c.getName() + "." + f.getName(), e);
                    }
                    final FieldInfo fi = new FieldInfo(f);
                    for (final FieldInfo earlier : result) {
                        if (earlier.xmlName.equals(fi.xmlName)) {
                            earlier.shadowed = true;
                        }
                    }
                    result.add(fi);
                }
            }
            return result;
        });
    }

    // ---------------------------------------------------------------- instantiation

    private static final Object UNSAFE;
    private static final Method ALLOCATE;

    static {
        Object unsafe = null;
        Method allocate = null;
        try {
            final Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
            final Field f = unsafeClass.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            unsafe = f.get(null);
            allocate = unsafeClass.getMethod("allocateInstance", Class.class);
        } catch (final Throwable t) {
            unsafe = null;
            allocate = null;
        }
        UNSAFE = unsafe;
        ALLOCATE = allocate;
    }

    /**
     * Creates an instance without running field initializers where the platform allows it (this is what XStream did on
     * most platforms and the save upgrade code relies on it), otherwise through the no-argument constructor.
     */
    private static Object newInstance(final Class<?> type) {
        if (type.isInterface() || Modifier.isAbstract(type.getModifiers()) || type.isEnum()) {
            throw new XmlException("Cannot instantiate " + type.getName());
        }
        if (ALLOCATE != null) {
            try {
                return ALLOCATE.invoke(UNSAFE, type);
            } catch (final ReflectiveOperationException | RuntimeException e) {
                // fall back to the constructor
            }
        }
        try {
            final Constructor<?> c = type.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (final ReflectiveOperationException | RuntimeException e) {
            throw new XmlException("Cannot instantiate " + type.getName()
                    + " (it needs a no-argument constructor on this platform)", e);
        }
    }
}
