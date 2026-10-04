package dev.lexawhatt.astraengine.client.flight;

import dev.lexawhatt.astraengine.surface.BodyFixedFrame;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.lexawhatt.astraengine.client.surface.EarthStateClient;
import dev.lexawhatt.astraengine.client.map.NavigationMapAccess;
import dev.lexawhatt.astraengine.client.map.NavigationMapOpeningEvent;
import dev.lexawhatt.astraengine.client.map.NavigationMapSnapshot;
import net.neoforged.neoforge.common.NeoForge;
import java.util.Optional;
import java.util.Set;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.RenderOptions;
import dev.lexawhatt.astraengine.client.compat.RenderCompatibility;
import dev.lexawhatt.astraengine.client.solar.SolarStateClient;
import dev.lexawhatt.astraengine.client.surface.SurfaceStateClient;
import dev.lexawhatt.astraengine.client.surface.SurfaceSkyRenderer;
import dev.lexawhatt.astraengine.cosmos.CelestialBody;
import dev.lexawhatt.astraengine.cosmos.NavigationPolicy;
import dev.lexawhatt.astraengine.network.NavigationPolicyReceivedEvent;
import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import dev.lexawhatt.astraengine.cosmos.CosmosIds;
import dev.lexawhatt.astraengine.cosmos.CosmosSystem;
import dev.lexawhatt.astraengine.cosmos.FlightDynamics;
import dev.lexawhatt.astraengine.cosmos.GalacticNavigation;
import dev.lexawhatt.astraengine.cosmos.GalaxyDescriptor;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.UniverseGenerator;
import dev.lexawhatt.astraengine.network.ExplorationPayload;
import dev.lexawhatt.astraengine.network.ExplorationReceivedEvent;
import dev.lexawhatt.astraengine.network.SurfaceReceivedEvent;
import dev.lexawhatt.astraengine.network.SurfacePayload;
import dev.lexawhatt.astraengine.network.CustomSystemsReceivedEvent;
import dev.lexawhatt.astraengine.network.FlightActionPayload;
import dev.lexawhatt.astraengine.network.EarthLandingPayload;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.EarthLandingTarget;
import dev.lexawhatt.astraengine.surface.SurfaceDefinition;
import dev.lexawhatt.astraengine.network.FlightControlPayload;
import dev.lexawhatt.astraengine.network.FlightSpeedPayload;
import dev.lexawhatt.astraengine.server.RocketService;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.CalculatePlayerTurnEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.InputEvent;
import net.neoforged.neoforge.client.event.MovementInputUpdateEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderHandEvent;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;
import net.neoforged.neoforge.client.event.RenderLivingEvent;
import net.neoforged.neoforge.client.event.RenderPlayerEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;

/** Client presentation/input for authoritative virtual flight; no world or celestial state is mutated here. */
public final class RocketController {
    private final Minecraft minecraft = Minecraft.getInstance();
    private final CosmosRenderer renderer;
    private final RenderOptions options;
    private final SolarStateClient solar;
    private final SurfaceStateClient surface = new SurfaceStateClient();
    private final KeyMapping toggle = key("toggle", GLFW.GLFW_KEY_R);
    private final KeyMapping map = key("map", GLFW.GLFW_KEY_M);
    private final KeyMapping controls = key("controls", GLFW.GLFW_KEY_K);
    private final KeyMapping scan = key("scan", GLFW.GLFW_KEY_C);
    private final KeyMapping brake = key("brake", GLFW.GLFW_KEY_B);
    private final KeyMapping land = key("land", GLFW.GLFW_KEY_L);
    private final KeyMapping rollLeft = key("roll_left", GLFW.GLFW_KEY_Q);
    private final KeyMapping rollRight = key("roll_right", GLFW.GLFW_KEY_E);
    private final KeyMapping faster = key("faster", GLFW.GLFW_KEY_EQUAL);
    private final KeyMapping slower = key("slower", GLFW.GLFW_KEY_MINUS);
    private final EarthStateClient earth;
    private final FlightCamera flightCamera = new FlightCamera();
    private final Map<String, CosmosSystem> systems = new HashMap<>();
    private String targetSystem = "";
    private boolean targetGalaxy;
    private int targetGalaxyIndex;
    private List<GalaxyDescriptor> galaxyAtlas = List.of();
    private String pendingAtlasTarget = "";
    private long pendingAtlasEpoch;
    private int pendingAtlasTicks;
    private Map<String, CosmosSystem> customSystems = Map.of();
    private ExplorationPayload snapshot;
    private NavigationPolicy navigationPolicy = NavigationPolicy.DEFAULT;
    private int jumpDurationTicks = 80;
    private long connectionGeneration;
    private boolean openingMap;
    private SpaceVector previousPosition = SpaceVector.ZERO;
    private FlightOrientation previousOrientation = FlightOrientation.IDENTITY;
    private boolean finishingGuidance;
    private long receivedAt;
    private double previousClockSeconds;
    private double previousOrbitalSeconds;
    private FlightOrientation previousEarthOrientation;
    private long previousCameraTime;
    private long sequence;
    private float forward;
    private float strafe;
    private float vertical;
    private double pendingYawDegrees;
    private double pendingPitchDegrees;
    private double pendingSpeedSteps;
    private int speedActionTicks;
    private float smoothing = 0.35f;
    private boolean showReticle = true;
    private boolean showFlightInfo = true;
    private boolean mapRequested;
    private boolean atlasRequested;
    private boolean wasActive;
    private CameraType previousCamera;
    private String targetBody = "earth";
    private Matrix4f viewProjection;
    private View renderedView;
    private BodyFixedFrame previousGroundFrame;
    private String previousGroundGeography = "";
    private net.minecraft.resources.ResourceLocation handoffTarget;
    private long handoffExpiresAt;

    /** Shares visual quality controls with the existing renderer, keeping independent flight ownership. */
    public RocketController(RenderOptions options, SolarStateClient solar, EarthStateClient earth) {
        this(options, solar, earth, null);
    }

    /** Borrows the normal client's celestial camera while retaining server-owned flight state. */
    public RocketController(RenderOptions options, SolarStateClient solar, EarthStateClient earth,
                            dev.lexawhatt.astraengine.client.render.CelestialExposure exposure) {
        renderer = exposure == null ? new CosmosRenderer() : new CosmosRenderer(exposure);
        if (earth == null) { throw new IllegalArgumentException("Earth connection owner is required"); }
        this.earth = earth;
        this.options = options; this.solar = solar; renderer.setBloomOptions(options);
        renderer.setPlanetContexts(earth.planets());
    }

    private static KeyMapping key(String name, int code) {
        return new KeyMapping("key.astraengine.flight." + name, code, "key.categories.astraengine");
    }

    /** Shares immutable connection observations with the orbital material renderer; owns no server edit state. */
    public void setOrbitalSummaries(dev.lexawhatt.astraengine.client.surface.orbit.OrbitalSummaryClient summaries) {
        renderer.setOrbitalSummaries(summaries);
    }

    /** Shares source-Earth weather and calendar with ground rendering, retaining no separate atmospheric clock. */
    public void setSkyState(dev.lexawhatt.astraengine.client.sky.SkyStateClient sky) { renderer.setSkyState(sky); }

    /** Connects the existing surface renderer to the flight renderer's owned weather resources. */
    public void shareEarthWeatherWith(dev.lexawhatt.astraengine.client.render.OverworldSkyRenderer sky) {
        renderer.shareEarthWeatherWith(sky);
    }

    /** Starts the bounded presentation cache work interval; no authoritative or weather time is advanced. */
    public void beginRenderFrame(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
        renderer.beginWeatherFrame();
    }

