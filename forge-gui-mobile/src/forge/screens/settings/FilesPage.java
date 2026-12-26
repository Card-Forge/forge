package forge.screens.settings;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.badlogic.gdx.files.FileHandle;
import com.google.common.collect.ImmutableList;
import forge.StaticData;
import forge.gui.FThreads;
import forge.gui.GuiBase;
import forge.gui.download.*;
import forge.screens.LoadingOverlay;
import forge.util.ZipUtil;
import org.apache.commons.lang3.StringUtils;

import com.badlogic.gdx.utils.Align;

import forge.Forge;
import forge.Graphics;
import forge.assets.FSkinColor;
import forge.assets.FSkinFont;
import forge.assets.FSkinImage;
import forge.localinstance.properties.ForgeConstants;
import forge.localinstance.properties.ForgeProfileProperties;
import forge.screens.TabPageScreen.TabPage;
import forge.toolbox.FFileChooser;
import forge.toolbox.FFileChooser.ChoiceType;
import forge.toolbox.FGroupList;
import forge.toolbox.FList;
import forge.toolbox.FOptionPane;
import forge.toolbox.GuiChoose;
import forge.util.FileUtil;
import forge.util.LogExporter;
import org.apache.commons.lang3.tuple.Pair;

public class FilesPage extends TabPage<SettingsScreen> {
    private final FGroupList<FilesItem> lstItems = add(new FGroupList<>());
    private static final AtomicBoolean auditRunning = new AtomicBoolean(false);

