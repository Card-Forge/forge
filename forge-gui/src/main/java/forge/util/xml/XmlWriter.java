package forge.util.xml;

import java.io.IOException;
import java.io.Writer;
import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Minimal pretty printing XML writer. Has no dependencies besides the JDK, so it works on every platform.
 * Element and attribute names are encoded the same way XStream did ('$' becomes "_-", '_' becomes "__"),
 * so that the produced files stay readable by older versions.
 */
public final class XmlWriter {
    private static final String INDENT = "  ";

    private static final class Node {
        final String name;
        boolean hasChild;
        boolean hasValue;

        Node(final String name) {
            this.name = name;
        }
    }

    private final Writer out;
    private final Deque<Node> stack = new ArrayDeque<>();
    private boolean tagOpen;
    private boolean first = true;

    public XmlWriter(final Writer out) {
        this.out = out;
    }

    public void startNode(final String name) {
        try {
            closeOpenTag();
            final Node parent = stack.peek();
            if (parent != null) {
                parent.hasChild = true;
            }
            if (!first) {
                newLine(stack.size());
            }
            first = false;
            final String encoded = encodeName(name);
            out.write('<');
            out.write(encoded);
            tagOpen = true;
            stack.push(new Node(encoded));
        } catch (final IOException e) {
            throw new XmlException("Cannot write XML", e);
        }
    }

    /** Attribute names are encoded, values are escaped. Must directly follow startNode/addAttribute. */
    public void addAttribute(final String name, final String value) {
        if (!tagOpen) {
            throw new XmlException("Attribute " + name + " added outside of a start tag");
        }
        try {
            out.write(' ');
            out.write(encodeName(name));
            out.write("=\"");
            out.write(escape(value, true));
            out.write('"');
        } catch (final IOException e) {
            throw new XmlException("Cannot write XML", e);
        }
    }

    public void setValue(final String text) {
        final Node n = stack.peek();
        if (n == null) {
            throw new XmlException("Value written outside of an element");
        }
        try {
            closeOpenTag();
            out.write(escape(text, false));
            n.hasValue = true;
        } catch (final IOException e) {
            throw new XmlException("Cannot write XML", e);
        }
    }

    public void endNode() {
        final Node n = stack.poll();
        if (n == null) {
            throw new XmlException("endNode without startNode");
        }
        try {
            if (tagOpen) {
                out.write("/>");
                tagOpen = false;
            } else {
                if (n.hasChild || !n.hasValue) {
                    newLine(stack.size());
                }
                out.write("</");
                out.write(n.name);
                out.write('>');
            }
        } catch (final IOException e) {
            throw new XmlException("Cannot write XML", e);
        }
    }

    public void flush() {
        try {
            out.flush();
        } catch (final IOException e) {
            throw new XmlException("Cannot write XML", e);
        }
    }

    private void closeOpenTag() throws IOException {
        if (tagOpen) {
            out.write('>');
            tagOpen = false;
        }
    }

    private void newLine(final int depth) throws IOException {
        out.write('\n');
        for (int i = 0; i < depth; i++) {
            out.write(INDENT);
        }
    }

    static String escape(final String s, final boolean attribute) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = null;
        for (int i = 0; i < s.length(); i++) {
            final char c = s.charAt(i);
            final String rep;
            switch (c) {
                case '&': rep = "&amp;"; break;
                case '<': rep = "&lt;"; break;
                case '>': rep = "&gt;"; break;
                case '"': rep = attribute ? "&quot;" : null; break;
                case '\r': rep = "&#xD;"; break;
                case '\n': rep = attribute ? "&#xA;" : null; break;
                case '\t': rep = attribute ? "&#x9;" : null; break;
                default:
                    if (c < 0x20 || c == 0xFFFE || c == 0xFFFF) {
                        rep = "\uFFFD"; // not allowed in XML 1.0
                    } else {
                        rep = null;
                    }
            }
            if (rep != null) {
                if (sb == null) {
                    sb = new StringBuilder(s.length() + 16).append(s, 0, i);
                }
                sb.append(rep);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? s : sb.toString();
    }

    /** '$' -> "_-", '_' -> "__" (same convention as XStream). */
    static String encodeName(final String name) {
        StringBuilder sb = null;
        for (int i = 0; i < name.length(); i++) {
            final char c = name.charAt(i);
            final String rep = c == '$' ? "_-" : c == '_' ? "__" : null;
            if (rep != null) {
                if (sb == null) {
                    sb = new StringBuilder(name.length() + 8).append(name, 0, i);
                }
                sb.append(rep);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb == null ? name : sb.toString();
    }

    static String decodeName(final String name) {
        if (name.indexOf('_') < 0) {
            return name;
        }
        final StringBuilder sb = new StringBuilder(name.length());
        for (int i = 0; i < name.length(); i++) {
            final char c = name.charAt(i);
            if (c == '_' && i + 1 < name.length()) {
                final char n = name.charAt(i + 1);
                if (n == '-') {
                    sb.append('$');
                    i++;
                    continue;
                } else if (n == '_') {
                    sb.append('_');
                    i++;
                    continue;
                }
            }
            sb.append(c);
        }
        return sb.toString();
    }
}
