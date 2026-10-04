package dev.lexawhatt.astraengine.client.flight;

import dev.lexawhatt.astraengine.client.map.NavigationMapAccess;
import dev.lexawhatt.astraengine.client.ui.AstraButton;
import dev.lexawhatt.astraengine.client.ui.AstraUi;
import dev.lexawhatt.astraengine.network.FlightActionPayload;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Non-pausing camera and navigation controls over the world; all flight actions retain server authority. */
public final class FlightControlsScreen extends Screen {
    private final RocketController controller;
    private int panelX;
    private int panelWidth;
    private int panelHeight;

    /** Opens controls for the current client connection; does not change flight or exposure on entry. */
    public FlightControlsScreen(RocketController controller) {
        super(FlightHud.text("camera"));
        if (controller == null) { throw new IllegalArgumentException("Flight controls require a controller"); }
        this.controller = controller;
    }

    /** Owning client controller for native interaction checks. */
    public RocketController controller() { return controller; }

    @Override
    protected void init() {
        panelWidth = Math.min(194, Math.max(140, width / 2 - 12));
        panelX = width - panelWidth - 8;
        panelHeight = 196;
        if (height < 252 || width < 340) {
            addRenderableWidget(new AstraButton(12, 30, Math.max(80, width - 24), 22,
                    Component.translatable("astraengine.map.smaller_ui"), button -> {
                minecraft.options.guiScale().set(1); minecraft.resizeDisplay();
            }));
            addRenderableWidget(new AstraButton(12, 58, Math.max(80, width - 24), 22,
                    Component.translatable("gui.done"), button -> onClose()));
            return;
        }
        int x = panelX + 10, inner = panelWidth - 20;
        int half = (inner - 4) / 2;
        addRenderableWidget(new AstraButton(x, 34, half, 20, FlightHud.text("auto"), button -> {
            controller.setAutomaticExposure(true); rebuildWidgets();
        }).selected(controller.automaticExposure()));
        addRenderableWidget(new AstraButton(x + half + 4, 34, inner - half - 4, 20,
                FlightHud.text("manual"), button -> {
            controller.setAutomaticExposure(false); rebuildWidgets();
        }).selected(!controller.automaticExposure()));
        addRenderableWidget(new AstraButton(x, 78, 27, 20, Component.literal("-"), button -> {
            controller.adjustExposure(-0.5); rebuildWidgets();
        })).active = controller.exposure() > 0.10001f;
        addRenderableWidget(new AstraButton(x + 31, 78, inner - 62, 20, FlightHud.text("reset_exposure"), button -> {
            controller.resetExposure(); rebuildWidgets();
        }));
        addRenderableWidget(new AstraButton(x + inner - 27, 78, 27, 20, Component.literal("+"), button -> {
            controller.adjustExposure(0.5); rebuildWidgets();
        })).active = controller.exposure() < 3.9999f;
        addRenderableWidget(new AstraButton(x, 104, inner, 20,
                FlightHud.text("bloom", onOff(controller.cameraBloom())), button -> {
            controller.toggleCameraBloom(); rebuildWidgets();
        })).setTooltip(Tooltip.create(FlightHud.text("bloom_hint")));
        addRenderableWidget(new AstraButton(x, 128, half, 20,
                FlightHud.text("reticle"), button -> {
            controller.toggleReticle(); rebuildWidgets();
        }).selected(controller.showReticle()));
        addRenderableWidget(new AstraButton(x + half + 4, 128, inner - half - 4, 20,
                FlightHud.text("info"), button -> {
            controller.toggleFlightInfo(); rebuildWidgets();
        }).selected(controller.showFlightInfo()));
        addRenderableWidget(new AstraButton(x, 152, inner, 20,
                Component.translatable("astraengine.map.smoothing", String.format(Locale.ROOT, "%.2f", controller.smoothing())), button -> {
            controller.cycleSmoothing(); rebuildWidgets();
        }));
        addRenderableWidget(new AstraButton(x, 180, inner, 20,
                FlightHud.text("return"), button -> onClose()));

        int navWidth = Math.min(160, panelX - 28);
        navButton(100, navWidth, "map", () -> controller.openMap(NavigationMapAccess.View.SYSTEM));
        navButton(124, navWidth, "atlas", () -> controller.openMap(NavigationMapAccess.View.ATLAS));
        if (controller.canRequestOrbit()) {
            navButton(148, navWidth, "orbit", () -> {
                controller.action(FlightActionPayload.Action.ORBIT, ""); onClose();
            });
        }
        if (controller.active()) {
            navButton(172, navWidth, "stop", () -> {
                controller.action(FlightActionPayload.Action.BRAKE, ""); onClose();
            });
        }
    }

    private void navButton(int y, int width, String key, Runnable action) {
        addRenderableWidget(new AstraButton(8, y, width, 20, FlightHud.text(key), button -> action.run()));
    }

    private static Component onOff(boolean value) { return Component.translatable(value ? "options.on" : "options.off"); }

    @Override
    public void tick() {
        if (minecraft.player == null || controller.snapshot() == null) { onClose(); }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (controller.controlsKeyMatches(keyCode, scanCode)) { onClose(); return true; }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        boolean handled = super.mouseClicked(mouseX, mouseY, button);
        // A callback may rebuild the panel before Minecraft focuses its original clicked widget.
        if (getFocused() != null && !children().contains(getFocused())) { setFocused(null); }
        return handled;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        if (width >= 340 && height >= 252) {
            FlightHud.render(controller, graphics, true);
            AstraUi.panel(graphics, panelX, 8, panelWidth, panelHeight);
            AstraUi.text(graphics, font, title, panelX + 10, 17, AstraUi.CYAN);
            FlightHud.row(graphics, FlightHud.text(controller.automaticExposure() ? "compensation" : "exposure"),
                    String.format(Locale.ROOT, "%+.1f EV", Math.log(controller.exposure()) / Math.log(2)),
                    panelX + 10, 63, panelWidth - 20);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    /** The live world remains visible; no host menu blur or full-screen tint is applied. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}

    @Override
    public boolean isPauseScreen() { return false; }
}
