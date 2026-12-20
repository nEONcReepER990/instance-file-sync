package com.instancesync.sync;

import com.instancesync.config.SyncSettings;
import com.instancesync.drive.DriveException;
import com.instancesync.sync.PathFilter.LocalFileInfo;
import com.instancesync.sync.SyncManifest.ManifestEntry;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 3-way state-aware synchronization engine with newest-timestamp-wins conflict resolution,
 * local pre-overwrite backups, and safe-mode deletions.
 */
public class SyncEngine {
    private final Path instanceDir;
    private final Path stagingDir;
    private final RemoteStorage storage;

    public SyncEngine(Path instanceDir, RemoteStorage storage) {
        this.instanceDir = instanceDir.toAbsolutePath().normalize();
        this.stagingDir = LogManager.getStagingDir(this.instanceDir);
        this.storage = storage;
    }

    public record SyncResult(
            boolean success,
            int uploaded,
            int downloaded,
            int backedUp,
            int deleted,
            int skipped,
            List<String> messages,
            String errorMessage
    ) {
        public String summaryText() {
            if (!success) {
                return "Sync failed: " + (errorMessage != null ? errorMessage : "Unknown error");
            }
            if (uploaded == 0 && downloaded == 0 && deleted == 0) {
                return "Already up to date (" + skipped + " files checked)";
            }
            return String.format("Synced: %d uploaded, %d downloaded, %d backed up, %d removed",
                    uploaded, downloaded, backedUp, deleted);
        }
    }

    public interface ProgressListener {
        void onProgress(int percent, String message);
    }

    public SyncResult sync(SyncSettings settings, Consumer<String> progress) {
        return syncWithProgress(settings, progress == null ? null : (pct, msg) -> progress.accept(msg));
    }

    /** Downloads changed or new cloud files to staging only. Never uploads files or edits the cloud manifest. */
    public SyncResult syncDownloadOnly(SyncSettings settings, ProgressListener progress) {
        return syncWithProgress(settings, progress, false);
    }

    public SyncResult syncWithProgress(SyncSettings settings, ProgressListener progress) {
        return syncWithProgress(settings, progress, true);
    }

