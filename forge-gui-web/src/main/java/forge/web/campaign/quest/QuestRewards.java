package forge.web.campaign.quest;

import forge.item.PaperCard;
import forge.localinstance.skin.FSkinProp;
import forge.web.images.Foil;
import forge.web.protocol.CampaignProtocol.PackCard;
import forge.web.protocol.CampaignProtocol.RewardKind;
import forge.web.protocol.CampaignProtocol.RewardLine;
import forge.web.protocol.CampaignProtocol.RewardMessage;
import forge.web.protocol.CampaignProtocol.RewardPack;
import forge.web.protocol.CampaignProtocol.RewardStep;

import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Builds the steps Quest's rewards are shown in. */
final class QuestRewards {
    static final String CREDITS = FSkinProp.ICO_QUEST_COINSTACK.name();
    /** A line of a result that ends in an amount of credits, split into the words and the amount. */
    private static final Pattern CREDIT_LINE = Pattern.compile("(.*?):?\\s+(-?\\d+) credits?\\.?");

    private QuestRewards() {
    }

    /** message is written for desktop's label, with line breaks and underline tags. paid is what it says the player gained or lost in credits. */
    static RewardStep message(final String title, final String message, final FSkinProp icon, final long paid) {
        final List<String> lines = Arrays.stream(message.replaceAll("</?u>", "").split("\n")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return message(title, icon == null ? null : icon.name(), lines.stream().map(line -> line(line, lines.size() > 1)).toList(), paid);
    }

    /** The same message, paying more or less than it did. */
    static RewardStep paying(final RewardStep message, final long paid) {
        return message(message.title(), message.icon(), message.message().lines(), paid);
    }

    private static RewardStep message(final String title, final String icon, final List<RewardLine> lines, final long paid) {
        return new RewardStep(RewardKind.MESSAGE, (int) paid, icon, title, new RewardMessage(lines, paid == 0 ? null : CREDITS), null, null, null);
    }

    /** Only a breakdown's amounts are split off, because a message of one line is shown as a sentence. */
    private static RewardLine line(final String text, final boolean breakdown) {
        final Matcher credits = CREDIT_LINE.matcher(text);
        return breakdown && credits.matches() ? new RewardLine(credits.group(1), Integer.valueOf(credits.group(2))) : new RewardLine(text, null);
    }

    static RewardStep cards(final String title, final List<PaperCard> cards) {
        return new RewardStep(RewardKind.CARDS, 0, null, title, null, shown(cards), null, null);
    }

    static RewardStep lostCards(final String title, final List<PaperCard> cards) {
        return new RewardStep(RewardKind.LOST_CARDS, 0, null, title, null, shown(cards), null, null);
    }

    /** image is the product's picture, or null for Forge's own wrapper. */
    static RewardStep pack(final String name, final List<PaperCard> cards, final String image) {
        return new RewardStep(RewardKind.BOOSTER, 0, null, null, null, shown(cards), new RewardPack(name, image, null, 1, 1), null);
    }

    private static List<PackCard> shown(final List<PaperCard> cards) {
        return cards.stream().map(c -> new PackCard(c.getName(), Foil.key(c), c.getRarity(), 0)).toList();
    }
}
