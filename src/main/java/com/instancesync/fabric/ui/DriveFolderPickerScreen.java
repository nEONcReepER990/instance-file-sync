package com.instancesync.fabric.ui;

import com.instancesync.config.SyncSettings;
import com.instancesync.drive.DriveModels.DriveFile;
import com.instancesync.fabric.SyncService;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Interactive Google Drive folder browser allowing the user to pick where synced files are stored.
 */
public class DriveFolderPickerScreen extends Screen {
    private record FolderCrumb(String id, String name) {
    }

    private final Screen parent;
    private final Deque<FolderCrumb> breadcrumbs = new ArrayDeque<>();
    private final List<DriveFile> folders = new ArrayList<>();
    private EditBox newFolderBox;
    private String statusMessage = "Loading Google Drive folders...";
    private boolean loading = false;
    private boolean initialLoadStarted = false;
    private int scrollOffset = 0;

    public DriveFolderPickerScreen(Screen parent) {
        super(Component.translatable("instancesync.screen.drive_picker"));
        this.parent = parent;
        this.breadcrumbs.push(new FolderCrumb("root", "My Drive"));
    }

    private void loadCurrentFolder() {
        SyncService service = SyncService.get();
        if (!service.getOAuthManager().isConnected()) {
            statusMessage = "Not connected to Google Drive. Connect your account first.";
            folders.clear();
            return;
        }
        loading = true;
        statusMessage = "Loading...";
        String parentId = breadcrumbs.peek().id();
        CompletableFuture.runAsync(() -> {
            try {
                String token = service.getOAuthManager().getValidAccessToken(service.getSettings());
                List<DriveFile> fetched = service.getDriveClient().listFolders(token, parentId);
                this.minecraft.execute(() -> {
                    folders.clear();
                    folders.addAll(fetched);
                    scrollOffset = 0;
                    loading = false;
                    statusMessage = fetched.isEmpty() ? "(Empty folder)" : "";
                    rebuildWidgets();
                });
            } catch (Exception e) {
                this.minecraft.execute(() -> {
                    loading = false;
                    statusMessage = "Error: " + e.getMessage();
                    rebuildWidgets();
                });
            }
        });
    }

    @Override
    protected void init() {
        if (!initialLoadStarted) {
            initialLoadStarted = true;
            loadCurrentFolder();
        }
        int centerX = this.width / 2;
        int listTop = 58;
        int rowHeight = 22;
        int visibleRows = Math.max(1, (this.height - 120) / rowHeight);

        if (breadcrumbs.size() > 1) {
            addRenderableWidget(Button.builder(Component.literal("↑ Up"), btn -> {
                        breadcrumbs.pop();
                        loadCurrentFolder();
                        rebuildWidgets();
                    })
                    .bounds(centerX - 180, 28, 50, 18)
                    .build());
        }

        addRenderableWidget(Button.builder(Component.literal("Refresh"), btn -> loadCurrentFolder())
                .bounds(centerX + 120, 28, 60, 18)
                .build());

        for (int i = 0; i < visibleRows && (scrollOffset + i) < folders.size(); i++) {
            DriveFile folder = folders.get(scrollOffset + i);
            int y = listTop + i * rowHeight;
            addRenderableWidget(Button.builder(Component.literal("[Folder] " + folder.name()), btn -> {
                        breadcrumbs.push(new FolderCrumb(folder.id(), folder.name()));
                        loadCurrentFolder();
                        rebuildWidgets();
                    })
                    .bounds(centerX - 180, y, 360, 18)
                    .build());
        }

        if (folders.size() > visibleRows) {
            addRenderableWidget(Button.builder(Component.literal("▲"), btn -> {
                        if (scrollOffset > 0) {
                            scrollOffset--;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop, 20, 20)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("▼"), btn -> {
                        if (scrollOffset + visibleRows < folders.size()) {
                            scrollOffset++;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop + 24, 20, 20)
                    .build());
        }

        newFolderBox = new EditBox(this.font, centerX - 180, this.height - 54, 240, 18, Component.literal("New folder name"));
        newFolderBox.setHint(Component.literal("New folder name..."));
        addRenderableWidget(newFolderBox);

        addRenderableWidget(Button.builder(Component.literal("Create Folder"), btn -> onCreateFolder())
                .bounds(centerX + 66, this.height - 54, 114, 18)
                .build());

        Button selectFolderBtn = Button.builder(Component.literal("Select This Folder"), btn -> {
                    SyncSettings settings = SyncService.get().getSettings();
                    FolderCrumb current = breadcrumbs.peek();
                    settings.driveFolderId = current.id();
                    settings.driveFolderPathDisplay = buildPathDisplay();
                    SyncService.get().saveSettings();
                    this.minecraft.setScreenAndShow(parent);
                })
                .bounds(centerX - 180, this.height - 28, 130, 20)
                .tooltip(Tooltip.create(Component.literal("root".equals(breadcrumbs.peek().id())
                        ? "Open or create a folder first, or click Use Default"
                        : "Store synced files inside this Google Drive folder")))
                .build();
        selectFolderBtn.active = !"root".equals(breadcrumbs.peek().id());
        addRenderableWidget(selectFolderBtn);

        addRenderableWidget(Button.builder(Component.literal("Use Default"), btn -> {
                    SyncSettings settings = SyncService.get().getSettings();
                    settings.driveFolderId = "";
                    settings.driveFolderPathDisplay = "MinecraftSync/" + settings.profileName;
                    SyncService.get().saveSettings();
                    this.minecraft.setScreenAndShow(parent);
                })
                .bounds(centerX - 44, this.height - 28, 110, 20)
                .build());

        addRenderableWidget(Button.builder(Component.literal("Cancel"), btn -> onClose())
                .bounds(centerX + 72, this.height - 28, 108, 20)
                .build());
    }

    private void onCreateFolder() {
        String name = newFolderBox.getValue().trim();
        if (name.isEmpty() || loading) {
            return;
        }
        SyncService service = SyncService.get();
        String parentId = breadcrumbs.peek().id();
        loading = true;
        statusMessage = "Creating folder...";
        CompletableFuture.runAsync(() -> {
            try {
                String token = service.getOAuthManager().getValidAccessToken(service.getSettings());
                service.getDriveClient().findOrCreateFolder(token, name, parentId);
                this.minecraft.execute(this::loadCurrentFolder);
            } catch (Exception e) {
                this.minecraft.execute(() -> {
                    loading = false;
                    statusMessage = "Create failed: " + e.getMessage();
                });
            }
        });
    }

    private String buildPathDisplay() {
        List<FolderCrumb> list = new ArrayList<>(breadcrumbs);
        StringBuilder sb = new StringBuilder();
        for (int i = list.size() - 1; i >= 0; i--) {
            if (!sb.isEmpty()) {
                sb.append('/');
            }
            sb.append(list.get(i).name());
        }
        return sb.toString();
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.centeredText(this.font, this.title, this.width / 2, 8, 0xFFFFFF);
        guiGraphics.centeredText(this.font, Component.literal(buildPathDisplay()), this.width / 2, 32, 0xCCCCCC);
        if (!statusMessage.isEmpty()) {
            guiGraphics.centeredText(this.font, Component.literal(statusMessage), this.width / 2, 46, 0xFFCC66);
        }
    }
}
