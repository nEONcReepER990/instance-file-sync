package com.instancesync.fabric.ui;

import com.instancesync.auth.OAuthManager;
import com.instancesync.config.SyncSettings;
import com.instancesync.fabric.SyncService;
import com.instancesync.sync.SyncEngine.SyncResult;
import com.instancesync.sync.LogManager;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.awt.Desktop;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Main hub screen for connecting Google Drive, choosing Drive destination & instance files,
 * triggering manual sync, and viewing sync logs.
 */
public class SyncManagerScreen extends Screen {
    private final Screen parent;
    private final List<String> logLines = new ArrayList<>();

    private Button connectBtn;
    private Button syncNowBtn;
    private Button cloudFilesBtn;
    private volatile boolean authInProgress = false;

    private final SyncService.SyncListener syncListener = new SyncService.SyncListener() {
        @Override
        public void onSyncProgress(int percent, String message) {
            if (minecraft != null) {
                minecraft.execute(() -> {
                    if (syncNowBtn != null) {
                        syncNowBtn.setTooltip(Tooltip.create(Component.literal("Syncing: " + percent + "%\n" + message)));
                    }
                    appendLog("[" + percent + "%] " + message);
                });
            }
        }

        @Override
        public void onSyncFinished(SyncResult result) {
            if (minecraft != null) {
                minecraft.execute(() -> {
                    appendLog("--- " + result.summaryText() + " ---");
                    for (String m : result.messages()) {
                        appendLog(m);
                    }
                    if (!result.success() && result.errorMessage() != null) {
                        appendLog("ERROR: " + result.errorMessage());
                    }
                    rebuildWidgets();
                });
            }
        }
    };

