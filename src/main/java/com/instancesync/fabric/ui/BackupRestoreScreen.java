package com.instancesync.fabric.ui;

import com.instancesync.fabric.InstanceSyncClient;
import com.instancesync.fabric.SyncService;
import com.instancesync.sync.BackupManager;
import com.instancesync.sync.BackupManager.BackupEntry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Lists local pre-overwrite backups and lets the user restore any snapshot.
 */
public class BackupRestoreScreen extends Screen {
    private final Screen parent;
    private final List<BackupEntry> backups = new ArrayList<>();
    private int scrollOffset = 0;
    private String statusMessage = "";

    public BackupRestoreScreen(Screen parent) {
        super(Component.translatable("instancesync.screen.backups"));
        this.parent = parent;
        reloadBackups();
    }

    private void reloadBackups() {
        backups.clear();
        try {
            backups.addAll(BackupManager.listBackups(SyncService.get().getInstanceDir()));
            if (backups.isEmpty()) {
                statusMessage = "No local backups created yet.";
            }
        } catch (IOException e) {
            statusMessage = "Failed to load backups: " + e.getMessage();
        }
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int listTop = 44;
        int rowHeight = 22;
        int visibleRows = Math.max(1, (this.height - 96) / rowHeight);

        for (int i = 0; i < visibleRows && (scrollOffset + i) < backups.size(); i++) {
            BackupEntry entry = backups.get(scrollOffset + i);
            int y = listTop + i * rowHeight;

            String label = entry.timestampDir() + " | " + entry.relativePath();
            String clipped = this.font.plainSubstrByWidth(label, 270);
            addRenderableWidget(Button.builder(Component.literal(clipped), btn -> {})
                    .bounds(centerX - 180, y, 285, 18)
                    .build());

            addRenderableWidget(Button.builder(Component.literal("Restore"), btn -> {
                        try {
                            BackupManager.restoreBackup(SyncService.get().getInstanceDir(), entry);
                            statusMessage = "Restored " + entry.relativePath();
                            InstanceSyncClient.showSyncToast(this.minecraft, "Backup Restored", entry.relativePath());
                        } catch (IOException e) {
                            statusMessage = "Restore failed: " + e.getMessage();
                        }
                    })
                    .bounds(centerX + 110, y, 70, 18)
                    .build());
        }

        if (backups.size() > visibleRows) {
            addRenderableWidget(Button.builder(Component.literal("▲"), btn -> {
                        if (scrollOffset > 0) {
                            scrollOffset--;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop, 20, 20)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("▼"), btn -> {
                        if (scrollOffset + visibleRows < backups.size()) {
                            scrollOffset++;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop + 24, 20, 20)
                    .build());
        }

        addRenderableWidget(Button.builder(Component.literal("Done"), btn -> onClose())
                .bounds(centerX - 60, this.height - 28, 120, 20)
                .build());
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
            guiGraphics.centeredText(this.font, Component.literal(statusMessage), this.width / 2, 24, 0xFFCC66);
        }
    }
}
