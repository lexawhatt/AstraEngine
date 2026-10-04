package dev.lexawhatt.astraengine.client.flight;

import dev.lexawhatt.astraengine.client.map.NavigationMapAccess;
import dev.lexawhatt.astraengine.client.ui.AstraButton;
import dev.lexawhatt.astraengine.client.ui.AstraUi;
import dev.lexawhatt.astraengine.cosmos.CosmicRegion;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.CosmosSystem;
import dev.lexawhatt.astraengine.cosmos.GalaxyDescriptor;
import dev.lexawhatt.astraengine.cosmos.PulsarGenerator;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.cosmos.UniverseGenerator;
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

/** Public atlas presentation; selecting or filtering never grants discovery or server navigation authority. */
public final class UniverseAtlasScreen extends Screen {
    private final RocketController controller;
    private List<GalaxyDescriptor> galaxies = List.of();
    private List<CosmicRegion> regions = List.of();
    private CosmosSystem pulsar;
    private int selectedGalaxy;
    private int selectedRegion;
    private int panelX, panelWidth, canvasRight, rows, page, listBottom;
    private final ChartViewport viewport = new ChartViewport();
    private final List<AstraButton> listButtons = new ArrayList<>();
    private final List<Marker> markers = new ArrayList<>();
    private Button aim, jump;
    private EditBox search;
    private String query = "";
    private boolean dragging;
    private boolean showGrid = true;
    private boolean showLabels = true;

    /** Opens a non-pausing atlas on the client thread using the existing connection's navigation controller. */
    public UniverseAtlasScreen(RocketController controller) {
        super(text("title"));
        if (controller == null) { throw new IllegalArgumentException("The atlas needs a navigation controller"); }
        this.controller = controller;
    }

    /** Owning navigation controller, for host integrations and native widget verification. */
    public RocketController controller() { return controller; }

    @Override
    protected void init() {
        aim = jump = null; search = null; dragging = false;
        markers.clear(); listButtons.clear();
        button(width - 62, 5, 54, text("close"), clicked -> onClose());
        if (width < 480 || height < 270) {
            button(width / 2 - 100, height / 2, 200, mapText("smaller_ui"), clicked -> {
                minecraft.options.guiScale().set(1); minecraft.resizeDisplay();
            });
            return;
        }
        if (controller.snapshot() == null) { return; }
        long seed = controller.snapshot().galaxySeed();
        galaxies = UniverseGenerator.galaxies(seed);
        selectedGalaxy = Math.clamp(selectedGalaxy, 0, galaxies.size() - 1);
        regions = UniverseGenerator.regions(seed, selectedGalaxy);
        pulsar = PulsarGenerator.landmark(seed, selectedGalaxy);
        selectedRegion = Math.clamp(selectedRegion, 0, regions.size());
        panelWidth = Math.clamp(width / 4, 176, 222);
        panelX = width - panelWidth - 8; canvasRight = panelX - 8;
        rows = Math.max(2, (height - 228) / 18); listBottom = 72 + rows * 18;
        button(8, 32, 26, Component.literal("<"), clicked -> chooseGalaxy(-1));
        button(canvasRight - 26, 32, 26, Component.literal(">"), clicked -> chooseGalaxy(1));
        search = addRenderableWidget(new EditBox(font, panelX + 8, 38, panelWidth - 16, 18, text("search")));
        search.setMaxLength(96); search.setBordered(false); search.setTextShadow(false);
        search.setTextColor(AstraUi.TEXT); search.setHint(AstraUi.styled(text("search")));
        search.setFormatter((value, offset) -> AstraUi.styled(Component.literal(value)).getVisualOrderText());
        search.setValue(query); search.setResponder(value -> { query = value; page = 0; refreshList(); });
        refreshList();
        jump = button(panelX + 8, height - 70, panelWidth - 16, mapText("jump"), clicked -> {
            if (controller.canJumpTo(selectedSystemId())) {
                controller.action(FlightActionPayload.Action.JUMP_SYSTEM, selectedSystemId()); onClose();
            }
        });
        aim = button(panelX + 8, height - 92, panelWidth - 16, text("aim"), clicked -> {
            if (controller.chartAtlasSystem(selectedSystemId())) { onClose(); }
        });
        button(panelX + 8, height - 48, panelWidth - 16, text("map"), clicked -> controller.openMap(NavigationMapAccess.View.SYSTEM));
        button(8, height - 23, 48, mapText("focus"), clicked -> focusSelected());
        button(60, height - 23, 48, mapText("reset"), clicked -> viewport.reset());
        button(112, height - 23, 44, mapText("grid"), clicked -> {
            showGrid = !showGrid; ((AstraButton) clicked).selected(showGrid);
        }).selected(showGrid);
        button(160, height - 23, 48, mapText("labels"), clicked -> {
            showLabels = !showLabels; ((AstraButton) clicked).selected(showLabels);
        }).selected(showLabels);
        button(212, height - 23, 56, mapText("camera"), clicked -> controller.openControls());
        refreshActions();
    }

