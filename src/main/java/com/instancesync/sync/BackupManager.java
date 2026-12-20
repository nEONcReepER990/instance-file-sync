package com.instancesync.sync;

import com.instancesync.config.SyncSettings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Creates local pre-overwrite backups inside {@code <instance>/config/instance-file-sync/backups/}
 * and prunes old snapshots according to {@link SyncSettings#maxBackupsPerFile}.
 */
public final class BackupManager {
    private static final DateTimeFormatter TS_FORMAT =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS").withZone(ZoneOffset.UTC);

    private BackupManager() {
    }

    public record BackupEntry(String timestampDir, String relativePath, Path fullPath, long size) {
    }

    public static Path getBackupsRoot(Path instanceDir) {
        return SyncSettings.getModDataDir(instanceDir).resolve("backups");
    }

    public static Path backupFile(Path instanceDir, String relativePath, int maxBackupsPerFile) throws IOException {
        Path source = PathFilter.resolveSafePath(instanceDir, relativePath);
        if (!Files.exists(source) || Files.isDirectory(source)) {
            return null;
        }
        String timestamp = TS_FORMAT.format(Instant.now());
        Path dest = getBackupsRoot(instanceDir)
                .resolve(timestamp)
                .resolve(PathFilter.normalizeRelativePath(relativePath));
        Files.createDirectories(dest.getParent());
        Files.copy(source, dest, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        pruneOldBackups(instanceDir, relativePath, maxBackupsPerFile);
        return dest;
    }

    public static void pruneOldBackups(Path instanceDir, String relativePath, int maxBackupsPerFile) throws IOException {
        if (maxBackupsPerFile < 1) {
            return;
        }
        Path backupsRoot = getBackupsRoot(instanceDir);
        if (!Files.exists(backupsRoot)) {
            return;
        }
        String normRel = PathFilter.normalizeRelativePath(relativePath);
        List<Path> matching = new ArrayList<>();
        try (Stream<Path> dirs = Files.list(backupsRoot)) {
            for (Path tsDir : dirs.filter(Files::isDirectory).toList()) {
                Path candidate = tsDir.resolve(normRel);
                if (Files.exists(candidate)) {
                    matching.add(candidate);
                }
            }
        }
        matching.sort(Comparator.comparing(p -> p.getNameCount() >= 2 ? backupsRoot.relativize(p).getName(0).toString() : ""));
        int toDelete = matching.size() - maxBackupsPerFile;
        for (int i = 0; i < toDelete; i++) {
            Path oldBackup = matching.get(i);
            Files.deleteIfExists(oldBackup);
            Path parent = oldBackup.getParent();
            if (parent != null && !parent.equals(backupsRoot) && Files.isDirectory(parent)) {
                try (Stream<Path> remaining = Files.list(parent)) {
                    if (remaining.findAny().isEmpty()) {
                        Files.deleteIfExists(parent);
                    }
                }
            }
        }
    }

    public static List<BackupEntry> listBackups(Path instanceDir) throws IOException {
        Path backupsRoot = getBackupsRoot(instanceDir);
        List<BackupEntry> entries = new ArrayList<>();
        if (!Files.exists(backupsRoot)) {
            return entries;
        }
        try (Stream<Path> tsDirs = Files.list(backupsRoot)) {
            List<Path> sortedDirs = tsDirs.filter(Files::isDirectory)
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            for (Path tsDir : sortedDirs) {
                String ts = tsDir.getFileName().toString();
                try (Stream<Path> walk = Files.walk(tsDir)) {
                    for (Path file : walk.filter(Files::isRegularFile).toList()) {
                        String rel = PathFilter.normalizeRelativePath(tsDir.relativize(file).toString());
                        entries.add(new BackupEntry(ts, rel, file, Files.size(file)));
                    }
                }
            }
        }
        return entries;
    }

    public static void restoreBackup(Path instanceDir, BackupEntry entry) throws IOException {
        Path target = PathFilter.resolveSafePath(instanceDir, entry.relativePath());
        Files.createDirectories(target.getParent());
        Files.copy(entry.fullPath(), target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
    }
}