    protected FilesPage() {
        super(Forge.getLocalizer().getMessage("lblFiles"), Forge.hdbuttons ? FSkinImage.HDOPEN : FSkinImage.OPEN);

        lstItems.setListItemRenderer(new FilesItemRenderer());

        lstItems.addGroup(Forge.getLocalizer().getMessage("lblDataManagement"));
        lstItems.addGroup(Forge.getLocalizer().getMessage("lblCardAudit"));
        lstItems.addGroup(Forge.getLocalizer().getMessage("ContentDownloaders"));
        lstItems.addGroup(Forge.getLocalizer().getMessage("lblStorageLocations"));

        //Backup and Restore
        lstItems.addItem(new Extra(Forge.getLocalizer().getMessage("lblBackupRestore"), Forge.getLocalizer().getMessage("lblBackupRestoreDescription")) {
            @Override
            public void select() {
                FOptionPane.showOptionDialog(Forge.getLocalizer().getMessage("lblPlsSelectActions"), "", FOptionPane.QUESTION_ICON, ImmutableList.of(Forge.getLocalizer().getMessage("lblBackup"), Forge.getLocalizer().getMessage("lblRestore"), Forge.getLocalizer().getMessage("lblCancel")), 2, result -> {
                switch (result) {
                    case 0:
                        FThreads.invokeInEdtLater(() -> LoadingOverlay.show(Forge.getLocalizer().getMessage("lblBackupMsg"), true, () -> {
                            File source = new FileHandle(ForgeProfileProperties.getUserDir()).file();
                            File target = new FileHandle(Forge.getDeviceAdapter().getDownloadsDir()).file();
                            try {
                                String name = ZipUtil.backupClsFile;
                                try {
                                    ZipUtil.zip(source, target, name);
                                } catch (IOException e) {
                                    if (!Forge.getDeviceAdapter().useSystemFilePicker())
                                        throw e;
                                    //scoped storage won't overwrite a backup left by another install
                                    name = ZipUtil.newClsBackupName();
                                    ZipUtil.zip(source, target, name, true);
                                }
                                FOptionPane.showMessageDialog(Forge.getLocalizer().getMessage("lblSuccess") + "\n" + target.getAbsolutePath() + File.separator + name, Forge.getLocalizer().getMessage("lblBackup"), FOptionPane.INFORMATION_ICON);
                            } catch (IOException e) {
                                FOptionPane.showMessageDialog(e.toString(), Forge.getLocalizer().getMessage("lblError"), FOptionPane.ERROR_ICON);
                             }
                        }));
                        break;
                    case 1:
                        restoreClassicBackup();
                        break;
                    default:
                        break;
                }
                });
            }
        }, 0);
        lstItems.addItem(new Extra(Forge.getLocalizer().getMessage("lblExportLogs"), Forge.getLocalizer().getMessage("lblExportLogsDescription")) {
            @Override
            public void select() {
                exportLogs();
            }
        }, 0);
        //Auditer
        lstItems.addItem(new Extra(Forge.getLocalizer().getMessage("btnListImageData"), Forge.getLocalizer().getMessage("lblListImageData")) {
            @Override
            public void select() {
                if (!auditRunning.compareAndSet(false, true)) {
                    return; //an audit is already in flight - ignore this click instead of starting another one
                }
                FThreads.invokeInEdtLater(() -> {
                    final String baseCaption = Forge.getLocalizer().getMessage("lblProcessingCards");
                    LoadingOverlay.runBackgroundTask(baseCaption, true, loader -> {
                        try {
                            StringBuffer nifSB = new StringBuffer();
                            StringBuffer cniSB = new StringBuffer();

                            Pair<Integer, Integer> totalAudit = StaticData.instance().audit(nifSB, cniSB, percent ->
                                    FThreads.invokeInEdtLater(() -> loader.setCaption(baseCaption + " " + percent + "%"))
                            );

                            String msg = nifSB.toString();
                            String title = "Missing images: " + totalAudit.getLeft() + "\nUnimplemented cards: " + totalAudit.getRight();
                            FThreads.invokeInEdtLater(() -> FOptionPane.showOptionDialog(msg, title, FOptionPane.INFORMATION_ICON, ImmutableList.of(Forge.getLocalizer().getMessage("lblCopy"), Forge.getLocalizer().getMessage("lblClose")), -1, result -> {
                                if (result == 0) Forge.getClipboard().setContents(msg);
                            }));
                        } finally {
                            auditRunning.set(false); //always release, even if audit() throws
                        }
                    });
                });
            }
        }, 1);
        //content downloaders
//        lstItems.addItem(new ContentDownloader(Forge.getLocalizer().getMessage("btnDownloadPics"),
//                Forge.getLocalizer().getMessage("lblDownloadPics")) {
//            @Override
//            protected GuiDownloadService createService() {
//                return new GuiDownloadPicturesLQ();
//            }
//        }, 2);
//        lstItems.addItem(new ContentDownloader(Forge.getLocalizer().getMessage("btnDownloadSetPics"),
//                Forge.getLocalizer().getMessage("lblDownloadSetPics")) {
//            @Override
//            protected GuiDownloadService createService() {
//                return new GuiDownloadSetPicturesLQ();
//            }
//        }, 2);
        lstItems.addItem(new ContentDownloader(Forge.getLocalizer().getMessage("btnDownloadQuestImages"),
                Forge.getLocalizer().getMessage("lblDownloadQuestImages")) {
            @Override
            protected GuiDownloadService createService() {
                return new GuiDownloadQuestImages();
            }
        }, 2);
//        lstItems.addItem(new ContentDownloader(Forge.getLocalizer().getMessage("btnDownloadAchievementImages"),
//                Forge.getLocalizer().getMessage("lblDownloadAchievementImages")) {
//            @Override
//            protected GuiDownloadService createService() {
//                return new GuiDownloadAchievementImages();
//            }
//        }, 2);
        lstItems.addItem(new ContentDownloader(Forge.getLocalizer().getMessage("btnDownloadPrices"),
                Forge.getLocalizer().getMessage("lblDownloadPrices")) {
            @Override
            protected GuiDownloadService createService() {
                return new GuiDownloadPrices();
            }
        }, 2);
        lstItems.addItem(new ContentDownloader(Forge.getLocalizer().getMessage("btnDownloadSkins"),
                Forge.getLocalizer().getMessage("lblDownloadSkins")) {
            @Override
            protected GuiDownloadService createService() {
                return new GuiDownloadSkins();
            }
            @Override
            protected void finishCallback() {
                SettingsScreen.getSettingsScreen().getSettingsPage().refreshSkinsList();
            }
        }, 2);
        lstItems.addItem(new Extra(Forge.getLocalizer().getMessage("btnDownloadCardImages"),
                Forge.getLocalizer().getMessage("lblDownloadCardImages")) {
            @Override
            public void select() {
                Forge.openScreen(new CardImageBrowserScreen());
            }
        }, 2);
        lstItems.addItem(new OptionContentDownloader(Forge.getLocalizer().getMessage("btnDownloadCJKFonts"),
                Forge.getLocalizer().getMessage("lblDownloadCJKFonts"),
                Forge.getLocalizer().getMessage("lblDownloadCJKFontPrompt")) {
            @Override
            protected Map<String, String> getCategories() {
                // read CJK font list
                Map<String, String> categories = new TreeMap<>();
                List<String> lines = FileUtil.readFile(ForgeConstants.CJK_FONTS_LIST_FILE);
                List<String> options = new ArrayList<>();
                for (String line : lines) {
                    int idx = line.indexOf('|');
                    if (idx != -1) {
                        String name = line.substring(0, idx).trim();
                        String url = line.substring(idx + 1).trim();
                        categories.put(name, url);
                        options.add(name);
                    }
                }
                return categories;
            }
            @Override
            protected void finishCallback() {
                SettingsScreen.getSettingsScreen().getSettingsPage().refreshCJKFontsList();
            }
        }, 2);
        //storage locations
        final StorageOption cardPicsOption = new StorageOption(Forge.getLocalizer().getMessage("lblCardPicsLocation"), ForgeProfileProperties.getCardPicsDir()) {
            @Override
            protected void onDirectoryChanged(String newDir) {
                ForgeProfileProperties.setCardPicsDir(newDir);
            }
        };
        final StorageOption decksOption = new StorageOption(Forge.getLocalizer().getMessage("lblDecksLocation"), ForgeProfileProperties.getDecksDir()) {
            @Override
            protected void onDirectoryChanged(String newDir) {
                ForgeProfileProperties.setDecksDir(newDir);
            }
        };
        if (!GuiBase.isUsingAppDirectory()) {
            lstItems.addItem(new StorageOption(Forge.getLocalizer().getMessage("lblDataLocation"), ForgeProfileProperties.getUserDir()) {
                @Override
                protected void onDirectoryChanged(String newDir) {
                    ForgeProfileProperties.setUserDir(newDir);

                    //ensure decks option is updated if needed
                    decksOption.updateDir(ForgeProfileProperties.getDecksDir());
                }
            }, 3);
            lstItems.addItem(new StorageOption(Forge.getLocalizer().getMessage("lblImageCacheLocation"), ForgeProfileProperties.getCacheDir()) {
                @Override
                protected void onDirectoryChanged(String newDir) {
                    ForgeProfileProperties.setCacheDir(newDir);

                    //ensure card pics option is updated if needed
                    cardPicsOption.updateDir(ForgeProfileProperties.getCardPicsDir());
                }
            }, 3);
            lstItems.addItem(cardPicsOption, 2);
            lstItems.addItem(decksOption, 2);
        }
    }

