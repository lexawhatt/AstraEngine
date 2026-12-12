package dev.lexawhatt.astraengine.client.render;

import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.AstraEngine;
import dev.lexawhatt.astraengine.client.sky.SkyVisibility;
import dev.lexawhatt.astraengine.client.solar.SolarStateClient;
import dev.lexawhatt.astraengine.client.solar.SolarVisual;
import dev.lexawhatt.astraengine.client.sky.SkyStateClient;
import dev.lexawhatt.astraengine.client.surface.EarthStateClient;
import dev.lexawhatt.astraengine.client.compat.RenderCompatibility;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.io.IOException;
import net.minecraft.client.Camera;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FogType;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

/**
 * Atmosphere-aware Overworld sky replacement. Astronomical pixels are presentation only;
 * Minecraft retains terrain, precipitation, fog setup, weather and the day/night clock.
 */
public final class OverworldSkyRenderer implements AutoCloseable {
    private final CelestialBloomPipeline bloom;
    private final AtmosphereVolumeRenderer volumes;
    private static final float SOLAR_RADIUS_RATIO = (float) (695_700_000.0 / 149_598_000_000.0);
    private final SolarStateClient state;
    private final RenderOptions options;
    private final SkyStateClient seasons;
    private final EarthStateClient earth;
    private final EarthLandscapeRenderer landscape;
    private ShaderInstance shader;
    private boolean yieldedToShaderPack;
    private java.util.function.Predicate<RenderLevelStageEvent> opaqueEarthSurface = event -> false;

    /** Uses the shared server-snapshot presentation and session-local environment controls. */
    public OverworldSkyRenderer(SolarStateClient state, RenderOptions options, SkyStateClient seasons, EarthStateClient earth) {
        this(state, options, seasons, earth, null);
    }

    /** Shares one camera gain with the orbital transition and foreground cloud radiance. */
    public OverworldSkyRenderer(SolarStateClient state, RenderOptions options, SkyStateClient seasons,
                                EarthStateClient earth, CelestialExposure exposure) {
        bloom = exposure == null ? new CelestialBloomPipeline("overworld")
                : new CelestialBloomPipeline("overworld", exposure);
        volumes = new AtmosphereVolumeRenderer(exposure);
        if (state == null || options == null || seasons == null) {
            throw new IllegalArgumentException("Sky services must not be null");
        }
        this.state = state;
        this.options = options;
        this.seasons = seasons;
        this.earth = earth;
        this.landscape = new EarthLandscapeRenderer(earth, seasons, state, options, volumes, exposure);
    }

    // Borrowed cache is owned/registered/closed only by CosmosRenderer, never by either ground pass.
    void setEarthWeatherOwner(CosmosRenderer owner) {
        landscape.setEarthWeatherOwner(owner);
        volumes.setEarthWeatherOwner(owner);
    }

    /** Shares connection-owned generic planetary light with the existing distant geometry owner. */
    public void setPlanetSky(dev.lexawhatt.astraengine.client.surface.PlanetSkyState state) { landscape.setPlanetSky(state); }

