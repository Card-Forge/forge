package forge.gamemodes.puzzle;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import forge.localinstance.properties.ForgeConstants;
import forge.util.FileSection;
import forge.util.FileUtil;

public class PuzzleIO {

    public static final String TXF_PROMPT = "[New Puzzle]";
    public static final String SUFFIX_DATA = ".pzl";
    public static final String SUFFIX_COMPLETE = ".complete";

    /** Loads the stock puzzles and the user's. A user puzzle replaces a stock one with the same file name. */
    public static ArrayList<Puzzle> loadPuzzles() {
        final File pFolder = new File(ForgeConstants.PUZZLE_DIR);
        if (!pFolder.isDirectory()) {
            throw new RuntimeException("Puzzles : folder not found -- folder is " + pFolder.getAbsolutePath());
        }

        final Map<String, Puzzle> puzzles = new HashMap<>();
        loadFolder(pFolder, puzzles);
        loadFolder(new File(ForgeConstants.USER_CUSTOM_PUZZLE_DIR), puzzles);
        return new ArrayList<>(puzzles.values());
    }

    private static void loadFolder(final File folder, final Map<String, Puzzle> puzzles) {
        final File[] files = folder.listFiles((dir, name) -> name.endsWith(SUFFIX_DATA));
        if (files == null) {
            return;
        }
        for (final File file : files) {
            final String filename = file.getName().replace(SUFFIX_DATA, "");
            // The solved marker is found by file name, so Puzzle needs it to save a matching one
            final boolean completed = FileUtil.doesFileExist(ForgeConstants.USER_PUZZLE_DIR + filename + SUFFIX_COMPLETE);
            try {
                puzzles.put(filename, new Puzzle(FileSection.parseSections(FileUtil.readFile(file)), filename, completed));
            } catch (final RuntimeException ex) {
                System.err.println("Could not load " + file.getPath());
                ex.printStackTrace();
            }
        }
    }

    /**
     * Loads a single puzzle from any path, so test boards don't have to live in the puzzle directory.
     */
    public static Puzzle loadPuzzle(final File file) {
        if (!file.isFile()) {
            throw new RuntimeException("Puzzle file not found -- " + file.getAbsolutePath());
        }
        final List<String> pfData = FileUtil.readFile(file);
        final String filename = file.getName().replace(SUFFIX_DATA, "");
        return new Puzzle(FileSection.parseSections(pfData), filename, false);
    }
}
