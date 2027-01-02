package forge.util;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/*
*  https://www.baeldung.com/java-compress-and-uncompress
*/
public class ZipUtil {
    public static String backupAdvFile = "forge.adv";
    public static String backupClsFile = "forge.cls";
    private static boolean isClassic = false;
    public static String newAdvBackupName() {
        return backupAdvFile.replace(".adv", "_" + new SimpleDateFormat("yyMMdd_HHmmss").format(new Date()) + ".adv");
    }
    public static String newClsBackupName() {
        return backupClsFile.replace(".cls", "_" + new SimpleDateFormat("yyMMdd_HHmmss").format(new Date()) + ".cls");
    }
    public static void zip(File source, File dest, String name) throws IOException {
        zip(source, dest, name, backupClsFile.equalsIgnoreCase(name));
    }
    // classic applies the classic-mode backup exclusions, whatever the file is called
    public static void zip(File source, File dest, String name, boolean classic) throws IOException {
        isClassic = classic;
        try(
        FileOutputStream fos = new FileOutputStream(dest.getAbsolutePath() + File.separator + name);
        ZipOutputStream zipOut = new ZipOutputStream(fos)) {
            zipFile(source, source.getName(), zipOut);
        }
    }

    /**
     * Write the given files to a flat zip archive at {@code zipFile}. Each entry uses the
     * source file's basename; no directory structure is preserved. Files that don't exist
     * are skipped silently so callers don't have to pre-filter.
     */
    public static void zipFiles(List<File> files, File zipFile) throws IOException {
        try (FileOutputStream fos = new FileOutputStream(zipFile);
             ZipOutputStream zipOut = new ZipOutputStream(fos)) {
            byte[] buffer = new byte[1024];
            for (File file : files) {
                if (file == null || !file.isFile()) continue;
                try (FileInputStream fis = new FileInputStream(file)) {
                    zipOut.putNextEntry(new ZipEntry(file.getName()));
                    int length;
                    while ((length = fis.read(buffer)) >= 0) {
                        zipOut.write(buffer, 0, length);
                    }
                    zipOut.closeEntry();
                }
            }
        }
    }

    private static void zipFile(File fileToZip, String fileName, ZipOutputStream zipOut) throws IOException {
        if (fileToZip.isHidden()) {
            return;
        }
        //skip loose files like forge.log, etc
        if (fileToZip.isFile() && isClassic && "Forge".equalsIgnoreCase(fileToZip.getParentFile().getName()))
            return;
        if (fileToZip.isDirectory()) {
            //skip adventure since we don't want to overwrite it and adventure has its own backup method
            if (isClassic && "adventure".equalsIgnoreCase(fileToZip.getName()) && "Forge".equalsIgnoreCase(fileToZip.getParentFile().getName()))
                return;
            if (fileName.endsWith("/")) {
                zipOut.putNextEntry(new ZipEntry(fileName));
                zipOut.closeEntry();
            } else {
                zipOut.putNextEntry(new ZipEntry(fileName + "/"));
                zipOut.closeEntry();
            }
            File[] children = fileToZip.listFiles();
            if (children != null) {
                for (File childFile : children) {
                    zipFile(childFile, fileName + "/" + childFile.getName(), zipOut);
                }
            }
            return;
        }
        try (FileInputStream fis = new FileInputStream(fileToZip)) {
            ZipEntry zipEntry = new ZipEntry(fileName);
            zipOut.putNextEntry(zipEntry);
            byte[] bytes = new byte[1024];
            int length;
            while ((length = fis.read(bytes)) >= 0) {
                zipOut.write(bytes, 0, length);
            }
        }
    }

    public static String unzip(File fileZip, File destDir) throws IOException {
        isClassic = backupClsFile.equalsIgnoreCase(fileZip.getName());
        StringBuilder val = new StringBuilder();
        byte[] buffer = new byte[1024];
        try (ZipInputStream zis = new ZipInputStream(Files.newInputStream(fileZip.toPath()))) {
            ZipEntry zipEntry = zis.getNextEntry();
            while (zipEntry != null) {
                File newFile = newFile(destDir, zipEntry);
                if (zipEntry.isDirectory()) {
                    if (!newFile.isDirectory() && !newFile.mkdirs()) {
                        throw new IOException("Failed to create directory " + newFile);
                    }
                    if (isClassic && "Forge".equalsIgnoreCase(newFile.getParentFile().getName()))
                        val.append(" * "). append(newFile.getName()).append("\n");
                } else {
                    // fix for Windows-created archives
                    File parent = newFile.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException("Failed to create directory " + parent);
                    }

                    if (!isClassic)
                        val.append(" * ").append(newFile.getParentFile().getName()).append("\\").append(newFile.getName()).append("\n");
                    // write file content
                    try(FileOutputStream fos = new FileOutputStream(newFile)) {
                        int len;
                        while ((len = zis.read(buffer)) > 0) {
                            fos.write(buffer, 0, len);
                        }
                    }
                }
                zipEntry = zis.getNextEntry();
            }

            zis.closeEntry();
        }
        return val.toString();
    }

    private static File newFile(File destinationDir, ZipEntry zipEntry) throws IOException {
        File destFile = new File(destinationDir, zipEntry.getName());

        String destDirPath = destinationDir.getCanonicalPath();
        String destFilePath = destFile.getCanonicalPath();

        if (!destFilePath.startsWith(destDirPath + File.separator)) {
            throw new IOException("Entry is outside of the target dir: " + zipEntry.getName());
        }

        return destFile;
    }

    // true if file is a readable zip whose entries all stay under the directory rootName
    public static boolean isBackupOf(File file, String rootName) {
        try (ZipFile zipFile = new ZipFile(file)) {
            var entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                String name = entries.nextElement().getName();
                if (!name.startsWith(rootName + "/") || name.contains("/../")) {
                    return false;
                }
            }
            return zipFile.size() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isValidZip(File file) {
        try (ZipFile zipFile = new ZipFile(file)) {
            var entries = zipFile.entries();
            while (entries.hasMoreElements()) {
                entries.nextElement();
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