    /** Shader reload/disposal belongs to Minecraft; a load failure restores the vanilla sky path. */
    public void registerShaders(RegisterShadersEvent event) {
        landscape.registerShaders(event);
        bloom.registerShaders(event);
        volumes.registerShaders(event);
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(AstraEngine.MOD_ID, "overworld_sky"),
                    DefaultVertexFormat.POSITION), loaded -> shader = loaded);
        } catch (IOException exception) {
            shader = null;
            AstraEngine.LOGGER.error("Could not load the Overworld sky shader; using vanilla sky", exception);
        }
    }

    /** Releases owned HDR/bloom attachments; safe to repeat on the render thread. */
    @Override
    public void close() { bloom.close(); volumes.close(); landscape.close(); }

    /** Borrows same-event opaque Earth readiness from the existing flight renderer. Render thread only. */
    public void setOpaqueEarthSurface(java.util.function.Predicate<RenderLevelStageEvent> ready) {
        if (ready == null) { throw new IllegalArgumentException("Earth sky readiness is required"); }
        opaqueEarthSurface = ready;
    }

    /** Adds geographic terrain unless the same event has a ready, fully opaque Earth replacement. */
    public void renderDistant(RenderLevelStageEvent event) {
        if (opaqueEarthSurface.test(event)) { landscape.suspendCoveredFrame(); return; }
        landscape.render(event);
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_SKY
                && !RenderCompatibility.shaderPackActive() && !RenderCompatibility.shadowPass()) {
            // Registered before RocketController: its later orbital mix already includes clouds.
            volumes.landscape(landscape.depth());
        }
    }

    /** Shares distant geographic haze with host terrain without overriding fluid or shader-pack fog. */
    public void distantFog(net.neoforged.neoforge.client.event.ViewportEvent.RenderFog event) { landscape.fog(event); }

    /** Borrows this frame's opaque depth before the host Fabulous transparency resolve replaces it. */
    public void captureTerrainDepth(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_WEATHER
                && !RenderCompatibility.shaderPackActive() && !RenderCompatibility.shadowPass()) {
            volumes.captureTerrainDepth();
        }
    }

    /** Called after world composition and before the editor's final effect; preserves terrain depth. */
    public void renderAtmosphere(RenderLevelStageEvent event) {
        if (RenderCompatibility.shadowPass()) { return; }
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) { return; }
        if (RenderCompatibility.shaderPackActive()) { yieldToShaderPack(); return; }
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null || !seasons.surfaceLevel(level) || !options.astronomicalSurface(level.dimension().location().toString())) {
            try (var saved = new FullscreenPass()) { volumes.close(); }
            return;
        }
        if (orbitalSky(level, Minecraft.getInstance().gameRenderer.getMainCamera())) {
            try (var saved = new FullscreenPass()) { volumes.close(); }
            return;
        }
        volumes.world();
    }

    /** Whether the reload-owned program is usable; fog and lightmap can share the same fallback. */
    public boolean available() { return shader != null; }

    /**
     * Implements DimensionSpecialEffects' sky hook on the render thread. False delegates to
     * Minecraft. True also represents an intentionally hidden sky in lava, powder snow,
     * thick fog, blindness or darkness, matching the host's suppression rules.
     */
    public boolean render(ClientLevel level, int ticks, float partialTick, Matrix4f modelView, Camera camera,
                          Matrix4f projection, boolean foggy, Runnable setupFog) {
        if (RenderCompatibility.shadowPass()) { return false; }
        volumes.clearFrame();
        landscape.clearFrame();
        if (RenderCompatibility.shaderPackActive()) {
            // The pack owns Overworld atmosphere, fog and lighting. Do not layer two skies.
            yieldToShaderPack();
            return false;
        }
        yieldedToShaderPack = false;
        if (shader == null || !options.astronomicalSurface(level.dimension().location().toString()) || !seasons.surfaceLevel(level)) {
            return false;
        }
        setupFog.run();
        // The shared orbital renderer is fully opaque here. Avoid allocating/composing a second
        // sea-level sky and cloud volume underneath it on every upper-atmosphere frame.
        if (orbitalSky(level, camera)) { return true; }
        FogType fluid = camera.getFluidInCamera();
        if (foggy || fluid == FogType.LAVA || fluid == FogType.POWDER_SNOW
                || SkyVisibility.underground(level, camera)
                || camera.getEntity() instanceof LivingEntity living
                && (living.hasEffect(MobEffects.BLINDNESS) || living.hasEffect(MobEffects.DARKNESS))) {
            return true;
        }
        Matrix4f view = new Matrix4f(modelView).setTranslation(0, 0, 0);
        Matrix4f inverseViewProjection = new Matrix4f(projection).mul(view).invert();
        shader.safeGetUniform("InverseViewProjection").set(inverseViewProjection);
        var sample = seasons.sample(level, partialTick);
        var sun = seasons.toHostDirection(level, sample.sunDirection());
        var localProfile = seasons.localProfile(level);
        shader.safeGetUniform("SunDirection").set((float) sun.x(), (float) sun.y(), (float) sun.z());
        float physicalSunRadius = (float) (SOLAR_RADIUS_RATIO / sample.orbitalDistanceAu());
        shader.safeGetUniform("SunPhysicalRadius").set(physicalSunRadius);
        shader.safeGetUniform("SunRadius").set((float) (physicalSunRadius * localProfile.sunSizeMultiplier()));
        double latitude = Math.toRadians(localProfile.latitudeDegrees());
        double spin = sample.siderealAngleRadians();
        double sinSpin = Math.sin(spin);
        double cosSpin = Math.cos(spin);
        double sinLatitude = Math.sin(latitude);
        double cosLatitude = Math.cos(latitude);
        vector("SkyNorth", seasons.toHostDirection(level, new SpaceVector(-sinSpin,
                cosLatitude * cosSpin, sinLatitude * cosSpin)));
        vector("SkyEast", seasons.toHostDirection(level, new SpaceVector(cosSpin,
                cosLatitude * sinSpin, sinLatitude * sinSpin)));
        vector("SkyPole", seasons.toHostDirection(level, new SpaceVector(0, sinLatitude, -cosLatitude)));
        float warmth = (float) (0.5 + 0.5 * Math.sin(sample.seasonPhase() * Math.PI * 2)
                * Math.clamp(localProfile.latitudeDegrees() / 30, -1, 1));
        float aerosol = 0.65f + warmth * 0.65f + seasons.rain(level, partialTick) * 0.7f;
        float cloudCover = Minecraft.getInstance().options.getCloudsType() == CloudStatus.OFF ? 0
                : options.cloudCover(0.38f + (1 - warmth) * 0.09f + seasons.rain(level, partialTick) * 0.48f);
        shader.safeGetUniform("AtmosphereParams").set(aerosol, cloudCover,
                seasons.pollution(), (float) sample.seasonPhase());
        shader.safeGetUniform("ObserverAltitudeKm").set((float) Math.max(0,
                seasons.altitudeMeters(level, camera.getPosition().y) / 1000));
        shader.safeGetUniform("CloudOffset").set((float) (camera.getPosition().x / 1800),
                (float) (camera.getPosition().z / 1800));
        // Periodic drift is continuous at the bounded phase wrap, unlike wrapping translated noise coordinates.
        double windAngle = (Math.floorMod(level.getGameTime(), 432_000) + partialTick) / 432_000 * Math.PI * 2;
        shader.safeGetUniform("CloudWind").set((float) (12 * Math.sin(windAngle)),
                (float) (12 * (Math.cos(windAngle) - 1)));
        shader.safeGetUniform("Time").set((level.getGameTime() % 1_310_720 + partialTick) / 20.0f);
        shader.safeGetUniform("MoonPhase").set(level.getMoonPhase());
        shader.safeGetUniform("Weather").set(seasons.rain(level, partialTick), seasons.thunder(level, partialTick));
        shader.safeGetUniform("Detail").set(options.quality().ordinal() + 3);
        var sky = level.getSkyColor(camera.getPosition(), partialTick);
        shader.safeGetUniform("SkyColor").set((float) sky.x, (float) sky.y, (float) sky.z);
        float[] fog = RenderSystem.getShaderFogColor();
        shader.safeGetUniform("AtmosphereFog").set(fog[0], fog[1], fog[2]);
        var window = Minecraft.getInstance().getWindow();
        shader.safeGetUniform("ScreenSize").set((float) window.getWidth(), (float) window.getHeight());
        SolarVisual visual = state.visual();
        shader.safeGetUniform("Evolution").set(visual.depletion(), visual.collapse(),
                visual.explosionSeconds(), visual.remnant());
        shader.safeGetUniform("SolarLight").set(visual.luminosity(), visual.flash(), visual.radiusScale(), 0.0f);
        shader.safeGetUniform("Exposure").set(options.exposure());
        var position = camera.getPosition();
        var earthChart = earth.chart(level.dimension().location().toString()).orElse(null);
        var cloudFrame = earthChart == null ? null : earthChart.tangentFrame(position.x, position.z,
                seasons.altitudeMeters(level, position.y));
        var earthClouds = earthChart == null ? null : EarthCloudUniforms.sample(level, partialTick, options, seasons,
                visual.luminosity());
        float night = 1 - (float) Math.clamp((sun.y() + 0.19) / 0.135, 0, 1);
        float moonlight = (float) Math.max(0, Math.cos(level.getMoonPhase() * Math.PI / 4))
                * night * visual.luminosity();
        float skyAccess = level.getBrightness(LightLayer.SKY, BlockPos.containing(position)) / 15.0f;
        var volumeFrame = new AtmosphereVolumeRenderer.Frame(level, inverseViewProjection,
                new SpaceVector(wrappedKm(position.x), seasons.altitudeMeters(level, position.y) / 1000, wrappedKm(position.z)), sun,
                (float) (12 * Math.sin(windAngle)), (float) (12 * (Math.cos(windAngle) - 1)),
                cloudCover, aerosol, visual.luminosity(), moonlight, seasons.rain(level, partialTick),
                seasons.thunder(level, partialTick), skyAccess, options.exposure(), options.shafts(), options.quality(),
                (float) seasons.cloudBaseKm(level), (float) seasons.cloudTopKm(level), earthClouds,
                cloudFrame == null ? SpaceVector.ZERO : cloudFrame.originMeters().multiply(.001),
                cloudFrame == null ? FlightOrientation.IDENTITY : cloudFrame.orientation(),
                cloudFrame == null ? sun : cloudFrame.toBodyDirection(sun));
        volumes.bindEarthSky(volumeFrame, shader);
        var clouds = fluid == FogType.NONE ? volumes.sky(volumeFrame, shader) : AtmosphereVolumeRenderer.CloudPass.FALLBACK;
        shader.safeGetUniform("VolumeEnabled").set(clouds.shaderValue);
        if (!bloom.render(shader, options, options.exposure())) {
            shader.safeGetUniform("HdrOutput").set(0);
            try (var saved = new FullscreenPass()) { FullscreenPass.draw(shader); }
        }
        return true;
    }

    private void vector(String name, SpaceVector value) {
        shader.safeGetUniform(name).set((float) value.x(), (float) value.y(), (float) value.z());
    }

    private boolean orbitalSky(ClientLevel level, Camera camera) {
        return earth.chart(level.dimension().location().toString()).isPresent()
                && seasons.altitudeMeters(level, camera.getPosition().y) >= 48_000;
    }

    private void yieldToShaderPack() {
        if (!yieldedToShaderPack) {
            try (var saved = new FullscreenPass()) { close(); }
            yieldedToShaderPack = true;
        }
    }

    private static double wrappedKm(double worldMeters) {
        double remainder = worldMeters % 64_000;
        return (remainder < 0 ? remainder + 64_000 : remainder) / 1000;
    }
}
