package forge.web.campaign.rogue;

import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.web.campaign.RecordedWinLoseView;
import forge.web.protocol.RogueProtocol.Spoil;

import java.util.ArrayList;
import java.util.List;

/** Records what the controller shows as spoils. */
final class RogueResultView extends RecordedWinLoseView {
    final List<Spoil> spoils = new ArrayList<>();

    @Override public void showCards(final String title, final List<PaperCard> cards) { }

    @Override
    public void showMessage(final String message, final String title, final FSkinProp icon) {
        spoils.add(new Spoil(title, message.replaceAll("\\s*\n\\s*", " ").trim(), icon == null ? null : icon.name()));
    }
}