    public SyncResult syncWithProgress(SyncSettings settings, ProgressListener progress, boolean uploads) {
        List<String> messages = new ArrayList<>();
        int uploaded = 0;
        int downloaded = 0;
        int backedUp = 0;
        int deleted = 0;
        int skipped = 0;
        String profileFolderId = null;
        SyncManifest remoteManifest = null;
        boolean remoteDirty = false;
        String currentPath = null;

        try {
            report(progress, 2, "Resolving Google Drive folder...");
            String fallbackPath = "MinecraftSync/" + settings.profileName;
            profileFolderId = storage.resolveProfileFolder(settings.driveFolderId, fallbackPath);

            report(progress, 5, "Scanning local files...");
            Map<String, LocalFileInfo> localFiles = PathFilter.collectLocalFiles(instanceDir, settings);

            report(progress, 10, "Fetching remote manifest...");
            remoteManifest = storage.downloadManifest(profileFolderId);
            if (remoteManifest.profileName == null || remoteManifest.profileName.isBlank()) {
                remoteManifest.profileName = settings.profileName;
            }

            SyncManifest localBaseline = SyncManifest.loadLocalState(instanceDir);
            if (localBaseline.profileFolderId != null
                    && !localBaseline.profileFolderId.isBlank()
                    && !localBaseline.profileFolderId.equals(profileFolderId)) {
                localBaseline = new SyncManifest();
            }

            Set<String> allPaths = new LinkedHashSet<>();
            allPaths.addAll(localFiles.keySet());
            allPaths.addAll(remoteManifest.entries.keySet());

            long maxBytes = settings.maxFileSizeMb * 1024L * 1024L;
            int totalFiles = Math.max(1, allPaths.size());
            int processedFiles = 0;

            for (String relPath : allPaths) {
                currentPath = relPath;
                int currentPercent = 10 + (int) Math.round((processedFiles * 85.0) / totalFiles);
                processedFiles++;
                if (!PathFilter.isSafeRelativePath(relPath)) {
                    messages.add("Skipped unsafe path: " + relPath);
                    skipped++;
                    continue;
                }

                LocalFileInfo local = localFiles.get(relPath);
                ManifestEntry remote = remoteManifest.entries.get(relPath);
                ManifestEntry base = localBaseline.entries.get(relPath);

                // Case 1: Remote has an explicit deletion tombstone
                if (remote != null && remote.deleted) {
                    if (!uploads) {
                        skipped++;
                        continue;
                    }
                    if (local == null) {
                        localBaseline.entries.remove(relPath);
                        clearStaged(relPath);
                        skipped++;
                    } else if (local.modifiedEpochMs() <= remote.deletedAtEpochMs) {
                        Path backup = BackupManager.backupFile(instanceDir, relPath, settings.maxBackupsPerFile);
                        if (backup != null) {
                            backedUp++;
                        }
                        Files.deleteIfExists(PathFilter.resolveSafePath(instanceDir, relPath));
                        clearStaged(relPath);
                        localBaseline.entries.remove(relPath);
                        deleted++;
                        messages.add("Removed locally (deleted in cloud): " + relPath);
                    } else {
                        // Local was modified after the cloud deletion: re-upload
                        if (local.size() > maxBytes) {
                            messages.add("Skipped oversized file (>" + settings.maxFileSizeMb + " MB): " + relPath);
                            skipped++;
                            continue;
                        }
                        report(progress, currentPercent, "Uploading " + relPath + "...");
                        UploadOutcome outcome = uploadOrReuse(profileFolderId, remoteManifest, local, remote.driveFileId);
                        ManifestEntry entry = outcome.entry();
                        remoteManifest.entries.put(relPath, entry);
                        localBaseline.entries.put(relPath, entry.copy());
                        remoteDirty = true;
                        if (outcome.copied()) {
                            skipped++;
                            messages.add("Skipped upload (same content already in cloud): " + relPath);
                        } else {
                            uploaded++;
                            messages.add("Uploaded (newer than deletion): " + relPath);
                        }
                    }
                    continue;
                }

                // Case 2: Only exists locally -> upload
                if (local != null && remote == null) {
                    if (!uploads) {
                        skipped++;
                        continue;
                    }
                    if (local.size() > maxBytes) {
                        messages.add("Skipped oversized file (>" + settings.maxFileSizeMb + " MB): " + relPath);
                        skipped++;
                        continue;
                    }
                    report(progress, currentPercent, "Uploading " + relPath + "...");
                    UploadOutcome outcome = uploadOrReuse(profileFolderId, remoteManifest, local, null);
                    ManifestEntry entry = outcome.entry();
                    remoteManifest.entries.put(relPath, entry);
                    localBaseline.entries.put(relPath, entry.copy());
                    remoteDirty = true;
                    if (outcome.copied()) {
                        skipped++;
                        messages.add("Skipped upload (same content already in cloud): " + relPath);
                    } else {
                        uploaded++;
                        messages.add("Uploaded new file: " + relPath);
                    }
                    continue;
                }

                // Case 3: Only exists remotely (safe mode: restore/download missing local file)
                if (local == null && remote != null) {
                    boolean allowed = settings.autoDownloadCloudFiles
                            ? (PathFilter.isSafeRelativePath(relPath) && !PathFilter.isExcluded(relPath, settings))
                            : PathFilter.shouldInclude(relPath, settings);
                    if (!allowed) {
                        skipped++;
                        continue;
                    }
                    report(progress, currentPercent, "Downloading " + relPath + " to .instance-sync...");
                    StageOutcome outcome = stageDownload(remoteManifest, remote);
                    if (outcome == StageOutcome.REMOTE_MISSING) {
                        if (uploads) {
                            remoteDirty = true;
                        }
                        skipped++;
                        messages.add("Dropped stale cloud entry (file missing in Google Drive): " + relPath);
                        continue;
                    }
                    localBaseline.entries.put(relPath, remote.copy());
                    if (outcome == StageOutcome.DOWNLOADED) {
                        downloaded++;
                        messages.add("Downloaded to .instance-sync: " + relPath);
                    } else {
                        skipped++;
                        messages.add("Already staged in .instance-sync (waiting to apply): " + relPath);
                    }
                    continue;
                }

                // Case 4: Exists both locally and remotely
                if (local != null && remote != null) {
                    if (local.sha256().equals(remote.sha256)) {
                        localBaseline.entries.put(relPath, remote.copy());
                        clearStaged(relPath);
                        skipped++;
                        continue;
                    }

                    boolean localChanged = (base == null) || !local.sha256().equals(base.sha256);
                    boolean remoteChanged = (base == null) || !remote.sha256.equals(base.sha256);

                    if (localChanged && !remoteChanged) {
                        if (!uploads) {
                            skipped++;
                            continue;
                        }
                        if (local.size() > maxBytes) {
                            messages.add("Skipped oversized file (>" + settings.maxFileSizeMb + " MB): " + relPath);
                            skipped++;
                            continue;
                        }
                        report(progress, currentPercent, "Uploading " + relPath + "...");
                        UploadOutcome outcome = uploadOrReuse(profileFolderId, remoteManifest, local, remote.driveFileId);
                        ManifestEntry entry = outcome.entry();
                        remoteManifest.entries.put(relPath, entry);
                        localBaseline.entries.put(relPath, entry.copy());
                        remoteDirty = true;
                        if (outcome.copied()) {
                            skipped++;
                            messages.add("Skipped upload (same content already in cloud): " + relPath);
                        } else {
                            uploaded++;
                            messages.add("Uploaded update: " + relPath);
                        }
                    } else if (!localChanged && remoteChanged) {
                        report(progress, currentPercent, "Downloading " + relPath + " to .instance-sync...");
                        // The local file is left untouched and the baseline is not changed, so the
                        // old local copy is not uploaded again before the user applies the staged file.
                        StageOutcome outcome = stageDownload(remoteManifest, remote);
                        if (outcome == StageOutcome.REMOTE_MISSING) {
                            if (uploads) {
                                remoteDirty = true;
                            }
                            skipped++;
                            messages.add("Dropped stale cloud entry (file missing in Google Drive): " + relPath);
                        } else if (outcome == StageOutcome.DOWNLOADED) {
                            downloaded++;
                            messages.add("Downloaded to .instance-sync: " + relPath);
                        } else {
                            skipped++;
                            messages.add("Already staged in .instance-sync (waiting to apply): " + relPath);
                        }
                    } else {
                        // Both changed (or first sync with differing content): newest timestamp wins
                        if (remote.modifiedEpochMs >= local.modifiedEpochMs()) {
                            report(progress, currentPercent, "Conflict (cloud newer), downloading " + relPath + " to .instance-sync...");
                            StageOutcome outcome = stageDownload(remoteManifest, remote);
                            if (outcome == StageOutcome.REMOTE_MISSING) {
                                if (uploads) {
                                    remoteDirty = true;
                                }
                                skipped++;
                                messages.add("Dropped stale cloud entry (file missing in Google Drive): " + relPath);
                            } else if (outcome == StageOutcome.DOWNLOADED) {
                                downloaded++;
                                messages.add("Conflict resolved (cloud newer, staged in .instance-sync): " + relPath);
                            } else {
                                skipped++;
                                messages.add("Conflict (cloud newer, already staged in .instance-sync): " + relPath);
                            }
                        } else {
                            if (!uploads) {
                                skipped++;
                                continue;
                            }
                            if (local.size() > maxBytes) {
                                messages.add("Skipped oversized file (>" + settings.maxFileSizeMb + " MB): " + relPath);
                                skipped++;
                                continue;
                            }
                            report(progress, currentPercent, "Conflict (local newer), uploading " + relPath + "...");
                            UploadOutcome outcome = uploadOrReuse(profileFolderId, remoteManifest, local, remote.driveFileId);
                            ManifestEntry entry = outcome.entry();
                            remoteManifest.entries.put(relPath, entry);
                            localBaseline.entries.put(relPath, entry.copy());
                            remoteDirty = true;
                            if (outcome.copied()) {
                                skipped++;
                                messages.add("Conflict resolved (same content already in cloud): " + relPath);
                            } else {
                                uploaded++;
                                messages.add("Conflict resolved (local newer): " + relPath);
                            }
                        }
                    }
                }
            }

            if (remoteDirty) {
                report(progress, 97, "Updating remote manifest...");
                remoteManifest.updatedAtEpochMs = System.currentTimeMillis();
                storage.uploadManifest(profileFolderId, remoteManifest);
            }
            localBaseline.profileName = settings.profileName;
            localBaseline.profileFolderId = profileFolderId;
            localBaseline.updatedAtEpochMs = System.currentTimeMillis();
            localBaseline.saveLocalState(instanceDir);

            report(progress, 100, "Sync complete.");
            return new SyncResult(true, uploaded, downloaded, backedUp, deleted, skipped, messages, null);
        } catch (Exception e) {
            // Keep the cloud manifest in step with Drive changes already made before the failure,
            // so no entry points at a file that was copied over or trashed earlier in this run.
            if (remoteDirty && remoteManifest != null && profileFolderId != null) {
                try {
                    remoteManifest.updatedAtEpochMs = System.currentTimeMillis();
                    storage.uploadManifest(profileFolderId, remoteManifest);
                } catch (Exception saveError) {
                    messages.add("Could not save manifest after failure: " + saveError.getMessage());
                }
            }
            String error = e.getMessage();
            if (currentPath != null) {
                error = "Failed on '" + currentPath + "': " + error;
            }
            return new SyncResult(false, uploaded, downloaded, backedUp, deleted, skipped, messages, error);
        }
    }