    public void registerKeys(RegisterKeyMappingsEvent event) {
        event.register(toggle); event.register(map); event.register(scan); event.register(brake);
        event.register(rollLeft); event.register(rollRight); event.register(faster); event.register(slower);
        event.register(land); event.register(controls);
    }

    /** Shared connection-scoped surface context for the registered fixed-dimension effects. */
    public SurfaceStateClient surfaceState() { return surface; }

    /** Receives authoritative handoff progress; it never transfers the local player. */
    public void receiveSurface(SurfaceReceivedEvent event) { surface.receive(event); }

    /** A prepared physical boundary advances input ownership without resetting the live camera heading. */
    public void receiveBoundary(dev.lexawhatt.astraengine.network.SpaceBoundaryHandoffReceivedEvent event) {
        var payload = event.payload();
        if (payload.cancelled()) { handoffTarget = null; return; }
        if (minecraft.level == null || !minecraft.level.dimension().location().equals(payload.source()) || !active()) { return; }
        handoffTarget = payload.target();
        handoffExpiresAt = System.nanoTime() + 5_000_000_000L;
    }

    public void registerShaders(RegisterShadersEvent event) {
        pendingYawDegrees = 0; pendingPitchDegrees = 0;
        previousCameraTime = System.nanoTime();
        renderer.registerShaders(event);
    }

    /** Receives a server-owned snapshot; descriptor derivation never makes an object discovered. */
    public void receive(ExplorationReceivedEvent event) {
        ExplorationPayload incoming = event.payload();
        if (snapshot != null && snapshot.galaxySeed() == incoming.galaxySeed() && incoming.revision() < snapshot.revision()) { return; }
        for (String id : incoming.discoveredSystems()) {
            if (CosmosIds.isCustom(id) && !customSystems.containsKey(id)) {
                throw new IllegalArgumentException("Navigation referenced an unsynchronized custom system: " + id);
            }
        }
        if (snapshot == null || snapshot.galaxySeed() != incoming.galaxySeed()) {
            systems.clear();
            galaxyAtlas = UniverseGenerator.galaxies(incoming.galaxySeed());
        }
        if (incoming.interstellarJump() && (snapshot == null || !snapshot.interstellarJump())) {
            jumpDurationTicks = Math.max(incoming.jumpTicks(), navigationPolicy.jumpTicks());
        }
        boolean wasApproaching = snapshot != null && snapshot.approaching();
        boolean manualRebase = snapshot != null && snapshot.active() && incoming.active()
                && !snapshot.systemId().equals(incoming.systemId()) && !snapshot.interstellarJump()
                && incoming.jumpTicks() == 0;
        boolean guidedChange = snapshot != null && snapshot.active() && incoming.active()
                && snapshot.systemId().equals(incoming.systemId()) && (wasApproaching || incoming.approaching());
        boolean calendarRebase = snapshot != null && (snapshot.calendarEpoch() != incoming.calendarEpoch()
                || snapshot.calendarEarth() != incoming.calendarEarth());
        boolean physicalHandoff = snapshot != null && snapshot.active() && incoming.active()
                && snapshot.systemId().equals(incoming.systemId()) && handoffTarget != null
                && minecraft.level != null && minecraft.level.dimension().location().equals(handoffTarget)
                && System.nanoTime() < handoffExpiresAt;
        if (physicalHandoff || System.nanoTime() >= handoffExpiresAt) { handoffTarget = null; }
        boolean relocated = calendarRebase || snapshot == null || !snapshot.active() || !snapshot.systemId().equals(incoming.systemId())
                || (snapshot.navigationEpoch() != incoming.navigationEpoch() && !guidedChange && !physicalHandoff)
                || (snapshot.interstellarJump() && incoming.jumpTicks() == 0);
        View currentView = view();
        previousPosition = manualRebase ? currentSystem().galaxyPosition().subtract(system(incoming.systemId()).galaxyPosition())
                .multiply(CosmosGenerator.LIGHT_YEAR).add(currentView.position())
                : relocated ? incoming.position() : currentView.position();
        boolean resetView = relocated && !manualRebase;
        previousOrientation = resetView ? incoming.orientation() : orientation();
        previousClockSeconds = resetView ? incoming.clockTicks() / 20.0 : currentView.timeSeconds();
        previousOrbitalSeconds = resetView || calendarRebase ? incoming.orbitalSeconds() : currentView.orbitalSeconds();
        previousEarthOrientation = resetView || calendarRebase ? incoming.earthOrientation() : currentView.earthOrientation();
        snapshot = incoming;
        if (resetView || !incoming.active()) { renderedView = null; viewProjection = null; }
        if (incoming.systemId().equals(targetSystem)) { targetSystem = ""; }
        receivedAt = System.nanoTime();
        if (relocated || !incoming.active() || incoming.approaching()) { finishingGuidance = false; }
        else if (wasApproaching) {
            finishingGuidance = true;
        }
        if (incoming.approaching()) {
            targetBody = incoming.approachBodyId();
            pendingYawDegrees = 0; pendingPitchDegrees = 0; pendingSpeedSteps = 0;
        }
        if (resetView && incoming.active() && minecraft.player != null) {
            flightCamera.reset(incoming.orientation());
            previousGroundFrame = null; previousGroundGeography = "";
            pendingYawDegrees = 0; pendingPitchDegrees = 0;
            minecraft.player.setYRot(incoming.yaw());
            minecraft.player.setXRot(incoming.pitch());
        }
        if (relocated && incoming.active()) {
            // A manual boundary changes the coordinate origin, not the live free-camera heading.
            pendingSpeedSteps = 0;
            targetBody = currentSystem().bodies().stream()
                    .min(Comparator.comparingDouble(body -> currentSystem().positionAt(body, orbitalSeconds()).distance(incoming.position())))
                    .map(CelestialBody::id).orElse(currentSystem().bodies().getFirst().id());
        }
        systems.keySet().retainAll(incoming.discoveredSystems());
        if (!pendingAtlasTarget.isEmpty()) {
            if (!active() || incoming.navigationEpoch() != pendingAtlasEpoch) {
                pendingAtlasTarget = "";
            } else if (incoming.discoveredSystems().contains(pendingAtlasTarget)) {
                String acknowledged = pendingAtlasTarget;
                pendingAtlasTarget = "";
                aimAtSystem(acknowledged);
            }
        }
    }

    /** Applies a complete private descriptor set on the client thread before its navigation snapshot. */
    public void receiveCustomSystems(CustomSystemsReceivedEvent event) {
        Map<String, CosmosSystem> replacement = new HashMap<>();
        for (CosmosSystem system : event.payload().systems()) {
            CosmosSystem previous = customSystems.get(system.id());
            if (previous != null && !previous.equals(system)) {
                throw new IllegalArgumentException("A saved custom descriptor changed within the connection: " + system.id());
            }
            replacement.put(system.id(), system);
        }
        if (snapshot != null) {
            for (String id : snapshot.discoveredSystems()) {
                if (CosmosIds.isCustom(id) && !replacement.containsKey(id)) {
                    throw new IllegalArgumentException("A known custom system was removed from synchronization: " + id);
                }
            }
        }
        customSystems = Map.copyOf(replacement);
    }

    /** Main-thread connection settings; resource reload does not reset server policy. */
    public void receiveNavigationPolicy(NavigationPolicyReceivedEvent event) {
        navigationPolicy = event.payload().policy();
    }

    /** Last server policy, or safe defaults before synchronization and after logout. */
    public NavigationPolicy navigationPolicy() { return navigationPolicy; }