    @Override
    protected void doLayout(float width, float height) {
        lstItems.setBounds(0, 0, width, height);
    }

    private void restoreClassicBackup() {
        if (!Forge.getDeviceAdapter().useSystemFilePicker()) {
            unzipClassicBackup(new FileHandle(Forge.getDeviceAdapter().getDownloadsDir() + ZipUtil.backupClsFile).file());
            return;
        }
        Forge.getDeviceAdapter().pickFile(ZipUtil.backupClsFile, source -> {
            if (ZipUtil.isBackupOf(source, new File(ForgeProfileProperties.getUserDir()).getName())) {
                unzipClassicBackup(source);
            } else {
                FOptionPane.showMessageDialog(Forge.getLocalizer().getMessageorUseDefault("lblCorruptedBackupError", "Corrupted Backup!"), Forge.getLocalizer().getMessage("lblError"), FOptionPane.ERROR_ICON);
            }
        });
    }

    private void unzipClassicBackup(File source) {
        FThreads.invokeInEdtLater(() -> LoadingOverlay.show(Forge.getLocalizer().getMessage("lblRestoreMsg"), true, () -> {
            File target = new FileHandle(ForgeProfileProperties.getUserDir()).file().getParentFile();
            try {
                String msg = ZipUtil.unzip(source, target);
                FOptionPane.showMessageDialog(Forge.getLocalizer().getMessage("lblSuccess") + "\n" + msg, Forge.getLocalizer().getMessage("lblRestore"), FOptionPane.INFORMATION_ICON);
            } catch (IOException e) {
                FOptionPane.showMessageDialog(e.toString(), Forge.getLocalizer().getMessage("lblError"), FOptionPane.ERROR_ICON);
            }
        }));
    }

