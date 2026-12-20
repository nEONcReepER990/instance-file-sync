package com.instancesync.fabric.ui;

import com.instancesync.fabric.InstanceSyncClient;
import com.instancesync.fabric.SyncService;
import com.instancesync.sync.SyncManifest.ManifestEntry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Lists files currently tracked in the active Google Drive profile's {@code manifest.json}
 * and allows explicit Safe-Mode removal from cloud storage.
 */
public class CloudFilesScreen extends Screen {
    private final Screen parent;
    private final List<ManifestEntry> cloudEntries = new ArrayList<>();
    private int scrollOffset = 0;
    private boolean loading = false;
    private boolean initialLoadStarted = false;
    private String statusMessage = "";

    public CloudFilesScreen(Screen parent) {
        super(Component.translatable("instancesync.screen.cloud_files"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (!initialLoadStarted) {
            initialLoadStarted = true;
            loadCloudFiles();
        }

        int centerX = this.width / 2;
        int listTop = 48;
        int rowHeight = 22;
        int visibleRows = Math.max(1, (this.height - 100) / rowHeight);

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.refresh"), btn -> loadCloudFiles())
                .bounds(centerX + 120, 22, 60, 18)
                .build());

        for (int i = 0; i < visibleRows && (scrollOffset + i) < cloudEntries.size(); i++) {
            ManifestEntry entry = cloudEntries.get(scrollOffset + i);
            int y = listTop + i * rowHeight;

            String sizeText = formatBytes(entry.size);
            String label = entry.relativePath + " (" + sizeText + ")";
            String clipped = this.font.plainSubstrByWidth(label, 255);

            Button infoBtn = Button.builder(Component.literal(clipped), btn -> {})
                    .bounds(centerX - 180, y, 265, 18)
                    .tooltip(Tooltip.create(Component.literal(entry.relativePath + "\nSize: " + sizeText)))
                    .build();
            addRenderableWidget(infoBtn);

            Button deleteBtn = Button.builder(Component.translatable("instancesync.button.delete_cloud"), btn -> deleteEntry(entry))
                    .bounds(centerX + 90, y, 90, 18)
                    .tooltip(Tooltip.create(Component.literal("Move file to Google Drive trash and mark deleted for other devices")))
                    .build();
            deleteBtn.active = !loading;
            addRenderableWidget(deleteBtn);
        }

        if (cloudEntries.size() > visibleRows) {
            addRenderableWidget(Button.builder(Component.literal("▲"), btn -> {
                        if (scrollOffset > 0) {
                            scrollOffset--;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop, 20, 20)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("▼"), btn -> {
                        if (scrollOffset + visibleRows < cloudEntries.size()) {
                            scrollOffset++;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop + 24, 20, 20)
                    .build());
        }

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.done"), btn -> onClose())
                .bounds(centerX - 60, this.height - 28, 120, 20)
                .build());
    }

    private void loadCloudFiles() {
        SyncService service = SyncService.get();
        if (!service.getOAuthManager().isConnected()) {
            statusMessage = "Not connected to Google Drive.";
            cloudEntries.clear();
            return;
        }
        loading = true;
        statusMessage = "Loading cloud manifest...";
        service.fetchRemoteManifestAsync().whenComplete((manifest, err) -> this.minecraft.execute(() -> {
            loading = false;
            if (err != null) {
                Throwable cause = err.getCause() != null ? err.getCause() : err;
                statusMessage = "Error: " + cause.getMessage();
            } else {
                cloudEntries.clear();
                manifest.entries.values().stream()
                        .filter(e -> !e.deleted)
                        .sorted(Comparator.comparing(e -> e.relativePath))
                        .forEach(cloudEntries::add);
                scrollOffset = 0;
                statusMessage = cloudEntries.isEmpty() ? "No files synced in this Drive folder yet." : cloudEntries.size() + " synced file(s) in cloud";
            }
            rebuildWidgets();
        }));
    }

    private void deleteEntry(ManifestEntry entry) {
        if (loading) {
            return;
        }
        loading = true;
        statusMessage = "Removing " + entry.relativePath + " from cloud...";
        rebuildWidgets();

        SyncService.get().deleteFromCloudAsync(entry.relativePath).whenComplete((ignored, err) -> this.minecraft.execute(() -> {
            loading = false;
            if (err != null) {
                Throwable cause = err.getCause() != null ? err.getCause() : err;
                statusMessage = "Delete failed: " + cause.getMessage();
                rebuildWidgets();
            } else {
                InstanceSyncClient.showSyncToast(this.minecraft, "Removed from Cloud", entry.relativePath);
                loadCloudFiles();
            }
        }));
    }

    private static String formatBytes(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024 * 1024) {
            return String.format("%.1f KB", bytes / 1024.0);
        }
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.centeredText(this.font, this.title, this.width / 2, 10, 0xFFFFFF);
        if (!statusMessage.isEmpty()) {
            guiGraphics.centeredText(this.font, Component.literal(statusMessage), this.width / 2, 26, 0xFFCC66);
        }
    }
}