    /** Opens all map entry points through the consumer replacement contract on the client thread. */
    public void openMap(NavigationMapAccess.View view) {
        if (!minecraft.isSameThread()) { throw new IllegalStateException("Maps require the client thread"); }
        if (view == null) { throw new IllegalArgumentException("Map view is required"); }
        if (openingMap) { throw new IllegalStateException("A map-opening listener cannot recursively open a map"); }
        if (minecraft.player == null || minecraft.getConnection() == null) { return; }
        openingMap = true;
        try {
            var screen = view == NavigationMapAccess.View.SYSTEM
                    ? new CosmosMapScreen(this) : new UniverseAtlasScreen(this);
            var event = new NavigationMapOpeningEvent(view, new MapAccess(connectionGeneration), screen);
            NeoForge.EVENT_BUS.post(event);
            minecraft.setScreen(event.screen());
        } finally { openingMap = false; }
    }

    private final class MapAccess implements NavigationMapAccess {
        private final long generation;
        private MapAccess(long generation) { this.generation = generation; }
        private boolean connected() {
            if (!minecraft.isSameThread()) { throw new IllegalStateException("Map access requires the client thread"); }
            return generation == connectionGeneration && minecraft.player != null && minecraft.getConnection() != null;
        }
        @Override
        public Optional<NavigationMapSnapshot> snapshot() {
            if (!connected() || RocketController.this.snapshot == null) { return Optional.empty(); }
            var value = RocketController.this.snapshot;
            return Optional.of(new NavigationMapSnapshot(value.galaxySeed(), currentSystem(), discoveredSystems(),
                    Set.copyOf(value.visitedSystems()), value.position(), value.orientation(), value.orbitalSeconds(),
                    active(), active() && value.jumpTicks() == 0 && !automaticCamera(),
                    value.jumpTicks(), value.jumpTarget(), targetBody, navigationPolicy));
        }
        @Override
        public boolean open(NavigationMapAccess.View view) {
            if (view == null) { throw new IllegalArgumentException("Map view is required"); }
            if (!connected()) { return false; }
            openMap(view); return true;
        }
        @Override
        public boolean request(Action request, String target) {
            if (request == null || target == null) { throw new IllegalArgumentException("Map action and target are required"); }
            if (!connected() || !active()) { return false; }
            boolean idle = RocketController.this.snapshot.jumpTicks() == 0 && !automaticCamera();
            switch (request) {
                case SCAN, CANCEL_ROUTE -> {
                    if (!target.isEmpty()) { return false; }
                    action(request == Action.SCAN ? FlightActionPayload.Action.SCAN : FlightActionPayload.Action.BRAKE, "");
                }
                case SELECT_BODY, APPROACH_BODY -> {
                    if (!idle || currentSystem().bodies().stream().noneMatch(body -> body.id().equals(target))) { return false; }
                    if (request == Action.SELECT_BODY) { setTargetBody(target); }
                    else { action(FlightActionPayload.Action.APPROACH_BODY, target); }
                }
                case AIM_SYSTEM -> { return idle && CosmosIds.isKnownId(target) && aimAtSystem(target); }
                case CHART_ATLAS -> { return idle && UniverseGenerator.isAtlasSystemId(target) && chartAtlasSystem(target); }
                case JUMP_SYSTEM -> {
                    if (!idle || !canJumpTo(target)) { return false; }
                    action(FlightActionPayload.Action.JUMP_SYSTEM, target);
                }
            }
            return true;
        }
    }

    public ExplorationPayload snapshot() { return snapshot; }
    public float smoothing() { return smoothing; }
    public float exposure() { return options.exposure(); }
    /** Shared session camera mode; the underlying celestial scene remains HDR in either mode. */
    public boolean automaticExposure() { return options.autoExposure(); }
    /** Applies a client-only camera mode without modifying celestial or navigation state. */
    public void setAutomaticExposure(boolean automatic) { options.setAutoExposure(automatic); }
    /** Opens a non-pausing screen on the client thread; Minecraft releases/reclaims the mouse normally. */
    public void openControls() {
        if (minecraft.player != null && snapshot != null) { minecraft.setScreen(new FlightControlsScreen(this)); }
    }
    void adjustExposure(double stops) {
        options.setExposure((float) Math.clamp(exposure() * Math.pow(2, stops), 0.1, 4.0));
    }
    void resetExposure() { options.setExposure(1); }
    boolean cameraBloom() { return options.bloom(); }
    void toggleCameraBloom() { options.setBloom(!options.bloom()); }
    boolean showReticle() { return showReticle; }
    void toggleReticle() { showReticle = !showReticle; }
    boolean showFlightInfo() { return showFlightInfo; }
    void toggleFlightInfo() { showFlightInfo = !showFlightInfo; }
    Component mapKey() { return map.getTranslatedKeyMessage(); }
    Component controlsKey() { return controls.getTranslatedKeyMessage(); }
    boolean controlsKeyMatches(int keyCode, int scanCode) { return controls.matches(keyCode, scanCode); }
    Component brakeKey() { return brake.getTranslatedKeyMessage(); }

    record HudTarget(Component name, Component kind, double distanceMeters, double diameterMeters) {}

    HudTarget hudTarget() {
        View display = renderedView == null ? view() : renderedView;
        if (!targetSystem.isEmpty() && snapshot != null && snapshot.discoveredSystems().contains(targetSystem)) {
            var system = system(targetSystem);
            double distance = system.galaxyPosition().subtract(currentSystem().galaxyPosition())
                    .multiply(CosmosGenerator.LIGHT_YEAR).subtract(display.position()).length();
            return new HudTarget(Component.literal(system.name()), FlightHud.text("system"), distance, 0);
        }
        if (targetGalaxy && !galaxyAtlas.isEmpty()) {
            var galaxy = galaxyAtlas.get(targetGalaxyIndex);
            return new HudTarget(Component.literal(galaxy.name()), FlightHud.text("galaxy"),
                    galaxyCenterRelative(display.position()).length(), galaxy.radiusLightYears() * 2 * CosmosGenerator.LIGHT_YEAR);
        }
        var body = currentSystem().bodies().stream().filter(value -> value.id().equals(targetBody)).findFirst();
        if (body.isPresent()) {
            var selected = body.get();
            return new HudTarget(Component.literal(selected.name()),
                    FlightHud.text("kind." + selected.kind().name().toLowerCase(Locale.ROOT)),
                    currentSystem().positionAt(selected, display.orbitalSeconds()).distance(display.position()),
                    selected.radiusMeters() * 2);
        }
        return new HudTarget(Component.literal(currentSystem().name()), FlightHud.text("system"), 0, 0);
    }
    public float yaw() { return orientation().yaw(); }
    public float pitch() { return orientation().pitch(); }
    public float roll() { return orientation().roll(); }
    public FlightOrientation orientation() { return flightCamera.orientation(); }
    public FlightOrientation targetOrientation() { return flightCamera.target(); }
    public String targetBody() { return targetBody; }

    public boolean active() {
        return snapshot != null && snapshot.active() && minecraft.level != null
                && (minecraft.level.dimension().equals(RocketService.FLIGHT)
                    || earth.cubeChart(minecraft.level.dimension().location().toString()).isPresent());
    }

    /** Client UI availability only; the server validates the occupied world and owns the actual transfer. */
    public boolean canRequestOrbit() {
        return groundChart() != null && minecraft.player != null && minecraft.player.isAlive()
                && !minecraft.player.isPassenger() && !minecraft.player.isSleeping();
    }

