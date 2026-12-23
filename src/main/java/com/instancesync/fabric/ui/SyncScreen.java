package com.instancesync.fabric.ui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/**
 * Base screen for both Minecraft 26.3 and 26.4.
 *
 * <p>26.3 calls {@code extractRenderState(GuiGraphicsExtractor, int, int, float)} and
 * 26.4 calls {@code extractRenderState(GuiGraphicsExtractor)}. This class implements
 * both entry points and forwards to {@link #renderContent(GuiGraphicsExtractor)}.</p>
 */
abstract class SyncScreen extends Screen {
    /**
     * Superclass 26.3 {@code Screen#extractRenderState(GuiGraphicsExtractor, int, int,
     * float)}, resolved at runtime: 26.4 removed that method, so it cannot be called
     * directly from code compiled against 26.4. Null on 26.4+.
     */
    private static final MethodHandle SUPER_EXTRACT_LEGACY = legacySuperExtract();

    private static MethodHandle legacySuperExtract() {
        try {
            return MethodHandles.lookup().findSpecial(Screen.class, "extractRenderState",
                    MethodType.methodType(void.class, GuiGraphicsExtractor.class, int.class, int.class, float.class),
                    SyncScreen.class);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    protected SyncScreen(Component title) {
        super(title);
    }

    /** Draws the screen's title and status text. */
    protected abstract void renderContent(GuiGraphicsExtractor guiGraphics);

    @Override
    public void extractRenderState(GuiGraphicsExtractor guiGraphics) {
        super.extractRenderState(guiGraphics);
        renderContent(guiGraphics);
    }

    /**
     * 26.3 entry point. Not {@code @Override}: 26.4 replaced it with
     * {@link #extractRenderState(GuiGraphicsExtractor)}.
     */
    public void extractRenderState(GuiGraphicsExtractor guiGraphics, int mouseX, int mouseY, float delta) {
        if (SUPER_EXTRACT_LEGACY != null) {
            try {
                // Renders this screen's widgets, the same call super makes on 26.3.
                SUPER_EXTRACT_LEGACY.invoke(this, guiGraphics, mouseX, mouseY, delta);
            } catch (Throwable t) {
                throw new RuntimeException(t);
            }
        }
        renderContent(guiGraphics);
    }
}
