package dev.lexawhatt.astraengine.client.flight;

import dev.lexawhatt.astraengine.client.ui.AstraButton;
import dev.lexawhatt.astraengine.client.ui.AstraUi;
import dev.lexawhatt.astraengine.cosmos.CelestialBody;
import dev.lexawhatt.astraengine.cosmos.CelestialOrbits;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.CosmosSystem;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.network.FlightActionPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Non-pausing chart of visible objects with server-owned visit/fast-travel eligibility. */
public final class CosmosMapScreen extends Screen {
    private final RocketController controller;
    private final List<Marker> markers = new ArrayList<>();
    private boolean galactic;
    private String selection;
    private String displayedSystem;
    private int page;
    private final ChartViewport localView = new ChartViewport();
    private final ChartViewport galacticView = new ChartViewport();
    private boolean draggingChart;
    private int panelX;
    private int canvasRight;
    private int rows;
    private int knownCount;
    private Button navigate;
    private Button target;
    private Button scan;
    private Button mode;
    private Button orbit;
    private EditBox search;
    private String query = "";
    private boolean showGrid = true;
    private boolean showLabels = true;
    private int panelWidth;
    private int listBottom;

    public CosmosMapScreen(RocketController controller) {
        super(text("title"));
        this.controller = controller;
        selection = controller.targetBody();
        displayedSystem = controller.currentSystem().id();
    }

    /** The owning client controller, exposed for host integrations and navigation UI verification. */
    public RocketController controller() { return controller; }

    @Override
    protected void init() {
        draggingChart = false;
        markers.clear();
        navigate = target = scan = mode = orbit = null;
        search = null; listButtons.clear();
        if (width < 480 || height < 270) {
            button(width / 2 - 100, height / 2, 200, text("smaller_ui"), clicked -> {
                minecraft.options.guiScale().set(1); minecraft.resizeDisplay();
            });
            button(width / 2 - 100, height / 2 + 24, 200, text("close"), clicked -> onClose());
            return;
        }
        panelWidth = Math.clamp(width / 4, 176, 222);
        panelX = width - panelWidth - 8;
        canvasRight = panelX - 8;
        rows = Math.max(2, (height - 228) / 18);
        listBottom = 72 + rows * 18;
        int tabWidth = Math.min(100, (canvasRight - 24) / 3);
        button(8, 32, tabWidth, text("local"), clicked -> switchChart(false)).selected(!galactic);
        button(12 + tabWidth, 32, tabWidth, text("nearby"), clicked -> switchChart(true)).selected(galactic);
        button(16 + tabWidth * 2, 32, tabWidth, text("atlas"), clicked ->
                controller.openMap(dev.lexawhatt.astraengine.client.map.NavigationMapAccess.View.ATLAS));
        button(width - 62, 5, 54, text("close"), clicked -> onClose());
        search = addRenderableWidget(new EditBox(font, panelX + 8, 38, panelWidth - 16, 18, text("search")));
        search.setMaxLength(96); search.setBordered(false); search.setTextColor(AstraUi.TEXT);
        search.setTextShadow(false); search.setHint(AstraUi.styled(text("search")));
        search.setFormatter((value, offset) -> AstraUi.styled(Component.literal(value)).getVisualOrderText());
        search.setValue(query);
        search.setResponder(value -> { query = value; page = 0; refreshList(); });
        refreshList();
        target = button(panelX + 8, height - 70, panelWidth - 16, text("target"), clicked -> {
            if (galactic) { controller.aimAtSystem(selection); }
            else { controller.setTargetBody(selection); }
            onClose();
        });
        navigate = button(panelX + 8, height - 92, panelWidth - 16, text(galactic ? "jump" : "approach"), clicked -> {
            if (controller.snapshot() != null && controller.snapshot().approaching()) {
                controller.action(FlightActionPayload.Action.BRAKE, "");
            } else {
                controller.action(galactic ? FlightActionPayload.Action.JUMP_SYSTEM
                        : FlightActionPayload.Action.APPROACH_BODY, selection);
            }
            onClose();
        });
        int half = (panelWidth - 20) / 2;
        scan = button(panelX + 8, height - 48, half, text("scan_short"), clicked ->
                controller.action(FlightActionPayload.Action.SCAN, ""));
        scan.setTooltip(Tooltip.create(text("scan")));
        mode = button(panelX + 12 + half, height - 48, half, text("enter_short"), clicked -> {
            controller.action(FlightActionPayload.Action.TOGGLE, ""); onClose();
        });
        orbit = button(panelX + 12 + half, height - 70, half, text("orbit"), clicked -> {
            controller.action(FlightActionPayload.Action.ORBIT, ""); onClose();
        });
        orbit.setTooltip(Tooltip.create(text("orbit_hint")));
        button(8, height - 23, 48, text("focus"), clicked -> focusSelected());
        button(60, height - 23, 48, text("reset"), clicked -> { view().reset(); draggingChart = false; });
        button(112, height - 23, 44, text("grid"), clicked -> {
            showGrid = !showGrid; ((AstraButton) clicked).selected(showGrid);
        }).selected(showGrid);
        button(160, height - 23, 48, text("labels"), clicked -> {
            showLabels = !showLabels; ((AstraButton) clicked).selected(showLabels);
        }).selected(showLabels);
        button(212, height - 23, 56, text("camera"), clicked -> controller.openControls());
        refreshActions();
    }

