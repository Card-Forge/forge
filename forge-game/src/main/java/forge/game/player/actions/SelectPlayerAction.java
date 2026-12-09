package forge.game.player.actions;

import forge.game.GameEntityView;

public class SelectPlayerAction extends PlayerAction {
    private final Prompt prompt;

    public SelectPlayerAction(GameEntityView playerView, Prompt prompt) {
        super(playerView, "Select player");
        this.prompt = prompt;
    }

    public Prompt getPrompt() {
        return prompt;
    }
}
