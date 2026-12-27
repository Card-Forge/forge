package forge.launcher;

import forge.card.CardEdition;
import forge.deck.DeckProxy;
import forge.game.GameFormat;
import forge.game.GameFormat.FormatType;
import forge.gui.GuiBase;
import forge.gui.download.CdnUuidCache;
import forge.gui.download.GuiDownloadFilteredCardImages;
import forge.gui.download.GuiDownloadFilteredCardImages.Count;
import forge.gui.download.GuiDownloadService.Failure;
import forge.gui.download.ScryfallBulkDataSync;
import forge.gui.interfaces.IGuiBase;
import forge.gui.interfaces.IProgressBar;
import forge.item.PaperCard;
import forge.itemmanager.SFilterUtil;
import forge.launcher.InstallSteps.State;
import forge.launcher.InstallSteps.StepIcon;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgePreferences;
import forge.localinstance.properties.ForgePreferences.FPref;
import forge.model.FModel;
import forge.util.BuildInfo;
import forge.util.IterableUtil;
import forge.util.OperatingSystem;
import forge.util.TextUtil;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.ListCellRenderer;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.UIManager;
import javax.swing.border.Border;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.DefaultTableModel;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridBagLayout;
import java.awt.Point;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Downloads the image index and card images ahead of time. CardImagesTab loads this class beside an installed client's
 * classes, so it and the launcher's own window share only JDK types.
 */
public final class CardImagesPanel extends JPanel {
    /** A rough size for one saved image. */
    private static final double MB_PER_IMAGE = 0.08;

    private enum Task { NONE, LOADING, INDEX, IMAGES }

    private record Choice(String name, Predicate<PaperCard> cards, Predicate<CardEdition> editions) {
        @Override
        public String toString() {
            return name;
        }
    }

    private static final Choice OTHER_FORMATS = new Choice("Other formats...", null, null);
    private static final Choice CHOOSE_SETS = new Choice("Choose sets...", null, null);