    private AstraButton button(int x, int y, int width, Component label, Button.OnPress action) {
        return addRenderableWidget(new AstraButton(x, y, width, 18, label, action));
    }

    private final List<Button> listButtons = new ArrayList<>();

    private void releaseRemovedFocus() {
        // Search keeps focus while its responder replaces rows. Removed rows must never receive later keys.
        if (getFocused() != null && !children().contains(getFocused())) { setFocused(null); }
    }

    private void refreshList() {
        for (Button item : listButtons) { removeWidget(item); }
        listButtons.clear();
        List<Entry> entries = entries();
        knownCount = entries.size();
        page = Math.clamp(page, 0, Math.max(0, (knownCount - 1) / rows));
        for (int index = page * rows; index < Math.min(knownCount, (page + 1) * rows); index++) {
            Entry entry = entries.get(index);
            var item = button(panelX + 8, 72 + (index % rows) * 18, panelWidth - 16,
                    Component.literal(entry.name), clicked -> { selection = entry.id; refreshList(); refreshActions(); });
            item.selected(entry.id.equals(selection));
            item.setTooltip(Tooltip.create(Component.literal(entry.name))); listButtons.add(item);
        }
        var previous = button(panelX + 8, listBottom + 2, 24, Component.literal("<"), clicked -> { page--; refreshList(); });
        previous.active = page > 0; listButtons.add(previous);
        var next = button(panelX + panelWidth - 32, listBottom + 2, 24, Component.literal(">"), clicked -> { page++; refreshList(); });
        next.active = (page + 1) * rows < knownCount; listButtons.add(next);
        releaseRemovedFocus();
    }

    private void switchChart(boolean value) {
        galactic = value; page = 0; query = ""; draggingChart = false;
        selection = value ? controller.currentSystem().id() : controller.targetBody();
        rebuildWidgets();
    }

    private List<Entry> allEntries() {
        if (galactic) {
            return controller.discoveredSystems().stream().map(system -> new Entry(system.id(), system.name())).toList();
        }
        if (controller.snapshot() == null) { return List.of(); }
        return controller.currentSystem().bodies().stream().map(body -> new Entry(body.id(), body.name())).toList();
    }

    private List<Entry> entries() {
        String filter = query.strip().toLowerCase(Locale.ROOT);
        return allEntries().stream().filter(entry -> filter.isEmpty()
                || entry.name.toLowerCase(Locale.ROOT).contains(filter) || entry.id.toLowerCase(Locale.ROOT).contains(filter)).toList();
    }

