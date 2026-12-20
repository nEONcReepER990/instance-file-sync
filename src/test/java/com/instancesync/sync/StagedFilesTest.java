package com.instancesync.sync;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class StagedFilesTest {

    @Test
    void listsNewAndChangedFilesAndIgnoresLogs(@TempDir Path instanceDir) throws Exception {
        Files.createDirectories(instanceDir.resolve("config"));
        Files.writeString(instanceDir.resolve("config/existing.json"), "old");
        Path staging = instanceDir.resolve(".instance-sync");
        Files.createDirectories(staging.resolve("config"));
        Files.createDirectories(staging.resolve("logs"));
        Files.writeString(staging.resolve("config/new.json"), "new");
        Files.writeString(staging.resolve("config/existing.json"), "updated");
        Files.writeString(staging.resolve("logs/2026-12-20-1.log"), "log");
        Files.writeString(staging.resolve("config/temp.json.sync.tmp"), "tmp");

        List<StagedFiles.StagedEntry> staged = StagedFiles.listStaged(instanceDir);
        assertEquals(2, staged.size());
        assertTrue(staged.stream().anyMatch(e -> e.relativePath().equals("config/new.json") && e.isNew()));
        assertTrue(staged.stream().anyMatch(e -> e.relativePath().equals("config/existing.json") && !e.isNew()));
        assertTrue(staged.stream().noneMatch(e -> e.relativePath().startsWith("logs/")));
    }

    @Test
    void appliesStagedFileBacksUpOldCopyAndRemovesStagedFolder(@TempDir Path instanceDir) throws Exception {
        Files.createDirectories(instanceDir.resolve("config"));
        Files.writeString(instanceDir.resolve("config/a.json"), "old");
        Path staging = instanceDir.resolve(".instance-sync");
        Files.createDirectories(staging.resolve("config/sub"));
        Files.writeString(staging.resolve("config/a.json"), "new");
        Files.writeString(staging.resolve("config/sub/b.json"), "new-b");

        StagedFiles.applyStaged(instanceDir, "config/a.json", 5);
        assertEquals("new", Files.readString(instanceDir.resolve("config/a.json")));
        assertFalse(Files.exists(staging.resolve("config/a.json")));
        assertTrue(Files.exists(staging.resolve("config/sub/b.json")));

        StagedFiles.applyStaged(instanceDir, "config/sub/b.json", 5);
        assertEquals("new-b", Files.readString(instanceDir.resolve("config/sub/b.json")));
        assertFalse(Files.exists(staging.resolve("config/sub")), "empty staged folders must be removed");
        assertTrue(Files.exists(staging), "staging root must stay");

        List<BackupManager.BackupEntry> backups = BackupManager.listBackups(instanceDir);
        assertTrue(backups.stream().anyMatch(b -> b.relativePath().equals("config/a.json")));
    }

    @Test
    void rejectsLogsAndMissingStagedFiles(@TempDir Path instanceDir) throws Exception {
        Path staging = instanceDir.resolve(".instance-sync/logs");
        Files.createDirectories(staging);
        Files.writeString(staging.resolve("2026-12-20-1.log"), "log");

        assertThrows(Exception.class, () -> StagedFiles.applyStaged(instanceDir, "logs/2026-12-20-1.log", 5));
        assertThrows(Exception.class, () -> StagedFiles.applyStaged(instanceDir, "config/missing.json", 5));
    }
}
