package com.instancesync.sync;

import com.instancesync.drive.DriveException;

import java.nio.file.Path;
import java.time.Instant;

/**
 * Abstraction over remote cloud storage so {@link SyncEngine} can run against
 * Google Drive in production and an in-memory fake in unit tests.
 */
public interface RemoteStorage {
    /**
     * Ensures the target profile folder and its {@code files/} subfolder exist.
     *
     * @return the resolved remote profile folder ID.
     */
    String resolveProfileFolder(String driveFolderId, String fallbackPath) throws Exception;

    SyncManifest downloadManifest(String profileFolderId) throws Exception;

    void uploadManifest(String profileFolderId, SyncManifest manifest) throws Exception;

    /**
     * Uploads a local file to {@code files/<relativePath>} under the profile folder.
     *
     * @return the resulting remote file ID.
     */
    String uploadFile(String profileFolderId, String relativePath, String existingFileId,
                      Path localFile, Instant modifiedTime) throws Exception;

    /**
     * Copies an existing remote file to {@code files/<relativePath>} under the profile folder,
     * without sending local file bytes.
     *
     * @return the resulting remote file ID.
     */
    String copyFile(String sourceFileId, String relativePath, String profileFolderId) throws Exception;

    void downloadFile(String remoteFileId, Path destinationTmp) throws Exception;

    void trashFile(String remoteFileId) throws DriveException, Exception;
}
