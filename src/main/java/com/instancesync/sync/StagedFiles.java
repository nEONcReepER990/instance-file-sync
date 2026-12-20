package com.instancesync.sync;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Lists files staged in {@code <instance>/.instance-sync} and copies them into the instance.
 */
public final class StagedFiles {
    private StagedFiles() {
    }

    public record StagedEntry(String relativePath, long size, boolean isNew) {
    }

    public static List<StagedEntry> listStaged(Path instanceDir) throws IOException {
        Path root = instanceDir.toAbsolutePath().normalize();
        Path stagingRoot = LogManager.getStagingDir(root);
        List<StagedEntry> result = new ArrayList<>();
        if (!Files.isDirectory(stagingRoot)) {
            return result;
        }
        try (Stream<Path> walk = Files.walk(stagingRoot)) {
            for (Path file : walk.filter(Files::isRegularFile).toList()) {
                if (Files.isSymbolicLink(file)) {
                    continue;
                }
                String rel = PathFilter.normalizeRelativePath(stagingRoot.relativize(file).toString());
                if (!PathFilter.isSafeRelativePath(rel) || rel.equals("logs") || rel.startsWith("logs/")
                        || rel.endsWith(".tmp")) {
                    continue;
                }
                result.add(new StagedEntry(rel, Files.size(file), !Files.exists(root.resolve(rel))));
            }
        }
        result.sort(Comparator.comparing(StagedEntry::relativePath));
        return result;
    }

    /**
     * Copies a staged file into the instance, backs up the old local file first if it exists,
     * and removes the staged file and its empty parent folders.
     */
    public static void applyStaged(Path instanceDir, String relativePath, int maxBackupsPerFile) throws IOException {
        String norm = PathFilter.normalizeRelativePath(relativePath);
        if (!PathFilter.isSafeRelativePath(norm) || norm.equals("logs") || norm.startsWith("logs/")) {
            throw new IOException("Unsafe staged path: " + relativePath);
        }
        Path root = instanceDir.toAbsolutePath().normalize();
        Path stagingRoot = LogManager.getStagingDir(root);
        Path source = stagingRoot.resolve(norm).normalize();
        if (!source.startsWith(stagingRoot) || source.equals(stagingRoot) || !Files.isRegularFile(source)) {
            throw new IOException("Staged file not found: " + norm);
        }
        Path target = PathFilter.resolveSafePath(root, norm);
        if (Files.exists(target)) {
            BackupManager.backupFile(root, norm, maxBackupsPerFile);
        }
        Files.createDirectories(target.getParent());
        Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.COPY_ATTRIBUTES);
        Files.deleteIfExists(source);
        deleteEmptyParents(source.getParent(), stagingRoot);
    }

    private static void deleteEmptyParents(Path dir, Path stagingRoot) throws IOException {
        Path current = dir;
        while (current != null && current.startsWith(stagingRoot) && !current.equals(stagingRoot)) {
            if (!Files.isDirectory(current)) {
                break;
            }
            try (Stream<Path> children = Files.list(current)) {
                if (children.findAny().isPresent()) {
                    break;
                }
            }
            Files.deleteIfExists(current);
            current = current.getParent();
        }
    }
}