    private AstraButton button(int x, int y, int width, Component label, Button.OnPress action) {
        return addRenderableWidget(new AstraButton(x, y, width, 18, label, action));
    }

    private void chooseGalaxy(int direction) {
        selectedGalaxy = Math.floorMod(selectedGalaxy + direction, galaxies.size());
        selectedRegion = 0; page = 0; query = ""; viewport.reset(); rebuildWidgets();
    }

    private List<Integer> matchingRegions() {
        List<Integer> matches = new ArrayList<>();
        String filter = query.strip().toLowerCase(Locale.ROOT);
        for (int index = 0; index <= regions.size(); index++) {
            String name = index == regions.size() ? pulsar.name() : regions.get(index).name();
            String id = index == regions.size() ? pulsar.id() : regions.get(index).systemId();
            String kind = index == regions.size() ? "pulsar" : regions.get(index).kind().name();
            if (filter.isEmpty() || name.toLowerCase(Locale.ROOT).contains(filter)
                    || id.toLowerCase(Locale.ROOT).contains(filter) || kind.toLowerCase(Locale.ROOT).contains(filter)) {
                matches.add(index);
            }
        }
        return matches;
    }

    private void releaseRemovedFocus() {
        // Search keeps focus while its responder replaces rows. Removed rows must never receive later keys.
        if (getFocused() != null && !children().contains(getFocused())) { setFocused(null); }
    }

    private void refreshList() {
        for (var item : listButtons) { removeWidget(item); }
        listButtons.clear();
        var matches = matchingRegions();
        page = Math.clamp(page, 0, Math.max(0, (matches.size() - 1) / rows));
        for (int index = page * rows; index < Math.min(matches.size(), (page + 1) * rows); index++) {
            int region = matches.get(index);
            String name = region == regions.size() ? pulsar.name() : regions.get(region).name();
            var item = button(panelX + 8, 72 + index % rows * 18, panelWidth - 16, Component.literal(name), clicked -> {
                selectedRegion = region; refreshList(); refreshActions();
            }).selected(region == selectedRegion);
            var type = text("kind." + (region == regions.size() ? "pulsar"
                    : regions.get(region).kind().name().toLowerCase(Locale.ROOT)));
            item.setTooltip(Tooltip.create(Component.literal(name + "\n").append(type)));
            listButtons.add(item);
        }
        var previous = button(panelX + 8, listBottom + 2, 24, Component.literal("<"), clicked -> { page--; refreshList(); });
        previous.active = page > 0; listButtons.add(previous);
        var next = button(panelX + panelWidth - 32, listBottom + 2, 24, Component.literal(">"), clicked -> { page++; refreshList(); });
        next.active = (page + 1) * rows < matches.size(); listButtons.add(next);
        releaseRemovedFocus();
    }

    @Override
    public void tick() {
        if (galaxies.isEmpty() && controller.snapshot() != null && width >= 480 && height >= 270) { rebuildWidgets(); }
        refreshActions();
    }

    private void refreshActions() {
        if (aim == null) { return; }
        boolean idle = controller.active() && controller.snapshot() != null && controller.snapshot().jumpTicks() == 0;
        boolean known = controller.snapshot() != null && controller.snapshot().discoveredSystems().contains(selectedSystemId());
        aim.active = idle && (known || controller.snapshot().discoveredSystems().size() < 256);
        jump.active = idle && controller.canJumpTo(selectedSystemId());
        jump.setTooltip(jump.active ? null : Tooltip.create(text(controller.active() ? "manual_hint" : "enter_hint")));
    }