    public SyncManifest fetchRemoteManifest(SyncSettings settings) throws Exception {
        String fallbackPath = "MinecraftSync/" + settings.profileName;
        String profileFolderId = storage.resolveProfileFolder(settings.driveFolderId, fallbackPath);
        return storage.downloadManifest(profileFolderId);
    }

    /**
     * Explicit cloud deletion (Safe Mode): marks a tombstone in {@code manifest.json}
     * and moves the remote file to Drive trash.
     */
    public void deleteFromCloud(SyncSettings settings, String relativePath) throws Exception {
        String norm = PathFilter.normalizeRelativePath(relativePath);
        String fallbackPath = "MinecraftSync/" + settings.profileName;
        String profileFolderId = storage.resolveProfileFolder(settings.driveFolderId, fallbackPath);
        SyncManifest remoteManifest = storage.downloadManifest(profileFolderId);

        ManifestEntry entry = remoteManifest.entries.get(norm);
        if (entry != null) {
            if (entry.driveFileId != null && !entry.driveFileId.isBlank()) {
                storage.trashFile(entry.driveFileId);
            }
            entry.deleted = true;
            entry.deletedAtEpochMs = System.currentTimeMillis();
            entry.sha256 = "";
            remoteManifest.updatedAtEpochMs = System.currentTimeMillis();
            storage.uploadManifest(profileFolderId, remoteManifest);
        }

        clearStaged(norm);
        SyncManifest localBaseline = SyncManifest.loadLocalState(instanceDir);
        localBaseline.entries.remove(norm);
        localBaseline.saveLocalState(instanceDir);
    }

