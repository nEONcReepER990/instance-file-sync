package com.instancesync.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Persistent user settings stored inside the Minecraft instance at
 * {@code <instance>/config/instance-file-sync/settings.json}.
 */
public class SyncSettings {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final String MOD_CONFIG_DIR_NAME = "instance-file-sync";
    public static final String SETTINGS_FILE_NAME = "settings.json";

    public boolean enabled = true;
    public boolean syncOnLaunch = true;
    public boolean syncOnExit = true;

    /** Old setting name, read once and then cleared. */
    @SerializedName("syncOnPreLaunch")
    private Boolean legacySyncOnPreLaunch;
    public boolean autoDownloadCloudFiles = true;
    public String profileName = "Default";

    /**
     * Google Drive folder ID where this profile's {@code files/} and {@code manifest.json} live.
     * When blank, the mod auto-resolves {@code MinecraftSync/<profileName>} in Drive root.
     */
    public String driveFolderId = "";
    public String driveFolderPathDisplay = "MinecraftSync/Default";

    public List<String> includedPaths = new ArrayList<>(List.of(
            "config",
            "options.txt",
            "servers.dat"
    ));

    public List<String> excludedGlobs = new ArrayList<>(List.of(
            "logs/**",
            "crash-reports/**",
            "mods/**",
            ".fabric/**",
            ".mixin.out/**",
            "**/session.lock",
            "config/instance-file-sync/**"
    ));

    public int maxBackupsPerFile = 10;
    public long maxFileSizeMb = 100;

    /**
     * How many launch log files to keep in {@code <instance>/.instance-sync/logs}.
     * Range 0 (no logs) to 50. The oldest logs are deleted first.
     */
    public int maxLogFiles = 10;

    /**
     * Optional user-supplied Google Cloud Desktop OAuth 2.0 Client ID & Secret.
     */
    public String customOAuthClientId = "";
    public String customOAuthClientSecret = "";

    public String getEffectiveDriveDisplay() {
        if (driveFolderId != null && !driveFolderId.isBlank()) {
            return (driveFolderPathDisplay != null && !driveFolderPathDisplay.isBlank())
                    ? driveFolderPathDisplay
                    : driveFolderId;
        }
        return "MinecraftSync/" + profileName;
    }

    public static Path getModDataDir(Path instanceDir) {
        return instanceDir.resolve("config").resolve(MOD_CONFIG_DIR_NAME);
    }

    public static SyncSettings load(Path instanceDir) {
        Path file = getModDataDir(instanceDir).resolve(SETTINGS_FILE_NAME);
        if (!Files.exists(file)) {
            SyncSettings defaults = new SyncSettings();
            try {
                defaults.save(instanceDir);
            } catch (IOException ignored) {
                // Best-effort initial creation
            }
            return defaults;
        }
        try {
            String json = Files.readString(file, StandardCharsets.UTF_8);
            SyncSettings loaded = GSON.fromJson(json, SyncSettings.class);
            if (loaded == null) {
                return new SyncSettings();
            }
            loaded.ensureDefaults();
            return loaded;
        } catch (Exception e) {
            return new SyncSettings();
        }
    }

    public void ensureDefaults() {
        if (legacySyncOnPreLaunch != null) {
            syncOnLaunch = legacySyncOnPreLaunch;
            legacySyncOnPreLaunch = null;
        }
        if (profileName == null || profileName.isBlank()) {
            profileName = "Default";
        }
        if (driveFolderId == null) {
            driveFolderId = "";
        }
        if (driveFolderPathDisplay == null || driveFolderPathDisplay.isBlank()) {
            driveFolderPathDisplay = "MinecraftSync/" + profileName;
        }
        if (includedPaths == null) {
            includedPaths = new ArrayList<>();
        }
        if (excludedGlobs == null) {
            excludedGlobs = new ArrayList<>();
        }
        if (maxBackupsPerFile < 1) {
            maxBackupsPerFile = 10;
        }
        if (maxFileSizeMb < 1) {
            maxFileSizeMb = 100;
        }
        if (maxLogFiles < 0) {
            maxLogFiles = 10;
        }
        if (maxLogFiles > 50) {
            maxLogFiles = 50;
        }
        if (customOAuthClientId == null) {
            customOAuthClientId = "";
        }
        if (customOAuthClientSecret == null) {
            customOAuthClientSecret = "";
        }
    }

    public void save(Path instanceDir) throws IOException {
        ensureDefaults();
        Path dir = getModDataDir(instanceDir);
        Files.createDirectories(dir);
        Path target = dir.resolve(SETTINGS_FILE_NAME);
        atomicWriteString(target, GSON.toJson(this));
    }

    public static void atomicWriteString(Path target, String content) throws IOException {
        Files.createDirectories(target.getParent());
        Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(tmp, content, StandardCharsets.UTF_8);
        try {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
