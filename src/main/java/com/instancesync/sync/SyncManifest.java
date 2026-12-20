package com.instancesync.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.instancesync.config.SyncSettings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tracks both the remote {@code manifest.json} on Google Drive and the local
 * {@code sync-state.json} baseline used for 3-way diffing.
 */
public class SyncManifest {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final String MANIFEST_FILE_NAME = "manifest.json";
    public static final String LOCAL_STATE_FILE_NAME = "sync-state.json";

    public int version = 1;
    public String profileName = "Default";
    public String profileFolderId = "";
    public long updatedAtEpochMs = 0L;
    public Map<String, ManifestEntry> entries = new LinkedHashMap<>();

    public static class ManifestEntry {
        public String relativePath = "";
        public String sha256 = "";
        public long modifiedEpochMs = 0L;
        public long size = 0L;
        public String driveFileId = "";
        public boolean deleted = false;
        public long deletedAtEpochMs = 0L;

        public ManifestEntry() {
        }

        public ManifestEntry(String relativePath, String sha256, long modifiedEpochMs, long size, String driveFileId) {
            this.relativePath = relativePath;
            this.sha256 = sha256;
            this.modifiedEpochMs = modifiedEpochMs;
            this.size = size;
            this.driveFileId = driveFileId;
        }

        public ManifestEntry copy() {
            ManifestEntry c = new ManifestEntry(relativePath, sha256, modifiedEpochMs, size, driveFileId);
            c.deleted = deleted;
            c.deletedAtEpochMs = deletedAtEpochMs;
            return c;
        }
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    public static SyncManifest fromJson(String json) {
        if (json == null || json.isBlank()) {
            return new SyncManifest();
        }
        SyncManifest parsed = GSON.fromJson(json, SyncManifest.class);
        if (parsed == null) {
            return new SyncManifest();
        }
        if (parsed.entries == null) {
            parsed.entries = new LinkedHashMap<>();
        }
        return parsed;
    }

    public static SyncManifest loadLocalState(Path instanceDir) {
        Path path = SyncSettings.getModDataDir(instanceDir).resolve(LOCAL_STATE_FILE_NAME);
        if (!Files.exists(path)) {
            return new SyncManifest();
        }
        try {
            return fromJson(Files.readString(path, StandardCharsets.UTF_8));
        } catch (IOException e) {
            return new SyncManifest();
        }
    }

    public void saveLocalState(Path instanceDir) throws IOException {
        Path path = SyncSettings.getModDataDir(instanceDir).resolve(LOCAL_STATE_FILE_NAME);
        SyncSettings.atomicWriteString(path, toJson());
    }
}
