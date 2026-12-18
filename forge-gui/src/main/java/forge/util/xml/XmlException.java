package forge.util.xml;

/** Thrown when a document cannot be converted to or from objects. */
public class XmlException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public XmlException(final String message) {
        super(message);
    }

    public XmlException(final String message, final Throwable cause) {
        super(message, cause);
    }
}
