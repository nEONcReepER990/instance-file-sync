package com.instancesync.fabric.ui;

import com.instancesync.config.SyncSettings;
import com.instancesync.fabric.SyncService;
import dev.isxander.yacl3.api.ButtonOption;
import dev.isxander.yacl3.api.ConfigCategory;
import dev.isxander.yacl3.api.ListOption;
import dev.isxander.yacl3.api.Option;
import dev.isxander.yacl3.api.OptionDescription;
import dev.isxander.yacl3.api.YetAnotherConfigLib;
import dev.isxander.yacl3.api.controller.IntegerSliderControllerBuilder;
import dev.isxander.yacl3.api.controller.LongFieldControllerBuilder;
import dev.isxander.yacl3.api.controller.StringControllerBuilder;
import dev.isxander.yacl3.api.controller.TickBoxControllerBuilder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;

/**
 * Builds the YACL configuration screen for Instance File Sync.
 */
public final class ConfigScreenFactory {
    private ConfigScreenFactory() {
    }

    public static Screen create(Screen parent) {
        SyncService service = SyncService.get();
        SyncSettings settings = service.getSettings();

        return YetAnotherConfigLib.createBuilder()
                .title(Component.literal("Instance File Sync Settings"))
                .category(ConfigCategory.createBuilder()
                        .name(Component.literal("General"))
                        .option(ButtonOption.createBuilder()
                                .name(Component.literal("Open Sync Manager"))
                                .description(OptionDescription.of(Component.literal("Connect Google Drive, choose Drive destination, pick files, and run sync.")))
                                .text(Component.literal("Open"))
                                .action((screen, opt) -> Minecraft.getInstance().setScreenAndShow(new SyncManagerScreen(screen)))
                                .build())
                        .option(Option.<Boolean>createBuilder()
                                .name(Component.literal("Enable Sync"))
                                .description(OptionDescription.of(Component.literal("Master toggle for automatic and manual synchronization.")))
                                .binding(true, () -> settings.enabled, val -> settings.enabled = val)
                                .controller(TickBoxControllerBuilder::create)
                                .build())
                        .option(Option.<Boolean>createBuilder()
                                .name(Component.literal("Sync After Launch"))
                                .description(OptionDescription.of(Component.literal("Download changed or new cloud files into .instance-sync in the background after Minecraft starts, without blocking launch. Uploads only run on exit or with the Sync button.")))
                                .binding(true, () -> settings.syncOnLaunch, val -> settings.syncOnLaunch = val)
                                .controller(TickBoxControllerBuilder::create)
                                .build())
                        .option(Option.<Boolean>createBuilder()
                                .name(Component.literal("Sync on Exit"))
                                .description(OptionDescription.of(Component.literal("Upload modified files to Google Drive when closing Minecraft.")))
                                .binding(true, () -> settings.syncOnExit, val -> settings.syncOnExit = val)
                                .controller(TickBoxControllerBuilder::create)
                                .build())
                        .option(Option.<Boolean>createBuilder()
                                .name(Component.literal("Auto-Download Cloud Profile Files"))
                                .description(OptionDescription.of(Component.literal("Automatically download files uploaded from other devices in this profile (still respects Excluded Globs).")))
                                .binding(true, () -> settings.autoDownloadCloudFiles, val -> settings.autoDownloadCloudFiles = val)
                                .controller(TickBoxControllerBuilder::create)
                                .build())
                        .option(Option.<String>createBuilder()
                                .name(Component.literal("Profile Name"))
                                .description(OptionDescription.of(Component.literal("Default subfolder name under MinecraftSync/ when no custom Drive folder is selected.")))
                                .binding("Default", () -> settings.profileName, val -> settings.profileName = val)
                                .controller(StringControllerBuilder::create)
                                .build())
                        .option(Option.<Integer>createBuilder()
                                .name(Component.literal("Max Local Backups Per File"))
                                .description(OptionDescription.of(Component.literal("Number of pre-overwrite backup copies kept locally per file.")))
                                .binding(10, () -> settings.maxBackupsPerFile, val -> settings.maxBackupsPerFile = val)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt).range(1, 50).step(1))
                                .build())
                        .option(Option.<Integer>createBuilder()
                                .name(Component.literal("Max Sync Log Files"))
                                .description(OptionDescription.of(Component.literal("How many launch log files to keep in .instance-sync/logs (0 to 50). The oldest log is deleted first. 0 turns logs off.")))
                                .binding(10, () -> settings.maxLogFiles, val -> settings.maxLogFiles = val)
                                .controller(opt -> IntegerSliderControllerBuilder.create(opt).range(0, 50).step(1))
                                .build())
                        .option(Option.<Long>createBuilder()
                                .name(Component.literal("Max File Size (MB)"))
                                .description(OptionDescription.of(Component.literal("Files larger than this limit are skipped during sync.")))
                                .binding(100L, () -> settings.maxFileSizeMb, val -> settings.maxFileSizeMb = val)
                                .controller(opt -> LongFieldControllerBuilder.create(opt).min(1L).max(2048L))
                                .build())
                        .build())
                .category(ConfigCategory.createBuilder()
                        .name(Component.literal("Google Drive & OAuth"))
                        .option(Option.<String>createBuilder()
                                .name(Component.literal("Google OAuth Client ID (Override)"))
                                .description(OptionDescription.of(Component.literal("Optional override for the built-in Desktop App OAuth 2.0 Client ID (leave blank to use default).")))
                                .binding("", () -> settings.customOAuthClientId, val -> settings.customOAuthClientId = val)
                                .controller(StringControllerBuilder::create)
                                .build())
                        .option(Option.<String>createBuilder()
                                .name(Component.literal("Google OAuth Client Secret (Optional)"))
                                .description(OptionDescription.of(Component.literal("Optional Client Secret if required by your Google Cloud Desktop OAuth client.")))
                                .binding("", () -> settings.customOAuthClientSecret, val -> settings.customOAuthClientSecret = val)
                                .controller(StringControllerBuilder::create)
                                .build())
                        .option(ButtonOption.createBuilder()
                                .name(Component.literal("Choose Google Drive Folder"))
                                .description(OptionDescription.of(Component.literal("Current: " + settings.getEffectiveDriveDisplay())))
                                .text(Component.literal("Browse..."))
                                .action((screen, opt) -> Minecraft.getInstance().setScreenAndShow(new DriveFolderPickerScreen(screen)))
                                .build())
                        .build())
                .category(ConfigCategory.createBuilder()
                        .name(Component.literal("Files & Filters"))
                        .option(ButtonOption.createBuilder()
                                .name(Component.literal("Interactive File & Folder Picker"))
                                .description(OptionDescription.of(Component.literal("Browse your Minecraft instance and check files/folders to sync.")))
                                .text(Component.literal("Choose Files..."))
                                .action((screen, opt) -> Minecraft.getInstance().setScreenAndShow(new FilePickerScreen(screen)))
                                .build())
                        .option(ListOption.<String>createBuilder()
                                .name(Component.literal("Included Paths / Globs"))
                                .description(OptionDescription.of(Component.literal("Relative paths or globs inside this Minecraft instance to sync.")))
                                .binding(new ArrayList<>(settings.includedPaths), () -> settings.includedPaths, val -> settings.includedPaths = new ArrayList<>(val))
                                .controller(StringControllerBuilder::create)
                                .initial("")
                                .build())
                        .option(ListOption.<String>createBuilder()
                                .name(Component.literal("Excluded Globs"))
                                .description(OptionDescription.of(Component.literal("Relative globs to exclude from syncing.")))
                                .binding(new ArrayList<>(settings.excludedGlobs), () -> settings.excludedGlobs, val -> settings.excludedGlobs = new ArrayList<>(val))
                                .controller(StringControllerBuilder::create)
                                .initial("")
                                .build())
                        .build())
                .save(service::saveSettings)
                .build()
                .generateScreen(parent);
    }
}