    @Override
    public void tick() {
        if (!controller.currentSystem().id().equals(displayedSystem)) {
            displayedSystem = controller.currentSystem().id();
            selection = galactic ? displayedSystem : controller.targetBody(); page = 0;
            localView.reset(); galacticView.reset(); draggingChart = false;
            rebuildWidgets();
        } else if (entries().size() != knownCount && width >= 480 && height >= 270) { rebuildWidgets(); }
        refreshActions();
    }

    private void refreshActions() {
        if (navigate == null) { return; }
        boolean idle = controller.active() && controller.snapshot().jumpTicks() == 0;
        boolean approaching = controller.active() && controller.snapshot().approaching();
        boolean selected = allEntries().stream().anyMatch(entry -> entry.id.equals(selection));
        navigate.setMessage(text(approaching ? "cancel_approach" : galactic ? "jump" : "approach"));
        navigate.active = approaching || (idle && selected && (!galactic
                || controller.canJumpTo(selection)));
        navigate.setTooltip(galactic && selected && !controller.visited(selection) && !controller.navigationPolicy().freeNavigation()
                ? Tooltip.create(text("unvisited")) : null);
        target.setMessage(text(galactic ? "aim_system" : "target"));
        target.active = selected && (!galactic || idle);
        scan.active = idle;
        orbit.visible = controller.canRequestOrbit();
        orbit.active = orbit.visible;
        target.setWidth(orbit.visible ? (panelWidth - 20) / 2 : panelWidth - 16);
        target.setMessage(text(galactic ? "aim_short" : "target_short"));
        mode.setMessage(text(controller.active() ? "leave_short" : "enter_short"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x70020810);
        AstraUi.panel(graphics, 0, 0, width, 27);
        AstraUi.text(graphics, font, title, 10, 9, AstraUi.CYAN);
        if (width < 480 || height < 270) {
            AstraUi.text(graphics, font, text("small"), 12, height / 2 - 24, AstraUi.MUTED);
            super.render(graphics, mouseX, mouseY, partialTick); return;
        }
        AstraUi.panel(graphics, panelX, 32, panelWidth, height - 60);
        AstraUi.outline(graphics, panelX + 5, 35, panelWidth - 10, 23, AstraUi.BORDER);
        AstraUi.text(graphics, font, text("results", knownCount), panelX + 8, 61, AstraUi.MUTED);
        graphics.fill(8, 56, canvasRight, height - 28, 0x65030A12);
        AstraUi.outline(graphics, 8, 56, canvasRight - 8, height - 84, 0x80354F62);
        graphics.enableScissor(9, 57, canvasRight - 1, height - 29);
        renderChart(graphics, mouseX, mouseY);
        graphics.disableScissor();
        renderSelection(graphics);
        var count = Component.literal((page + 1) + " / " + Math.max(1, (knownCount + rows - 1) / rows));
        AstraUi.text(graphics, font, count, panelX + (panelWidth - font.width(AstraUi.styled(count))) / 2,
                listBottom + 7, AstraUi.MUTED);
        if (knownCount == 0) { AstraUi.text(graphics, font, text("no_results"), panelX + 8, 79, AstraUi.MUTED); }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private ChartViewport view() { return galactic ? galacticView : localView; }
    private double centerX() { return (8 + canvasRight) * 0.5; }
    private double centerY() { return (56 + height - 28) * 0.5; }
    private double extent() { return Math.min(canvasRight - 8, height - 84) * 0.43; }

    private double units() {
        if (galactic) { return 14; }
        CosmosSystem system = controller.currentSystem();
        return system.bodies().stream().mapToDouble(body -> orbitalReach(system, body)).max()
                .orElse(CosmosGenerator.AU) * 1.1;
    }

    private double baseScale() { return extent() / Math.max(1, units()); }
    private double chartX(double x, double scale) { return centerX() + (x - view().centerX()) * scale; }
    private double chartY(double z, double scale) { return centerY() + (z - view().centerZ()) * scale; }

    private static double orbitalReach(CosmosSystem system, CelestialBody body) {
        return body.radiusMeters() + CelestialOrbits.maximumDistance(system.bodies(), body);
    }

    private void renderChart(GuiGraphics graphics, int mouseX, int mouseY) {
        markers.clear();
        double scale = view().scale(baseScale());
        double gridX = 14 + ((chartX(0, scale) - 14) % 40 + 40) % 40;
        double gridY = 65 + ((chartY(0, scale) - 65) % 40 + 40) % 40;
        for (double x = gridX; showGrid && x < canvasRight; x += 40) {
            graphics.fill((int) x, 56, (int) x + 1, height - 28, 0x70314B5B);
        }
        for (double y = gridY; showGrid && y < height - 28; y += 40) {
            graphics.fill(8, (int) y, canvasRight, (int) y + 1, 0x70314B5B);
        }
        if (galactic) {
            SpaceVector origin = controller.currentSystem().galaxyPosition();
            for (CosmosSystem system : controller.discoveredSystems()) {
                SpaceVector delta = system.galaxyPosition().subtract(origin);
                int color = switch (system.kind()) {
                    case BLACK_HOLE -> 0xFFE7ACF7;
                    case SUPERNOVA -> 0xFFFF9F80;
                    case PULSAR -> 0xFF92E8FF;
                    case BINARY -> 0xFFE6D493;
                    default -> 0xFFA8D5F0;
                };
                if (!controller.visited(system.id())) { color = 0xFF687D94; }
                marker(graphics, system.id(), system.name(), chartX(delta.x(), scale), chartY(delta.z(), scale), color);
            }
        } else if (controller.snapshot() != null) {
            CosmosSystem system = controller.currentSystem();
            double time = controller.orbitalSeconds();
            for (CelestialBody body : system.bodies()) {
                if (body.orbitMeters() <= 0) { continue; }
                SpaceVector parent = body.parentId().isEmpty() ? SpaceVector.ZERO : system.positionAt(body.parentId(), time);
                SpaceVector previous = parent.add(body.positionAt(0));
                for (int index = 1; index <= 96; index++) {
                    SpaceVector next = parent.add(body.positionAt(body.orbitalPeriodSeconds() * index / 96));
                    line(graphics, chartX(previous.x(), scale), chartY(previous.z(), scale),
                            chartX(next.x(), scale), chartY(next.z(), scale),
                            body.id().equals(selection) ? 0xFF3B7583 : 0xFF23414D);
                    previous = next;
                }
            }
            for (CelestialBody body : system.bodies()) {
                SpaceVector position = system.positionAt(body, time);
                int color = 0xFF000000 | ((int) (body.color().x() * 200 + 55) << 16)
                        | ((int) (body.color().y() * 200 + 55) << 8) | (int) (body.color().z() * 200 + 55);
                marker(graphics, body.id(), body.name(), chartX(position.x(), scale), chartY(position.z(), scale), color);
            }
            SpaceVector position = controller.visualPosition();
            double px = chartX(position.x(), scale), py = chartY(position.z(), scale);
            if (insideCanvas(px, py)) {
                int x = (int) px, y = (int) py;
                graphics.fill(x - 5, y, x + 6, y + 1, 0xFF64FFD4);
                graphics.fill(x, y - 5, x + 1, y + 6, 0xFF64FFD4);
                AstraUi.text(graphics, font, text("you"), x - font.width(text("you")) - 8, y + 5, 0xFF64FFD4);
            }
        }
        if (showLabels) { renderLabels(graphics, mouseX, mouseY); }
        String scaleLabel = galactic ? String.format(Locale.ROOT, "%.2f ly", 40 / scale)
                : RocketController.distance(40 / scale);
        AstraUi.text(graphics, font, text("scale", scaleLabel), 15, 63, AstraUi.MUTED);
    }

    private void focusSelected() {
        if (galactic) {
            controller.discoveredSystems().stream().filter(system -> system.id().equals(selection)).findFirst()
                    .ifPresent(system -> {
                        SpaceVector delta = system.galaxyPosition().subtract(controller.currentSystem().galaxyPosition());
                        view().focus(delta.x(), delta.z(), Math.max(1, view().zoom()));
                    });
            return;
        }
        CosmosSystem system = controller.currentSystem();
        CelestialBody selected = system.bodies().stream().filter(body -> body.id().equals(selection)).findFirst().orElse(null);
        if (selected == null) { return; }
        SpaceVector position = system.positionAt(selected, controller.orbitalSeconds());
        double radius = selected.radiusMeters() * 12;
        if (!selected.parentId().isEmpty()) {
            radius = Math.max(radius, selected.orbitMeters() * (1 + selected.eccentricity()) * 1.5);
        }
        for (CelestialBody child : system.bodies()) {
            if (child.parentId().equals(selected.id())) {
                radius = Math.max(radius, (child.orbitMeters() * (1 + child.eccentricity()) + child.radiusMeters()) * 1.35);
            }
        }
        view().focus(position.x(), position.z(), units() / Math.max(1, radius));
        draggingChart = false;
    }

    private void marker(GuiGraphics graphics, String id, String name, double px, double py, int color) {
        if (px < 16 || px > canvasRight - 8 || py < 80 || py > height - 36) { return; }
        int x = (int) px, y = (int) py;
        if (id.equals(selection)) {
            AstraUi.outline(graphics, x - 6, y - 6, 13, 13, AstraUi.CYAN);
        }
        graphics.fill(x - 2, y - 2, x + 3, y + 3, color);
        markers.add(new Marker(id, name, x, y, color));
    }

    private void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        List<Marker> ordered = new ArrayList<>(markers);
        ordered.sort(java.util.Comparator.comparingInt(marker -> marker.id.equals(selection) ? 0
                : Math.hypot(marker.x - mouseX, marker.y - mouseY) < 12 ? 1 : 2));
        List<LabelBox> occupied = new ArrayList<>();
        for (Marker marker : ordered) {
            int labelWidth = font.width(AstraUi.styled(Component.literal(marker.name)));
            int x = marker.x + 8;
            if (x + labelWidth >= canvasRight - 5) { x = marker.x - labelWidth - 8; }
            int y = marker.y - 4;
            LabelBox box = new LabelBox(x - 2, y - 2, x + labelWidth + 3, y + 11);
            if (x < 16 || occupied.stream().anyMatch(box::overlaps)) { continue; }
            graphics.fill(box.left, box.top, box.right, box.bottom, 0xC0050A11);
            AstraUi.text(graphics, font, marker.name, x, y, marker.color);
            occupied.add(box);
        }
    }

    private void renderSelection(GuiGraphics graphics) {
        Component name = text("select_object"), first = Component.empty(), second = Component.empty();
        if (galactic) {
            CosmosSystem selected = controller.discoveredSystems().stream().filter(value -> value.id().equals(selection)).findFirst().orElse(null);
            if (selected != null) {
                name = Component.literal(selected.name());
                first = text("distance", RocketController.distance(selected.galaxyPosition()
                        .distance(controller.galaxyPosition()) * CosmosGenerator.LIGHT_YEAR));
                second = text(controller.visited(selected.id()) ? "visited_short" : "charted_short");
            }
        } else {
            CelestialBody selected = controller.currentSystem().bodies().stream().filter(value -> value.id().equals(selection)).findFirst().orElse(null);
            if (selected != null) {
                name = Component.literal(selected.name());
                first = text("distance", RocketController.distance(controller.currentSystem().positionAt(selected,
                        controller.orbitalSeconds()).distance(controller.visualPosition())));
                second = text("radius", RocketController.distance(selected.radiusMeters()));
            }
        }
        graphics.enableScissor(panelX + 6, height - 140, width - 14, height - 94);
        AstraUi.text(graphics, font, name, panelX + 8, height - 136, AstraUi.CYAN);
        AstraUi.text(graphics, font, first, panelX + 8, height - 121, AstraUi.TEXT);
        AstraUi.text(graphics, font, second, panelX + 8, height - 107, AstraUi.MUTED);
        graphics.disableScissor();
    }

    private void line(GuiGraphics graphics, double x1, double y1, double x2, double y2, int color) {
        // Clip before rasterization: deeply zoomed satellite views must not draw billion-pixel segments.
        double dx = x2 - x1, dy = y2 - y1;
        double start = 0, end = 1;
        for (int edge = 0; edge < 4; edge++) {
            double direction = switch (edge) { case 0 -> -dx; case 1 -> dx; case 2 -> -dy; default -> dy; };
            double distance = switch (edge) {
                case 0 -> x1 - 8;
                case 1 -> canvasRight - 1 - x1;
                case 2 -> y1 - 56;
                default -> height - 29 - y1;
            };
            if (direction == 0) {
                if (distance < 0) { return; }
            } else {
                double crossing = distance / direction;
                if (direction < 0) { start = Math.max(start, crossing); }
                else { end = Math.min(end, crossing); }
                if (start > end) { return; }
            }
        }
        double left = x1 + dx * start, top = y1 + dy * start;
        double right = x1 + dx * end, bottom = y1 + dy * end;
        int steps = Math.min(4096, (int) Math.ceil(Math.max(Math.abs(right - left), Math.abs(bottom - top))));
        for (int index = 0; index <= steps; index++) {
            double fraction = steps == 0 ? 0 : (double) index / steps;
            double x = left + (right - left) * fraction, y = top + (bottom - top) * fraction;
            if (insideCanvas(x, y)) { graphics.fill((int) x, (int) y, (int) x + 1, (int) y + 1, color); }
        }
    }

    private boolean insideCanvas(double x, double y) {
        return width >= 480 && height >= 270 && x >= 8 && x < canvasRight && y >= 56 && y < height - 28;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && insideCanvas(mouseX, mouseY)) {
            draggingChart = true;
            return true;
        }
        if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT && insideCanvas(mouseX, mouseY)) {
            Marker closest = markers.stream().filter(marker -> Math.hypot(marker.x - mouseX, marker.y - mouseY) < 12)
                    .min(java.util.Comparator.comparingDouble(marker -> Math.hypot(marker.x - mouseX, marker.y - mouseY))).orElse(null);
            if (closest != null) { selection = closest.id; rebuildWidgets(); return true; }
        }
        boolean handled = super.mouseClicked(mouseX, mouseY, button);
        // The host focuses the clicked widget after its callback; that callback may have replaced the rows.
        releaseRemovedFocus();
        return handled;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (draggingChart && button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) {
            view().pan(deltaX, deltaY, baseScale());
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE && draggingChart) {
            draggingChart = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (insideCanvas(mouseX, mouseY)) {
            view().zoomAt(vertical, mouseX - centerX(), mouseY - centerY(), baseScale());
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    @Override
    public void removed() { draggingChart = false; super.removed(); }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (search != null && search.isFocused()) { return super.keyPressed(key, scanCode, modifiers); }
        if (key == GLFW.GLFW_KEY_M) { onClose(); return true; }
        if (width >= 480 && height >= 270) {
            if (key == GLFW.GLFW_KEY_F) { focusSelected(); return true; }
            if (key == GLFW.GLFW_KEY_HOME) { view().reset(); draggingChart = false; return true; }
        }
        return super.keyPressed(key, scanCode, modifiers);
    }

    /** The chart paints its own background before widgets; the host blur would blur the chart itself. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {}

    @Override
    public boolean isPauseScreen() { return false; }
    private static Component text(String key, Object... values) { return Component.translatable("astraengine.map." + key, values); }
    private record Entry(String id, String name) {}
    private record Marker(String id, String name, int x, int y, int color) {}
    private record LabelBox(int left, int top, int right, int bottom) {
        boolean overlaps(LabelBox other) {
            return left < other.right && right > other.left && top < other.bottom && bottom > other.top;
        }
    }
}
