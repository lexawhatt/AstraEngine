package dev.lexawhatt.astraengine.client.render;

import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.client.sky.EarthCloudState;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.AstraEngine;
import dev.lexawhatt.astraengine.client.sky.CloudNoiseField;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/** Render-thread cloud/air transport. Owns attachments; registered programs remain Minecraft-owned. */
final class AtmosphereVolumeRenderer implements AutoCloseable {
    private final CelestialExposure exposure;
    private final CloudNoiseAtlas noise = new CloudNoiseAtlas();
    private CosmosRenderer weatherOwner;
    private final EarthAtmosphereCache earthOptics = new EarthAtmosphereCache();
    private ShaderInstance transport;
    private ShaderInstance compose;
    private HdrColorTarget sky;
    private HdrColorTarget geometry;
    private RenderTarget scene;
    private boolean failed;
    private boolean terrainDepthCaptured;
    private boolean landscapeComposed;
    private Frame frame;

    /** One sky extraction shared by the later geometry pass; no simulation is advanced here. */
    record Frame(ClientLevel level, Matrix4f inverseViewProjection, SpaceVector originKm, SpaceVector sun,
                 float windX, float windZ, float coverage, float aerosol, float incident, float moonlight,
                 float rain, float thunder, float skyAccess, float exposure, boolean shafts,
                 RenderOptions.Quality quality, float cloudBaseKm, float cloudTopKm,
                 EarthCloudState earthClouds, SpaceVector bodyKm,
                 FlightOrientation localToBody, SpaceVector bodySun) {
        Frame { inverseViewProjection = new Matrix4f(inverseViewProjection); }
    }

    AtmosphereVolumeRenderer(CelestialExposure exposure) { this.exposure = exposure; }

    void registerShaders(RegisterShadersEvent event) {
        close();
        failed = false;
        transport = null;
        compose = null;
        try {
            event.registerShader(load(event, "atmosphere_volume"), value -> transport = value);
            event.registerShader(load(event, "atmosphere_compose"), value -> compose = value);
        } catch (IOException failure) {
            AstraEngine.LOGGER.error("Could not load volumetric atmosphere; retaining layered sky fallback", failure);
        }
    }

    /** Ground sky and its clouds consume the same radius-only optics, including clear/clouds-off frames. */
    void bindEarthSky(Frame extracted, ShaderInstance skyProgram) {
        if (extracted.earthClouds == null) {
            skyProgram.safeGetUniform("CloudPlanet").set(0.0f, 0.0f, 0.0f, 0.0f);
            skyProgram.safeGetUniform("EarthOpticsReady").set(0);
            return;
        }
        earthOptics.update(6371.0);
        earthOptics.bind(skyProgram);
        EarthCloudUniforms.bind(skyProgram, extracted.earthClouds, extracted.bodyKm, 6371.0,
                extracted.localToBody, extracted.bodySun);
    }

    /** Native Earth material borrows this existing radius-only optics owner, including clouds-off frames. */
    void bindEarthMaterial(ShaderInstance program, double radiusKm) {
        earthOptics.update(radiusKm);
        earthOptics.bind(program);
    }

    private static ShaderInstance load(RegisterShadersEvent event, String name) throws IOException {
        return new ShaderInstance(event.getResourceProvider(),
                ResourceLocation.fromNamespaceAndPath(AstraEngine.MOD_ID, name), DefaultVertexFormat.POSITION);
    }

    void clearFrame() { frame = null; terrainDepthCaptured = false; landscapeComposed = false; }

    void setEarthWeatherOwner(CosmosRenderer owner) { weatherOwner = owner; }

