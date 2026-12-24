package forge.web;

import forge.game.GameType;
import forge.gamemodes.planarconquest.ConquestData;
import forge.gamemodes.planarconquest.ConquestLocation;
import forge.gamemodes.planarconquest.ConquestPlane;
import forge.gamemodes.planarconquest.ConquestPreferences;
import forge.gamemodes.planarconquest.ConquestPreferences.CQPref;
import forge.gamemodes.planarconquest.ConquestUtil;
import forge.item.PaperCard;
import forge.localinstance.properties.ForgeConstants;
import forge.model.FModel;
import forge.util.FileUtil;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** Creates conquests in the test profile for a test, and removes them afterwards. */
final class ConquestFixture {
    private static final List<ConquestData> made = new ArrayList<>();
    private static final List<Path> junk = new ArrayList<>();
    private static String currentBefore;

    private ConquestFixture() {
    }

    static String name() {
        return "Conquest test " + UUID.randomUUID().toString().substring(0, 8);
    }

    /** A new conquest on a plane, with the plane's first commander and that commander's first planeswalker. */
    static ConquestData create(final String planeName) {
        return create(planeName, name());
    }

    static ConquestData create(final String planeName, final String name) {
        if (currentBefore == null) {
            currentBefore = FModel.getConquestPreferences().getPref(CQPref.CURRENT_CONQUEST);
        }
        final ConquestPlane plane = FModel.getPlanes().get(planeName);
        final PaperCard commander = plane.getCommanders().get(0);
        final PaperCard planeswalker = ConquestUtil.getStartingPlaneswalkerOptions(commander, plane).iterator().next();
        FModel.getConquest().create(name, plane, planeswalker, commander);
        final ConquestData data = FModel.getConquest().getModel();
        made.add(data);
        return data;
    }

    /** A new conquest on Zendikar that also owns Millstone and Ornithopter. The random starting deck cannot hold them, because no Zendikar set prints them. */
    static ConquestData createWithSpares() {
        final ConquestData data = create("Zendikar");
        data.unlockCard(FModel.getMagicDb().getCommonCards().getCard("Millstone"));
        data.unlockCard(FModel.getMagicDb().getCommonCards().getCard("Ornithopter"));
        data.saveData();
        return data;
    }

    /** Writes a save folder whose data cannot be read, and returns the name it would be listed under. */
    static String broken(final String xml) throws IOException {
        final String name = name();
        final Path dir = Path.of(ForgeConstants.CONQUEST_SAVE_DIR, name.replace(' ', '_'));
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("data.xml"), xml);
        junk.add(dir);
        return name;
    }

    static void cleanUp() {
        FModel.getConquest().cancelBattle();
        FModel.getConquest().setModel(null);
        for (final ConquestData data : made) {
            FileUtil.deleteDirectory(data.getDirectory());
        }
        made.clear();
        for (final Path dir : junk) {
            FileUtil.deleteDirectory(dir.toFile());
        }
        junk.clear();
        // The whole process shares the portal flag
        for (final ConquestPlane plane : FModel.getPlanes()) {
            if (List.of("Time_Vault", "Unstable_Realm").contains(plane.getName())) {
                plane.setTemporarilyReachable(false);
            }
        }
        if (currentBefore != null) {
            final ConquestPreferences prefs = FModel.getConquestPreferences();
            prefs.setPref(CQPref.CURRENT_CONQUEST, currentBefore);
            prefs.save();
            currentBefore = null;
        }
    }

    /** The first place on the plane whose event variants match wanted. */
    static ConquestLocation eventWhere(final ConquestPlane plane, final Predicate<Set<GameType>> wanted) {
        for (int region = 0; region < plane.getRegions().size(); region++) {
            for (int row = 0; row < plane.getRowsPerRegion(); row++) {
                for (int col = 0; col < plane.getCols(); col++) {
                    final ConquestLocation loc = new ConquestLocation(plane, region, row, col);
                    if (wanted.test(loc.getEvent().getVariants())) {
                        return loc;
                    }
                }
            }
        }
        throw new AssertionError("no such event on " + plane.getName());
    }
}
