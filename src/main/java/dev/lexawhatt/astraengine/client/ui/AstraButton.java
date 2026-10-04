package dev.lexawhatt.astraengine.client.ui;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;

/** Compact outlined button retaining Minecraft's keyboard, tooltip and narration behavior. */
public final class AstraButton extends Button {
    private boolean selected;

    /** Creates a client widget; its callback has the ordinary Button ownership and input semantics. */
    public AstraButton(int x, int y, int width, int height, Component message, OnPress onPress) {
        super(x, y, width, height, message, onPress, DEFAULT_NARRATION);
    }

    /** Marks the current presentation choice without changing its active or focused state. */
    public AstraButton selected(boolean value) { selected = value; return this; }

    @Override
    protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        boolean highlight = active && isHoveredOrFocused();
        graphics.fill(getX(), getY(), getX() + width, getY() + height,
                selected || highlight ? AstraUi.SELECTED : 0xA5091929);
        AstraUi.outline(graphics, getX(), getY(), width, height,
                highlight ? AstraUi.CYAN : active ? AstraUi.BORDER : 0xFF263B4B);
        var font = Minecraft.getInstance().font;
        FormattedText label = AstraUi.styled(getMessage());
        int available = Math.max(0, width - 10);
        if (font.width(label) > available) {
            var suffix = AstraUi.styled(Component.literal("..."));
            label = FormattedText.composite(font.substrByWidth(label,
                    Math.max(0, available - font.width(suffix))), suffix);
        }
        int left = getX() + Math.max(5, (width - font.width(label)) / 2);
        graphics.enableScissor(getX() + 4, getY(), getX() + width - 4, getY() + height);
        graphics.drawString(font, Language.getInstance().getVisualOrder(label), left, getY() + (height - 9) / 2,
                active ? selected || highlight ? AstraUi.CYAN : AstraUi.TEXT : 0xFF627786, false);
        graphics.disableScissor();
    }
}