    public CosmosSystem currentSystem() {
        return snapshot == null ? CosmosGenerator.sol() : system(snapshot.systemId());
    }

    public CosmosSystem system(String id) {
        if (CosmosIds.isCustom(id)) {
            CosmosSystem system = customSystems.get(id);
            if (system == null) { throw new IllegalArgumentException("Custom system was not synchronized: " + id); }
            return system;
        }
        if (snapshot == null) { return CosmosGenerator.sol(); }
        return systems.computeIfAbsent(id, key -> CosmosGenerator.byId(snapshot.galaxySeed(), key));
    }

    /** Lists only discoveries in the last server snapshot, sorted relative to the current system. */
    public List<CosmosSystem> discoveredSystems() {
        if (snapshot == null) { return List.of(); }
        SpaceVector origin = currentSystem().galaxyPosition();
        return snapshot.discoveredSystems().stream().map(this::system)
                .sorted(Comparator.comparingDouble((CosmosSystem value) -> value.galaxyPosition().distance(origin))
                        .thenComparing(CosmosSystem::id)).toList();
    }

    /** Whether the server has recorded a visit and unlocked fast travel for this connection's pilot. */
    public boolean visited(String id) {
        return snapshot != null && snapshot.visitedSystems().contains(id);
    }

    /** Includes returning to the current origin after leaving its arrival envelope in manual flight. */
    public boolean canJumpTo(String id) {
        return active() && snapshot.jumpTicks() == 0 && CosmosIds.isKnownId(id)
                && navigationPolicy.permitsJump(visited(id))
                && (!CosmosIds.isCustom(id) || customSystems.containsKey(id))
                && (!snapshot.systemId().equals(id)
                    || snapshot.position().length() > GalacticNavigation.arrivalRadiusMeters(currentSystem()));
    }

    /** Observer in galactic light-years; local render calculations continue to use double meters. */
    public SpaceVector galaxyPosition() {
        return currentSystem().galaxyPosition().add(visualPosition().multiply(1 / CosmosGenerator.LIGHT_YEAR));
    }

    private SpaceVector galaxyCenterRelative() { return galaxyCenterRelative(visualPosition()); }

    private SpaceVector galaxyCenterRelative(SpaceVector observer) {
        SpaceVector center = galaxyAtlas.isEmpty() ? UniverseGenerator.MILKY_WAY_CENTER_LIGHT_YEARS
                : galaxyAtlas.get(targetGalaxyIndex).centerLightYears();
        return center.subtract(currentSystem().galaxyPosition())
                .multiply(CosmosGenerator.LIGHT_YEAR).subtract(observer);
    }

    /** Aims toward a charted system for manual flight. It neither starts movement nor grants a visit. */
    public boolean aimAtSystem(String id) {
        if (!active() || snapshot.jumpTicks() > 0 || !snapshot.discoveredSystems().contains(id)) { return false; }
        SpaceVector relative = system(id).galaxyPosition().subtract(currentSystem().galaxyPosition())
                .multiply(CosmosGenerator.LIGHT_YEAR).subtract(visualPosition());
        if (!aimDirection(relative)) { return false; }
        pendingAtlasTarget = "";
        targetSystem = id;
        targetGalaxy = false;
        return true;
    }

    /**
     * Requests visibility of a public atlas anchor, then aims only after a matching server chart acknowledgement.
     * Client thread, active idle flight only. Refusal leaves navigation unchanged; requests expire after two seconds.
     */
    public boolean chartAtlasSystem(String id) {
        if (!UniverseGenerator.isAtlasSystemId(id) || !active() || snapshot.jumpTicks() != 0) { return false; }
        if (snapshot.discoveredSystems().contains(id)) { return aimAtSystem(id); }
        pendingAtlasTarget = id;
        pendingAtlasEpoch = snapshot.navigationEpoch();
        pendingAtlasTicks = 40;
        action(FlightActionPayload.Action.CHART_ATLAS, id);
        return true;
    }

    /** Aims without translation; host yaw/pitch are derived from a finite direction in local axes. */
    private boolean aimDirection(SpaceVector relative) {
        if (!active() || snapshot.jumpTicks() > 0 || relative.length() < 1) { return false; }
        SpaceVector direction = relative.normalized();
        finishingGuidance = false;
        flightCamera.aim(FlightOrientation.fromAngles(Math.toDegrees(Math.atan2(-direction.x(), direction.z())),
                -Math.toDegrees(Math.asin(Math.clamp(direction.y(), -1, 1))), 0));
        pendingYawDegrees = 0; pendingPitchDegrees = 0;
        return true;
    }

    /** Requests the selected inspection speed; only the owning server can accept and persist it. */
    public boolean setSpeed(double metersPerSecond) {
        FlightDynamics.validateSpeed(metersPerSecond);
        if (!active() || snapshot.jumpTicks() > 0) { return false; }
        pendingSpeedSteps = 0;
        PacketDistributor.sendToServer(new FlightSpeedPayload(metersPerSecond));
        return true;
    }

    /** Immutable system-meter camera position and seconds at one interpolation instant; null rotation denotes legacy spin. */
    public record View(SpaceVector position, double timeSeconds, double orbitalSeconds, FlightOrientation earthOrientation) {
        public View {
            if (position == null || !Double.isFinite(timeSeconds) || timeSeconds < 0 || !Double.isFinite(orbitalSeconds)) {
                throw new IllegalArgumentException("A displayed navigation frame requires a position and finite clocks");
            }
        }

        /** Resolves the physical surface frame at this exact presentation instant. Null rotation selects legacy spin. */
        public BodyFixedFrame surfaceFrame(CosmosSystem system, SurfaceDefinition definition) {
            return earthOrientation == null ? definition.frame(system, orbitalSeconds, timeSeconds * 20)
                    : definition.calendarFrame(system, orbitalSeconds, earthOrientation);
        }
    }

    /** Captures all interpolated state once on the client thread; never advances simulation or predicts another tick. */
    public View view() {
        if (snapshot == null) { return new View(SpaceVector.ZERO, 0, 0, null); }
        double factor = snapshotBlend();
        FlightOrientation rotation = snapshot.earthOrientation() == null ? null : previousEarthOrientation == null
                ? snapshot.earthOrientation() : previousEarthOrientation.interpolate(snapshot.earthOrientation(), factor);
        return new View(previousPosition.multiply(1 - factor).add(snapshot.position().multiply(factor)),
                previousClockSeconds * (1 - factor) + snapshot.clockTicks() / 20.0 * factor,
                previousOrbitalSeconds * (1 - factor) + snapshot.orbitalSeconds() * factor, rotation);
    }

    /** Last displayed navigation frame, including physical chart cameras; null before a frame or after disconnect. */
    public View renderedView() { return renderedView; }
    /** Occupied presentation seconds; paired position/time consumers should capture {@link #view()} once. */
    public double timeSeconds() { return view().timeSeconds(); }
    /** Signed orbital seconds; paired position/time consumers should capture {@link #view()} once. */
    public double orbitalSeconds() { return view().orbitalSeconds(); }
    /** Complete calendar rotation, or null for the legacy occupied-clock policy. */
    public FlightOrientation earthOrientation() { return view().earthOrientation(); }
    /** Supported body frame at the current display interpolation instant. */
    public BodyFixedFrame surfaceFrame(SurfaceDefinition definition) { return view().surfaceFrame(currentSystem(), definition); }
    /** Interpolates snapshots in local meters; it never accumulates an independent client trajectory. */
    public SpaceVector visualPosition() { return view().position(); }

