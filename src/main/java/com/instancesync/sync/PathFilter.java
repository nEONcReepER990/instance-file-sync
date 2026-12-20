package com.instancesync.sync;

import com.instancesync.config.SyncSettings;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.FileSystems;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves included/excluded paths relative to the Minecraft instance root and
 * enforces path-traversal and credential-exclusion safety rules.
 */
public final class PathFilter {
    private static final String MOD_DATA_PREFIX = "config/" + SyncSettings.MOD_CONFIG_DIR_NAME;
    public static final String STAGING_DIR_NAME = ".instance-sync";

    private PathFilter() {
    }

    public record LocalFileInfo(String relativePath, String sha256, long modifiedEpochMs, long size) {
    }

    public static String normalizeRelativePath(String path) {
        String normalized = path.replace('\\', '/').trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        while (normalized.endsWith("/") && normalized.length() > 1) {
            normalized = normalized.substring(0, normalized.length() - 1);
        }
        return normalized;
    }

    public static boolean isSafeRelativePath(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return false;
        }
        String norm = normalizeRelativePath(relativePath);
        if (norm.startsWith("/") || norm.contains(":") || norm.equals("..") || norm.startsWith("../") || norm.contains("/../") || norm.endsWith("/..")) {
            return false;
        }
        return !isHardExcluded(norm);
    }

    public static boolean isHardExcluded(String normalizedRelPath) {
        return normalizedRelPath.equals(MOD_DATA_PREFIX)
                || normalizedRelPath.startsWith(MOD_DATA_PREFIX + "/")
                || normalizedRelPath.equals(STAGING_DIR_NAME)
                || normalizedRelPath.startsWith(STAGING_DIR_NAME + "/")
                || normalizedRelPath.endsWith(".tmp");
    }

    public static Path resolveSafePath(Path instanceDir, String relativePath) throws IOException {
        if (!isSafeRelativePath(relativePath)) {
            throw new IOException("Unsafe or excluded relative path: " + relativePath);
        }
        Path root = instanceDir.toAbsolutePath().normalize();
        Path resolved = root.resolve(normalizeRelativePath(relativePath)).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IOException("Path escapes instance directory: " + relativePath);
        }
        return resolved;
    }

    public static boolean shouldInclude(String normalizedRelPath, SyncSettings settings) {
        if (!isSafeRelativePath(normalizedRelPath) || isExcluded(normalizedRelPath, settings)) {
            return false;
        }
        return matchesAnyInclusion(normalizedRelPath, settings.includedPaths);
    }

    public static boolean isExcluded(String normalizedRelPath, SyncSettings settings) {
        return matchesExclusion(normalizedRelPath, settings.excludedGlobs);
    }

    /**
     * Checks whether one excluded path or glob pattern matches the given relative path.
     * A literal path also matches every path below it.
     */
    public static boolean matchesExclusion(String normalizedRelPath, String rawPattern) {
        String pattern = normalizeRelativePath(rawPattern == null ? "" : rawPattern);
        if (pattern.isEmpty()) {
            return false;
        }
        if (normalizedRelPath.equals(pattern) || normalizedRelPath.startsWith(pattern + "/")) {
            return true;
        }
        return matchesGlob(normalizedRelPath, pattern);
    }

    public static boolean matchesExclusion(String normalizedRelPath, Iterable<String> excludedPatterns) {
        if (excludedPatterns == null) {
            return false;
        }
        for (String raw : excludedPatterns) {
            if (matchesExclusion(normalizedRelPath, raw)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isIncludedDirectlyOrByParent(String normalizedRelPath, Iterable<String> includedPaths) {
        if (includedPaths == null) {
            return false;
        }
        for (String raw : includedPaths) {
            String pattern = normalizeRelativePath(raw);
            if (!pattern.isEmpty() && !pattern.contains("*") && !pattern.contains("?")) {
                if (normalizedRelPath.equals(pattern) || normalizedRelPath.startsWith(pattern + "/")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesAnyInclusion(String relPath, List<String> includedPaths) {
        if (includedPaths == null || includedPaths.isEmpty()) {
            return false;
        }
        for (String raw : includedPaths) {
            String pattern = normalizeRelativePath(raw);
            if (pattern.isEmpty()) {
                continue;
            }
            if (pattern.contains("*") || pattern.contains("?")) {
                if (matchesGlob(relPath, pattern)) {
                    return true;
                }
            } else if (relPath.equals(pattern) || relPath.startsWith(pattern + "/")) {
                return true;
            }
        }
        return false;
    }


    private static boolean matchesGlob(String relPath, String globPattern) {
        List<String> variants = new ArrayList<>();
        variants.add(globPattern);
        if (globPattern.endsWith("/**")) {
            variants.add(globPattern.substring(0, globPattern.length() - 3));
        }
        for (String v : variants) {
            PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + v);
            if (matcher.matches(Path.of(relPath))) {
                return true;
            }
        }
        return false;
    }

    public static Map<String, LocalFileInfo> collectLocalFiles(Path instanceDir, SyncSettings settings) throws IOException {
        Path root = instanceDir.toAbsolutePath().normalize();
        Map<String, LocalFileInfo> result = new LinkedHashMap<>();
        if (!Files.exists(root)) {
            return result;
        }

        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(root)) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = normalizeRelativePath(root.relativize(dir).toString());
                if (isHardExcluded(rel) || matchesExclusion(rel, settings.excludedGlobs)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                if (Files.isSymbolicLink(file)) {
                    return FileVisitResult.CONTINUE;
                }
                String rel = normalizeRelativePath(root.relativize(file).toString());
                if (shouldInclude(rel, settings)) {
                    String sha = sha256(file);
                    long mtime = Files.getLastModifiedTime(file).toMillis();
                    long size = Files.size(file);
                    result.put(rel, new LocalFileInfo(rel, sha, mtime, size));
                }
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }

    public static String sha256(Path file) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            try (InputStream in = Files.newInputStream(file)) {
                int read;
                while ((read = in.read(buf)) != -1) {
                    digest.update(buf, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable", e);
        }
    }
}
