package forge.web.campaign.quest;

import forge.card.CardEdition;
import forge.card.CardEdition.EditionEntry;
import forge.card.MagicColor;
import forge.gamemodes.quest.QuestWorld;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.util.Localizer;
import forge.web.protocol.ToBrowser.HostOption;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;

/** What the pages show of a quest world: its sets, its picture, and what waits there. */
public final class QuestWorlds {
    private static final String GENERATED = "(*)";

    private QuestWorlds() {
    }

    /** worlds.txt marks a world generated from decks found online, rather than made by hand, only by the end of its name. */
    static boolean isGenerated(final QuestWorld world) {
        return world.getName().endsWith(GENERATED);
    }

    /** A world as a place to travel to. */
    public static HostOption option(final QuestWorld world) {
        final boolean generated = isGenerated(world);
        final String name = generated ? world.getName().substring(0, world.getName().length() - GENERATED.length()).trim() : world.getName();
        final String art = art(world);
        return new HostOption(name, art == null ? List.of() : List.of(art), line(world), setNames(world), generated);
    }

    /** How many duels and challenges a world has. A world without its own shares the main world's or makes them up, so its sets are counted instead. */
    private static String line(final QuestWorld world) {
        final Localizer text = Localizer.getInstance();
        if (world.getDuelsDir() == null) {
            final int sets = sets(world).size();
            return sets == 0 ? null : text.getMessage("lblWebQuestWorldSets", sets);
        }
        final int duels = decksIn(world, world.getDuelsDir());
        final int challenges = decksIn(world, world.getChallengesDir());
        return challenges == 0 ? text.getMessage("lblWebQuestWorldDuels", duels) : text.getMessage("lblWebQuestWorldEvents", duels, challenges);
    }

    private static int decksIn(final QuestWorld world, final String dir) {
        final String[] decks = new File((world.isCustom() ? ForgeConstants.USER_QUEST_WORLD_DIR : ForgeConstants.QUEST_WORLD_DIR) + dir)
                .list((d, name) -> name.endsWith(".dck"));
        return decks == null ? 0 : decks.length;
    }

    /** The world's sets, oldest first. */
    private static List<CardEdition> sets(final QuestWorld world) {
        if (world == null || world.getFormat() == null) {
            return List.of();
        }
        return world.getFormat().getAllowedSetCodes().stream().map(FModel.getMagicDb().getEditions()::get).filter(Objects::nonNull).sorted().toList();
    }

    static List<String> setNames(final QuestWorld world) {
        return sets(world).stream().map(CardEdition::getName).toList();
    }

    /**
     * A world's picture, the same one each time: a basic land from its newest set that has any, because a generated world is named after its newest set.
     * A world whose sets have no basics gets a card from the newest, and a world without sets of its own a basic's newest printing.
     */
    static String art(final QuestWorld world) {
        if (world == null) {
            return null;
        }
        final Random pick = new Random(world.getName().hashCode());
        final List<CardEdition> sets = sets(world);
        if (sets.isEmpty()) {
            return image(FModel.getMagicDb().getCommonCards().getCard(MagicColor.Constant.BASIC_LANDS.get(pick.nextInt(MagicColor.Constant.BASIC_LANDS.size()))));
        }
        for (int i = sets.size() - 1; i >= 0; i--) {
            final String code = sets.get(i).getCode();
            final List<PaperCard> lands = new ArrayList<>();
            for (final String name : MagicColor.Constant.BASIC_LANDS) {
                lands.addAll(FModel.getMagicDb().getCommonCards().getAllCards(name, c -> code.equals(c.getEdition())));
            }
            if (!lands.isEmpty()) {
                return image(lands.get(pick.nextInt(lands.size())));
            }
        }
        final CardEdition newest = sets.get(sets.size() - 1);
        final List<EditionEntry> cards = newest.getAllCardsInSet();
        return cards.isEmpty() ? null : image(FModel.getMagicDb().getCommonCards().getCard(cards.get(pick.nextInt(cards.size())).name(), newest.getCode()));
    }

    private static String image(final PaperCard card) {
        return card == null ? null : card.getImageKey(false);
    }
}
