package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import dev.lexawhatt.astraengine.client.flight.CosmosMapScreen;
import dev.lexawhatt.astraengine.client.flight.FlightControlsScreen;
import dev.lexawhatt.astraengine.client.flight.RocketController;
import dev.lexawhatt.astraengine.client.flight.UniverseAtlasScreen;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.client.ui.AstraUi;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.server.RocketService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;

/** Real flight screens and host input in a disposable ordinary world; screenshots are not FPS evidence. */
final class FlightUiScenario {
    private record Authority(String system, SpaceVector position, long epoch,
                             List<String> discovered, List<String> visited, double speed) { }
    private record Capture(String name, Screen screen, int width, int height, boolean hidden) { }

    private final Minecraft game = Minecraft.getInstance();
    private final long started = System.nanoTime();
    private final Consumer<RenderFrameEvent.Post> frames = event -> afterFrame();
    private final Consumer<ScreenEvent.Render.Post> screens = this::screenRendered;
    private final Consumer<RenderGuiEvent.Pre> hud = this::hudRendered;
    private final StringBuilder report = new StringBuilder(
            "Actual production flight UI. Native keys, screen clicks/typing and post-render screenshots.\n"
                    + "Functional completion does not establish visual approval or frame-rate performance.\n");
    private final int originalWidth = game.getWindow().getWidth();
    private final int originalHeight = game.getWindow().getHeight();
    private final int originalScale = game.options.guiScale().get();
    private final boolean originalHidden = game.options.hideGui;
    private final boolean originalFocusPause = game.options.pauseOnLostFocus;
    private final KeyMapping mapBinding;
    private final InputConstants.Key originalMapKey;
    private CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private RocketController controller;
    private RenderOptions options;
    private Authority authority;
    private Capture capture;
    private Screen renderedScreen;
    private RuntimeException renderFailure;
    private boolean originalAutomatic, originalBloom, restored;
    private float originalExposure;
    private int step, ticks, captured, captureFrames, hudEvents, visibleHudBorder;
    private long stepStarted = System.nanoTime();

