package forge.web.campaign.quest;

import com.google.common.primitives.Doubles;
import forge.gamemodes.quest.data.QuestPreferences.QPref;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.campaign.CampaignPreferences;
import forge.web.campaign.CampaignPreferences.Field;

import java.util.ArrayList;
import java.util.List;

/** Quest's preferences, which every quest shares. */
final class QuestPrefs {
    private QuestPrefs() {
    }

    /** Desktop's preferences in desktop's order (VSubmenuQuestPrefs). Each value in the difficulty table is its own field. */
    static final CampaignPreferences<QPref> PREFS = new CampaignPreferences<>(fields(), QuestPrefs::refusal);

    /** Two values are decimals, and Quest validates the rest as whole numbers. */
    private static String refusal(final QPref pref, final String typed) {
        if (pref == QPref.UNLOCK_DISTANCE_MULTIPLIER || pref == QPref.WILD_OPPONENTS_MULTIPLIER) {
            return Doubles.tryParse(typed) == null ? Localizer.getInstance().getMessage("lblEnteraDecimal") : null;
        }
        return CampaignPreferences.wholeNumber(typed, n -> FModel.getQuestPreferences().validatePreference(pref, n));
    }

    private static List<Field<QPref>> fields() {
        final List<Field<QPref>> fields = new ArrayList<>();
        fields.add(new Field<>(QPref.WORLD_RULES_CONFORMANCE, "lblWorldRulesConformance", "lblQuestGameSettings"));
        add(fields, "lblRewards", new Object[][] {{QPref.REWARDS_BASE, "lblBaseWinnings"}, {QPref.REWARDS_UNDEFEATED, "lblNoLosses"}, {QPref.REWARDS_POISON, "lblPoisonWin"},
                {QPref.REWARDS_MILLED, "lblMillingWin"}, {QPref.REWARDS_MULLIGAN0, "lblMulligan0Win"}, {QPref.REWARDS_ALTERNATIVE, "lblAlternativeWin"},
                {QPref.REWARDS_WINS_MULTIPLIER, "lblBonusMultiplierperWin"}, {QPref.REWARDS_WINS_MULTIPLIER_MAX, "lblMaxWinsforMultiplier"},
                {QPref.REWARDS_TURN15, "lblWinbyTurn15"}, {QPref.REWARDS_TURN10, "lblWinbyTurn10"}, {QPref.REWARDS_TURN5, "lblWinbyTurn5"},
                {QPref.REWARDS_TURN1, "lblFirstTurnWin"}, {QPref.REWARDS_HEALTH_DIFF_MAX, "lblMaxLifeDiffBonus"},
                {QPref.EXCLUDE_PROMOS_FROM_POOL, "lblExcludePromosFromRewardPool"}});
        final String[][] perDifficulty = {{"WINS_BOOSTER", "lblWinsforBooster"}, {"WINS_RANKUP", "lblWinsforRankIncrease"},
                {"WINS_MEDIUMAI", "lblWinsforMediumAI"}, {"WINS_HARDAI", "lblWinsforHardAI"}, {"WINS_EXPERTAI", "lblWinsforExpertAI"},
                {"STARTING_COMMONS", "lblStartingCommons"}, {"STARTING_UNCOMMONS", "lblStartingUncommons"}, {"STARTING_RARES", "lblStartingRares"},
                {"STARTING_CREDITS", "lblStartingCredits"}};
        final String[] suffixes = {"EASY", "MEDIUM", "HARD", "EXPERT"};
        for (final String[] row : perDifficulty) {
            for (int d = 0; d < suffixes.length; d++) {
                fields.add(new Field<>(QPref.valueOf(row[0] + "_" + suffixes[d]), row[1], "lblDifficultyAdjustments", NewQuest.DIFFICULTIES[d]));
            }
        }
        add(fields, "lblDifficultyAdjustments", new Object[][] {{QPref.WINS_NEW_CHALLENGE, "lblWinsforNewChallenge"},
                {QPref.STARTING_SNOW_LANDS, "lblStartingSnowLands"}, {QPref.STARTING_POOL_COLOR_BIAS, "lblColorBias"},
                {QPref.PENALTY_LOSS, "lblPenaltyforLoss"}, {QPref.MORE_DUEL_CHOICES, "lblMoreDuelChoices"},
                {QPref.WILD_OPPONENTS_MULTIPLIER, "lblWildOpponentMultiplier"}, {QPref.WILD_OPPONENTS_NUMBER, "lblWildOpponentNumber"}});
        add(fields, "lblBoosterPackRatios", new Object[][] {{QPref.BOOSTER_COMMONS, "lblCommon"}, {QPref.BOOSTER_UNCOMMONS, "lblUncommon"},
                {QPref.BOOSTER_RARES, "lblRare"}, {QPref.SPECIAL_BOOSTERS, "lblSpecialBoosters"}});
        add(fields, "lblShopPreferences", new Object[][] {{QPref.SHOP_MAX_PACKS, "lblMaximumPacks"}, {QPref.SHOP_MIN_PACKS, "lblMinimumPacks"},
                {QPref.SHOP_STARTING_PACKS, "lblStartingPacks"}, {QPref.SHOP_WINS_FOR_ADDITIONAL_PACK, "lblWinsforPack"},
                {QPref.WINS_UNLOCK_SET, "lblWinsperSetUnlock"}, {QPref.UNLIMITED_UNLOCKING, "lblAllowFarUnlocks"},
                {QPref.UNLOCK_DISTANCE_MULTIPLIER, "lblUnlockDistanceMultiplier"}, {QPref.SHOP_SINGLES_COMMON, "lblCommonSingles"},
                {QPref.SHOP_SINGLES_UNCOMMON, "lblUncommonSingles"}, {QPref.SHOP_SINGLES_RARE, "lblRareSingles"},
                {QPref.SHOP_SELLING_PERCENTAGE_BASE, "lblCardSalePercentageBase"}, {QPref.SHOP_SELLING_PERCENTAGE_MAX, "lblCardSalePercentageCap"},
                {QPref.SHOP_MAX_SELLING_PRICE, "lblCardSalePriceCap"}, {QPref.SHOP_WINS_FOR_NO_SELL_LIMIT, "lblWinstoUncapSalePrice"},
                {QPref.PLAYSET_SIZE, "lblPlaysetSize"}, {QPref.PLAYSET_BASIC_LAND_SIZE, "lblPlaysetSizeBasicLand"},
                {QPref.PLAYSET_ANY_NUMBER_SIZE, "lblPlaysetSizeAnyNumber"}, {QPref.ITEM_LEVEL_RESTRICTION, "lblItemLevelRestriction"}});
        add(fields, "lblDraftTournaments", new Object[][] {{QPref.WINS_NEW_DRAFT, "lblWinsforNewDraft"}, {QPref.WINS_ROTATE_DRAFT, "lblWinsperDraftRotation"},
                {QPref.DRAFT_ROTATION, "lblRotationType"}});
        return List.copyOf(fields);
    }

    private static void add(final List<Field<QPref>> fields, final String group, final Object[][] rows) {
        for (final Object[] row : rows) {
            fields.add(new Field<>((QPref) row[0], (String) row[1], group));
        }
    }
}