    private double snapshotBlend() { return Math.clamp((System.nanoTime() - receivedAt) / 100_000_000.0, 0, 1); }

    public void action(FlightActionPayload.Action action, String target) {
        if (minecraft.getConnection() != null && minecraft.player != null) {
            if (action == FlightActionPayload.Action.LAND_BODY && "earth".equals(target) && earth.active()
                    && active() && "sol".equals(currentSystem().id())) {
                if (snapshot.jumpTicks() > 0 || automaticCamera()) { return; }
                View display = view();
                var frame = display.surfaceFrame(currentSystem(), SurfaceDefinition.byBody("earth"));
                var hit = EarthLandingTarget.aim(new ContinentalTerrain(earth.terrainVersion(), ContinentalTerrain.SEED),
                        frame.toBodyPoint(display.position()), frame.toBodyDirection(orientation().forward()));
                if (hit.isEmpty()) { minecraft.player.displayClientMessage(text("surface_aim"), true); return; }
                var point = hit.get();
                PacketDistributor.sendToServer(new EarthLandingPayload(point.chart().normal(point.localFeet().x(),
                        point.localFeet().z()), snapshot.navigationEpoch()));
            } else {
                PacketDistributor.sendToServer(new FlightActionPayload(action, target));
            }
        }
    }

    public void setTargetBody(String id) {
        if (currentSystem().bodies().stream().anyMatch(body -> body.id().equals(id))) {
            targetBody = id; targetSystem = ""; targetGalaxy = false; pendingAtlasTarget = "";
        }
    }

    public void cycleSmoothing() { smoothing = smoothing >= 0.89f ? 0 : Math.min(0.9f, smoothing + 0.15f); }
    public void cycleExposure() { options.setExposure(exposure() >= 1.75f ? 0.75f : exposure() + 0.25f); }

    /** Tick-paced input avoids frame-rate-dependent network traffic and simulation. */
    public void tick(ClientTickEvent.Post event) {
        if (!pendingAtlasTarget.isEmpty() && --pendingAtlasTicks <= 0) { pendingAtlasTarget = ""; }
        while (toggle.consumeClick()) {
            if (minecraft.screen == null) {
                action(FlightActionPayload.Action.TOGGLE, "");
            }
        }
        while (land.consumeClick()) {
            if (active() && minecraft.screen == null) { action(FlightActionPayload.Action.LAND_BODY, targetBody); }
        }
        while (map.consumeClick()) { if (minecraft.screen == null) { mapRequested = true; } }
        while (controls.consumeClick()) { if (active() && minecraft.screen == null) { openControls(); } }
        while (scan.consumeClick()) { if (minecraft.screen == null) { action(FlightActionPayload.Action.SCAN, ""); } }
        while (faster.consumeClick()) { if (active() && controlsAvailable()) { pendingSpeedSteps = Math.min(16, pendingSpeedSteps + 1); } }
        while (slower.consumeClick()) { if (active() && controlsAvailable()) { pendingSpeedSteps = Math.max(-16, pendingSpeedSteps - 1); } }
        if (mapRequested && minecraft.screen == null && minecraft.player != null) {
            mapRequested = false;
            openMap(NavigationMapAccess.View.SYSTEM);
        }
        if (atlasRequested && minecraft.screen == null && minecraft.player != null) {
            atlasRequested = false;
            openMap(NavigationMapAccess.View.ATLAS);
        }
        if (active()) {
            if (!wasActive) {
                previousCamera = minecraft.options.getCameraType();
                previousCameraTime = System.nanoTime();
            }
            minecraft.options.setCameraType(CameraType.FIRST_PERSON);
            boolean controls = controlsAvailable();
            boolean guided = automaticCamera();
            if (!controls || guided) {
                pendingSpeedSteps = 0;
                // Loading overlays may suppress camera callbacks while the host recenters its cursor.
                pendingYawDegrees = 0; pendingPitchDegrees = 0;
            }
            if (++speedActionTicks >= 4 && Math.abs(pendingSpeedSteps) >= 1) {
                boolean increase = pendingSpeedSteps > 0;
                action(increase ? FlightActionPayload.Action.SPEED_UP : FlightActionPayload.Action.SPEED_DOWN, "");
                pendingSpeedSteps += increase ? -1 : 1;
                speedActionTicks = 0;
            }
            boolean manual = controls && !guided;
            var chart = groundChart();
            var inputOrientation = guided ? snapshot.orientation() : orientation();
            if (chart != null) {
                var inputFrame = previousGroundFrame != null && previousGroundGeography.equals(chart.geographyId())
                        ? previousGroundFrame : groundFrame(chart, view());
                inputOrientation = inputFrame.toBodyOrientation(inputOrientation);
            }
            PacketDistributor.sendToServer(new FlightControlPayload(manual ? forward : 0, manual ? strafe : 0,
                    manual ? vertical : 0, inputOrientation,
                    guided ? controls && brake.isDown() : !controls || brake.isDown(),
                    ++sequence, snapshot.navigationEpoch(), chart != null));
        } else if (wasActive) { restoreCamera(); }
        wasActive = active();
        if (minecraft.player instanceof dev.lexawhatt.astraengine.surface.PlanetaryInspectionAccess controlled) {
            controlled.astra$inspectionMovement(active() && groundChart() != null);
        }
    }

    /** Captures movement intent before clearing vanilla walking/jumping in the bounded flight room. */
    public void movement(MovementInputUpdateEvent event) {
        if (!active()) { return; }
        var input = event.getInput();
        forward = input.forwardImpulse;
        strafe = input.leftImpulse;
        vertical = (input.jumping ? 1 : 0) - (input.shiftKeyDown ? 1 : 0);
        input.forwardImpulse = 0; input.leftImpulse = 0;
        input.up = false; input.down = false; input.left = false; input.right = false;
        input.jumping = false; input.shiftKeyDown = false;
    }

    private boolean controlsAvailable() {
        return minecraft.screen == null && minecraft.getOverlay() == null && minecraft.isWindowActive();
    }

    private boolean automaticCamera() {
        SurfacePayload context = surface.snapshot();
        boolean surfaceRoute = context != null && (context.phase() == SurfacePayload.Phase.PREPARING
                || context.phase() == SurfacePayload.Phase.DESCENDING || context.phase() == SurfacePayload.Phase.ASCENDING);
        return snapshot != null && (snapshot.approaching() || finishingGuidance || surfaceRoute);
    }

    /** Reads host-accepted movement before MouseHandler consumes it, preserving its cursor-recenter suppression. */
    public void mouseTurn(CalculatePlayerTurnEvent event) {
        if (!active() || automaticCamera() || !controlsAvailable() || !minecraft.mouseHandler.isMouseGrabbed()) {
            pendingYawDegrees = 0; pendingPitchDegrees = 0;
            return;
        }
        double sensitivity = Math.pow(event.getMouseSensitivity() * 0.6 + 0.2, 3) * 8 * 0.15;
        pendingYawDegrees += minecraft.mouseHandler.getXVelocity() * sensitivity;
        pendingPitchDegrees += minecraft.mouseHandler.getYVelocity() * sensitivity
                * (minecraft.options.invertYMouse().get() ? -1 : 1);
    }