    public SyncManagerScreen(Screen parent) {
        super(Component.translatable("instancesync.screen.sync_manager"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        SyncService service = SyncService.get();
        service.removeListener(syncListener);
        service.addListener(syncListener);

        SyncSettings settings = service.getSettings();
        OAuthManager oauth = service.getOAuthManager();

        int centerX = this.width / 2;
        int leftCol = centerX - 155;
        int rightCol = centerX + 5;
        int btnW = 150;
        int btnH = 20;

        Component connectLabel = Component.translatable(authInProgress
                ? "instancesync.button.waiting_browser"
                : (oauth.isConnected() ? "instancesync.button.disconnect" : "instancesync.button.connect"));
        connectBtn = Button.builder(connectLabel, btn -> onConnectClicked())
                .bounds(leftCol, 52, btnW, btnH)
                .build();
        connectBtn.active = !authInProgress;
        addRenderableWidget(connectBtn);

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.settings_yacl"), btn ->
                        this.minecraft.setScreenAndShow(ConfigScreenFactory.create(this)))
                .bounds(rightCol, 52, btnW, btnH)
                .build());

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.choose_drive_folder"), btn ->
                        this.minecraft.setScreenAndShow(new DriveFolderPickerScreen(this)))
                .bounds(leftCol, 78, btnW, btnH)
                .build());

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.choose_files"), btn ->
                        this.minecraft.setScreenAndShow(new FilePickerScreen(this)))
                .bounds(rightCol, 78, btnW, btnH)
                .build());

        int thirdW = 100;
        syncNowBtn = Button.builder(
                        Component.translatable(service.isSyncing() ? "instancesync.button.syncing" : "instancesync.button.sync_now"),
                        btn -> onSyncNowClicked())
                .bounds(leftCol, 104, thirdW, btnH)
                .tooltip(Tooltip.create(Component.literal(service.isSyncing()
                        ? "Syncing: " + service.getProgressPercent() + "%\n" + service.getStatusText()
                        : "Sync chosen files with Google Drive")))
                .build();
        syncNowBtn.active = oauth.isConnected() && !service.isSyncing() && !authInProgress;
        addRenderableWidget(syncNowBtn);

        cloudFilesBtn = Button.builder(Component.translatable("instancesync.button.cloud_files"), btn ->
                        this.minecraft.setScreenAndShow(new CloudFilesScreen(this)))
                .bounds(leftCol + thirdW + 5, 104, thirdW, btnH)
                .tooltip(Tooltip.create(Component.literal("Inspect or delete files stored in Google Drive")))
                .build();
        cloudFilesBtn.active = oauth.isConnected() && !service.isSyncing() && !authInProgress;
        addRenderableWidget(cloudFilesBtn);

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.restore_backup"), btn ->
                        this.minecraft.setScreenAndShow(new BackupRestoreScreen(this)))
                .bounds(leftCol + (thirdW + 5) * 2, 104, thirdW, btnH)
                .build());

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.open_sync_folder"), btn -> openSyncFolder())
                .bounds(leftCol, 130, btnW, btnH)
                .tooltip(Tooltip.create(Component.literal("Downloaded files wait in .instance-sync. Quit the game, then copy them into the instance and overwrite old files.")))
                .build());

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.staged_files"), btn ->
                        this.minecraft.setScreenAndShow(new StagedFilesScreen(this)))
                .bounds(rightCol, 130, btnW, btnH)
                .tooltip(Tooltip.create(Component.literal("List files waiting in .instance-sync and copy them into the instance.")))
                .build());

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.done"), btn -> onClose())
                .bounds(centerX - 60, this.height - 28, 120, 20)
                .build());

        if (logLines.isEmpty()) {
            SyncResult last = service.getLastSyncResult();
            if (last != null) {
                logLines.add(last.summaryText());
                logLines.addAll(last.messages());
            } else {
                logLines.add("Status: " + service.getStatusText());
                logLines.add("Included paths: " + String.join(", ", settings.includedPaths));
            }
        }
    }

    private void onConnectClicked() {
        SyncService service = SyncService.get();
        OAuthManager oauth = service.getOAuthManager();
        if (oauth.isConnected()) {
            oauth.disconnect();
            appendLog("Disconnected from Google Drive.");
            rebuildWidgets();
            return;
        }
        if (!oauth.hasClientIdConfigured(service.getSettings())) {
            appendLog("Missing Google OAuth Client ID. Open 'Settings (YACL)' -> 'Google Drive & OAuth' to enter your Client ID.");
            return;
        }
        authInProgress = true;
        connectBtn.active = false;
        connectBtn.setMessage(Component.literal("Waiting for Browser..."));
        appendLog("Opening browser for Google Drive authentication...");

        CompletableFuture.runAsync(() -> {
            try {
                var creds = oauth.authenticateInteractive(service.getSettings());
                this.minecraft.execute(() -> {
                    authInProgress = false;
                    appendLog("Connected as " + (creds.accountEmail.isEmpty() ? "Google User" : creds.accountEmail));
                    rebuildWidgets();
                });
            } catch (Exception e) {
                this.minecraft.execute(() -> {
                    authInProgress = false;
                    appendLog("Auth error: " + e.getMessage());
                    rebuildWidgets();
                });
            }
        });
    }

    private void onSyncNowClicked() {
        SyncService service = SyncService.get();
        if (service.isSyncing()) {
            return;
        }
        logLines.clear();
        appendLog("Starting sync...");
        syncNowBtn.active = false;
        syncNowBtn.setMessage(Component.translatable("instancesync.button.syncing"));
        syncNowBtn.setTooltip(Tooltip.create(Component.literal("Syncing: 0%\nStarting sync...")));
        if (cloudFilesBtn != null) {
            cloudFilesBtn.active = false;
        }

        service.runSyncAsync(null, null);
    }

    private void openSyncFolder() {
        Path stagingDir = LogManager.getStagingDir(SyncService.get().getInstanceDir());
        try {
            Files.createDirectories(stagingDir);
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.OPEN)) {
                Desktop.getDesktop().open(stagingDir.toFile());
                appendLog("Opened " + stagingDir);
            } else {
                appendLog("Open this folder manually: " + stagingDir);
            }
        } catch (Exception e) {
            appendLog("Could not open folder: " + stagingDir + " (" + e.getMessage() + ")");
        }
    }

    private void appendLog(String line) {
        logLines.add(line);
        while (logLines.size() > 100) {
            logLines.remove(0);
        }
    }

    @Override
    public void removed() {
        SyncService.get().removeListener(syncListener);
        super.removed();
    }

    @Override
    public void onClose() {
        SyncService.get().removeListener(syncListener);
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);

        SyncService service = SyncService.get();
        SyncSettings settings = service.getSettings();
        OAuthManager oauth = service.getOAuthManager();

        guiGraphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFF);

        String accountInfo = oauth.isConnected()
                ? "Account: " + (oauth.getConnectedEmail().isEmpty() ? "Connected" : oauth.getConnectedEmail())
                : "Account: Not connected";
        String driveDest = "Drive Folder: " + settings.getEffectiveDriveDisplay();
        guiGraphics.centeredText(this.font, Component.literal(accountInfo), this.width / 2, 26, oauth.isConnected() ? 0x55FF55 : 0xFFAA55);
        guiGraphics.centeredText(this.font, Component.literal(driveDest), this.width / 2, 38, 0xCCCCCC);

        int logTop = 160;
        int logBottom = this.height - 36;
        int boxLeft = this.width / 2 - 190;
        int boxRight = this.width / 2 + 190;
        guiGraphics.fill(boxLeft, logTop, boxRight, logBottom, 0x88000000);

        int maxLines = Math.max(1, (logBottom - logTop - 8) / 10);
        int start = Math.max(0, logLines.size() - maxLines);
        int y = logTop + 5;
        for (int i = start; i < logLines.size(); i++) {
            String line = this.font.plainSubstrByWidth(logLines.get(i), boxRight - boxLeft - 10);
            guiGraphics.text(this.font, line, boxLeft + 5, y, 0xDDDDDD, false);
            y += 10;
        }
    }
}
