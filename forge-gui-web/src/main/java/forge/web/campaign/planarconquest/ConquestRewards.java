package forge.web.campaign.planarconquest;

import forge.gamemodes.planarconquest.ConquestBattle;
import forge.gamemodes.planarconquest.ConquestChaosBattle;
import forge.gamemodes.planarconquest.ConquestPlane;
import forge.gamemodes.planarconquest.ConquestReward;
import forge.gamemodes.planarconquest.ConquestRewardStep;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.protocol.CampaignProtocol.PackCard;
import forge.web.protocol.CampaignProtocol.Reward;
import forge.web.protocol.CampaignProtocol.RewardKind;
import forge.web.protocol.CampaignProtocol.RewardLine;
import forge.web.protocol.CampaignProtocol.RewardMessage;
import forge.web.protocol.CampaignProtocol.RewardPack;
import forge.web.protocol.CampaignProtocol.RewardStep;

import java.util.ArrayList;
import java.util.List;

/** What a won battle gave, as the steps the browser shows. */
final class ConquestRewards {
    private static final String SHARDS = "IMG_AETHER_SHARD";
    private static final String EMBLEMS = "IMG_PW_BADGE_COMMON";

    private ConquestRewards() {
    }

    static Reward reward(final List<ConquestRewardStep> given, final ConquestBattle battle) {
        final Localizer text = Localizer.getInstance();
        final List<RewardStep> steps = new ArrayList<>();
        for (int i = 0; i < given.size(); i++) {
            final ConquestRewardStep s = given.get(i);
            switch (s.kind()) {
                case CONQUER_EMBLEMS -> {
                    final String title = text.getMessage("lblWebConquestFirstConquest");
                    // The emblems are shown above a wheel that follows them, so the two are one step
                    if (i + 1 < given.size() && given.get(i + 1).kind() == ConquestRewardStep.Kind.WHEEL) {
                        i++;
                        steps.add(new RewardStep(RewardKind.WHEEL, s.amount(), EMBLEMS, title, null, null, null, given.get(i).outcome()));
                    } else {
                        steps.add(amount(s.amount(), EMBLEMS, title));
                    }
                }
                case WHEEL -> steps.add(new RewardStep(RewardKind.WHEEL, 0, null, null, null, null, null, s.outcome()));
                case REGION_COMMANDER -> steps.add(new RewardStep(RewardKind.CARDS, 0, SHARDS,
                        text.getMessage("lblConqueredNReceivedCommander", battle.getLocation().getRegion().getName()).replace("\n", " \u00b7 "),
                        null, cards(s.cards()), null, null));
                case BOOSTER -> steps.add(booster(s, battle));
                case SHARDS -> steps.add(amount(s.amount(), SHARDS, text.getMessage("lblReceivedAetherShards")));
                case EMBLEMS -> steps.add(amount(s.amount(), EMBLEMS, text.getMessage("lblReceivedBonusPlaneswalkEmblems")));
                case ALL_PLANES_UNLOCKED -> steps.add(notice(EMBLEMS, text.getMessage("lblAllPlanesUnlocked"), text.getMessage("lblAllPlanesUnlockedNotify")));
                case CHAOS_BATTLE -> steps.add(notice("IMG_MULTIVERSE", text.getMessage("lblChaosApproaching").replace("...", "\u2026"), text.getMessage("lblWebCampaignNoRefusal")));
                // The boosters before it have already shown what their duplicates became
                case DUPLICATE_SHARDS -> { }
            }
        }
        return new Reward(steps);
    }

    private static RewardStep amount(final int amount, final String icon, final String title) {
        return new RewardStep(RewardKind.AMOUNT, amount, icon, title, null, null, null, null);
    }

    private static RewardStep notice(final String icon, final String title, final String line) {
        return new RewardStep(RewardKind.MESSAGE, 0, icon, title, new RewardMessage(List.of(new RewardLine(line, null)), null), null, null, null);
    }

    private static RewardStep booster(final ConquestRewardStep s, final ConquestBattle battle) {
        if (battle instanceof ConquestChaosBattle chaos) {
            return new RewardStep(RewardKind.CHAOS_BOOSTER, 0, SHARDS, null, null, cards(s.cards()),
                    new RewardPack(chaos.getWorldName(), null, null, s.number(), s.total()), null);
        }
        final ConquestPlane plane = FModel.getConquest().getModel().getCurrentPlane();
        return new RewardStep(RewardKind.BOOSTER, 0, SHARDS, null, null, cards(s.cards()),
                new RewardPack(ConquestGame.planeName(plane), null, ConquestGame.art(plane), s.number(), s.total()), null);
    }

    private static List<PackCard> cards(final List<ConquestReward> cards) {
        return cards.stream().map(r -> new PackCard(r.getCard().getName(), r.getCard().getImageKey(false), r.getCard().getRarity(),
                r.getReplacementShards())).toList();
    }
}
