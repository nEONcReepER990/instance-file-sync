package com.instancesync.sync;

import com.instancesync.config.SyncSettings;
import com.instancesync.drive.DriveException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class SyncEngineTest {

    private static class FakeRemoteStorage implements RemoteStorage {
        private final Map<String, byte[]> files = new HashMap<>();
        private final Map<String, SyncManifest> manifests = new HashMap<>();

        @Override
        public String resolveProfileFolder(String driveFolderId, String fallbackPath) {
            return (driveFolderId != null && !driveFolderId.isBlank()) ? driveFolderId : fallbackPath;
        }

        @Override
        public SyncManifest downloadManifest(String profileFolderId) {
            SyncManifest m = manifests.get(profileFolderId);
            return m == null ? new SyncManifest() : SyncManifest.fromJson(m.toJson());
        }

        @Override
        public void uploadManifest(String profileFolderId, SyncManifest manifest) {
            manifests.put(profileFolderId, SyncManifest.fromJson(manifest.toJson()));
        }

        @Override
        public String uploadFile(String profileFolderId, String relativePath, String existingFileId,
                                 Path localFile, Instant modifiedTime) throws Exception {
            String id = (existingFileId != null && !existingFileId.isBlank()) ? existingFileId : UUID.randomUUID().toString();
            files.put(id, Files.readAllBytes(localFile));
            return id;
        }

        @Override
        public String copyFile(String sourceFileId, String relativePath, String profileFolderId) throws Exception {
            byte[] data = files.get(sourceFileId);
            if (data == null) {
                throw new DriveException("Google Drive API error (HTTP 404): File not found: " + sourceFileId, 404);
            }
            String id = UUID.randomUUID().toString();
            files.put(id, data.clone());
            return id;
        }

        @Override
        public void downloadFile(String remoteFileId, Path destinationTmp) throws Exception {
            byte[] data = files.get(remoteFileId);
            if (data == null) {
                throw new DriveException("Failed to download file " + remoteFileId + " (HTTP 404)", 404);
            }
            Files.createDirectories(destinationTmp.getParent());
            Files.write(destinationTmp, data);
        }

        @Override
        public void trashFile(String remoteFileId) {
            files.remove(remoteFileId);
        }
    }

    private static Path stagedPath(Path device, String relPath) {
        return device.resolve(".instance-sync").resolve(relPath);
    }

    /** Simulates the user copying a staged file from .instance-sync into the instance. */
    private static void applyStaged(Path device, String relPath) throws Exception {
        Path staged = stagedPath(device, relPath);
        Path target = device.resolve(relPath);
        Files.createDirectories(target.getParent());
        Files.copy(staged, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    @Test
    void syncsBetweenTwoInstancesAndResolvesConflictsByNewestTimestamp(@TempDir Path tempRoot) throws Exception {
        Path deviceA = tempRoot.resolve("deviceA");
        Path deviceB = tempRoot.resolve("deviceB");
        Files.createDirectories(deviceA.resolve("config"));
        Files.createDirectories(deviceB.resolve("config"));

        FakeRemoteStorage cloud = new FakeRemoteStorage();
        SyncSettings settings = new SyncSettings();

        // 1. Device A creates a config and syncs to cloud
        Path cfgA = deviceA.resolve("config/mod.json");
        Files.writeString(cfgA, "{\"value\":1}");
        Files.setLastModifiedTime(cfgA, FileTime.fromMillis(1_000_000L));

        SyncEngine engineA = new SyncEngine(deviceA, cloud);
        SyncEngine.SyncResult resA1 = engineA.sync(settings, null);
        assertTrue(resA1.success());
        assertEquals(1, resA1.uploaded());

        // 2. Device B syncs: the file goes to .instance-sync, not into the instance
        SyncEngine engineB = new SyncEngine(deviceB, cloud);
        SyncEngine.SyncResult resB1 = engineB.sync(settings, null);
        assertTrue(resB1.success());
        assertEquals(1, resB1.downloaded());
        Path cfgB = deviceB.resolve("config/mod.json");
        assertFalse(Files.exists(cfgB));
        assertEquals("{\"value\":1}", Files.readString(stagedPath(deviceB, "config/mod.json")));

        // Another sync before applying does not download again
        SyncEngine.SyncResult resB1b = engineB.sync(settings, null);
        assertTrue(resB1b.success());
        assertEquals(0, resB1b.downloaded());

        // User applies the staged file; next sync clears the staged copy
        applyStaged(deviceB, "config/mod.json");
        SyncEngine.SyncResult resB1c = engineB.sync(settings, null);
        assertTrue(resB1c.success());
        assertEquals(0, resB1c.downloaded());
        assertTrue(Files.exists(cfgB));
        assertFalse(Files.exists(stagedPath(deviceB, "config/mod.json")));

        // 3. Conflict: both edit, Device B has newer timestamp
        Files.writeString(cfgA, "{\"value\":2}");
        Files.setLastModifiedTime(cfgA, FileTime.fromMillis(2_000_000L));
        Files.writeString(cfgB, "{\"value\":3}");
        Files.setLastModifiedTime(cfgB, FileTime.fromMillis(3_000_000L));

        assertTrue(engineB.sync(settings, null).success());
        SyncEngine.SyncResult resA2 = engineA.sync(settings, null);
        assertTrue(resA2.success());
        assertEquals(1, resA2.downloaded());
        // Local file is not overwritten and not backed up; the newer copy waits in .instance-sync
        assertEquals("{\"value\":2}", Files.readString(cfgA));
        assertEquals("{\"value\":3}", Files.readString(stagedPath(deviceA, "config/mod.json")));
        assertEquals(0, resA2.backedUp());
        applyStaged(deviceA, "config/mod.json");
        assertTrue(engineA.sync(settings, null).success());
        assertEquals("{\"value\":3}", Files.readString(cfgA));
        assertFalse(Files.exists(stagedPath(deviceA, "config/mod.json")));

        // 4. Safe mode: deleting locally on Device B downloads the file back to .instance-sync
        Files.delete(cfgB);
        SyncEngine.SyncResult resB2 = engineB.sync(settings, null);
        assertTrue(resB2.success());
        assertEquals(1, resB2.downloaded());
        assertFalse(Files.exists(cfgB));
        assertEquals("{\"value\":3}", Files.readString(stagedPath(deviceB, "config/mod.json")));
        applyStaged(deviceB, "config/mod.json");
        assertTrue(engineB.sync(settings, null).success());
        assertTrue(Files.exists(cfgB));

        // 5. Explicit cloud deletion propagates to Device A
        engineB.deleteFromCloud(settings, "config/mod.json");
        SyncEngine.SyncResult resA3 = engineA.sync(settings, null);
        assertTrue(resA3.success());
        assertEquals(1, resA3.deleted());
        assertFalse(Files.exists(cfgA));
    }

    @Test
    void copiesCloudFileInsteadOfUploadingSameContentTwice(@TempDir Path tempRoot) throws Exception {
        Path device = tempRoot.resolve("device");
        Files.createDirectories(device.resolve("config"));
        Files.createDirectories(device.resolve("resourcepacks"));
        FakeRemoteStorage cloud = new FakeRemoteStorage();
        SyncSettings settings = new SyncSettings();
        settings.includedPaths.add("resourcepacks");
        Files.writeString(device.resolve("config/a.json"), "same-content");
        Files.writeString(device.resolve("resourcepacks/b.zip"), "same-content");

        SyncEngine engine = new SyncEngine(device, cloud);
        SyncEngine.SyncResult result = engine.sync(settings, null);
        assertTrue(result.success());
        assertEquals(1, result.uploaded());
        assertEquals(2, cloud.files.size());

        SyncManifest manifest = engine.fetchRemoteManifest(settings);
        assertTrue(manifest.entries.containsKey("config/a.json"));
        assertTrue(manifest.entries.containsKey("resourcepacks/b.zip"));
        assertNotEquals(
                manifest.entries.get("config/a.json").driveFileId,
                manifest.entries.get("resourcepacks/b.zip").driveFileId);

        SyncEngine.SyncResult second = engine.sync(settings, null);
        assertTrue(second.success());
        assertEquals(0, second.uploaded());
        assertEquals(0, second.downloaded());
    }

    @Test
    void autoDownloadsCustomCloudFilesToSecondDeviceAndResetsBaselineOnProfileSwitch(@TempDir Path tempRoot) throws Exception {
        Path deviceA = tempRoot.resolve("deviceA");
        Path deviceB = tempRoot.resolve("deviceB");
        Files.createDirectories(deviceA.resolve("shaderpacks"));
        Files.createDirectories(deviceB);

        FakeRemoteStorage cloud = new FakeRemoteStorage();

        // Device A explicitly includes shaderpacks in addition to defaults
        SyncSettings settingsA = new SyncSettings();
        settingsA.includedPaths.add("shaderpacks");
        Files.writeString(deviceA.resolve("shaderpacks/Complementary.zip"), "shader-data");

        SyncEngine engineA = new SyncEngine(deviceA, cloud);
        SyncEngine.SyncResult resA = engineA.sync(settingsA, null);
        assertTrue(resA.success());
        assertEquals(1, resA.uploaded());

        // Device B uses default includedPaths, with autoDownloadCloudFiles=true
        SyncSettings settingsB = new SyncSettings();
        assertTrue(settingsB.autoDownloadCloudFiles);
        SyncEngine engineB = new SyncEngine(deviceB, cloud);
        SyncEngine.SyncResult resB = engineB.sync(settingsB, null);
        assertTrue(resB.success());
        assertEquals(1, resB.downloaded());
        assertFalse(Files.exists(deviceB.resolve("shaderpacks/Complementary.zip")));
        assertEquals("shader-data", Files.readString(stagedPath(deviceB, "shaderpacks/Complementary.zip")));
        applyStaged(deviceB, "shaderpacks/Complementary.zip");
        assertEquals("shader-data", Files.readString(deviceB.resolve("shaderpacks/Complementary.zip")));

        // Verify fetchRemoteManifest lists active entry
        SyncManifest manifest = engineB.fetchRemoteManifest(settingsB);
        assertTrue(manifest.entries.containsKey("shaderpacks/Complementary.zip"));

        // Switching Device A to a brand-new profile resets baseline and uploads to the new profile
        settingsA.profileName = "SecondProfile";
        assertEquals("MinecraftSync/SecondProfile", settingsA.getEffectiveDriveDisplay());
        SyncEngine.SyncResult resSwitch = engineA.sync(settingsA, null);
        assertTrue(resSwitch.success());
        assertEquals(1, resSwitch.uploaded());
    }

    @Test
    void recoversWhenCloudManifestPointsToMissingDriveFiles(@TempDir Path tempRoot) throws Exception {
        Path device = tempRoot.resolve("device");
        Files.createDirectories(device.resolve("config"));
        FakeRemoteStorage cloud = new FakeRemoteStorage();
        SyncSettings settings = new SyncSettings();

        // Local file whose content matches a manifest entry whose Drive file is gone
        Files.writeString(device.resolve("config/b.json"), "same-content");
        // Remote-only entry whose Drive file is gone too
        String sha = PathFilter.sha256(device.resolve("config/b.json"));
        SyncManifest stale = new SyncManifest();
        stale.entries.put("config/a.json", new SyncManifest.ManifestEntry("config/a.json", sha, 1000L, 12L, "gone-source"));
        stale.entries.put("config/c.json", new SyncManifest.ManifestEntry("config/c.json", "other-sha", 1000L, 5L, "gone-remote"));
        cloud.manifests.put("MinecraftSync/Default", stale);

        SyncEngine engine = new SyncEngine(device, cloud);
        SyncEngine.SyncResult result = engine.sync(settings, null);
        assertTrue(result.success(), result.errorMessage());
        assertEquals(1, result.uploaded());
        assertEquals(0, result.downloaded());
        assertTrue(result.messages().stream().anyMatch(m -> m.contains("Dropped stale cloud entry") && m.contains("config/c.json")));

        SyncManifest manifest = engine.fetchRemoteManifest(settings);
        assertFalse(manifest.entries.containsKey("config/a.json"));
        assertFalse(manifest.entries.containsKey("config/c.json"));
        assertTrue(manifest.entries.containsKey("config/b.json"));
        assertNotNull(cloud.files.get(manifest.entries.get("config/b.json").driveFileId));
    }

    @Test
    void downloadOnlySyncStagesCloudFilesAndNeverUploads(@TempDir Path tempRoot) throws Exception {
        Path deviceA = tempRoot.resolve("deviceA");
        Path deviceB = tempRoot.resolve("deviceB");
        Files.createDirectories(deviceA.resolve("config"));
        Files.createDirectories(deviceB.resolve("config"));
        FakeRemoteStorage cloud = new FakeRemoteStorage();
        SyncSettings settings = new SyncSettings();
        SyncEngine engineA = new SyncEngine(deviceA, cloud);
        SyncEngine engineB = new SyncEngine(deviceB, cloud);

        Files.writeString(deviceA.resolve("config/a.json"), "v1");
        assertTrue(engineA.sync(settings, null).success());
        SyncManifest before = engineB.fetchRemoteManifest(settings);

        // Device B has a local-only file; download-only sync must not upload it
        Files.writeString(deviceB.resolve("config/local-only.json"), "local");
        SyncEngine.SyncResult b1 = engineB.syncDownloadOnly(settings, null);
        assertTrue(b1.success());
        assertEquals(1, b1.downloaded());
        assertEquals("v1", Files.readString(stagedPath(deviceB, "config/a.json")));
        SyncManifest afterB1 = engineB.fetchRemoteManifest(settings);
        assertFalse(afterB1.entries.containsKey("config/local-only.json"));
        assertEquals(before.entries.keySet(), afterB1.entries.keySet());
        assertEquals(before.updatedAtEpochMs, afterB1.updatedAtEpochMs);

        // Device A uploads an update; a later download-only sync stages the new content
        Files.writeString(deviceA.resolve("config/a.json"), "v2");
        assertTrue(engineA.sync(settings, null).success());
        SyncEngine.SyncResult b2 = engineB.syncDownloadOnly(settings, null);
        assertTrue(b2.success());
        assertEquals(1, b2.downloaded());
        assertEquals("v2", Files.readString(stagedPath(deviceB, "config/a.json")));
        assertFalse(Files.exists(deviceB.resolve("config/a.json")));
    }

    @Test
    void clearsStagedCopyWhenCloudDeletionArrives(@TempDir Path tempRoot) throws Exception {
        Path deviceA = tempRoot.resolve("deviceA");
        Path deviceB = tempRoot.resolve("deviceB");
        Files.createDirectories(deviceA.resolve("config"));
        Files.createDirectories(deviceB.resolve("config"));
        FakeRemoteStorage cloud = new FakeRemoteStorage();
        SyncSettings settings = new SyncSettings();
        SyncEngine engineA = new SyncEngine(deviceA, cloud);
        SyncEngine engineB = new SyncEngine(deviceB, cloud);

        Files.writeString(deviceA.resolve("config/a.json"), "data");
        assertTrue(engineA.sync(settings, null).success());
        SyncEngine.SyncResult download = engineB.sync(settings, null);
        assertEquals(1, download.downloaded());
        Path staged = stagedPath(deviceB, "config/a.json");
        assertTrue(Files.exists(staged));

        engineA.deleteFromCloud(settings, "config/a.json");
        SyncEngine.SyncResult resB = engineB.sync(settings, null);
        assertTrue(resB.success());
        assertFalse(Files.exists(staged), "staged copy of a cloud-deleted file must be removed");
    }

    @Test
    void savesCloudManifestWhenSyncFailsPartway(@TempDir Path tempRoot) throws Exception {
        Path device = tempRoot.resolve("device");
        Files.createDirectories(device.resolve("config"));
        SyncSettings settings = new SyncSettings();
        Files.writeString(device.resolve("config/a.json"), "first");
        Files.writeString(device.resolve("config/b.json"), "second");

        FakeRemoteStorage cloud = new FakeRemoteStorage() {
            @Override
            public String uploadFile(String profileFolderId, String relativePath, String existingFileId,
                                     Path localFile, Instant modifiedTime) throws Exception {
                if (relativePath.equals("config/b.json")) {
                    throw new DriveException("Google Drive API error (HTTP 500): boom", 500);
                }
                return super.uploadFile(profileFolderId, relativePath, existingFileId, localFile, modifiedTime);
            }
        };

        SyncEngine engine = new SyncEngine(device, cloud);
        SyncEngine.SyncResult result = engine.sync(settings, null);
        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("config/b.json"), result.errorMessage());

        SyncManifest saved = cloud.manifests.get("MinecraftSync/Default");
        assertNotNull(saved, "cloud manifest must be saved after a partial failure");
        assertTrue(saved.entries.containsKey("config/a.json"));
        assertFalse(saved.entries.containsKey("config/b.json"));
    }
}
