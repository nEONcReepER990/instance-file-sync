package com.instancesync.fabric.ui;

import com.instancesync.config.SyncSettings;
import com.instancesync.fabric.SyncService;
import com.instancesync.sync.PathFilter;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Interactive browser for selecting files and directories inside the Minecraft instance to sync.
 */
public class FilePickerScreen extends Screen {
    private static final int ROW_HEIGHT = 22;

    private final Screen parent;
    private final Path instanceRoot;
    private Path currentDir;
    private final Set<String> selectedPaths;
    private final Set<String> excludedGlobs;
    private final List<Path> entries = new ArrayList<>();
    private int scrollOffset = 0;

    public FilePickerScreen(Screen parent) {
        super(Component.translatable("instancesync.screen.file_picker"));
        this.parent = parent;
        this.instanceRoot = SyncService.get().getInstanceDir().toAbsolutePath().normalize();
        this.currentDir = this.instanceRoot;
        SyncSettings settings = SyncService.get().getSettings();
        this.selectedPaths = new LinkedHashSet<>(settings.includedPaths);
        this.excludedGlobs = new LinkedHashSet<>();
        if (settings.excludedGlobs != null) {
            for (String pattern : settings.excludedGlobs) {
                String norm = PathFilter.normalizeRelativePath(pattern);
                if (!norm.isEmpty()) {
                    this.excludedGlobs.add(norm);
                }
            }
        }
        refreshEntries();
    }

    private boolean isExcluded(String rel) {
        return PathFilter.matchesExclusion(rel, excludedGlobs);
    }

    private int visibleRows() {
        return Math.max(1, (this.height - 96) / ROW_HEIGHT);
    }

    private boolean isIncluded(String rel) {
        return !isExcluded(rel) && PathFilter.isIncludedDirectlyOrByParent(rel, selectedPaths);
    }

    /**
     * Unchecking a path inside an included parent adds it to the excluded globs, so only that
     * path is left out. Checking an excluded path removes every excluded glob that covers it
     * (or sits under it), removes excluded entries above it, and adds the path to the include list.
     */
    private void toggle(String rel) {
        if (isIncluded(rel)) {
            selectedPaths.remove(rel);
            if (PathFilter.isIncludedDirectlyOrByParent(rel, selectedPaths)) {
                excludedGlobs.add(rel);
            }
        } else {
            excludedGlobs.removeIf(ex -> PathFilter.matchesExclusion(rel, ex) || ex.startsWith(rel + "/"));
            selectedPaths.add(rel);
        }
    }

    private void refreshEntries() {
        entries.clear();
        scrollOffset = 0;
        try (Stream<Path> stream = Files.list(currentDir)) {
            stream.filter(p -> {
                        String rel = PathFilter.normalizeRelativePath(instanceRoot.relativize(p).toString());
                        return PathFilter.isSafeRelativePath(rel);
                    })
                    .sorted(Comparator.<Path, Boolean>comparing(p -> !Files.isDirectory(p))
                            .thenComparing(p -> p.getFileName().toString().toLowerCase()))
                    .forEach(entries::add);
        } catch (IOException ignored) {
        }
    }

