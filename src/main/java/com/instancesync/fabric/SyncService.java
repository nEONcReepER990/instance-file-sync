package com.instancesync.fabric;

import com.instancesync.auth.OAuthManager;
import com.instancesync.config.SyncSettings;
import com.instancesync.drive.DriveClient;
import com.instancesync.sync.GoogleDriveStorage;
import com.instancesync.sync.LogManager;
import com.instancesync.sync.SyncEngine;
import com.instancesync.sync.SyncEngine.SyncResult;
import com.instancesync.sync.SyncManifest;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * Coordinates settings, OAuth, Drive client, and serialized sync execution.
 */
public final class SyncService {
    public static final Logger LOGGER = LoggerFactory.getLogger("instance-file-sync");
    private static volatile SyncService instance;

    private final Path instanceDir;
    private final OAuthManager oauthManager;
    private final DriveClient driveClient;
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "InstanceFileSync-Worker");
        t.setDaemon(true);
        return t;
    });

    public interface SyncListener {
        default void onSyncProgress(int percent, String message) {}
        default void onSyncFinished(SyncResult result) {}
    }

    private final List<SyncListener> listeners = new CopyOnWriteArrayList<>();

    private volatile SyncSettings settings;
    private volatile boolean syncing = false;
    private volatile int progressPercent = 0;
    private volatile String statusText = "Idle";
    private volatile SyncResult lastSyncResult;
    private volatile Path launchLogFile;

    private SyncService(Path instanceDir) {
        this.instanceDir = instanceDir;
        this.settings = SyncSettings.load(instanceDir);
        this.oauthManager = new OAuthManager(instanceDir);
        this.driveClient = new DriveClient();
        this.launchLogFile = LogManager.startLaunchLog(instanceDir, this.settings.maxLogFiles);
    }

    public static SyncService get() {
        if (instance == null) {
            synchronized (SyncService.class) {
                if (instance == null) {
                    instance = new SyncService(FabricLoader.getInstance().getGameDir());
                }
            }
        }
        return instance;
    }

    public Path getInstanceDir() {
        return instanceDir;
    }

    public SyncSettings getSettings() {
        return settings;
    }

    public void reloadSettings() {
        this.settings = SyncSettings.load(instanceDir);
    }

    public void saveSettings() {
        try {
            settings.save(instanceDir);
        } catch (Exception e) {
            LOGGER.error("Failed to save settings", e);
        }
    }

    public OAuthManager getOAuthManager() {
        return oauthManager;
    }

    public DriveClient getDriveClient() {
        return driveClient;
    }

    public boolean isSyncing() {
        return syncing;
    }

    public int getProgressPercent() {
        return progressPercent;
    }

    public String getStatusText() {
        return statusText;
    }

    public SyncResult getLastSyncResult() {
        return lastSyncResult;
    }

    public void addListener(SyncListener listener) {
        if (listener != null) {
            listeners.add(listener);
        }
    }

    public void removeListener(SyncListener listener) {
        listeners.remove(listener);
    }

    public CompletableFuture<SyncManifest> fetchRemoteManifestAsync() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                GoogleDriveStorage storage = new GoogleDriveStorage(oauthManager, driveClient, settings);
                SyncEngine engine = new SyncEngine(instanceDir, storage);
                return engine.fetchRemoteManifest(settings);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }, syncExecutor);
    }

    public CompletableFuture<Void> deleteFromCloudAsync(String relativePath) {
        return CompletableFuture.runAsync(() -> {
            try {
                GoogleDriveStorage storage = new GoogleDriveStorage(oauthManager, driveClient, settings);
                SyncEngine engine = new SyncEngine(instanceDir, storage);
                engine.deleteFromCloud(settings, relativePath);
            } catch (Exception e) {
                throw new RuntimeException(e.getMessage(), e);
            }
        }, syncExecutor);
    }

    public CompletableFuture<SyncResult> runSyncAsync(SyncEngine.ProgressListener progressListener, Consumer<SyncResult> onComplete) {
        return CompletableFuture.supplyAsync(() -> {
            SyncResult result = runSyncInternal(progressListener, true);
            if (onComplete != null) {
                onComplete.accept(result);
            }
            for (SyncListener l : listeners) {
                l.onSyncFinished(result);
            }
            return result;
        }, syncExecutor);
    }

    /** Downloads changed or new cloud files to staging only. No uploads. */
    public CompletableFuture<SyncResult> runDownloadOnlyAsync() {
        return CompletableFuture.supplyAsync(() -> {
            SyncResult result = runSyncInternal(null, false);
            for (SyncListener l : listeners) {
                l.onSyncFinished(result);
            }
            return result;
        }, syncExecutor);
    }

    public SyncResult runSyncBlocking(Duration timeout, SyncEngine.ProgressListener progressListener) {
        Future<SyncResult> future = syncExecutor.submit(() -> runSyncInternal(progressListener, true));
        try {
            return future.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            SyncResult err = new SyncResult(false, 0, 0, 0, 0, 0, List.of(),
                    "Sync timed out after " + timeout.toSeconds() + "s and was stopped.");
            this.lastSyncResult = err;
            return err;
        } catch (Exception e) {
            future.cancel(true);
            SyncResult err = new SyncResult(false, 0, 0, 0, 0, 0, List.of(), "Sync timed out or interrupted: " + e.getMessage());
            this.lastSyncResult = err;
            return err;
        }
    }

    private SyncResult runSyncInternal(SyncEngine.ProgressListener progressListener, boolean uploads) {
        if (!settings.enabled) {
            SyncResult disabled = new SyncResult(false, 0, 0, 0, 0, 0, List.of(), "Sync is disabled in settings.");
            this.lastSyncResult = disabled;
            writeLaunchLog(disabled);
            return disabled;
        }
        if (!oauthManager.isConnected()) {
            SyncResult notConnected = new SyncResult(false, 0, 0, 0, 0, 0, List.of(), "Not connected to Google Drive.");
            this.lastSyncResult = notConnected;
            writeLaunchLog(notConnected);
            return notConnected;
        }
        syncing = true;
        progressPercent = 0;
        statusText = "Starting sync...";
        try {
            GoogleDriveStorage storage = new GoogleDriveStorage(oauthManager, driveClient, settings);
            SyncEngine engine = new SyncEngine(instanceDir, storage);
            SyncResult result = engine.syncWithProgress(settings, (percent, msg) -> {
                progressPercent = percent;
                statusText = msg;
                if (progressListener != null) {
                    progressListener.onProgress(percent, msg);
                }
                for (SyncListener l : listeners) {
                    l.onSyncProgress(percent, msg);
                }
            }, uploads);
            this.lastSyncResult = result;
            progressPercent = result.success() ? 100 : progressPercent;
            statusText = result.summaryText();
            writeLaunchLog(result);
            return result;
        } finally {
            syncing = false;
            // Clear a possible interrupt from a timed-out sync before this worker runs again.
            Thread.interrupted();
        }
    }

    private void writeLaunchLog(SyncResult result) {
        Path logFile = this.launchLogFile;
        if (logFile == null) {
            return;
        }
        LogManager.append(logFile, "=== Sync ===");
        LogManager.append(logFile, result.summaryText());
        for (String message : result.messages()) {
            LogManager.append(logFile, message);
        }
        if (!result.success() && result.errorMessage() != null) {
            LogManager.append(logFile, "ERROR: " + result.errorMessage());
        }
    }
}
