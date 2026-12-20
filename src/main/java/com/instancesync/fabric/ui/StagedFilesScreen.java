package com.instancesync.fabric.ui;

import com.instancesync.fabric.InstanceSyncClient;
import com.instancesync.fabric.SyncService;
import com.instancesync.sync.StagedFiles;
import com.instancesync.sync.StagedFiles.StagedEntry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Lists files waiting in {@code <instance>/.instance-sync} and lets the user apply them.
 */
public class StagedFilesScreen extends Screen {
    private static final String WARNING = "Close Minecraft before you apply files. Configs loaded now stay in memory until restart.";

    private final Screen parent;
    private final List<StagedEntry> staged = new ArrayList<>();
    private int scrollOffset = 0;
    private String statusMessage = "";

    public StagedFilesScreen(Screen parent) {
        super(Component.translatable("instancesync.screen.staged_files"));
        this.parent = parent;
        reloadStaged();
    }

    private void reloadStaged() {
        staged.clear();
        try {
            staged.addAll(StagedFiles.listStaged(SyncService.get().getInstanceDir()));
            if (staged.isEmpty() && statusMessage.isEmpty()) {
                statusMessage = "No staged files. Downloads from Google Drive wait in .instance-sync.";
            }
        } catch (IOException e) {
            statusMessage = "Failed to load staged files: " + e.getMessage();
        }
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int listTop = 52;
        int rowHeight = 22;
        int visibleRows = Math.max(1, (this.height - 104) / rowHeight);

        for (int i = 0; i < visibleRows && (scrollOffset + i) < staged.size(); i++) {
            StagedEntry entry = staged.get(scrollOffset + i);
            int y = listTop + i * rowHeight;
            String status = entry.isNew() ? "New" : "Changed";
            String label = "[" + status + "] " + entry.relativePath() + " (" + formatBytes(entry.size()) + ")";
            String clipped = this.font.plainSubstrByWidth(label, 270);

            addRenderableWidget(Button.builder(Component.literal(clipped), btn -> {})
                    .bounds(centerX - 180, y, 280, 18)
                    .tooltip(Tooltip.create(Component.literal(entry.relativePath() + "\nStatus: " + status)))
                    .build());

            addRenderableWidget(Button.builder(Component.translatable("instancesync.button.apply"), btn -> applyOne(entry))
                    .bounds(centerX + 110, y, 70, 18)
                    .tooltip(Tooltip.create(Component.literal("Copy this file from .instance-sync into the instance. Close Minecraft first.")))
                    .build());
        }

        if (staged.size() > visibleRows) {
            addRenderableWidget(Button.builder(Component.literal("▲"), btn -> {
                        if (scrollOffset > 0) {
                            scrollOffset--;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop, 20, 20)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("▼"), btn -> {
                        if (scrollOffset + visibleRows < staged.size()) {
                            scrollOffset++;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop + 24, 20, 20)
                    .build());
        } else {
            scrollOffset = 0;
        }

        Button applyAllBtn = Button.builder(Component.literal("Apply All (" + staged.size() + ")"), btn -> applyAll())
                .bounds(centerX - 160, this.height - 28, 130, 20)
                .tooltip(Tooltip.create(Component.literal("Copy all staged files into the instance. Close Minecraft first.")))
                .build();
        applyAllBtn.active = !staged.isEmpty();
        addRenderableWidget(applyAllBtn);

        addRenderableWidget(Button.builder(Component.translatable("instancesync.button.done"), btn -> onClose())
                .bounds(centerX + 30, this.height - 28, 120, 20)
                .build());
    }

    private void applyOne(StagedEntry entry) {
        try {
            StagedFiles.applyStaged(SyncService.get().getInstanceDir(), entry.relativePath(),
                    SyncService.get().getSettings().maxBackupsPerFile);
            statusMessage = "Applied " + entry.relativePath() + " (restart Minecraft to load it).";
            InstanceSyncClient.showSyncToast(this.minecraft, "Staged File Applied", entry.relativePath());
        } catch (IOException e) {
            statusMessage = "Apply failed: " + e.getMessage();
        }
        reloadStaged();
        rebuildWidgets();
    }

    private void applyAll() {
        if (staged.isEmpty()) {
            return;
        }
        int applied = 0;
        List<String> errors = new ArrayList<>();
        for (StagedEntry entry : new ArrayList<>(staged)) {
            try {
                StagedFiles.applyStaged(SyncService.get().getInstanceDir(), entry.relativePath(),
                        SyncService.get().getSettings().maxBackupsPerFile);
                applied++;
            } catch (IOException e) {
                errors.add(entry.relativePath() + ": " + e.getMessage());
            }
        }
        if (errors.isEmpty()) {
            statusMessage = "Applied " + applied + " file(s). Restart Minecraft to load them.";
            InstanceSyncClient.showSyncToast(this.minecraft, "Staged Files Applied", applied + " file(s) copied into the instance");
        } else {
            statusMessage = "Applied " + applied + " file(s). Failed: " + String.join("; ", errors);
        }
        reloadStaged();
        rebuildWidgets();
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
        guiGraphics.centeredText(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        guiGraphics.centeredText(this.font, Component.literal(WARNING), this.width / 2, 22, 0xFFAA55);
        if (!statusMessage.isEmpty()) {
            String clipped = this.font.plainSubstrByWidth(statusMessage, this.width - 20);
            guiGraphics.centeredText(this.font, Component.literal(clipped), this.width / 2, 36, 0xFFCC66);
        }
    }
}
