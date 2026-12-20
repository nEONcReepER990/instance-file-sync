package com.instancesync.drive;

import java.time.Instant;
import java.util.List;

public final class DriveModels {
    private DriveModels() {
    }

    public static final String FOLDER_MIME_TYPE = "application/vnd.google-apps.folder";

    public record DriveFile(
            String id,
            String name,
            String mimeType,
            List<String> parents,
            Instant modifiedTime,
            long size,
            String md5Checksum,
            boolean trashed
    ) {
        public boolean isFolder() {
            return FOLDER_MIME_TYPE.equals(mimeType);
        }
    }
}
