package forge.gui.events;

public interface IUiEventVisitor<T> {
    T visit(UiEventNextGameDecision event);
}