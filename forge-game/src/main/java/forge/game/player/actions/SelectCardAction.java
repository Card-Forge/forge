package forge.game.player.actions;

import forge.game.GameEntityView;

public class SelectCardAction extends PlayerAction {
    private final Prompt prompt;
    /** The ability the click activated, at priority or while paying mana, or null. */
    private final String abilityDescription;

    public SelectCardAction(GameEntityView cardView, Prompt prompt, String abilityDescription) {
        super(cardView, "Select card");
        this.prompt = prompt;
        this.abilityDescription = abilityDescription;
    }

    public Prompt getPrompt() {
        return prompt;
    }

    public String getAbilityDescription() {
        return abilityDescription;
    }

    @Override
    protected void appendDetails(final StringBuilder sb) {
        if (abilityDescription != null) {
            sb.append(" ability=\"").append(abilityDescription).append("\"");
        }
    }
}
