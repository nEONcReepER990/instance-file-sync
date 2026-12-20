package com.instancesync.sync;

import com.instancesync.config.SyncSettings;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PathFilterTest {

    @Test
    void rejectsTraversalAndModInternalFiles() {
        assertFalse(PathFilter.isSafeRelativePath("../secret.txt"));
        assertFalse(PathFilter.isSafeRelativePath("config/../../secret.txt"));
        assertFalse(PathFilter.isSafeRelativePath("C:/Windows/win.ini"));
        assertFalse(PathFilter.isSafeRelativePath("config/instance-file-sync/credentials.json"));
        assertFalse(PathFilter.isSafeRelativePath("config/instance-file-sync/settings.json"));
        assertFalse(PathFilter.isSafeRelativePath("options.txt.tmp"));

        assertTrue(PathFilter.isSafeRelativePath("config/sodium-options.json"));
        assertTrue(PathFilter.isSafeRelativePath("options.txt"));
    }

    @Test
    void collectsIncludedFilesAndSkipsExcluded(@TempDir Path instanceDir) throws Exception {
        Files.createDirectories(instanceDir.resolve("config/instance-file-sync"));
        Files.createDirectories(instanceDir.resolve("logs"));
        Files.writeString(instanceDir.resolve("options.txt"), "fov:90");
        Files.writeString(instanceDir.resolve("config/test.json"), "{}");
        Files.writeString(instanceDir.resolve("config/instance-file-sync/credentials.json"), "{\"token\":\"secret\"}");
        Files.writeString(instanceDir.resolve("logs/latest.log"), "hello");

        SyncSettings settings = new SyncSettings();
        Map<String, PathFilter.LocalFileInfo> collected = PathFilter.collectLocalFiles(instanceDir, settings);

        assertTrue(collected.containsKey("options.txt"));
        assertTrue(collected.containsKey("config/test.json"));
        assertFalse(collected.containsKey("config/instance-file-sync/credentials.json"));
        assertFalse(collected.containsKey("logs/latest.log"));
    }

    @Test
    void excludesSingleFileInsideIncludedFolder(@TempDir Path instanceDir) throws Exception {
        Files.createDirectories(instanceDir.resolve("config/sub"));
        Files.writeString(instanceDir.resolve("config/sub/keep.json"), "keep");
        Files.writeString(instanceDir.resolve("config/sub/skip.json"), "skip");

        SyncSettings settings = new SyncSettings();
        settings.excludedGlobs.add("config/sub/skip.json");
        Map<String, PathFilter.LocalFileInfo> collected = PathFilter.collectLocalFiles(instanceDir, settings);

        assertTrue(collected.containsKey("config/sub/keep.json"));
        assertFalse(collected.containsKey("config/sub/skip.json"));
    }

    @Test
    void pickerExclusionSemanticsMatchGlobMatching() {
        var excluded = java.util.List.of("config/sub/skip.json", "*.tmp", "saves/**");
        assertTrue(PathFilter.matchesExclusion("config/sub/skip.json", excluded));
        assertFalse(PathFilter.matchesExclusion("config/sub/keep.json", excluded));
        assertTrue(PathFilter.matchesExclusion("notes.txt.tmp", excluded));
        assertTrue(PathFilter.matchesExclusion("saves/World1/level.dat", excluded));

        // One entry can be tested on its own, with the same rules as the whole list.
        assertTrue(PathFilter.matchesExclusion("config/sub/skip.json", "config/sub/skip.json"));
        assertTrue(PathFilter.matchesExclusion("config/sub/skip.json/child", "config/sub/skip.json"));
        assertTrue(PathFilter.matchesExclusion("notes.txt.tmp", "*.tmp"));
        assertFalse(PathFilter.matchesExclusion("notes.txt", "*.tmp"));
    }

    @Test
    void detectsParentDirectoryInclusion() {
        var included = java.util.List.of("config", "options.txt");
        assertTrue(PathFilter.isIncludedDirectlyOrByParent("config/sodium/options.json", included));
        assertTrue(PathFilter.isIncludedDirectlyOrByParent("options.txt", included));
        assertFalse(PathFilter.isIncludedDirectlyOrByParent("saves/World1/level.dat", included));
    }
}
