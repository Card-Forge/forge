package forge.util.xml;

/**
 * Custom (de)serialization for one class. The serializer writes/reads the surrounding element,
 * the converter only deals with its attributes and child nodes.
 */
public interface XmlConverter<T> {
    /** @return true if this converter handles exactly this class */
    boolean canConvert(Class<?> type);

    /** Write attributes and child nodes of the current element. */
    void write(T value, XmlWriter writer);

    /** Build the object from the element the reader is positioned on. */
    T read(XmlReader reader);
}
