package forge.game.player.actions;

import forge.game.GameEntityView;

public class SelectCardAction extends PlayerAction {
    private final Prompt prompt;

    public SelectCardAction(GameEntityView cardView, Prompt prompt) {
        super(cardView, "Select card");
        this.prompt = prompt;
    }

    public Prompt getPrompt() {
        return prompt;
    }
}
