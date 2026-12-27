package forge.player;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import forge.LobbyPlayer;
import forge.gui.GuiBase;
import forge.util.GuiDisplayUtil;
import forge.util.NameGenerator;

/** Who a player is from one match to the next. aiProfile is how the AI plays them, or empty for the profile set in preferences. */
public record PlayerIdentity(String name, int avatar, int sleeve, String aiProfile) {
    /**
     * The AI opponents of a saved draft or sealed pool, in order. The pool's name decides them, so they are the same in every match.
     * Only one with the player's own name gets another.
     */
    public static List<PlayerIdentity> ofPool(final String pool, final int count) {
        final Random random = new Random(pool.hashCode());
        final List<String> names = NameGenerator.shuffledNames(random);
        final int clash = names.indexOf(GuiDisplayUtil.getPlayerName());
        if (clash >= 0 && clash < count) {
            names.set(clash, names.get(count));
        }
        final List<Integer> avatars = shuffled(GuiBase.getInterface().getAvatarCount(), random);
        final List<Integer> sleeves = shuffled(GuiBase.getInterface().getSleevesCount(), random);
        final List<PlayerIdentity> out = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            out.add(new PlayerIdentity(names.get(i), avatars.get(i % avatars.size()), sleeves.get(i % sleeves.size()), ""));
        }
        return out;
    }

    private static List<Integer> shuffled(final int count, final Random random) {
        final List<Integer> out = IntStream.range(0, Math.max(1, count)).boxed().collect(Collectors.toList());
        Collections.shuffle(out, random);
        return out;
    }

    public PlayerIdentity named(final String newName) {
        return new PlayerIdentity(newName, avatar, sleeve, aiProfile);
    }

    public LobbyPlayer createAi() {
        return GamePlayerUtil.createAiPlayer(name, avatar, sleeve, null, aiProfile);
    }

    public LobbyPlayer createHuman() {
        return GamePlayerUtil.getGuiPlayer(name, avatar, sleeve, false);
    }
}
