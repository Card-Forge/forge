package forge.web;

import forge.StaticData;
import forge.card.CardEdition;
import forge.game.GameFormat;
import forge.gamemodes.quest.QuestWorld;
import forge.item.PaperCard;
import forge.web.campaign.quest.QuestWorlds;
import forge.web.images.Foil;
import forge.web.lobby.LobbyFormats;
import forge.web.protocol.ToBrowser.HostLook;
import forge.web.protocol.ToBrowser.HostOption;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

/** The choices of a question from Forge, drawn by what they are: cards, set packs, quest worlds or formats. Anything else is a list of names. */
record HostOptions(HostLook look, List<HostOption> options) {
    private static final Set<CardEdition.Type> MAIN_SETS = EnumSet.of(CardEdition.Type.CORE, CardEdition.Type.EXPANSION);

    static <T> HostOptions of(final List<T> choices, final Function<T, String> name) {
        if (all(choices, CardEdition.class)) {
            return new HostOptions(HostLook.pack, choices.stream().map(c -> HostOption.pictured(name.apply(c), WebGuiBase.boosterImage((CardEdition) c))).toList());
        }
        if (all(choices, PaperCard.class)) {
            return new HostOptions(HostLook.card, choices.stream().map(c -> HostOption.pictured(name.apply(c), Foil.key((PaperCard) c))).toList());
        }
        if (all(choices, QuestWorld.class)) {
            return new HostOptions(HostLook.world, choices.stream().map(c -> QuestWorlds.option((QuestWorld) c)).toList());
        }
        if (all(choices, GameFormat.class)) {
            final Set<List<String>> shown = new HashSet<>();
            return new HostOptions(HostLook.format, choices.stream().map(c -> {
                final GameFormat format = (GameFormat) c;
                return new HostOption(name.apply(c), samplePacks(format, shown), LobbyFormats.lineOf(format), List.of(), false);
            }).toList());
        }
        return new HostOptions(HostLook.text, choices.stream().map(c -> HostOption.named(name.apply(c))).toList());
    }

    private static boolean all(final List<?> choices, final Class<?> type) {
        return !choices.isEmpty() && choices.stream().allMatch(type::isInstance);
    }

    /** Packs from a format's oldest, middle and newest sets. Formats with the same sets take the next ones along, so that their pictures differ. */
    private static List<String> samplePacks(final GameFormat format, final Set<List<String>> shown) {
        final List<CardEdition> sets = new ArrayList<>();
        for (final CardEdition set : StaticData.instance().getEditions()) {
            if (MAIN_SETS.contains(set.getType()) && set.hasBoosterTemplate() && format.isSetLegal(set.getCode())) {
                sets.add(set);
            }
        }
        sets.sort(null);
        List<String> packs = List.of();
        for (int i = 0; i < sets.size() / 3; i++) {
            packs = List.of(WebGuiBase.boosterImage(sets.get(i)), WebGuiBase.boosterImage(sets.get(sets.size() / 2 + i)), WebGuiBase.boosterImage(sets.get(sets.size() - 1 - i)));
            if (shown.add(packs)) {
                break;
            }
        }
        return packs;
    }
}