    /** The virtual camera owns its unrestricted orientation; the walking player's pitch clamp is irrelevant. */
    public void camera(ViewportEvent.ComputeCameraAngles event) {
        if (!active() || minecraft.player == null) { return; }
        var chart = groundChart();
        var display = view();
        BodyFixedFrame frame = chart == null ? null : groundFrame(chart, display);
        if (frame != null && previousGroundFrame != null && previousGroundGeography.equals(chart.geographyId())) {
            flightCamera.transport(previousGroundFrame, frame);
        }
        previousGroundFrame = frame;
        previousGroundGeography = chart == null ? "" : chart.geographyId();
        long now = System.nanoTime();
        double dt = Math.clamp((now - previousCameraTime) / 1_000_000_000.0, 0, 0.1);
        previousCameraTime = now;
        if (automaticCamera()) {
            FlightOrientation guidedPose = finishingGuidance ? snapshot.orientation()
                    : previousOrientation.interpolate(snapshot.orientation(), snapshotBlend());
            flightCamera.follow(guidedPose, dt);
            if (finishingGuidance && flightCamera.orientation().equals(snapshot.orientation())) {
                finishingGuidance = false;
            }
        } else {
            boolean captured = controlsAvailable() && minecraft.mouseHandler.isMouseGrabbed();
            double roll = captured ? ((rollLeft.isDown() ? 1 : 0) - (rollRight.isDown() ? 1 : 0)) * 75 * dt : 0;
            flightCamera.update(captured ? pendingYawDegrees : 0, captured ? pendingPitchDegrees : 0, roll, dt, smoothing);
        }
        pendingYawDegrees = 0; pendingPitchDegrees = 0;
        if (chart == null) {
            event.setYaw(yaw()); event.setPitch(pitch()); event.setRoll(roll());
        } else {
            var bodyEye = frame.toBodyPoint(display.position());
            double denominator = bodyEye.dot(chart.face().outward());
            if (denominator > 0) {
                double x = bodyEye.dot(chart.face().u()) * chart.radiusMeters() / denominator;
                double z = bodyEye.dot(chart.face().v()) * chart.radiusMeters() / denominator;
                double altitude = bodyEye.length() - chart.radiusMeters();
                var tangent = chart.tangentFrame(x, z, altitude);
                var local = tangent.toLocalOrientation(frame.toBodyOrientation(orientation()));
                event.setYaw(local.yaw()); event.setPitch(local.pitch()); event.setRoll(local.roll());
                ((dev.lexawhatt.astraengine.mixin.PlanetaryCameraAccessor) event.getCamera()).astra$position(
                        new net.minecraft.world.phys.Vec3(x, altitude - chart.altitudeOriginMeters(), z));
            }
        }
    }

    private dev.lexawhatt.astraengine.surface.CubeStorageChart groundChart() {
        return minecraft.level == null ? null : earth.cubeChart(minecraft.level.dimension().location().toString()).orElse(null);
    }

    private BodyFixedFrame groundFrame(dev.lexawhatt.astraengine.surface.CubeStorageChart chart, View view) {
        return chart instanceof dev.lexawhatt.astraengine.surface.PlanetChart planet
                ? planet.profile().frame(system(planet.profile().systemId()), view.orbitalSeconds())
                : view.surfaceFrame(system("sol"), SurfaceDefinition.byBody("earth"));
    }

    /** Flight bindings own Q/E and L without dropping items, opening inventory or opening advancements. */
    public void keyInput(InputEvent.Key event) {
        if (!active() || !controlsAvailable()
                || (!rollLeft.matches(event.getKey(), event.getScanCode())
                    && !rollRight.matches(event.getKey(), event.getScanCode())
                    && !land.matches(event.getKey(), event.getScanCode()))) { return; }
        for (KeyMapping host : new KeyMapping[] {minecraft.options.keyDrop, minecraft.options.keyInventory,
                minecraft.options.keyAdvancements}) {
            if (host.matches(event.getKey(), event.getScanCode())) {
                host.setDown(false);
                while (host.consumeClick()) { /* The flight binding owns this action in the active flight context. */ }
            }
        }
    }

    public void scroll(InputEvent.MouseScrollingEvent event) {
        if (active() && minecraft.screen == null) {
            if (event.getScrollDeltaY() != 0) {
                pendingSpeedSteps = Math.clamp(pendingSpeedSteps + event.getScrollDeltaY(), -16, 16);
            }
            event.setCanceled(true);
        }
    }

    public void interaction(InputEvent.InteractionKeyMappingTriggered event) {
        if (active()) { event.setCanceled(true); event.setSwingHand(false); }
    }

    public void highlight(RenderHighlightEvent.Block event) { if (active()) { event.setCanceled(true); } }

    public void hand(RenderHandEvent event) { if (active()) { event.setCanceled(true); } }

    /** Co-located pilots in the physical staging room are not objects in the virtual cosmos. */
    public void player(RenderPlayerEvent.Pre event) {
        if (active() && (groundChart() == null || event.getEntity() == minecraft.player)) { event.setCanceled(true); }
    }
    public void living(RenderLivingEvent.Pre<?, ?> event) {
        if (active() && (groundChart() == null || event.getEntity() == minecraft.player)) { event.setCanceled(true); }
    }