    /** Preserve actual opaque depth before Fabulous resolves transparency with a fullscreen depth-writing quad. */
    void captureTerrainDepth() {
        Minecraft game = Minecraft.getInstance();
        if (frame == null || frame.level != game.level || failed || scene == null) { return; }
        RenderTarget main = game.getMainRenderTarget();
        if (scene.width != main.width || scene.height != main.height) { return; }
        try (var saved = new FullscreenPass()) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scene.frameBufferId);
            GL30.glBlitFramebuffer(0, 0, main.width, main.height, 0, 0, scene.width, scene.height,
                    GL11.GL_DEPTH_BUFFER_BIT, GL11.GL_NEAREST);
            terrainDepthCaptured = true;
        }
    }

    enum CloudPass {
        FALLBACK(0), SAMPLED(1), CLEAR(2);

        final int shaderValue;
        CloudPass(int shaderValue) { this.shaderValue = shaderValue; }
    }

    /** Produces a reduced-resolution linear transport image before celestial HDR composition. */
    CloudPass sky(Frame extracted, ShaderInstance skyProgram) {
        frame = null;
        if (transport == null || compose == null || failed || extracted.coverage <= 0) { return CloudPass.FALLBACK; }
        if (extracted.earthClouds != null && PlanetaryViewCulling.aboveCloudsLookingAway(
                extracted.inverseViewProjection, extracted.bodyKm, extracted.localToBody)) {
            return CloudPass.CLEAR;
        }
        RenderTarget main = Minecraft.getInstance().getMainRenderTarget();
        try (var saved = new FullscreenPass(5); var masks = new CelestialBloomPipeline.ColorState()) {
            try {
                noise.ensureUploaded();
                ensureTargets(main, extracted.quality);
            } catch (RuntimeException failure) {
                close();
                failed = true;
                AstraEngine.LOGGER.error("Could not allocate volumetric atmosphere; using layered sky until reload", failure);
                return CloudPass.FALLBACK;
            }
            uniforms(extracted, main);
            sky.bind();
            transport.safeGetUniform("GeometryPass").set(0);
            distantUniforms(transport, null, false);
            transport.setSampler("SceneDepth", main.getDepthTextureId());
            FullscreenPass.draw(transport);
            skyProgram.setSampler("CloudTransport", sky.texture());
            frame = extracted;
            return CloudPass.SAMPLED;
        }
    }

    /**
     * Applies native terrain transport before Rocket blends its already-clouded orbital image.
     * The sky extraction stays alive for the later opaque-host pass. Missing distant data is a no-op.
     */
    void landscape(EarthLandscapeRenderer.Depth distant) {
        Frame current = frame;
        Minecraft game = Minecraft.getInstance();
        if (current == null || current.level != game.level || failed || scene == null
                || distant == null || landscapeComposed) { return; }
        RenderTarget main = game.getMainRenderTarget();
        if (scene.width != main.width || scene.height != main.height) { return; }
        geometry(current, main, distant, true);
        landscapeComposed = true;
    }

    /**
     * Applies transport only to this frame's captured opaque host geometry. Native terrain and
     * the orbital background already contain clouds; pixels without host depth remain identical.
     */
    void world() {
        Frame current = frame;
        boolean captured = terrainDepthCaptured;
        frame = null;
        terrainDepthCaptured = false;
        Minecraft game = Minecraft.getInstance();
        if (current == null || current.level != game.level || failed || scene == null || !captured) { return; }
        RenderTarget main = game.getMainRenderTarget();
        if (scene.width != main.width || scene.height != main.height) { return; }
        geometry(current, main, null, false);
    }

    private void geometry(Frame current, RenderTarget main, EarthLandscapeRenderer.Depth distant,
                          boolean nativeDepthOnly) {
        try (var saved = new FullscreenPass(5); var masks = new CelestialBloomPipeline.ColorState()) {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, scene.frameBufferId);
            // AFTER_SKY copies fresh main depth as well as color; never borrow last frame's scene
            // depth. The native-only selector ignores host depth here. AFTER_LEVEL retains the
            // actual opaque depth copied at AFTER_WEATHER, before Fabulous replaces main depth.
            int buffers = GL11.GL_COLOR_BUFFER_BIT | (nativeDepthOnly ? GL11.GL_DEPTH_BUFFER_BIT : 0);
            GL30.glBlitFramebuffer(0, 0, main.width, main.height, 0, 0, scene.width, scene.height,
                    buffers, GL11.GL_NEAREST);
            uniforms(current, main);
            geometry.bind();
            transport.safeGetUniform("GeometryPass").set(1);
            distantUniforms(transport, distant, nativeDepthOnly);
            transport.setSampler("SceneDepth", scene.getDepthTextureId());
            FullscreenPass.draw(transport);
            main.bindWrite(true);
            distantUniforms(compose, distant, nativeDepthOnly);
            compose.setSampler("SceneColor", scene.getColorTextureId());
            compose.setSampler("SceneDepth", scene.getDepthTextureId());
            compose.setSampler("Transport", geometry.texture());
            compose.safeGetUniform("InverseViewProjection").set(current.inverseViewProjection);
            compose.safeGetUniform("TransportSize").set((float) geometry.width, (float) geometry.height);
            compose.safeGetUniform("Exposure").set(current.exposure);
            int exposureState = exposure == null ? 0 : exposure.frameTexture();
            compose.setSampler("ExposureState", exposureState != 0 ? exposureState : geometry.texture());
            compose.safeGetUniform("AutoExposure").set(exposureState != 0 ? 1 : 0);
            FullscreenPass.draw(compose);
        }
    }

    private static void distantUniforms(ShaderInstance shader, EarthLandscapeRenderer.Depth depth,
                                        boolean nativeDepthOnly) {
        shader.safeGetUniform("NativeDepthOnly").set(nativeDepthOnly ? 1 : 0);
        shader.safeGetUniform("DistantReady").set(depth == null ? 0 : 1);
        shader.setSampler("DistantDepth", depth == null ? 0 : depth.texture());
        shader.safeGetUniform("DistantInverseViewProjection").set(depth == null ? new Matrix4f() : depth.inverseViewProjection());
    }

    private void uniforms(Frame value, RenderTarget main) {
        transport.setSampler("CloudNoise", noise.texture());
        transport.safeGetUniform("CloudNoiseLayout").set((float) CloudNoiseField.PERIOD, (float) CloudNoiseField.TILE_SIZE,
                (float) CloudNoiseField.ATLAS_SIZE, (float) CloudNoiseField.TILES_PER_ROW);
        transport.safeGetUniform("InverseViewProjection").set(value.inverseViewProjection);
        transport.safeGetUniform("ObserverKm").set((float) value.originKm.x(), (float) value.originKm.y(),
                (float) value.originKm.z());
        transport.safeGetUniform("SunDirection").set((float) value.sun.x(), (float) value.sun.y(), (float) value.sun.z());
        transport.safeGetUniform("CloudWind").set(value.windX, value.windZ);
        transport.safeGetUniform("CloudLayer").set(value.cloudBaseKm, value.cloudTopKm);
        transport.safeGetUniform("CloudParams").set(value.coverage, value.aerosol, value.incident, value.moonlight);
        transport.safeGetUniform("Weather").set(value.rain, value.thunder);
        transport.safeGetUniform("ViewSteps").set(32 + value.quality.ordinal() * 16);
        transport.safeGetUniform("ShadowSteps").set(4 + value.quality.ordinal());
        transport.safeGetUniform("ShaftStrength").set(value.shafts ? 1.0f : 0.0f);
        transport.safeGetUniform("SkyAccess").set(value.skyAccess);
        transport.safeGetUniform("SceneTexel").set(1.0f / main.width, 1.0f / main.height);
        transport.safeGetUniform("VolumeTexel").set(1.0f / sky.width, 1.0f / sky.height);
        transport.safeGetUniform("EarthWeatherReady").set(0);
        if (value.earthClouds != null) {
            earthOptics.update(6371.0); earthOptics.bind(transport);
            EarthCloudUniforms.bind(transport, value.earthClouds, value.bodyKm, 6371.0, value.localToBody, value.bodySun);
            if (weatherOwner != null) {
                weatherOwner.prepareEarthWeather(value.earthClouds, value.bodyKm, 6371.0);
                weatherOwner.bindEarthWeather(transport, "EarthWeatherSystems");
            }
        } else {
            transport.safeGetUniform("CloudPlanet").set(0.0f, 0.0f, 0.0f, 0.0f);
            transport.safeGetUniform("EarthOpticsReady").set(0);
        }
    }

    private void ensureTargets(RenderTarget main, RenderOptions.Quality quality) {
        int divisor = switch (quality) { case LOW -> 6; case BALANCED -> 4; case HIGH -> 2; };
        int width = Math.max(1, main.width / divisor);
        int height = Math.max(1, main.height / divisor);
        if (scene != null && scene.width == main.width && scene.height == main.height
                && scene.isStencilEnabled() == main.isStencilEnabled() && sky.width == width && sky.height == height) { return; }
        closeTargets();
        scene = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
        if (main.isStencilEnabled()) { scene.enableStencil(); }
        sky = new HdrColorTarget(width, height);
        geometry = new HdrColorTarget(width, height);
    }

    @Override
    public void close() {
        closeTargets();
        noise.close();
        earthOptics.close();
    }

    private void closeTargets() {
        frame = null; terrainDepthCaptured = false; landscapeComposed = false;
        if (sky != null) { sky.close(); sky = null; }
        if (geometry != null) { geometry.close(); geometry = null; }
        if (scene != null) { scene.destroyBuffers(); scene = null; }
    }
}