    private boolean pulsarSelected() { return selectedRegion == regions.size(); }
    private String selectedSystemId() { return pulsarSelected() ? pulsar.id() : regions.get(selectedRegion).systemId(); }
    private SpaceVector selectedPosition() { return pulsarSelected() ? pulsar.galaxyPosition() : regions.get(selectedRegion).centerLightYears(); }
    private String selectedName() { return pulsarSelected() ? pulsar.name() : regions.get(selectedRegion).name(); }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0x70020810);
        AstraUi.panel(graphics, 0, 0, width, 27);
        AstraUi.text(graphics, font, title, 10, 9, AstraUi.CYAN);
        if (width < 480 || height < 270) {
            AstraUi.text(graphics, font, mapText("small"), 12, height / 2 - 24, AstraUi.MUTED);
        } else if (galaxies.isEmpty() || controller.snapshot() == null) {
            AstraUi.text(graphics, font, text("waiting"), 16, 44, AstraUi.MUTED);
        } else {
            AstraUi.panel(graphics, panelX, 32, panelWidth, height - 60);
            AstraUi.outline(graphics, panelX + 5, 35, panelWidth - 10, 23, AstraUi.BORDER);
            AstraUi.text(graphics, font, mapText("results", matchingRegions().size()), panelX + 8, 61, AstraUi.MUTED);
            var galaxy = galaxies.get(selectedGalaxy);
            graphics.enableScissor(40, 32, canvasRight - 30, 53);
            AstraUi.text(graphics, font, galaxy.name(), 42, 37, AstraUi.CYAN);
            graphics.disableScissor();
            graphics.fill(8, 56, canvasRight, height - 28, 0x65030A12);
            AstraUi.outline(graphics, 8, 56, canvasRight - 8, height - 84, 0x80354F62);
            graphics.enableScissor(9, 57, canvasRight - 1, height - 29);
            renderChart(graphics, galaxy, mouseX, mouseY);
            graphics.disableScissor();
            renderSelection(graphics);
            var count = Component.literal((page + 1) + " / " + Math.max(1, (matchingRegions().size() + rows - 1) / rows));
            AstraUi.text(graphics, font, count, panelX + (panelWidth - font.width(AstraUi.styled(count))) / 2,
                    listBottom + 7, AstraUi.MUTED);
            if (matchingRegions().isEmpty()) { AstraUi.text(graphics, font, mapText("no_results"), panelX + 8, 79, AstraUi.MUTED); }
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    private double centerX() { return (8 + canvasRight) * .5; }
    private double centerY() { return (56 + height - 28) * .5; }
    private double baseScale() { return Math.min(canvasRight - 24, height - 108) * .44 / galaxies.get(selectedGalaxy).radiusLightYears(); }
    private double screenX(double x) { return centerX() + (x - viewport.centerX()) * viewport.scale(baseScale()); }
    private double screenY(double z) { return centerY() + (z - viewport.centerZ()) * viewport.scale(baseScale()); }

    private void renderChart(GuiGraphics graphics, GalaxyDescriptor galaxy, int mouseX, int mouseY) {
        markers.clear();
        if (showGrid) {
            double scale = viewport.scale(baseScale());
            double step = Math.pow(10, Math.floor(Math.log10(60 / scale)));
            for (int axis = 0; axis < 2; axis++) {
                double center = axis == 0 ? viewport.centerX() : viewport.centerZ();
                double span = (axis == 0 ? canvasRight - 8 : height - 84) / scale;
                double first = Math.ceil((center - span * .5) / step) * step;
                for (int line = 0; line < 200; line++) {
                    double value = first + line * step;
                    double pixel = axis == 0 ? screenX(value) : screenY(value);
                    if (pixel > (axis == 0 ? canvasRight : height - 28)) { break; }
                    if (axis == 0) { graphics.fill((int) pixel, 56, (int) pixel + 1, height - 28, 0x70314B5B); }
                    else { graphics.fill(8, (int) pixel, canvasRight, (int) pixel + 1, 0x70314B5B); }
                }
            }
            AstraUi.text(graphics, font, text("grid_scale", format(step)), 15, 63, AstraUi.MUTED);
        }
        for (int index = 0; index < regions.size(); index++) {
            var region = regions.get(index);
            var local = galaxy.toLocalLightYears(region.centerLightYears());
            int color = 0xFF000000 | (int) (region.color().x() * 180 + 75) << 16
                    | (int) (region.color().y() * 180 + 75) << 8 | (int) (region.color().z() * 180 + 75);
            marker(graphics, index, region.name(), local, color);
        }
        marker(graphics, regions.size(), pulsar.name(), galaxy.toLocalLightYears(pulsar.galaxyPosition()), 0xFF91DEFF);
        if (showLabels) { renderLabels(graphics, mouseX, mouseY); }
        AstraUi.text(graphics, font, text("projection"), 15, height - 44, AstraUi.MUTED);
    }

    private void marker(GuiGraphics graphics, int region, String name, SpaceVector local, int color) {
        double px = screenX(local.x()), py = screenY(local.z());
        if (px < 17 || px > canvasRight - 10 || py < 83 || py > height - 52) { return; }
        int x = (int) px, y = (int) py;
        boolean selected = region == selectedRegion;
        AstraUi.outline(graphics, x - 3, y - 3, 7, 7, color);
        if (selected) { AstraUi.outline(graphics, x - 7, y - 7, 15, 15, AstraUi.CYAN); }
        markers.add(new Marker(region, name, x, y, color));
    }

    private void renderLabels(GuiGraphics graphics, int mouseX, int mouseY) {
        var ordered = new ArrayList<>(markers);
        ordered.sort(java.util.Comparator.comparingInt(marker -> marker.region == selectedRegion ? 0
                : Math.hypot(marker.x - mouseX, marker.y - mouseY) < 12 ? 1 : 2));
        List<LabelBox> occupied = new ArrayList<>();
        for (var marker : ordered) {
            int labelWidth = font.width(AstraUi.styled(Component.literal(marker.name)));
            int x = marker.x + 10;
            if (x + labelWidth > canvasRight - 5) { x = marker.x - labelWidth - 10; }
            int y = marker.y - 4;
            var box = new LabelBox(x - 2, y - 2, x + labelWidth + 3, y + 11);
            if (x < 12 || occupied.stream().anyMatch(box::overlaps)) { continue; }
            graphics.fill(box.left, box.top, box.right, box.bottom, 0xC00B1B2B);
            AstraUi.text(graphics, font, marker.name, x, y,
                    marker.region == selectedRegion ? AstraUi.TEXT : marker.color);
            occupied.add(box);
        }
    }

    private void renderSelection(GuiGraphics graphics) {
        String state = controller.visited(selectedSystemId()) ? "visited_short"
                : controller.snapshot().discoveredSystems().contains(selectedSystemId()) ? "charted_short" : "uncharted_short";
        graphics.enableScissor(panelX + 6, height - 140, width - 14, height - 94);
        AstraUi.text(graphics, font, selectedName(), panelX + 8, height - 136, AstraUi.CYAN);
        AstraUi.text(graphics, font, text("distance", RocketController.distance(selectedPosition()
                .distance(controller.galaxyPosition()) * CosmosGenerator.LIGHT_YEAR)), panelX + 8, height - 121, AstraUi.TEXT);
        AstraUi.text(graphics, font, text(state), panelX + 8, height - 107, AstraUi.MUTED);
        graphics.disableScissor();
    }

    private void focusSelected() {
        var point = galaxies.get(selectedGalaxy).toLocalLightYears(selectedPosition());
        viewport.focus(point.x(), point.z(), Math.max(2, viewport.zoom()));
    }

    private boolean insideChart(double x, double y) {
        return width >= 480 && height >= 270 && !galaxies.isEmpty()
                && x >= 8 && x < canvasRight && y >= 56 && y < height - 28;
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (insideChart(x, y)) {
            if (button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) { dragging = true; return true; }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                var nearest = markers.stream().filter(marker -> Math.hypot(marker.x - x, marker.y - y) < 12)
                        .min(java.util.Comparator.comparingDouble(marker -> Math.hypot(marker.x - x, marker.y - y))).orElse(null);
                if (nearest != null) { selectedRegion = nearest.region; refreshList(); refreshActions(); return true; }
            }
        }
        boolean handled = super.mouseClicked(x, y, button);
        // The host focuses the clicked widget after its callback; that callback may have replaced the rows.
        releaseRemovedFocus();
        return handled;
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging && button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) { viewport.pan(dx, dy, baseScale()); return true; }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (dragging && button == GLFW.GLFW_MOUSE_BUTTON_MIDDLE) { dragging = false; return true; }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double horizontal, double vertical) {
        if (insideChart(x, y)) { viewport.zoomAt(vertical, x - centerX(), y - centerY(), baseScale()); return true; }
        return super.mouseScrolled(x, y, horizontal, vertical);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (search != null && search.isFocused()) { return super.keyPressed(keyCode, scanCode, modifiers); }
        if (keyCode == GLFW.GLFW_KEY_M) { onClose(); return true; }
        if (!galaxies.isEmpty()) {
            if (keyCode == GLFW.GLFW_KEY_F) { focusSelected(); return true; }
            if (keyCode == GLFW.GLFW_KEY_HOME) { viewport.reset(); return true; }
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void removed() { dragging = false; super.removed(); }

    @Override
    public boolean isPauseScreen() { return false; }

    /** The atlas draws translucent panels over the live view, without applying host background blur. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }

    private static String format(double value) { return String.format(Locale.ROOT, "%,.0f", value); }
    private static Component text(String key, Object... args) { return Component.translatable("astraengine.atlas." + key, args); }
    private static Component mapText(String key, Object... args) { return Component.translatable("astraengine.map." + key, args); }
    private record Marker(int region, String name, int x, int y, int color) { }
    private record LabelBox(int left, int top, int right, int bottom) {
        boolean overlaps(LabelBox other) {
            return left < other.right && right > other.left && top < other.bottom && bottom > other.top;
        }
    }
}
