package dev.lexawhatt.astraengine.client.flight;

import dev.lexawhatt.astraengine.client.ui.AstraUi;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;

/** Compact instruments over the live flight view. Reads snapshots and owns no navigation state. */
final class FlightHud {
    private FlightHud() {}

    static void render(RocketController controller, GuiGraphics graphics, boolean controlsOpen) {
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        if (controller.snapshot() == null) { return; }
        int leftWidth = Math.min(214, (width - 24) / 2);
        int rightWidth = Math.min(192, width - leftWidth - 28);
        if (controller.showFlightInfo()) {
            var target = controller.hudTarget();
            AstraUi.panel(graphics, 8, 8, leftWidth, 80);
            label(graphics, target.name(), 16, 15, leftWidth - 16, AstraUi.CYAN);
            label(graphics, target.kind(), 16, 28, leftWidth - 16, AstraUi.MUTED);
            row(graphics, text("distance"), RocketController.distance(target.distanceMeters()),
                    16, 45, leftWidth - 16);
            if (target.diameterMeters() > 0) {
                row(graphics, text("diameter"), RocketController.distance(target.diameterMeters()),
                        16, 58, leftWidth - 16);
            }
            label(graphics, Component.literal(controller.currentSystem().name()),
                    16, 73, leftWidth - 16, AstraUi.MUTED);
        }
        AstraUi.panel(graphics, 8, height - 43, leftWidth, 35);
        row(graphics, text("speed"), RocketController.distance(controller.snapshot().velocity().length()) + "/s",
                16, height - 36, leftWidth - 16);
        row(graphics, text("selected_speed"), RocketController.distance(controller.snapshot().speedMetersPerSecond()) + "/s",
                16, height - 23, leftWidth - 16);
        int right = width - rightWidth - 8;
        AstraUi.panel(graphics, right, height - 43, rightWidth, 35);
        row(graphics, text("camera"), text(controller.automaticExposure() ? "auto" : "manual").getString(),
                right + 8, height - 36, rightWidth - 16);
        row(graphics, text(controller.automaticExposure() ? "compensation" : "exposure"),
                String.format(Locale.ROOT, "%+.1f EV", Math.log(controller.exposure()) / Math.log(2)),
                right + 8, height - 23, rightWidth - 16);
        if (!controlsOpen) {
            Component keys = text("shortcuts", controller.mapKey(), controller.controlsKey(), controller.brakeKey());
            label(graphics, keys, 12, height - 57, width - 24, AstraUi.MUTED);
            if (controller.showReticle()) {
                int x = width / 2, y = height / 2;
                int color = 0xAF91DDEB;
                graphics.fill(x - 6, y, x - 3, y + 1, color);
                graphics.fill(x + 3, y, x + 6, y + 1, color);
                graphics.fill(x, y - 6, x + 1, y - 3, color);
                graphics.fill(x, y + 3, x + 1, y + 6, color);
            }
        }
    }

    static void row(GuiGraphics graphics, Component label, String value, int x, int y, int width) {
        var font = Minecraft.getInstance().font;
        Component styledValue = AstraUi.styled(Component.literal(value));
        int valueWidth = font.width(styledValue);
        int labelWidth = Math.max(0, width - valueWidth - 8);
        label(graphics, label, x, y, labelWidth, AstraUi.MUTED);
        if (valueWidth <= width) {
            AstraUi.text(graphics, font, styledValue, x + width - valueWidth, y, AstraUi.TEXT);
        } else { label(graphics, styledValue, x, y, width, AstraUi.TEXT); }
    }

    static void status(GuiGraphics graphics, Component message) {
        var font = Minecraft.getInstance().font;
        var lines = font.split(AstraUi.styled(message), Math.max(120, graphics.guiWidth() - 40));
        int y = graphics.guiHeight() - 80 - lines.size() * 11;
        for (var line : lines) {
            int x = (graphics.guiWidth() - font.width(line)) / 2;
            graphics.fill(x - 4, y - 2, x + font.width(line) + 4, y + 10, 0xB0091929);
            graphics.drawString(font, line, x, y, 0xFFEED4AA, false);
            y += 11;
        }
    }

    static void label(GuiGraphics graphics, Component value, int x, int y, int width, int color) {
        if (width <= 0) { return; }
        var font = Minecraft.getInstance().font;
        graphics.drawString(font, Language.getInstance().getVisualOrder(font.substrByWidth(AstraUi.styled(value), width)),
                x, y, color, false);
    }

    static Component text(String key, Object... args) {
        return Component.translatable("astraengine.flight.ui." + key, args);
    }
}