    private final Path installDir;
    private final Consumer<String> status;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "Card images");
        thread.setDaemon(true);
        // the client's libraries look up their own files through this
        thread.setContextClassLoader(CardImagesPanel.class.getClassLoader());
        return thread;
    });

    private Task task = Task.LOADING;
    private long indexUpdated;
    private boolean indexFailed;
    /** The language images download in. */
    private String language;
    /** The chosen cards' images, or null while they are counted. */
    private Count count;
    /** Tells the latest count from those still running for an earlier choice. */
    private volatile int counting;
    /** The cards whose images a finished download could not save. */
    private Map<String, Failure> failedCards = Map.of();
    /** Why the last download stopped early, or null. */
    private String saveError;
    private GuiDownloadFilteredCardImages download;
    private volatile boolean cancelled;

    private final JPanel index = new JPanel(new BorderLayout(16, 0));
    private final JLabel indexText = new JLabel();
    private final JProgressBar indexBar = LauncherFrame.accentBar();
    private final JComboBox<Choice> choices = new JComboBox<>();
    private Choice chosen;
    /** The formats or sets picked last, kept in the list. */
    private Choice picked;
    private final JTextField search = PickDialog.searchField(this::searchChanged);
    private final Timer searchPause = new Timer(200, e -> recount(Map.of(), null));
    private final JCheckBox includeTokens = new JCheckBox("Include token images");
    private final JCheckBox overwrite = new JCheckBox("Overwrite existing images");
    private final JProgressBar savedBar = LauncherFrame.accentBar();
    private final JLabel savedText = new JLabel(" ");
    private final JLabel detail = LauncherFrame.formLabel(" ");
    private final JPanel savedButton = LauncherFrame.clear(new JPanel(new GridBagLayout()));
    private final DefaultTableModel failures = new DefaultTableModel(new String[]{"Card", "Problem"}, 0);
    private final JScrollPane failuresBox = new JScrollPane(failuresTable());

    /** @param status takes what is running, for the rest of the launcher to show and wait for, or null once it ends */
    public CardImagesPanel(Path installDir, Consumer<String> status) {
        super(new BorderLayout(0, 34));
        this.installDir = installDir;
        this.status = status;
        setBorder(BorderFactory.createEmptyBorder(14, 16, 14, 16));
        setBackground(Color.WHITE);

        JPanel choose = LauncherFrame.clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        choose.add(heading("Save images for"));
        choose.add(Box.createHorizontalStrut(14));
        choose.add(choices);
        choose.add(Box.createHorizontalStrut(14));
        choose.add(search);
        search.setColumns(18);
        searchPause.setRepeats(false);
        search.setEnabled(false);
        choices.setEnabled(false);
        choices.setMaximumRowCount(20);
        // a fixed width, since a long set name would push the search field out of view
        choices.setPrototypeDisplayValue(new Choice("m".repeat(16), null, null));
        choices.setRenderer(separatePickers(choices.getRenderer()));
        JPanel options = LauncherFrame.clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        option(includeTokens, "Also download the token images belonging to the sets of the chosen cards.");
        option(overwrite, "Download images that are already saved again and replace them.");
        includeTokens.addActionListener(e -> recount(Map.of(), null));
        overwrite.addActionListener(e -> refresh());
        options.add(includeTokens);
        options.add(Box.createHorizontalStrut(14));
        options.add(overwrite);
        savedBar.setPreferredSize(new Dimension(0, 12));
        indexBar.setPreferredSize(new Dimension(0, 12));
        savedText.setFont(savedText.getFont().deriveFont(Font.BOLD));
        JPanel saved = LauncherFrame.clear(new JPanel(new BorderLayout(14, 0)));
        saved.add(column(savedText, detail), BorderLayout.CENTER);
        saved.add(savedButton, BorderLayout.EAST);
        JPanel images = LauncherFrame.clear(new JPanel(new BorderLayout(0, 14)));
        images.setBorder(BorderFactory.createEmptyBorder(24, 2, 0, 2));
        images.add(column(choose, options), BorderLayout.NORTH);
        images.add(savedBar, BorderLayout.CENTER);
        images.add(saved, BorderLayout.SOUTH);

        JPanel content = LauncherFrame.clear(new JPanel(new BorderLayout()));
        content.add(index, BorderLayout.NORTH);
        content.add(images, BorderLayout.CENTER);
        add(content, BorderLayout.NORTH);
        failuresBox.setBorder(BorderFactory.createLineBorder(LauncherFrame.LINE, 1, true));
        add(failuresBox, BorderLayout.CENTER);

        status.accept("Loading cards");
        worker.execute(this::load);
    }

    private void load() {
        try {
            GuiBase.setInterface((IGuiBase) Proxy.newProxyInstance(IGuiBase.class.getClassLoader(), new Class<?>[]{IGuiBase.class},
                    (proxy, method, args) -> answer(installDir, method, args)));
            String savedLanguage = new ForgePreferences().getPref(FPref.UI_CARD_DOWNLOAD_LANG);
            SwingUtilities.invokeLater(() -> {
                language = savedLanguage;
                indexUpdated = CdnUuidCache.lastBulkSync(language);
                refresh();
            });
            FModel.initialize(null, prefs -> {
                // every card must be loaded to be counted, every format can be chosen, and nothing here builds decks; none of this is saved
                prefs.setPref(FPref.LOAD_CARD_SCRIPTS_LAZILY, false);
                prefs.setPref(FPref.DECKGEN_CARDBASED, false);
                prefs.setPref(FPref.LOAD_ARCHIVED_FORMATS, true);
                return null;
            });
            Set<PaperCard> inDecks = cardsInDecks();
            SwingUtilities.invokeLater(() -> {
                choices.addItem(new Choice("Cards in my decks", inDecks::contains, edition -> false));
                choices.addItem(new Choice("All cards", card -> true, edition -> true));
                for (GameFormat format : FModel.getFormats().getFilterList()) {
                    choices.addItem(new Choice(format.getName(), format.getFilterRules(), edition -> format.isSetLegal(edition.getCode())));
                }
                choices.addItem(OTHER_FORMATS);
                choices.addItem(CHOOSE_SETS);
                chosen = (Choice) choices.getSelectedItem();
                // after the event, since the list reports no change that is made while it reports another
                choices.addActionListener(e -> SwingUtilities.invokeLater(() -> choose((Choice) choices.getSelectedItem())));
                end();
                recount(Map.of(), null);
            });
        } catch (RuntimeException | Error e) {
            e.printStackTrace();
            SwingUtilities.invokeLater(() -> {
                status.accept(null);
                savedText.setText("Could not load the cards: " + LauncherFrame.rootMessage(e));
            });
        }
    }

    /** The few questions the card data and the downloads ask of the running GUI. */
    private static Object answer(Path installDir, Method method, Object[] args) {
        switch (method.getName()) {
            case "isRunningOnDesktop":
                return true;
            case "getAssetsDir":
                return installDir + File.separator;
            case "getCurrentVersion":
                return BuildInfo.getVersionString();
            case "getUserAgent":
                return "Forge/" + BuildInfo.getVersionString() + " (launcher)";
            case "isGuiThread":
                return SwingUtilities.isEventDispatchThread();
            case "invokeInEdtLater":
                SwingUtilities.invokeLater((Runnable) args[0]);
                return null;
            case "preventSystemSleep":
                OperatingSystem.preventSystemSleep((boolean) args[0]);
                return null;
            case "clearImageCache":
                return null; // asked for after an overwrite run; this tab draws no card images
            default:
                throw new UnsupportedOperationException(method.getName());
        }
    }

    private static Set<PaperCard> cardsInDecks() {
        Set<PaperCard> cards = new HashSet<>();
        for (Iterable<DeckProxy> decks : List.of(DeckProxy.getAllConstructedDecks(), DeckProxy.getAllCommanderDecks(),
                DeckProxy.getAllOathbreakerDecks(), DeckProxy.getAllBrawlDecks(), DeckProxy.getAllTinyLeadersDecks())) {
            for (DeckProxy deck : decks) {
                // the printing the card database lists, which is never foil
                deck.getDeck().getAllCardsInASinglePool(true, true)
                        .forEach(entry -> cards.add(entry.getKey().getUnFoiled().copyWithoutFlags()));
            }
        }
        return cards;
    }

    private void choose(Choice choice) {
        if (choice == chosen) {
            return;
        }
        if (choice == OTHER_FORMATS) {
            pick("Other formats", "format", otherFormats(), GameFormat::getName,
                    formats -> IterableUtil.or(formats.stream().map(GameFormat::getFilterRules).toList()),
                    formats -> edition -> formats.stream().anyMatch(format -> format.isSetLegal(edition.getCode())));
        } else if (choice == CHOOSE_SETS) {
            pick("Choose sets", "set", sets(), CardEdition::toString,
                    sets -> new GameFormat(null, sets.stream().map(CardEdition::getCode).toList(), null).getFilterPrinted(),
                    sets -> sets::contains);
        } else {
            chosen = choice;
            recount(Map.of(), null);
        }
    }

    private <T> void pick(String title, String noun, Map<String, List<T>> groups, Function<T, String> name,
                          Function<List<T>, Predicate<PaperCard>> cards, Function<List<T>, Predicate<CardEdition>> editions) {
        List<T> picks = PickDialog.show(this, title, noun, groups, name);
        if (picks.isEmpty()) {
            choices.setSelectedItem(chosen);
            return;
        }
        if (picked != null) {
            choices.removeItem(picked);
        }
        picked = new Choice(picks.size() == 1 ? name.apply(picks.get(0)) : number(picks.size()) + " " + noun + "s",
                cards.apply(picks), editions.apply(picks));
        choices.insertItemAt(picked, choices.getItemCount() - 2);
        choices.setSelectedItem(picked);
    }

    /** The formats the main list leaves out. */
    private static Map<String, List<GameFormat>> otherFormats() {
        Map<String, List<GameFormat>> groups = new TreeMap<>();
        for (GameFormat format : FModel.getFormats().getOrderedList()) {
            if (format.getFormatType() == FormatType.ARCHIVED || format.getFormatType() == FormatType.DIGITAL) {
                groups.computeIfAbsent(TextUtil.capitalize(format.getFormatSubType().name().toLowerCase()), g -> new ArrayList<>()).add(format);
            }
        }
        return groups;
    }

    private static Map<String, List<CardEdition>> sets() {
        Map<String, List<CardEdition>> groups = new LinkedHashMap<>();
        FModel.getMagicDb().getEditionsTypeMap().forEach((type, sets) -> {
            if (!sets.isEmpty()) {
                groups.put(type.toString(), sets);
            }
        });
        return groups;
    }

    private Predicate<PaperCard> chosenCards() {
        return chosen.cards().and(SFilterUtil.buildTextFilter(search.getText(), false, true, true, true, false));
    }

    /** The chosen editions that have tokens but no cards. A search names cards, so it leaves these out. */
    private Predicate<CardEdition> chosenEditions() {
        return search.getText().isBlank() ? chosen.editions() : edition -> false;
    }

    private void searchChanged() {
        // no download can start from the old count
        counting++;
        count = null;
        failedCards = Map.of();
        refresh();
        searchPause.restart();
    }

    private void begin(Task next, String text) {
        task = next;
        cancelled = false;
        status.accept(text);
        refresh();
    }

    private void end() {
        task = Task.NONE;
        status.accept(null);
        refresh();
    }

    private void recount(Map<String, Failure> failed, String error) {
        int current = ++counting;
        Predicate<PaperCard> cards = chosenCards();
        Predicate<CardEdition> editions = chosenEditions();
        boolean tokens = includeTokens.isSelected();
        failedCards = failed;
        saveError = error;
        count = null;
        refresh();
        worker.execute(() -> {
            if (current != counting) {
                return;
            }
            try {
                Count counted = GuiDownloadFilteredCardImages.count(cards, editions, tokens);
                SwingUtilities.invokeLater(() -> {
                    if (current == counting) {
                        count = counted;
                        refresh();
                    }
                });
            } catch (RuntimeException | Error e) {
                e.printStackTrace();
                SwingUtilities.invokeLater(() -> savedText.setText("Could not count the images: " + LauncherFrame.rootMessage(e)));
            }
        });
    }

    private void downloadIndex() {
        begin(Task.INDEX, "Downloading the image index");
        worker.execute(() -> {
            int sets = -1;
            try {
                sets = ScryfallBulkDataSync.sync(language,
                        (message, fraction) -> SwingUtilities.invokeLater(() -> showIndexProgress(fraction)), () -> cancelled);
            } catch (RuntimeException | Error e) {
                e.printStackTrace();
            }
            boolean failed = sets < 0 && !cancelled;
            long updated = CdnUuidCache.lastBulkSync(language);
            SwingUtilities.invokeLater(() -> {
                indexUpdated = updated;
                indexFailed = failed;
                end();
            });
        });
    }

    /** Asks for Forge to be closed first, since a running client writes its own preferences back. */
    private boolean savePreference(FPref pref, String value) {
        if (LauncherFrame.warnIfClientRunning(this, installDir)) {
            return false;
        }
        FModel.getPreferences().setPref(pref, value);
        // read again from the file, since the loaded preferences hold changes meant only for this tab
        ForgePreferences file = new ForgePreferences();
        file.setPref(pref, value);
        file.save();
        return true;
    }

    private void showIndexOptions(JButton cog) {
        JDialog options = new JDialog(SwingUtilities.getWindowAncestor(this));
        options.setUndecorated(true);

        Map<String, String> languages = ForgeConstants.getScryfallCardLanguageMapping();
        JComboBox<String> names = new JComboBox<>(languages.keySet().toArray(String[]::new));
        names.setMaximumRowCount(names.getItemCount());
        names.setSelectedItem(languageName(language));
        names.addActionListener(e -> {
            String chosenLanguage = languages.get((String) names.getSelectedItem());
            if (!chosenLanguage.equals(language) && savePreference(FPref.UI_CARD_DOWNLOAD_LANG, chosenLanguage)) {
                language = chosenLanguage;
                indexUpdated = CdnUuidCache.lastBulkSync(language);
                indexFailed = false;
                refresh();
            }
        });
        JCheckBox prefer = new JCheckBox("Prefer my language for unique cards",
                FModel.getPreferences().getPrefBoolean(FPref.UI_PREFER_LANG_FOR_UNIQUE_CARDS));
        prefer.setOpaque(false);
        prefer.setBorder(BorderFactory.createEmptyBorder());
        prefer.setToolTipText("When showing only unique cards, prefer a printing in your card image language.");
        prefer.addActionListener(e -> {
            if (!savePreference(FPref.UI_PREFER_LANG_FOR_UNIQUE_CARDS, String.valueOf(prefer.isSelected()))) {
                prefer.setSelected(!prefer.isSelected());
            }
        });
        JButton clear = new JButton("Clear the image index");
        clear.setEnabled(CdnUuidCache.hasAnyCachedSets());
        clear.addActionListener(e -> {
            options.dispose();
            clearIndex();
        });

        JPanel languageRow = LauncherFrame.clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        languageRow.add(new JLabel("Language"));
        languageRow.add(Box.createHorizontalStrut(14));
        languageRow.add(names);
        JPanel clearRow = LauncherFrame.clear(new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0)));
        clearRow.add(clear);
        JPanel content = new JPanel(new BorderLayout(0, 8));
        content.setBackground(Color.WHITE);
        content.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(Color.GRAY),
                BorderFactory.createEmptyBorder(12, 14, 12, 14)));
        content.add(languageRow, BorderLayout.NORTH);
        content.add(prefer, BorderLayout.CENTER);
        content.add(clearRow, BorderLayout.SOUTH);
        options.setContentPane(content);
        options.getRootPane().registerKeyboardAction(e -> options.dispose(), KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);
        options.addWindowFocusListener(new WindowAdapter() {
            @Override
            public void windowLostFocus(WindowEvent e) {
                options.dispose();
            }
        });
        options.pack();
        Point corner = cog.getLocationOnScreen();
        options.setLocation(corner.x + cog.getWidth() - options.getWidth(), corner.y + cog.getHeight() + 4);
        options.setVisible(true);
    }

    private static String languageName(String code) {
        return ForgeConstants.getScryfallCardLanguageMapping().entrySet().stream()
                .filter(e -> e.getValue().equals(code)).map(Map.Entry::getKey).findFirst().orElse("English");
    }

    private void clearIndex() {
        if (JOptionPane.showConfirmDialog(this, "This will delete the image index. Saved images are kept.\n\nClear the image index?",
                "Clear the image index", JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE) != JOptionPane.YES_OPTION) {
            return;
        }
        CdnUuidCache.clearCache();
        indexUpdated = 0;
        indexFailed = false;
        refresh();
    }

    private void showIndexProgress(double fraction) {
        indexBar.setIndeterminate(fraction < 0);
        if (fraction >= 0) {
            int percent = (int) (fraction * 100);
            indexBar.setValue(percent);
            indexText.setText(percent + "%");
            status.accept("Downloading the image index, " + percent + "%");
        }
    }

    private void saveImages() {
        download = new GuiDownloadFilteredCardImages(chosenCards(), chosenEditions(), includeTokens.isSelected(), overwrite.isSelected()) {
            @Override
            protected void reportStatus(String message) {
                SwingUtilities.invokeLater(() -> detail.setText(message));
            }
        };
        // an overwrite run downloads the saved images again, so its bar starts from none
        Count before = overwrite.isSelected() ? new Count(count.total(), 0) : count;
        failedCards = Map.of();
        begin(Task.IMAGES, "Saving card images");
        detail.setText("Finding what to download");
        worker.execute(() -> {
            String error = null;
            try {
                download.run(new SaveProgress(before));
            } catch (Exception | Error e) {
                e.printStackTrace();
                error = LauncherFrame.rootMessage(e);
            }
            String stopped = error;
            // a large download fetches the index itself
            long updated = CdnUuidCache.lastBulkSync(language);
            SwingUtilities.invokeLater(() -> {
                indexUpdated = updated;
                end();
                recount(cancelled ? Map.of() : download.failedCards(), stopped);
            });
        });
    }

    /** Continues the bar from the images that count as saved when the download starts. */
    private final class SaveProgress implements IProgressBar {
        private final Count before;
        private int maximum;
        private long started;

        SaveProgress(Count before) {
            this.before = before;
        }

        @Override
        public void setValue(int done) {
            int left = maximum - done;
            long minutes = Math.max(1, (System.currentTimeMillis() - started) * left / done / 60_000);
            showSaved(new Count(before.total(), before.saved() + done - download.getFailureCount()));
            detail.setText(number(left) + " to download, " + (minutes < 120 ? minutes + " min" : minutes / 60 + " hours") + " left. You can keep playing.");
            status.accept("Saving card images, " + number(left) + " left");
        }

        @Override
        public void setMaximum(int maximum0) {
            maximum = maximum0;
            started = System.currentTimeMillis();
        }

        @Override
        public int getMaximum() {
            return maximum;
        }

        @Override
        public void setDescription(String text) { }

        @Override
        public void reset() { }

        @Override
        public void setShowETA(boolean show) { }

        @Override
        public void setShowCount(boolean show) { }

        @Override
        public void setPercentMode(boolean percent) { }
    }

    /** Lays the panel out for what is running. Progress only changes the texts and bars, so it never replaces a pressed button. */
    private void refresh() {
        boolean idle = task == Task.NONE;
        boolean hasIndex = indexUpdated > 0;
        refreshIndex(idle, hasIndex);

        choices.setEnabled(idle);
        search.setEnabled(idle);
        includeTokens.setEnabled(idle);
        overwrite.setEnabled(idle);
        failures.setRowCount(0);
        failedCards.forEach((card, failure) -> failures.addRow(new Object[]{card, reason(failure)}));
        failuresBox.setVisible(!failedCards.isEmpty());
        savedButton.removeAll();
        if (task == Task.IMAGES) {
            savedButton.add(button("Cancel", false, true, () -> {
                cancelled = true;
                download.setCancel(true);
            }));
        } else if (count == null) {
            savedBar.setValue(0);
            savedText.setText(task == Task.LOADING ? "Loading cards" : "Counting images");
            detail.setText(" ");
            savedButton.add(button("Download", hasIndex, false, this::saveImages));
        } else {
            showSaved(count);
            int left = overwrite.isSelected() ? count.total() : count.total() - count.saved();
            detail.setText(saveError != null ? "Could not download the images: " + saveError
                    : left == 0 ? " " : failedCards.isEmpty() ? number(left) + " to download, about " + size(left)
                    : "Could not download " + (failedCards.size() == 1 ? "1 image" : number(failedCards.size()) + " images"));
            if (left > 0) {
                savedButton.add(button("Download", hasIndex, idle, this::saveImages));
            }
        }
        revalidate();
        repaint();
    }

    private void refreshIndex(boolean idle, boolean hasIndex) {
        boolean ready = hasIndex && task != Task.INDEX;
        index.setBackground(ready ? Color.WHITE : LauncherFrame.UPDATE_BACKGROUND);
        index.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ready ? LauncherFrame.LINE : LauncherFrame.UPDATE_LINE, 1, true),
                BorderFactory.createEmptyBorder(16, 16, 16, 16)));
        indexText.setForeground(ready ? UIManager.getColor("Label.disabledForeground") : LauncherFrame.UPDATE_TEXT);
        index.removeAll();
        index.add(new JLabel(new IndexIcon(ready)), BorderLayout.WEST);
        JPanel action = LauncherFrame.clear(new JPanel(new GridBagLayout()));
        index.add(action, BorderLayout.EAST);
        if (task == Task.INDEX) {
            indexText.setText(" ");
            index.add(column(heading("Downloading the image index"), indexText, indexBar), BorderLayout.CENTER);
            action.add(button("Cancel", false, true, () -> cancelled = true));
        } else if (hasIndex) {
            indexText.setText("<html>" + (indexFailed ? "The image index did not download." : "Images download directly from Scryfall's servers with no rate limit.")
                    + "<br>Updated " + DateFormat.getDateInstance().format(new Date(indexUpdated)) + ".</html>");
            index.add(column(heading("Image index is ready"), indexText), BorderLayout.CENTER);
            action.add(button("Update", false, idle, this::downloadIndex));
        } else if (!"en".equals(language)) {
            indexText.setText(indexFailed ? "The image index did not download." : "The index for languages other than English is larger.");
            index.add(column(heading("Download the " + languageName(language) + " image index"), indexText), BorderLayout.CENTER);
        } else {
            indexText.setText(indexFailed
                    ? "<html>The image index did not download.<br>Images still come through Scryfall's rate-limited API.</html>"
                    : "<html>Without it images download through Scryfall's<br>rate-limited API. The index removes the limit.</html>");
            index.add(column(heading("Download the image index first"), indexText), BorderLayout.CENTER);
        }
        if (!hasIndex && task != Task.INDEX) {
            action.add(button("Download (" + ScryfallBulkDataSync.approxSizeLabel(language) + ")", true, idle, this::downloadIndex));
        }
        if (task != Task.INDEX) {
            JButton cog = new JButton(new LauncherFrame.CogIcon(16));
            cog.setToolTipText("Image index options");
            cog.getAccessibleContext().setAccessibleName("Image index options");
            int height = action.getComponent(0).getPreferredSize().height;
            cog.setPreferredSize(new Dimension(height, height));
            cog.setEnabled(idle);
            cog.addActionListener(e -> showIndexOptions(cog));
            action.add(Box.createHorizontalStrut(8));
            action.add(cog);
        }
    }

    private void showSaved(Count images) {
        savedBar.setMaximum(Math.max(1, images.total()));
        savedBar.setValue(images.saved());
        savedText.setText(images.total() == 0 ? "No cards"
                : images.saved() == images.total() ? "All " + number(images.total()) + " images saved"
                : number(images.saved()) + " of " + number(images.total()) + " images saved");
    }

    private JTable failuresTable() {
        JTable table = new JTable(failures);
        table.setRowHeight(table.getRowHeight() + 6);
        table.setShowGrid(false);
        table.setIntercellSpacing(new Dimension(0, 0));
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        table.setEnabled(false);
        table.getColumnModel().getColumn(0).setPreferredWidth(420);
        table.getColumnModel().getColumn(1).setPreferredWidth(130);
        table.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable t, Object value, boolean selected, boolean focus, int row, int col) {
                super.getTableCellRendererComponent(t, value, false, false, row, col);
                setEnabled(true);
                setBorder(BorderFactory.createEmptyBorder(0, 5, 0, 5));
                setBackground(LauncherFrame.rowBackground(row));
                return this;
            }
        });
        return table;
    }

    /** Draws a line above the entries that open a dialog. */
    private static ListCellRenderer<Choice> separatePickers(ListCellRenderer<? super Choice> renderer) {
        Border plain = ((JComponent) renderer).getBorder();
        Border line = BorderFactory.createMatteBorder(1, 0, 0, 0, LauncherFrame.LINE);
        return (list, choice, row, selected, focus) -> {
            JComponent cell = (JComponent) renderer.getListCellRendererComponent(list, choice, row, selected, focus);
            cell.setBorder(choice == OTHER_FORMATS && row >= 0 ? BorderFactory.createCompoundBorder(line, plain) : plain);
            return cell;
        };
    }

    private static String reason(Failure failure) {
        return switch (failure) {
            case NOT_FOUND -> "Not found";
            case RATE_LIMITED -> "Rate limited";
            case SERVER_ERROR -> "Server error";
            case NO_CONNECTION -> "No connection";
            case OTHER -> "Not saved";
        };
    }

    private static String number(long n) {
        return NumberFormat.getIntegerInstance().format(n);
    }

    private static String size(int images) {
        double megabytes = images * MB_PER_IMAGE;
        return megabytes < 1000 ? Math.max(1, Math.round(megabytes)) + " MB" : String.format("%.1f GB", megabytes / 1000);
    }

    private static JButton button(String text, boolean accent, boolean enabled, Runnable action) {
        JButton button = accent ? LauncherFrame.accentButton(text) : new JButton(text);
        button.setEnabled(enabled);
        button.addActionListener(e -> {
            button.setEnabled(false);
            action.run();
        });
        return button;
    }

    private static void option(JCheckBox box, String tip) {
        box.setOpaque(false);
        box.setBorder(BorderFactory.createEmptyBorder());
        box.setToolTipText(tip);
        box.setEnabled(false);
    }

    private static JLabel heading(String text) {
        JLabel label = new JLabel(text);
        label.setFont(label.getFont().deriveFont(Font.BOLD, label.getFont().getSize2D() + 2));
        return label;
    }

    private static JPanel column(JComponent... parts) {
        JPanel column = LauncherFrame.clear(new JPanel());
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        for (JComponent part : parts) {
            if (column.getComponentCount() > 0) {
                column.add(Box.createVerticalStrut(3));
            }
            part.setAlignmentX(LEFT_ALIGNMENT);
            // stretched, since a bold label measures a pixel short of what it draws
            part.setMaximumSize(new Dimension(Integer.MAX_VALUE, part.getPreferredSize().height));
            column.add(part);
        }
        return column;
    }

    /** The install steps' tick once there is an index, else a download arrow. */
    private record IndexIcon(boolean ready) implements Icon {
        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g2.translate(x, y);
            if (ready) {
                g2.scale(getIconWidth() / 16.0, getIconHeight() / 16.0);
                new StepIcon(State.DONE).paintIcon(c, g2, 0, 0);
            } else {
                Ellipse2D circle = new Ellipse2D.Double(1, 1, 28, 28);
                g2.setColor(Color.WHITE);
                g2.fill(circle);
                g2.setColor(LauncherFrame.ACCENT);
                g2.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(circle);
                Path2D arrow = new Path2D.Double();
                arrow.moveTo(15, 8.5);
                arrow.lineTo(15, 20.5);
                arrow.moveTo(10, 15.5);
                arrow.lineTo(15, 20.5);
                arrow.lineTo(20, 15.5);
                g2.draw(arrow);
            }
            g2.dispose();
        }

        @Override
        public int getIconWidth() {
            return 30;
        }

        @Override
        public int getIconHeight() {
            return 30;
        }
    }
}
