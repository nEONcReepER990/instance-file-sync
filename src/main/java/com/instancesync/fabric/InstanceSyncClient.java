package com.instancesync.fabric;

import com.instancesync.config.SyncSettings;
import com.instancesync.fabric.ui.SyncManagerScreen;
import com.instancesync.sync.SyncEngine.SyncResult;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

import java.time.Duration;

/**
 * Client entrypoint: registers the Title/Pause screen Sync button,
 * the after-launch sync hook, and the on-exit sync hook.
 */
public class InstanceSyncClient implements ClientModInitializer {
    private volatile Screen activeMenuScreen;
    private volatile Button activeMenuSyncBtn;

    @Override
    public void onInitializeClient() {
        SyncService.get().addListener(new SyncService.SyncListener() {
            @Override
            public void onSyncProgress(int percent, String message) {
                Minecraft mc = Minecraft.getInstance();
                mc.execute(() -> {
                    Button btn = activeMenuSyncBtn;
                    if (btn != null) {
                        btn.active = false;
                        btn.setMessage(Component.translatable("instancesync.button.syncing"));
                        btn.setTooltip(Tooltip.create(Component.literal(formatSyncTooltip(percent, message))));
                    }
                });
            }

            @Override
            public void onSyncFinished(SyncResult result) {
                Minecraft mc = Minecraft.getInstance();
                mc.execute(() -> {
                    Button btn = activeMenuSyncBtn;
                    if (btn != null) {
                        btn.active = true;
                        btn.setMessage(Component.translatable("instancesync.button.sync"));
                        btn.setTooltip(Tooltip.create(Component.translatable("instancesync.tooltip.sync_button")));
                    }
                    showSyncToast(mc, "Instance File Sync", result.summaryText());
                });
            }
        });

        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof TitleScreen) {
                addMenuSyncButtons(client, screen, true);
            } else if (screen instanceof PauseScreen) {
                addMenuSyncButtons(client, screen, false);
            } else {
                activeMenuScreen = null;
                activeMenuSyncBtn = null;
            }
        });

        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            SyncService service = SyncService.get();
            SyncSettings settings = service.getSettings();
            if (settings.enabled && settings.syncOnLaunch && service.getOAuthManager().isConnected()) {
                SyncService.LOGGER.info("[InstanceFileSync] Running after-launch download sync...");
                service.runDownloadOnlyAsync();
            }
        });

        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
            SyncService service = SyncService.get();
            SyncSettings settings = service.getSettings();
            if (settings.enabled && settings.syncOnExit && service.getOAuthManager().isConnected()) {
                SyncService.LOGGER.info("[InstanceFileSync] Running on-exit sync...");
                SyncResult result = service.runSyncBlocking(Duration.ofSeconds(30), null);
                SyncService.LOGGER.info("[InstanceFileSync] On-exit sync: {}", result.summaryText());
            }
        });
    }

    private void addMenuSyncButtons(Minecraft client, Screen screen, boolean isTitleScreen) {
        int btnWidth = 64;
        int gearWidth = 20;
        int height = 20;
        int x = screen.width - btnWidth - gearWidth - 8;
        int y = isTitleScreen ? 8 : screen.height - height - 8;

        SyncService service = SyncService.get();
        Component initialTooltip = service.isSyncing()
                ? Component.literal(formatSyncTooltip(service.getProgressPercent(), service.getStatusText()))
                : Component.translatable("instancesync.tooltip.sync_button");
        Button syncBtn = Button.builder(
                        Component.translatable(service.isSyncing() ? "instancesync.button.syncing" : "instancesync.button.sync"),
                        btn -> onSyncButtonPressed(client, screen, btn))
                .bounds(x, y, btnWidth, height)
                .tooltip(Tooltip.create(initialTooltip))
                .build();
        syncBtn.active = !service.isSyncing();
        activeMenuScreen = screen;
        activeMenuSyncBtn = syncBtn;
        ScreenEvents.remove(screen).register(removed -> {
            if (activeMenuScreen == removed) {
                activeMenuScreen = null;
                activeMenuSyncBtn = null;
            }
        });

        Button managerBtn = Button.builder(
                        Component.literal("⚙"),
                        btn -> client.setScreenAndShow(new SyncManagerScreen(screen)))
                .bounds(x + btnWidth + 2, y, gearWidth, height)
                .tooltip(Tooltip.create(Component.translatable("instancesync.tooltip.open_manager")))
                .build();

        Screens.getWidgets(screen).add(syncBtn);
        Screens.getWidgets(screen).add(managerBtn);
    }

    private static void onSyncButtonPressed(Minecraft client, Screen parent, Button syncBtn) {
        SyncService service = SyncService.get();
        if (!service.getOAuthManager().isConnected()) {
            client.setScreenAndShow(new SyncManagerScreen(parent));
            return;
        }
        if (service.isSyncing()) {
            return;
        }
        syncBtn.active = false;
        syncBtn.setMessage(Component.translatable("instancesync.button.syncing"));
        syncBtn.setTooltip(Tooltip.create(Component.literal(formatSyncTooltip(0, "Starting sync..."))));
        service.runSyncAsync(null, null);
    }

    private static String formatSyncTooltip(int percent, String status) {
        String base = "Syncing: " + percent + "%";
        if (status != null && !status.isBlank()) {
            return base + "\n" + status;
        }
        return base;
    }

    public static void showSyncToast(Minecraft client, String title, String message) {
        SystemToast.addOrUpdate(
                client.gui.toastManager(),
                SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                Component.literal(title),
                Component.literal(message != null ? message : "")
        );
    }
}