    private void exportLogs() {
        final String dialogTitle = Forge.getLocalizer().getMessage("lblExportLogs");
        FThreads.invokeInEdtLater(() -> LoadingOverlay.show(Forge.getLocalizer().getMessage("lblExporting"), true, () -> {
            try {
                File downloads = new FileHandle(Forge.getDeviceAdapter().getDownloadsDir()).file();
                File zipFile = LogExporter.exportLogs(downloads);
                if (zipFile == null) {
                    FOptionPane.showMessageDialog(Forge.getLocalizer().getMessage("lblNoLogFilesFound"), dialogTitle, FOptionPane.INFORMATION_ICON);
                    return;
                }
                FOptionPane.showMessageDialog(Forge.getLocalizer().getMessage("lblSuccess") + "\n" + zipFile.getAbsolutePath(), dialogTitle, FOptionPane.INFORMATION_ICON);
            } catch (IOException e) {
                FOptionPane.showMessageDialog(e.toString(), Forge.getLocalizer().getMessage("lblError"), FOptionPane.ERROR_ICON);
            }
        }));
    }

    private abstract class FilesItem {
        protected String label;
        protected String description;

        FilesItem(String label0, String description0) {
            label = label0;
            description = description0;
        }

        public abstract void select();
    }

    private static class FilesItemRenderer extends FList.ListItemRenderer<FilesItem> {
        @Override
        public float getItemHeight() {
            return SettingsScreen.SETTING_HEIGHT;
        }

        @Override
        public boolean tap(Integer index, FilesItem value, float x, float y, int count) {
            value.select();
            return true;
        }

        @Override
        public void drawValue(Graphics g, Integer index, FilesItem value, FSkinFont font, FSkinColor foreColor, FSkinColor backColor, boolean pressed, float x, float y, float w, float h) {
            float offset = SettingsScreen.getInsets(w) - FList.PADDING; //increase padding for settings items
            x += offset;
            y += offset;
            w -= 2 * offset;
            h -= 2 * offset;

            float totalHeight = h;
            h = font.getMultiLineBounds(value.label).height + SettingsScreen.SETTING_PADDING;

            g.drawText(value.label, font, foreColor, x, y, w, h, false, Align.left, false);
            h += SettingsScreen.SETTING_PADDING;
            g.drawText(value.description, SettingsScreen.DESC_FONT, SettingsScreen.DESC_COLOR, x, y + h, w, totalHeight - h + SettingsScreen.getInsets(w), true, Align.left, false);
        }
    }
    private abstract class Extra extends FilesItem {
        Extra(String label0, String description0) {
            super(label0, description0);
        }

        @Override
        public void select() {

        }

        protected void finishCallback() {
        }
    }
    private abstract class ContentDownloader extends FilesItem {
        ContentDownloader(String label0, String description0) {
            super(label0, description0);
        }

        @Override
        public void select() {
            new GuiDownloader(createService(), finished -> {
                if (finished) {
                    finishCallback();
                }
            }).show();
        }
        protected abstract GuiDownloadService createService();

        protected void finishCallback() {
        }
    }

    private abstract class OptionContentDownloader extends FilesItem {
        private final String prompt;

        OptionContentDownloader(String label0, String description0, String propmt0) {
            super(label0, description0);
            prompt = propmt0;
        }

        @Override
        public void select() {
            final Map<String, String> categories = getCategories();
            GuiChoose.one(prompt, categories.keySet(), result -> {
                final String url = categories.get(result);
                final String name = url.substring(url.lastIndexOf("/") + 2);
                new GuiDownloader(new GuiDownloadZipService(name, name, url, ForgeConstants.FONTS_DIR, null, null), finished -> {
                    if (finished) {
                        finishCallback();
                    }
                }).show();
            });
        }
        protected abstract Map<String, String> getCategories();

        protected void finishCallback() {
        }
    }

    private abstract class StorageOption extends FilesItem {
        StorageOption(String name0, String dir0) {
            super(name0, dir0);
        }

        private void updateDir(String dir0) {
            description = dir0;
        }

        @Override
        public void select() {
            FFileChooser.show(Forge.getLocalizer().getMessage("lblSelect").replace("%s", label), ChoiceType.GetDirectory, description, result -> {
                if (StringUtils.isEmpty(result) || description.equals(result)) { return; }
                updateDir(result);
                onDirectoryChanged(result);
                FOptionPane.showMessageDialog(Forge.getLocalizer().getMessage("lblRestartForgeMoveFilesNewLocation"), Forge.getLocalizer().getMessage("lblRestartRequired"), FOptionPane.INFORMATION_ICON);
            });
        }
        protected abstract void onDirectoryChanged(String newDir);
    }
}