    /**
     * Same-event eligibility for suppressing the geographic background hidden by an opaque Earth sky.
     * Render thread only; shader packs and their fallible late composition never suppress that fallback.
     * Program reload and client snapshot application do not interleave this synchronous render event.
     */
    public boolean opaqueEarthSurfaceReady(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_SKY
                || RenderCompatibility.shaderPackActive()) { return false; }
        EarthSurfacePass pass = earthSurfacePass(event);
        return pass != null && pass.altitudeMeters() >= 48_000 && pass.opacity() == 1.0f;
    }

    private EarthSurfacePass earthSurfacePass(RenderLevelStageEvent event) {
        if (!(groundChart() instanceof dev.lexawhatt.astraengine.surface.EarthChart chart)
                || !renderer.readyFor(event)) { return null; }
        if (RenderCompatibility.lateWorldPasses()
                && minecraft.level.dimension().equals(net.minecraft.world.level.Level.OVERWORLD)) { return null; }
        var camera = event.getCamera().getPosition();
        double altitude = camera.y + chart.altitudeOriginMeters();
        float blend = (float) Math.clamp((altitude - 16_000) / 32_000, 0, 1);
        blend = blend * blend * (3 - 2 * blend);
        if (blend == 0) { return null; }
        var system = system("sol");
        return system == null ? null : new EarthSurfacePass(system, camera, altitude, blend);
    }

    private record EarthSurfacePass(CosmosSystem system, net.minecraft.world.phys.Vec3 camera,
                                    double altitudeMeters, float opacity) { }

    /** Records one actual camera frame for both HUD distances and system-space target projection. */
    private void captureRenderedView(RenderLevelStageEvent event, View display, FlightOrientation localToSystem) {
        SpaceVector east = localToSystem.left(), up = localToSystem.up(), south = localToSystem.forward();
        Matrix4f systemToLocal = new Matrix4f()
                .setColumn(0, new Vector4f((float) east.x(), (float) east.y(), (float) east.z(), 0))
                .setColumn(1, new Vector4f((float) up.x(), (float) up.y(), (float) up.z(), 0))
                .setColumn(2, new Vector4f((float) south.x(), (float) south.y(), (float) south.z(), 0)).transpose();
        Matrix4f view = new Matrix4f(event.getModelViewMatrix()).setTranslation(0, 0, 0);
        viewProjection = new Matrix4f(event.getProjectionMatrix()).mul(view).mul(systemToLocal);
        renderedView = display;
    }

    /** Flight sky uses its own physical-scale scene and does not depend on the chunk far plane. */
    public void render(RenderLevelStageEvent event) {
        if (RenderCompatibility.shadowPass()) { return; }
        var stage = RenderCompatibility.lateWorldPasses()
                ? RenderLevelStageEvent.Stage.AFTER_LEVEL : RenderLevelStageEvent.Stage.AFTER_SKY;
        if (event.getStage() != stage) { return; }
        renderedView = null; viewProjection = null;
        if (groundChart() instanceof dev.lexawhatt.astraengine.surface.EarthChart chart) {
            var camera = event.getCamera().getPosition();
            double altitude = camera.y + chart.altitudeOriginMeters();
            var system = system("sol");
            if (system == null) { return; }
            View display = active() ? view() : null;
            double seconds = display == null ? surface.orbitalSeconds() : display.orbitalSeconds();
            double animation = display == null ? surface.clockTicks() / 20 : display.timeSeconds();
            FlightOrientation rotation = display == null ? surface.earthOrientation() : display.earthOrientation();
            var definition = SurfaceDefinition.byBody("earth");
            var frame = rotation == null ? definition.frame(system, seconds, animation * 20)
                    : definition.calendarFrame(system, seconds, rotation);
            var tangent = chart.tangentFrame(camera.x, camera.z, altitude);
            var observer = new View(frame.toSystemPoint(tangent.originMeters()), animation, seconds, rotation);
            var localToSystem = frame.toSystemOrientation(tangent.orientation());
            // The physical camera still owns the HUD when the orbital layer is absent below 16 km.
            captureRenderedView(event, observer, localToSystem);
            EarthSurfacePass pass = earthSurfacePass(event);
            if (pass == null) { return; }
            renderer.setContinentalEarth(earth.terrainVersion());
            renderer.setQuality(options.quality().ordinal());
            renderer.setGalaxySeed(snapshot == null ? 0 : snapshot.galaxySeed());
            renderer.setSolarVisual(solar.visual());
            renderer.renderSurface(event, system, observer.position(), animation,
                    seconds, rotation, exposure(), localToSystem, pass.opacity());
            return;
        }
        if (groundChart() instanceof dev.lexawhatt.astraengine.surface.PlanetChart planet) {
            var system = system(planet.profile().systemId());
            if (system == null) { return; }
            var camera = event.getCamera().getPosition();
            double altitude = camera.y + planet.altitudeOriginMeters();
            if (planet.radiusMeters() + altitude <= 0) { return; }
            double clockTicks = surface.clockTicks(), seconds = surface.orbitalSeconds();
            FlightOrientation rotation = surface.earthOrientation();
            var frame = planet.profile().frame(system, seconds);
            var tangent = planet.tangentFrame(camera.x, camera.z, altitude);
            captureRenderedView(event, new View(frame.toSystemPoint(tangent.originMeters()), clockTicks / 20,
                    seconds, rotation), frame.toSystemOrientation(tangent.orientation()));
            renderer.setContinentalEarth(earth.terrainVersion());
            renderer.setQuality(options.quality().ordinal());
            renderer.setGalaxySeed(snapshot == null ? 0 : snapshot.galaxySeed());
            renderer.setSolarVisual(solar.visual());
            SurfaceSkyRenderer.render(event, renderer, system, planet, clockTicks, seconds, rotation, exposure());
            return;
        }
        if (groundChart() != null) { return; }
        var ground = surface.definition(minecraft.level);
        if (!active() && ground == null) { return; }
        renderer.setContinentalEarth(ground == null ? earth.terrainVersion() : 0);
        renderer.setQuality(options.quality().ordinal());
        renderer.setGalaxySeed(snapshot == null ? 0 : snapshot.galaxySeed());
        renderer.setSolarVisual(solar.visual());
        if (ground != null) {
            var system = CosmosGenerator.sol();
            double clockTicks = surface.clockTicks(), seconds = surface.orbitalSeconds();
            FlightOrientation rotation = surface.earthOrientation();
            var frame = rotation == null ? ground.frame(system, seconds, clockTicks)
                    : ground.calendarFrame(system, seconds, rotation);
            var camera = event.getCamera().getPosition();
            var observer = ground.patch().toBody(new SpaceVector(camera.x, camera.y, camera.z));
            captureRenderedView(event, new View(frame.toSystemPoint(observer), clockTicks / 20, seconds, rotation),
                    frame.toSystemOrientation(ground.patch().orientationAt(camera.x, camera.z)));
            SurfaceSkyRenderer.render(event, renderer, system, ground, clockTicks, seconds, rotation, exposure());
            return;
        }
        float warp = snapshot.interstellarJump() ? (float) Math.sin(Math.PI * (1 - snapshot.jumpTicks() / (double) jumpDurationTicks)) : 0;
        View display = view();
        renderer.render(event, currentSystem(), display.position(), display.timeSeconds(), display.orbitalSeconds(),
                display.earthOrientation(), warp, exposure());
        captureRenderedView(event, display, FlightOrientation.IDENTITY);
    }

    /** Replaces the walking HUD with navigation instruments while retaining the host's screen rendering. */
    public void hud(RenderGuiEvent.Pre event) {
        if (!active() && !(minecraft.screen instanceof CosmosMapScreen)
                && !(minecraft.screen instanceof UniverseAtlasScreen)
                && !(minecraft.screen instanceof FlightControlsScreen)) { return; }
        event.setCanceled(true);
        if (minecraft.options.hideGui || minecraft.screen != null) { return; }
        GuiGraphics graphics = event.getGuiGraphics();
        int width = graphics.guiWidth();
        int height = graphics.guiHeight();
        FlightHud.render(this, graphics, false);
        SurfacePayload context = surface.snapshot();
        if (context != null && context.phase() == SurfacePayload.Phase.PREPARING) {
            FlightHud.status(graphics, text("surface_loading", brake.getTranslatedKeyMessage()));
        } else if (context != null && (context.phase() == SurfacePayload.Phase.DESCENDING
                || context.phase() == SurfacePayload.Phase.ASCENDING)) {
            FlightHud.status(graphics, text(context.phase() == SurfacePayload.Phase.DESCENDING
                    ? "surface_descending" : "surface_ascending",
                    String.format(Locale.ROOT, "%.1f", context.remainingTicks() / 20.0), brake.getTranslatedKeyMessage()));
        } else if (snapshot.approaching()) {
            String name = currentSystem().bodies().stream().filter(body -> body.id().equals(snapshot.approachBodyId()))
                    .map(CelestialBody::name).findFirst().orElse(snapshot.approachBodyId());
            FlightHud.status(graphics, text("approaching", name,
                    String.format(Locale.ROOT, "%.1f", snapshot.jumpTicks() / 20.0), brake.getTranslatedKeyMessage()));
            targetMarker(graphics, width, height);
        } else if (snapshot.interstellarJump()) {
            FlightHud.status(graphics, text("jumping", snapshot.jumpTarget()));
        } else { targetMarker(graphics, width, height); }
    }

    private void targetMarker(GuiGraphics graphics, int width, int height) {
        if (!showFlightInfo) { return; }
        View display = renderedView == null ? view() : renderedView;
        if (!targetSystem.isEmpty() && snapshot.discoveredSystems().contains(targetSystem)) {
            CosmosSystem target = system(targetSystem);
            SpaceVector relative = target.galaxyPosition().subtract(currentSystem().galaxyPosition())
                    .multiply(CosmosGenerator.LIGHT_YEAR).subtract(display.position());
            drawTargetMarker(graphics, width, height, relative, target.name());
            graphics.drawCenteredString(minecraft.font, text(visited(target.id()) ? "target_visited" : "target_unvisited"),
                    width / 2, height - 65, 0xFFEED4AA);
            return;
        }
        if (targetGalaxy) {
            String name = galaxyAtlas.isEmpty() ? text("galaxy_center").getString()
                    : galaxyAtlas.get(targetGalaxyIndex).name();
            drawTargetMarker(graphics, width, height, galaxyCenterRelative(display.position()), name);
            return;
        }
        CelestialBody body = currentSystem().bodies().stream().filter(value -> value.id().equals(targetBody)).findFirst().orElse(null);
        if (body == null) { return; }
        drawTargetMarker(graphics, width, height, currentSystem().positionAt(body, display.orbitalSeconds())
                .subtract(display.position()), body.name());
    }

    private void drawTargetMarker(GuiGraphics graphics, int width, int height, SpaceVector relative, String name) {
        if (viewProjection == null) { return; }
        double length = relative.length();
        if (length < 1) { return; }
        SpaceVector direction = relative.multiply(1 / length);
        Vector4f projected = viewProjection.transform(new Vector4f((float) direction.x(), (float) direction.y(), (float) direction.z(), 1));
        if (projected.w <= 0) { return; }
        int x = (int) ((projected.x / projected.w * 0.5 + 0.5) * width);
        int y = (int) ((-projected.y / projected.w * 0.5 + 0.5) * height);
        if (x < 35 || y < 55 || x > width - 35 || y > height - 58) { return; }
        int color = 0xAAEABF76;
        graphics.fill(x - 5, y - 5, x + 5, y - 4, color); graphics.fill(x - 5, y + 4, x + 5, y + 5, color);
        graphics.fill(x - 5, y - 5, x - 4, y + 5, color); graphics.fill(x + 4, y - 5, x + 5, y + 5, color);
        graphics.drawCenteredString(minecraft.font, dev.lexawhatt.astraengine.client.ui.AstraUi.styled(
                Component.literal(name + " / " + distance(length))), x, y + 9, 0xFFEED4AA);
    }

    public void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("astra-flight")
                .executes(context -> { action(FlightActionPayload.Action.TOGGLE, ""); return 1; })
                .then(Commands.literal("takeoff").executes(context -> {
                    action(FlightActionPayload.Action.TAKE_OFF, ""); return 1;
                }))
                .then(Commands.literal("orbit").executes(context -> {
                    action(FlightActionPayload.Action.ORBIT, ""); return 1;
                }))
                .then(Commands.literal("land").executes(context -> {
                    action(FlightActionPayload.Action.LAND_BODY, targetBody); return 1;
                }).then(Commands.argument("body", StringArgumentType.word())
                        .suggests((context, builder) -> builder.suggest("moon").suggest("earth").buildFuture())
                        .executes(context -> {
                            action(FlightActionPayload.Action.LAND_BODY, StringArgumentType.getString(context, "body"));
                            return 1;
                        })))
                .then(Commands.literal("map").executes(context -> { mapRequested = true; return 1; }))
                .then(Commands.literal("atlas").executes(context -> { atlasRequested = true; return 1; }))
                .then(Commands.literal("jump").then(Commands.argument("system", StringArgumentType.word())
                        .executes(context -> {
                            String id = StringArgumentType.getString(context, "system");
                            if (!CosmosIds.isKnownId(id)) { return 0; }
                            action(FlightActionPayload.Action.JUMP_SYSTEM, id); return 1;
                        })))
                .then(Commands.literal("scan").executes(context -> { action(FlightActionPayload.Action.SCAN, ""); return 1; }))
                .then(Commands.literal("speed")
                        .then(Commands.literal("local").executes(context -> setSpeed(FlightDynamics.LOCAL_MAX_SPEED) ? 1 : 0))
                        .then(Commands.literal("interstellar").executes(context -> setSpeed(CosmosGenerator.LIGHT_YEAR) ? 1 : 0))
                        .then(Commands.literal("galactic").executes(context -> setSpeed(FlightDynamics.MAX_SPEED) ? 1 : 0))
                        .then(Commands.argument("metersPerSecond",
                                DoubleArgumentType.doubleArg(FlightDynamics.MIN_SPEED, FlightDynamics.MAX_SPEED))
                        .executes(context -> setSpeed(DoubleArgumentType.getDouble(context, "metersPerSecond")) ? 1 : 0)))
                .then(Commands.literal("galaxy").then(Commands.literal("aim").executes(context -> {
                    if (!active() || galaxyAtlas.isEmpty()) { return 0; }
                    SpaceVector observer = galaxyPosition();
                    targetGalaxyIndex = galaxyAtlas.stream().min(Comparator.comparingDouble(
                            galaxy -> galaxy.centerLightYears().distance(observer))).orElseThrow().index();
                    if (!aimDirection(galaxyCenterRelative())) { return 0; }
                    targetSystem = ""; targetGalaxy = true; pendingAtlasTarget = ""; return 1;
                })))
                .then(Commands.literal("smoothness").then(Commands.argument("value", FloatArgumentType.floatArg(0, 0.95f))
                        .executes(context -> { smoothing = FloatArgumentType.getFloat(context, "value"); return 1; })))
                .then(Commands.literal("exposure").then(Commands.argument("value", FloatArgumentType.floatArg(0.1f, 4))
                        .executes(context -> { options.setExposure(FloatArgumentType.getFloat(context, "value")); return 1; }))));
    }

    public void logout(ClientPlayerNetworkEvent.LoggingOut event) {
        if (minecraft.screen instanceof FlightControlsScreen) { minecraft.setScreen(null); }
        showReticle = true; showFlightInfo = true;
        surface.clear();
        navigationPolicy = NavigationPolicy.DEFAULT; jumpDurationTicks = 80; connectionGeneration++;
        restoreCamera(); snapshot = null; renderedView = null; previousOrbitalSeconds = 0; previousEarthOrientation = null; systems.clear(); customSystems = Map.of(); previousPosition = SpaceVector.ZERO;
        targetSystem = ""; targetGalaxy = false; pendingAtlasTarget = ""; pendingAtlasTicks = 0; atlasRequested = false;
        galaxyAtlas = List.of(); targetGalaxyIndex = 0;
        forward = 0; strafe = 0; vertical = 0; sequence = 0; wasActive = false; mapRequested = false;
        flightCamera.reset(FlightOrientation.IDENTITY); pendingYawDegrees = 0; pendingPitchDegrees = 0; pendingSpeedSteps = 0;
        previousOrientation = FlightOrientation.IDENTITY; finishingGuidance = false;
        previousGroundFrame = null; previousGroundGeography = ""; handoffTarget = null;
        if (RenderSystem.isOnRenderThread()) { renderer.close(); }
        else { RenderSystem.recordRenderCall(renderer::close); }
        viewProjection = null;
    }

    private void restoreCamera() {
        pendingYawDegrees = 0; pendingPitchDegrees = 0;
        if (previousCamera != null) { minecraft.options.setCameraType(previousCamera); previousCamera = null; }
    }

    public static String distance(double meters) {
        double amount = Math.abs(meters);
        if (amount >= CosmosGenerator.LIGHT_YEAR * 0.01) { return String.format(Locale.ROOT, "%.2f ly", meters / CosmosGenerator.LIGHT_YEAR); }
        if (amount >= CosmosGenerator.AU * 0.01) { return String.format(Locale.ROOT, "%.3f AU", meters / CosmosGenerator.AU); }
        if (amount >= 1_000_000) { return String.format(Locale.ROOT, "%.2f Mm", meters / 1_000_000); }
        if (amount >= 1000) { return String.format(Locale.ROOT, "%.1f km", meters / 1000); }
        return String.format(Locale.ROOT, "%.0f m", meters);
    }

    static Component text(String key, Object... arguments) { return Component.translatable("astraengine.flight." + key, arguments); }
}
