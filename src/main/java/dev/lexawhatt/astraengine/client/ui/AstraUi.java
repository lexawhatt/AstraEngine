package dev.lexawhatt.astraengine.client.ui;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;

/** Stateless client presentation primitives. Font resources remain owned by Minecraft's resource manager. */
public final class AstraUi {
    public static final int PANEL = 0xDC0B1B2B;
    public static final int BORDER = 0xFF426377;
    public static final int TEXT = 0xFFE1E9ED;
    public static final int MUTED = 0xFF94AAB8;
    public static final int CYAN = 0xFF8ADBE8;
    public static final int SELECTED = 0xD02A4D66;
    private static final ResourceLocation FONT = ResourceLocation.fromNamespaceAndPath("astraengine", "ui");

    private AstraUi() { }

    /** Copies a label with Astra's bundled sans font, preserving translation and existing styling. */
    public static MutableComponent styled(Component value) {
        return value.copy().withStyle(style -> style.withFont(FONT));
    }

    /** Draws a translated label without the vanilla bitmap shadow. Coordinates use logical GUI pixels. */
    public static void text(GuiGraphics graphics, Font font, Component value, int x, int y, int color) {
        graphics.drawString(font, styled(value), x, y, color, false);
    }

    /** Literal counterpart for already formatted domain values. */
    public static void text(GuiGraphics graphics, Font font, String value, int x, int y, int color) {
        text(graphics, font, Component.literal(value), x, y, color);
    }

    /** A bounded translucent navy panel and its one-pixel border. */
    public static void panel(GuiGraphics graphics, int x, int y, int width, int height) {
        graphics.fill(x, y, x + width, y + height, PANEL);
        outline(graphics, x, y, width, height, BORDER);
    }

    /** Draws an outline, without touching any GL or resource lifecycle state. */
    public static void outline(GuiGraphics graphics, int x, int y, int width, int height, int color) {
        graphics.fill(x, y, x + width, y + 1, color);
        graphics.fill(x, y + height - 1, x + width, y + height, color);
        graphics.fill(x, y, x + 1, y + height, color);
        graphics.fill(x + width - 1, y, x + width, y + height, color);
    }
}