    FlightUiScenario() {
        require(game.getSingleplayerServer() != null && game.player != null,
                "Flight UI requires its disposable integrated world");
        mapBinding = Arrays.stream(game.options.keyMappings)
                .filter(binding -> binding.getName().equals("key.astraengine.flight.map")).findFirst()
                .orElseThrow(() -> new IllegalStateException("Astra map binding is missing"));
        originalMapKey = mapBinding.getKey();
        InputConstants.Key verificationKey = InputConstants.Type.KEYSYM.getOrCreate(GLFW.GLFW_KEY_F9);
        require(Arrays.stream(game.options.keyMappings)
                        .noneMatch(binding -> binding != mapBinding && binding.getKey().equals(verificationKey)),
                "The scoped map verification key F9 is already bound");
        report.append("Scoped map binding: ").append(originalMapKey.getName()).append(" -> ")
                .append(verificationKey.getName()).append("; original-key peers=")
                .append(Arrays.stream(game.options.keyMappings)
                        .filter(binding -> binding != mapBinding && binding.getKey().equals(originalMapKey))
                        .map(KeyMapping::getName).toList()).append('\n')
                .append("This fixture does not qualify default-M coexistence with Xaero. Its Pre handler opens ")
                .append("GuiMap before Astra's Post handler. Other bindings are untouched; Astra's key is restored.\n");
        mapBinding.setKey(verificationKey);
        KeyMapping.resetMapping();
        game.options.pauseOnLostFocus = false;
        game.options.hideGui = false;
        GLFW.glfwFocusWindow(game.getWindow().getWindow());
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, frames);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, screens);
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, hud);
    }

    boolean tick() throws Exception {
        try {
            require(System.nanoTime() - started < 360_000_000_000L, "Flight UI exceeded six minutes");
            require(System.nanoTime() - stepStarted < 60_000_000_000L, "Flight UI step exceeded one minute");
            if (renderFailure != null) { throw renderFailure; }
            if (!pending.isDone()) { return false; }
            pending.join();
            if (capture != null || game.getOverlay() != null) { return false; }
            ticks++;
            if (authority != null && step < 25) { verifyAuthority(); }
            return advance();
        } catch (Exception failure) {
            report.append("FAIL step=").append(step).append(' ').append(failure)
                    .append(' ').append(stateDetails()).append('\n');
            try { retain(); } catch (Exception retaining) { failure.addSuppressed(retaining); }
            restore();
            throw failure;
        }
    }

    private boolean advance() throws Exception {
        switch (step) {
            case 0 -> {
                resize(1280, 720, 2);
                var server = game.getSingleplayerServer();
                pending = server.submit(() -> {
                    server.overworld().getGameRules().getRule(GameRules.RULE_DAYLIGHT).set(false, server);
                    server.overworld().setDayTime(1000);
                    server.overworld().setWeatherParameters(100000, 0, false, false);
                    for (int x = -2; x <= 2; x++) {
                        for (int z = -2; z <= 2; z++) {
                            server.overworld().setBlockAndUpdate(new BlockPos(x, 199, z), Blocks.STONE_BRICKS.defaultBlockState());
                        }
                    }
                    server.getPlayerList().getPlayers().getFirst().teleportTo(0.5, 200, 0.5);
                });
                next();
            }
            case 1 -> {
                if (ticks < 35 || game.screen != null) { return false; }
                tap(GLFW.GLFW_KEY_F9); next();
            }
            case 2 -> {
                if (!(game.screen instanceof CosmosMapScreen map)) { return false; }
                controller = map.controller();
                var field = RocketController.class.getDeclaredField("options");
                field.setAccessible(true); options = (RenderOptions) field.get(controller);
                originalAutomatic = options.autoExposure(); originalExposure = options.exposure();
                originalBloom = options.bloom();
                tap(GLFW.GLFW_KEY_ESCAPE);
                require(game.screen == null, "Escape did not close the initial map");
                tap(GLFW.GLFW_KEY_R); next();
            }
            case 3 -> {
                if (!controller.active() || ticks < 30 || game.screen != null
                        || !game.level.dimension().equals(RocketService.FLIGHT)) { return false; }
                require(controller.snapshot().velocity().length() == 0, "Initial flight is moving without input");
                authority = authority();
                request("01-hud-scale2"); next();
            }
            case 4 -> { tap(GLFW.GLFW_KEY_K); next(); }
            case 5 -> {
                if (!(game.screen instanceof FlightControlsScreen controls)) { return false; }
                require(controls.controller() == controller && !controls.isPauseScreen(), "Camera screen lost its live owner");
                clickKey("astraengine.flight.ui.auto");
                require(options.autoExposure(), "Auto camera button did not update shared options");
                tap(GLFW.GLFW_KEY_TAB); verifyFocus();
                require(game.screen.getFocused() != null, "Tab did not focus a current camera control");
                request("02-camera-auto-scale2"); next();
            }
            case 6 -> {
                clickKey("astraengine.flight.ui.manual");
                require(!options.autoExposure(), "Manual camera button left auto adaptation enabled");
                clickKey("astraengine.flight.ui.reset_exposure");
                require(options.exposure() == 1, "Reset did not restore unit exposure");
                clickLabel("+");
                require(Math.abs(options.exposure() - Math.sqrt(2)) < .00001, "+0.5 EV is not an exposure multiplier");
                clickLabel("-");
                require(Math.abs(options.exposure() - 1) < .00001, "Opposite exposure steps did not cancel");
                clickLabel("+");
                boolean before = options.bloom();
                clickKey("astraengine.flight.ui.bloom", onOff(before));
                require(options.bloom() != before, "Bloom button did not update shared options");
                request("03-camera-manual-compensation"); next();
            }
            case 7 -> {
                clickKey("astraengine.flight.ui.reset_exposure");
                if (options.bloom() != originalBloom) {
                    clickKey("astraengine.flight.ui.bloom", onOff(options.bloom()));
                }
                clickKey("astraengine.flight.ui.map"); next();
            }
            case 8 -> {
                if (!(game.screen instanceof CosmosMapScreen)) { return false; }
                typeQuery("Mars");
                require(search().getValue().equals("Mars"), "Map search did not retain typed text");
                clickLabel(bodyName("mars"));
                require(game.screen instanceof CosmosMapScreen, "Selecting a map row started a route");
                verifyFocus(); tap(GLFW.GLFW_KEY_TAB); verifyFocus();
                require(game.screen.getFocused() != null, "Tab did not focus a current map control");
                request("04-map-mars-search"); next();
            }
            case 9 -> {
                typeQuery("");
                tap(GLFW.GLFW_KEY_M); type('m');
                tap(GLFW.GLFW_KEY_F); type('f');
                tap(GLFW.GLFW_KEY_HOME);
                require(game.screen instanceof CosmosMapScreen && search().getValue().equals("mf"),
                        "Focused map search dispatched M/F/Home as navigation shortcuts");
                typeQuery("Mars"); clickLabel(bodyName("mars"));
                clickKey("astraengine.map.target_short");
                require(game.screen == null && controller.targetBody().equals("mars"),
                        "Map target selection did not select Mars and return to flight");
                tap(GLFW.GLFW_KEY_F9); next();
            }
            case 10 -> {
                if (!(game.screen instanceof CosmosMapScreen)) { return false; }
                request("05-map-selected-mars"); next();
            }
            case 11 -> { clickKey("astraengine.map.atlas"); next(); }
            case 12 -> {
                if (!(game.screen instanceof UniverseAtlasScreen atlas)) { return false; }
                require(atlas.controller() == controller && !atlas.isPauseScreen(), "Atlas lost its live owner");
                typeQuery(""); tap(GLFW.GLFW_KEY_M); type('m');
                require(game.screen == atlas && search().getValue().equals("m"), "Atlas search M closed the screen");
                typeQuery("");
                verifyFocus(); tap(GLFW.GLFW_KEY_TAB); verifyFocus();
                require(!button(Component.translatable("astraengine.map.jump").getString()).active,
                        "An unvisited atlas destination was offered as an unlocked jump");
                request("06-atlas-scale2"); next();
            }
            case 13 -> {
                clickKey("astraengine.atlas.map"); resize(1920, 1080, 3); next();
            }
            case 14 -> {
                if (!sized(1920, 1080, 640, 360) || !(game.screen instanceof CosmosMapScreen) || ticks < 3) { return false; }
                require(game.options.guiScale().get() == 3, "GUI scale3 was not retained");
                search(); request("07-map-scale3"); next();
            }
            case 15 -> {
                clickKey("astraengine.map.atlas"); resize(960, 540, 2); next();
            }
            case 16 -> {
                if (!sized(960, 540, 480, 270) || !(game.screen instanceof UniverseAtlasScreen) || ticks < 3) { return false; }
                search(); request("08-atlas-480x270"); next();
            }
            case 17 -> { clickKey("astraengine.atlas.map"); next(); }
            case 18 -> {
                if (!(game.screen instanceof CosmosMapScreen)) { return false; }
                search(); request("09-map-480x270"); next();
            }
            case 19 -> { clickKey("astraengine.map.camera"); next(); }
            case 20 -> {
                if (!(game.screen instanceof FlightControlsScreen)) { return false; }
                button(Component.translatable("astraengine.flight.ui.auto").getString());
                request("10-camera-480x270"); next();
            }
            case 21 -> {
                tap(GLFW.GLFW_KEY_ESCAPE);
                require(game.screen == null && controller.active(), "Escape exited flight instead of closing camera controls");
                request("11-hud-480x270"); next();
            }
            case 22 -> {
                tap(GLFW.GLFW_KEY_F1);
                require(game.options.hideGui && game.screen == null, "F1 did not hide the flight HUD");
                request("12-hud-hidden-f1"); next();
            }
            case 23 -> {
                tap(GLFW.GLFW_KEY_F1);
                require(!game.options.hideGui && controller.active(), "F1 did not restore the flight view");
                hudEvents = 0; next();
            }
            case 24 -> {
                if (ticks < 4 || hudEvents == 0) { return false; }
                require(captured == 12, "Flight UI omitted a required rendered window");
                verifyAuthority(); tap(GLFW.GLFW_KEY_R); next();
            }
            case 25 -> {
                if (controller.active() || !game.level.dimension().equals(Level.OVERWORLD) || ticks < 20) { return false; }
                require(game.player.position().distanceTo(new net.minecraft.world.phys.Vec3(.5, 200, .5)) < 2,
                        "Flight return did not preserve the ordinary-world origin");
                report.append("PASS 12 production UI windows; native F1/Escape/R and camera/search interactions.\n");
                retain(); restore(); return true;
            }
            default -> throw new IllegalStateException("Unknown flight UI step " + step);
        }
        return false;
    }

    private void request(String name) {
        require(capture == null, "A UI capture is already pending");
        if (game.screen != null) { verifyWidgets(game.screen); }
        capture = new Capture(name, game.screen, game.getWindow().getWidth(), game.getWindow().getHeight(), game.options.hideGui);
        captureFrames = 0; hudEvents = 0; renderedScreen = null;
    }

    private void screenRendered(ScreenEvent.Render.Post event) { renderedScreen = event.getScreen(); }
    private void hudRendered(RenderGuiEvent.Pre event) { hudEvents++; }

    private void afterFrame() {
        if (restored || capture == null || renderFailure != null) { renderedScreen = null; return; }
        try {
            var requested = capture;
            require(game.screen == requested.screen() && game.options.hideGui == requested.hidden(),
                    "UI changed before its retained frame");
            if (game.getOverlay() != null || game.getWindow().getWidth() != requested.width()
                    || game.getWindow().getHeight() != requested.height()
                    || requested.screen() != null && renderedScreen != requested.screen()) { return; }
            if (++captureFrames < 3) { return; }
            if (requested.screen() == null) {
                // NeoForge dispatches the outer GUI event even when F1 hides its layers.
                require(hudEvents > 0, "The actual host GUI render path was not invoked");
            }
            try (var image = Screenshot.takeScreenshot(game.getMainRenderTarget())) {
                image.writeToFile(output().resolve(requested.name() + ".png"));
                if (requested.name().equals("11-hud-480x270")) {
                    visibleHudBorder = hudBorderPixels(image);
                    require(visibleHudBorder > 320, "The expected production HUD border is absent");
                } else if (requested.name().equals("12-hud-hidden-f1")) {
                    int hiddenBorder = hudBorderPixels(image);
                    require(hiddenBorder < visibleHudBorder / 10, "F1 left the production HUD visible");
                    report.append("F1 actual HUD border pixels: visible=").append(visibleHudBorder)
                            .append(" hidden=").append(hiddenBorder).append('\n');
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "GL error after UI screenshot " + requested.name());
            report.append(requested.name()).append(" window=").append(requested.width()).append('x').append(requested.height())
                    .append(" gui=").append(game.getWindow().getGuiScaledWidth()).append('x').append(game.getWindow().getGuiScaledHeight())
                    .append(" scale=").append(game.options.guiScale().get()).append(" screen=")
                    .append(game.screen == null ? "none" : game.screen.getClass().getSimpleName())
                    .append(" hidden=").append(requested.hidden()).append(" automatic=").append(options.autoExposure())
                    .append(" exposure=").append(options.exposure()).append(" bloom=").append(options.bloom()).append('\n');
            captured++; capture = null; retain();
        } catch (Exception failure) {
            renderFailure = new IllegalStateException("Flight UI post-render capture failed", failure);
        } finally { renderedScreen = null; }
    }

    private int hudBorderPixels(NativeImage image) {
        double scaleX = image.getWidth() / (double) game.getWindow().getGuiScaledWidth();
        double scaleY = image.getHeight() / (double) game.getWindow().getGuiScaledHeight();
        int y = (int) (8.5 * scaleY), count = 0;
        // Inspect the opaque top edge of the real 214-logical-pixel target panel.
        // A dark dynamic star background cannot satisfy this uniform border mask.
        for (int x = (int) Math.ceil(9 * scaleX); x < (int) (221 * scaleX); x++) {
            int color = image.getPixelRGBA(x, y);
            int red = color & 255, green = color >> 8 & 255, blue = color >> 16 & 255;
            if (Math.abs(red - (AstraUi.BORDER >> 16 & 255)) <= 2
                    && Math.abs(green - (AstraUi.BORDER >> 8 & 255)) <= 2
                    && Math.abs(blue - (AstraUi.BORDER & 255)) <= 2) { count++; }
        }
        return count;
    }

    private void verifyWidgets(Screen screen) {
        List<AbstractWidget> widgets = screen.children().stream().filter(AbstractWidget.class::isInstance)
                .map(AbstractWidget.class::cast).filter(value -> value.visible).toList();
        require(!widgets.isEmpty(), "Visible screen has no interactive controls");
        for (int i = 0; i < widgets.size(); i++) {
            AbstractWidget first = widgets.get(i);
            require(first.getX() >= 0 && first.getY() >= 0 && first.getX() + first.getWidth() <= screen.width
                            && first.getY() + first.getHeight() <= screen.height,
                    "Control lies outside the logical viewport: " + first.getMessage());
            for (int j = i + 1; j < widgets.size(); j++) {
                AbstractWidget second = widgets.get(j);
                boolean overlap = first.getX() < second.getX() + second.getWidth()
                        && first.getX() + first.getWidth() > second.getX()
                        && first.getY() < second.getY() + second.getHeight()
                        && first.getY() + first.getHeight() > second.getY();
                require(!overlap, "Interactive controls overlap: " + first.getMessage() + " / " + second.getMessage());
            }
        }
    }

    private Authority authority() {
        var state = controller.snapshot();
        return new Authority(state.systemId(), state.position(), state.navigationEpoch(),
                List.copyOf(state.discoveredSystems()), List.copyOf(state.visitedSystems()), state.speedMetersPerSecond());
    }

    private void verifyAuthority() {
        require(controller.active() && authority.equals(authority()) && controller.snapshot().jumpTicks() == 0
                        && !controller.snapshot().approaching() && controller.snapshot().velocity().length() == 0,
                "Passive UI/camera settings changed server flight authority");
    }

    private EditBox search() {
        require(game.screen != null, "Search requires an actual screen");
        return game.screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(value -> value.visible).findFirst().orElseThrow(() -> new IllegalStateException("Screen has no search field"));
    }

    private void typeQuery(String value) {
        EditBox edit = search();
        click(edit);
        require(edit.isFocused(), "Search click did not focus its EditBox");
        tap(GLFW.GLFW_KEY_END);
        int length = edit.getValue().length();
        for (int index = 0; index < length; index++) { tap(GLFW.GLFW_KEY_BACKSPACE); }
        require(edit.getValue().isEmpty(), "Keyboard backspace did not clear the search field");
        for (char character : value.toCharArray()) { type(character); }
    }

    private void type(char character) {
        require(game.screen != null && game.screen.charTyped(character, 0), "Search rejected typed character " + character);
    }

    private void verifyFocus() {
        require(game.screen != null && (game.screen.getFocused() == null
                        || game.screen.children().contains(game.screen.getFocused())),
                "Keyboard focus retained a removed search/list widget");
    }

    private Button button(String label) {
        require(game.screen != null, "Button requires an actual screen");
        return game.screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(value -> value.visible && value.getMessage().getString().equals(label)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing button: " + label));
    }

    private void clickKey(String key, Object... args) { clickLabel(Component.translatable(key, args).getString()); }
    private void clickLabel(String label) { click(button(label)); }
    private void click(AbstractWidget widget) {
        require(widget.active && widget.visible, "Control is unavailable: " + widget.getMessage());
        Screen screen = game.screen;
        double x = widget.getX() + widget.getWidth() / 2.0, y = widget.getY() + widget.getHeight() / 2.0;
        require(screen.mouseClicked(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT), "Control did not consume its mouse click");
        screen.mouseReleased(x, y, GLFW.GLFW_MOUSE_BUTTON_LEFT);
        if (game.screen != null) { verifyFocus(); }
    }

    private String bodyName(String id) {
        return controller.currentSystem().bodies().stream().filter(body -> body.id().equals(id)).findFirst().orElseThrow().name();
    }

    private static Component onOff(boolean value) { return Component.translatable(value ? "options.on" : "options.off"); }
    private void tap(int key) {
        game.keyboardHandler.keyPress(game.getWindow().getWindow(), key, 0, GLFW.GLFW_PRESS, 0);
        game.keyboardHandler.keyPress(game.getWindow().getWindow(), key, 0, GLFW.GLFW_RELEASE, 0);
    }

    private void resize(int width, int height, int scale) {
        game.options.guiScale().set(scale);
        GLFW.glfwSetWindowSize(game.getWindow().getWindow(), width, height);
        game.resizeDisplay();
    }

    private boolean sized(int width, int height, int guiWidth, int guiHeight) {
        return game.getWindow().getWidth() == width && game.getWindow().getHeight() == height
                && game.getWindow().getGuiScaledWidth() == guiWidth && game.getWindow().getGuiScaledHeight() == guiHeight;
    }

    private Path output() throws Exception {
        Path path = game.gameDirectory.toPath().resolve("evidence"); Files.createDirectories(path); return path;
    }
    private void retain() throws Exception { Files.writeString(output().resolve("flight-ui-results.txt"), report); }
    private void next() {
        report.append("Completed step=").append(step).append(' ').append(stateDetails()).append('\n');
        step++; ticks = 0; stepStarted = System.nanoTime();
    }

    private String stateDetails() {
        Screen screen = game.screen;
        return "screen=" + (screen == null ? "none" : screen.getClass().getName())
                + " focus=" + (screen == null || screen.getFocused() == null ? "none"
                        : screen.getFocused().getClass().getName())
                + " overlay=" + (game.getOverlay() == null ? "none" : game.getOverlay().getClass().getName())
                + " mapKey=" + mapBinding.getKey().getName()
                + " dimension=" + (game.level == null ? "none" : game.level.dimension().location());
    }

    private void restore() {
        if (restored) { return; }
        restored = true; capture = null;
        NeoForge.EVENT_BUS.unregister(frames); NeoForge.EVENT_BUS.unregister(screens); NeoForge.EVENT_BUS.unregister(hud);
        mapBinding.setKey(originalMapKey);
        KeyMapping.resetMapping();
        if (options != null) {
            options.setAutoExposure(originalAutomatic); options.setExposure(originalExposure); options.setBloom(originalBloom);
        }
        game.options.hideGui = originalHidden; game.options.pauseOnLostFocus = originalFocusPause;
        resize(originalWidth, originalHeight, originalScale);
    }

    private void require(boolean condition, String message) {
        if (!condition) { throw new IllegalStateException(message + " (flight-ui step " + step + ")"); }
    }
}
