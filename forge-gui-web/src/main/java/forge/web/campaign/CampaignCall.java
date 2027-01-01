package forge.web.campaign;

import forge.web.protocol.Commands.Handler;

/** A command to a mode's game. save is the open save, or null when the command comes from the list of saves. */
public record CampaignCall<G>(G game, String save, Campaign.Host host) {
    /** Runs a command only on the list of saves. */
    public static <G, T extends Record> Handler<CampaignCall<G>, T> onShelf(final Handler<CampaignCall<G>, T> handler) {
        return (c, ch, command) -> {
            if (c.save() == null) {
                handler.run(c, ch, command);
            }
        };
    }

    public static <G, T extends Record> Handler<CampaignCall<G>, T> inSave(final Handler<CampaignCall<G>, T> handler) {
        return (c, ch, command) -> {
            if (c.save() != null) {
                handler.run(c, ch, command);
            }
        };
    }
}
