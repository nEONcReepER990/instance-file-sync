package com.instancesync.sync;

import com.instancesync.auth.OAuthManager;
import com.instancesync.config.SyncSettings;
import com.instancesync.drive.DriveClient;
import com.instancesync.drive.DriveException;
import com.instancesync.drive.DriveModels.DriveFile;

import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * {@link RemoteStorage} implementation backed by Google Drive REST API v3.
 */
public class GoogleDriveStorage implements RemoteStorage {
    private static final String FILES_ROOT_NAME = "files";

    private final OAuthManager oauthManager;
    private final DriveClient driveClient;
    private final SyncSettings settings;

    private final Map<String, String> folderIdCache = new HashMap<>();
    private String cachedManifestFileId;
    private String cachedFilesRootId;

    public GoogleDriveStorage(OAuthManager oauthManager, DriveClient driveClient, SyncSettings settings) {
        this.oauthManager = oauthManager;
        this.driveClient = driveClient;
        this.settings = settings;
    }

    @Override
    public String resolveProfileFolder(String driveFolderId, String fallbackPath) throws Exception {
        String token = oauthManager.getValidAccessToken(settings);
        DriveFile folder;
        if (driveFolderId != null && !driveFolderId.isBlank()) {
            folder = driveClient.getFileMetadata(token, driveFolderId.trim());
            if (folder.trashed() || !folder.isFolder()) {
                throw new DriveException("Selected Google Drive folder is invalid or trashed.");
            }
        } else {
            String path = (fallbackPath == null || fallbackPath.isBlank()) ? "MinecraftSync/Default" : fallbackPath;
            folder = driveClient.resolveFolderPath(token, path);
        }
        DriveFile filesFolder = driveClient.findOrCreateFolder(token, FILES_ROOT_NAME, folder.id());
        this.cachedFilesRootId = filesFolder.id();
        return folder.id();
    }

    @Override
    public SyncManifest downloadManifest(String profileFolderId) throws Exception {
        String token = oauthManager.getValidAccessToken(settings);
        DriveFile manifestFile = driveClient.findFileByName(token, SyncManifest.MANIFEST_FILE_NAME, profileFolderId);
        if (manifestFile == null) {
            this.cachedManifestFileId = null;
            return new SyncManifest();
        }
        this.cachedManifestFileId = manifestFile.id();
        String json = driveClient.downloadText(token, manifestFile.id());
        return SyncManifest.fromJson(json);
    }

    @Override
    public void uploadManifest(String profileFolderId, SyncManifest manifest) throws Exception {
        String token = oauthManager.getValidAccessToken(settings);
        if (cachedManifestFileId == null) {
            DriveFile existing = driveClient.findFileByName(token, SyncManifest.MANIFEST_FILE_NAME, profileFolderId);
            if (existing != null) {
                cachedManifestFileId = existing.id();
            }
        }
        DriveFile uploaded = driveClient.uploadText(
                token,
                SyncManifest.MANIFEST_FILE_NAME,
                profileFolderId,
                cachedManifestFileId,
                manifest.toJson()
        );
        cachedManifestFileId = uploaded.id();
    }

    @Override
    public String uploadFile(String profileFolderId, String relativePath, String existingFileId,
                             Path localFile, Instant modifiedTime) throws Exception {
        String token = oauthManager.getValidAccessToken(settings);
        String norm = PathFilter.normalizeRelativePath(relativePath);
        int lastSlash = norm.lastIndexOf('/');
        String fileName = lastSlash >= 0 ? norm.substring(lastSlash + 1) : norm;
        String parentDirRel = lastSlash >= 0 ? norm.substring(0, lastSlash) : "";

        String parentFolderId = resolveRemoteFilesSubdir(token, profileFolderId, parentDirRel);

        String targetFileId = existingFileId;
        if (targetFileId != null && !targetFileId.isBlank()) {
            try {
                DriveFile meta = driveClient.getFileMetadata(token, targetFileId);
                if (meta.trashed()) {
                    targetFileId = null;
                }
            } catch (DriveException e) {
                if (e.getStatusCode() == 404) {
                    targetFileId = null;
                } else {
                    throw e;
                }
            }
        }
        if (targetFileId == null || targetFileId.isBlank()) {
            DriveFile byName = driveClient.findFileByName(token, fileName, parentFolderId);
            if (byName != null && !byName.isFolder()) {
                targetFileId = byName.id();
            }
        }

        DriveFile uploaded = driveClient.uploadFile(token, fileName, parentFolderId, targetFileId, localFile, modifiedTime);
        return uploaded.id();
    }

    @Override
    public String copyFile(String sourceFileId, String relativePath, String profileFolderId) throws Exception {
        String token = oauthManager.getValidAccessToken(settings);
        String norm = PathFilter.normalizeRelativePath(relativePath);
        int lastSlash = norm.lastIndexOf('/');
        String fileName = lastSlash >= 0 ? norm.substring(lastSlash + 1) : norm;
        String parentDirRel = lastSlash >= 0 ? norm.substring(0, lastSlash) : "";
        String parentFolderId = resolveRemoteFilesSubdir(token, profileFolderId, parentDirRel);
        DriveFile copied = driveClient.copyFile(token, sourceFileId, fileName, parentFolderId);
        return copied.id();
    }

    @Override
    public void downloadFile(String remoteFileId, Path destinationTmp) throws Exception {
        String token = oauthManager.getValidAccessToken(settings);
        driveClient.downloadFile(token, remoteFileId, destinationTmp);
    }

    @Override
    public void trashFile(String remoteFileId) throws Exception {
        if (remoteFileId == null || remoteFileId.isBlank()) {
            return;
        }
        String token = oauthManager.getValidAccessToken(settings);
        try {
            driveClient.trashFile(token, remoteFileId);
        } catch (DriveException e) {
            if (e.getStatusCode() != 404) {
                throw e;
            }
        }
    }

    private String resolveRemoteFilesSubdir(String token, String profileFolderId, String dirRelPath) throws DriveException {
        if (cachedFilesRootId == null) {
            cachedFilesRootId = driveClient.findOrCreateFolder(token, FILES_ROOT_NAME, profileFolderId).id();
        }
        if (dirRelPath == null || dirRelPath.isEmpty()) {
            return cachedFilesRootId;
        }
        if (folderIdCache.containsKey(dirRelPath)) {
            return folderIdCache.get(dirRelPath);
        }
        String currentParent = cachedFilesRootId;
        StringBuilder pathSoFar = new StringBuilder();
        for (String segment : dirRelPath.split("/")) {
            if (segment.isEmpty()) {
                continue;
            }
            if (!pathSoFar.isEmpty()) {
                pathSoFar.append('/');
            }
            pathSoFar.append(segment);
            String key = pathSoFar.toString();
            String cached = folderIdCache.get(key);
            if (cached != null) {
                currentParent = cached;
            } else {
                DriveFile folder = driveClient.findOrCreateFolder(token, segment, currentParent);
                folderIdCache.put(key, folder.id());
                currentParent = folder.id();
            }
        }
        return currentParent;
    }
}
