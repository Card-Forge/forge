package forge.util.xml;

import org.w3c.dom.Element;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * Forward-only cursor over the child elements of a DOM element, for converters.
 * Navigation works like walking a tree: {@link #moveDown()} enters the next child element,
 * {@link #moveUp()} leaves it again.
 */
public final class XmlReader {
    private static final class Level {
        final Element element;
        final List<Element> children;
        int next;

        Level(final Element element) {
            this.element = element;
            this.children = XmlSerializer.childElements(element);
        }
    }

    private final Deque<Level> stack = new ArrayDeque<>();

    public XmlReader(final Element root) {
        stack.push(new Level(root));
    }

    /** The element the cursor is currently on. */
    public Element getElement() {
        return stack.peek().element;
    }

    public boolean hasMoreChildren() {
        final Level l = stack.peek();
        return l.next < l.children.size();
    }

    public void moveDown() {
        final Level l = stack.peek();
        if (l.next >= l.children.size()) {
            throw new XmlException("No more child elements in <" + l.element.getTagName() + ">");
        }
        stack.push(new Level(l.children.get(l.next++)));
    }

    public void moveUp() {
        if (stack.size() <= 1) {
            throw new XmlException("Cannot move above the converted element");
        }
        stack.pop();
    }

    /** Name of the current element, decoded. */
    public String getNodeName() {
        return XmlWriter.decodeName(getElement().getTagName());
    }

    /** Value of an attribute of the current element, null if it does not exist. */
    public String getAttribute(final String name) {
        return XmlSerializer.attribute(getElement(), name);
    }

    /** Own text of the current element. */
    public String getValue() {
        return XmlSerializer.text(getElement());
    }
}