    @Override
    protected void init() {
        int centerX = this.width / 2;
        int listTop = 44;
        int visibleRows = visibleRows();
        scrollOffset = Math.max(0, Math.min(scrollOffset, Math.max(0, entries.size() - visibleRows)));

        if (!currentDir.equals(instanceRoot)) {
            addRenderableWidget(Button.builder(Component.literal("↑ Up"), btn -> {
                        currentDir = currentDir.getParent();
                        refreshEntries();
                        rebuildWidgets();
                    })
                    .bounds(centerX - 180, 20, 50, 18)
                    .build());
        }

        for (int i = 0; i < visibleRows && (scrollOffset + i) < entries.size(); i++) {
            Path entry = entries.get(scrollOffset + i);
            String rel = PathFilter.normalizeRelativePath(instanceRoot.relativize(entry).toString());
            boolean isDir = Files.isDirectory(entry);
            boolean excluded = isExcluded(rel);
            boolean checkedDirectly = !excluded && selectedPaths.contains(rel);
            boolean includedByParent = !excluded && !checkedDirectly
                    && PathFilter.isIncludedDirectlyOrByParent(rel, selectedPaths);
            int y = listTop + i * ROW_HEIGHT;

            String checkGlyph = checkedDirectly ? "[✓]" : (includedByParent ? "[•]" : "[ ]");
            addRenderableWidget(Button.builder(Component.literal(checkGlyph), btn -> {
                        toggle(rel);
                        rebuildWidgets();
                    })
                    .bounds(centerX - 180, y, 28, 18)
                    .build());

            String suffix = excluded ? " (excluded)" : (includedByParent ? " (via parent)" : "");
            String label = (isDir ? "[DIR] " : "") + entry.getFileName().toString() + suffix;
            Button nameBtn = Button.builder(Component.literal(label), btn -> {
                        if (isDir) {
                            currentDir = entry;
                            refreshEntries();
                            rebuildWidgets();
                        } else {
                            toggle(rel);
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX - 148, y, 328, 18)
                    .build();
            addRenderableWidget(nameBtn);
        }

        if (entries.size() > visibleRows) {
            addRenderableWidget(Button.builder(Component.literal("▲"), btn -> {
                        if (scrollOffset > 0) {
                            scrollOffset--;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop, 20, 20)
                    .build());
            addRenderableWidget(Button.builder(Component.literal("▼"), btn -> {
                        if (scrollOffset + visibleRows < entries.size()) {
                            scrollOffset++;
                            rebuildWidgets();
                        }
                    })
                    .bounds(centerX + 184, listTop + 24, 20, 20)
                    .build());
        }

        addRenderableWidget(Button.builder(Component.literal("Save"), btn -> {
                    saveSelection();
                    this.minecraft.setScreenAndShow(parent);
                })
                .bounds(centerX - 105, this.height - 28, 100, 20)
                .build());

        addRenderableWidget(Button.builder(Component.literal("Cancel"), btn -> onClose())
                .bounds(centerX + 5, this.height - 28, 100, 20)
                .build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        int direction = (int) Math.signum(scrollY);
        if (direction == 0) {
            return false;
        }
        int maxOffset = Math.max(0, entries.size() - visibleRows());
        int newOffset = Math.max(0, Math.min(maxOffset, scrollOffset - direction));
        if (newOffset == scrollOffset) {
            return false;
        }
        scrollOffset = newOffset;
        rebuildWidgets();
        return true;
    }

    /**
     * Saves the picker selection. The picker and the Excluded Globs setting share one list:
     * every exclusion the user sees or adds in the picker is written here, and an exclusion
     * under another excluded folder is dropped.
     */
    private void saveSelection() {
        SyncSettings settings = SyncService.get().getSettings();
        settings.includedPaths = new ArrayList<>(selectedPaths);
        List<String> newExclusions = new ArrayList<>();
        for (String ex : excludedGlobs) {
            boolean coveredByOther = excludedGlobs.stream()
                    .anyMatch(other -> !other.equals(ex) && PathFilter.matchesExclusion(ex, other));
            if (!coveredByOther) {
                newExclusions.add(ex);
            }
        }
        settings.excludedGlobs = newExclusions;
        SyncService.get().saveSettings();
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(guiGraphics, mouseX, mouseY, partialTick);
        guiGraphics.centeredText(this.font, this.title, this.width / 2, 6, 0xFFFFFF);
        String relDir = currentDir.equals(instanceRoot)
                ? "<instance root>"
                : PathFilter.normalizeRelativePath(instanceRoot.relativize(currentDir).toString());
        guiGraphics.centeredText(this.font, Component.literal(relDir + "  (" + selectedPaths.size() + " selected)"),
                this.width / 2, 24, 0xAAAAAA);
    }
}