    private record UploadOutcome(ManifestEntry entry, boolean copied) {
    }

    /**
     * If another active file in the same Drive profile already has identical content, copies that
     * Drive file instead of uploading local bytes again. Otherwise uploads the local file.
     */
    private UploadOutcome uploadOrReuse(String profileFolderId, SyncManifest remoteManifest,
                                        LocalFileInfo local, String existingFileId) throws Exception {
        ManifestEntry duplicate = findDuplicateContent(remoteManifest, local.relativePath(), local.sha256());
        String copiedFileId = null;
        if (duplicate != null) {
            try {
                copiedFileId = storage.copyFile(duplicate.driveFileId, local.relativePath(), profileFolderId);
            } catch (DriveException e) {
                if (e.getStatusCode() != 404) {
                    throw e;
                }
                // Stale manifest entry: the source file is gone from Drive. Drop it and upload normally.
                remoteManifest.entries.remove(duplicate.relativePath);
                duplicate = null;
            }
        }
        if (copiedFileId != null) {
            if (existingFileId != null && !existingFileId.isBlank() && !existingFileId.equals(duplicate.driveFileId)) {
                try {
                    storage.trashFile(existingFileId);
                } catch (Exception ignored) {
                    // Best effort: the new copy is already recorded by the caller.
                }
            }
            ManifestEntry copiedEntry = new ManifestEntry(
                    local.relativePath(),
                    local.sha256(),
                    local.modifiedEpochMs(),
                    local.size(),
                    copiedFileId
            );
            return new UploadOutcome(copiedEntry, true);
        }
        Path localPath = PathFilter.resolveSafePath(instanceDir, local.relativePath());
        String fileId = storage.uploadFile(
                profileFolderId,
                local.relativePath(),
                existingFileId,
                localPath,
                Instant.ofEpochMilli(local.modifiedEpochMs())
        );
        ManifestEntry entry = new ManifestEntry(
                local.relativePath(),
                local.sha256(),
                local.modifiedEpochMs(),
                local.size(),
                fileId
        );
        return new UploadOutcome(entry, false);
    }

