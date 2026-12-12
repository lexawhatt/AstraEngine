package dev.lexawhatt.astraengine.client.render;

import java.util.Locale;
import dev.lexawhatt.astraengine.client.performance.PerformanceCheck;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

/** Client-local graphics preset selection. Closing the screen returns to the invoking menu or game. */
public final class AstraGraphicsScreen extends Screen {
    private final Screen parent;
    private final RenderOptions options;

    private final PerformanceCheck performance;

    public AstraGraphicsScreen(Screen parent, RenderOptions options, PerformanceCheck performance) {
        super(Component.translatable("astraengine.graphics.title"));
        this.parent = parent;
        this.options = options;
        this.performance = performance;
    }

    @Override
    protected void init() {
        int top = height / 2 - 66;
        for (var preset : RenderOptions.Quality.values()) {
            String key = "astraengine.graphics." + preset.name().toLowerCase(Locale.ROOT);
            boolean selected = preset == options.quality();
            Component name = Component.translatable(key);
            Component label = selected ? Component.translatable("astraengine.graphics.selected", name) : name;
            var button = addRenderableWidget(Button.builder(label, pressed -> {
                options.setQuality(preset);
                rebuildWidgets();
            }).bounds(width / 2 - 90, top, 180, 20).tooltip(Tooltip.create(Component.translatable(key + ".tip"))).build());
            button.active = !selected;
            top += 24;
        }
        var check = addRenderableWidget(Button.builder(Component.translatable(performance.recording()
                ? "astraengine.performance.stop" : "astraengine.performance.check"), pressed -> {
            if (performance.recording()) { performance.stop(); } else { performance.start(60); }
            minecraft.setScreen(null);
        }).bounds(width / 2 - 90, top + 3, 180, 20).build());
        check.active = minecraft.level != null && !performance.saving();
        top += 24;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, pressed -> onClose())
                .bounds(width / 2 - 90, top + 5, 180, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, Math.max(4, height / 2 - 86), 0xffffff);
    }

    @Override
    public void onClose() { minecraft.setScreen(parent); }
}