    private static ManifestEntry findDuplicateContent(SyncManifest remoteManifest, String relPath, String sha256) {
        if (sha256 == null || sha256.isBlank()) {
            return null;
        }
        for (ManifestEntry candidate : remoteManifest.entries.values()) {
            if (candidate == null || candidate.deleted) {
                continue;
            }
            if (candidate.relativePath == null || candidate.relativePath.equals(relPath)) {
                continue;
            }
            if (candidate.driveFileId == null || candidate.driveFileId.isBlank()) {
                continue;
            }
            if (sha256.equals(candidate.sha256)) {
                return candidate;
            }
        }
        return null;
    }

    private Path resolveStagingPath(String relativePath) throws IOException {
        if (!PathFilter.isSafeRelativePath(relativePath)) {
            throw new IOException("Unsafe or excluded relative path: " + relativePath);
        }
        Path root = stagingDir.toAbsolutePath().normalize();
        Path resolved = root.resolve(PathFilter.normalizeRelativePath(relativePath)).normalize();
        if (!resolved.startsWith(root) || resolved.equals(root)) {
            throw new IOException("Path escapes staging directory: " + relativePath);
        }
        return resolved;
    }

    private enum StageOutcome { DOWNLOADED, ALREADY_STAGED, REMOTE_MISSING }

    /**
     * Downloads a cloud file into {@code <instance>/.instance-sync/<relativePath>}. The instance
     * file is not overwritten; the user applies the staged file manually. If Drive reports the
     * file as missing (HTTP 404), the stale entry is removed from {@code remoteManifest}.
     */
    private StageOutcome stageDownload(SyncManifest remoteManifest, ManifestEntry remote) throws Exception {
        Path target = resolveStagingPath(remote.relativePath);
        if (Files.isRegularFile(target) && remote.sha256 != null && !remote.sha256.isBlank()) {
            try {
                if (PathFilter.sha256(target).equals(remote.sha256)) {
                    return StageOutcome.ALREADY_STAGED;
                }
            } catch (IOException ignored) {
                // Unreadable staged file: download it again.
            }
        }
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".sync.tmp");
        try {
            try {
                storage.downloadFile(remote.driveFileId, tmp);
            } catch (DriveException e) {
                if (e.getStatusCode() != 404) {
                    throw e;
                }
                remoteManifest.entries.remove(remote.relativePath);
                return StageOutcome.REMOTE_MISSING;
            }
            if (remote.sha256 != null && !remote.sha256.isBlank()) {
                String actualSha = PathFilter.sha256(tmp);
                if (!actualSha.equals(remote.sha256)) {
                    throw new IOException("Checksum mismatch after downloading " + remote.relativePath);
                }
            }
            try {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (remote.modifiedEpochMs > 0) {
                Files.setLastModifiedTime(target, FileTime.fromMillis(remote.modifiedEpochMs));
            }
            return StageOutcome.DOWNLOADED;
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private void clearStaged(String relativePath) {
        try {
            Path staged = resolveStagingPath(relativePath);
            Files.deleteIfExists(staged);
        } catch (IOException ignored) {
            // Best effort cleanup of an already applied staged file.
        }
    }

    private static void report(ProgressListener progress, int percent, String msg) {
        if (progress != null) {
            progress.onProgress(Math.max(0, Math.min(100, percent)), msg);
        }
    }
}
