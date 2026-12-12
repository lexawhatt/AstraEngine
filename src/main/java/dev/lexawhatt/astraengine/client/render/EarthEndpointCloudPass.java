package dev.lexawhatt.astraengine.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.AstraEngine;
import dev.lexawhatt.astraengine.client.sky.EarthCloudState;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.io.IOException;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

/**
 * Render-thread owner of same-frame actual Earth endpoints and spatial cloud transport.
 * The required Cosmos draw produces clear-air color and its existing mapped hit together;
 * no second relief march, previous frame, world reference, or simulation clock is retained.
 * Registered programs remain Minecraft-owned. Missing resources use direct clouds this frame.
 */
final class EarthEndpointCloudPass implements AutoCloseable {
    private ShaderInstance transport;
    private ShaderInstance resolve;
    private ShaderInstance preparedCosmos;
    private EarthCloudTarget base;
    private EarthCloudTarget clouds;
    private int width;
    private int height;
    private boolean allocationFailed;
    private final Runnable sceneProducer = this::drawScene;

    void registerShaders(RegisterShadersEvent event) {
        close();
        transport = null;
        resolve = null;
        try {
            event.registerShader(load(event, "earth_endpoint_clouds"), value -> transport = value);
            event.registerShader(load(event, "earth_endpoint_resolve"), value -> resolve = value);
        } catch (IOException failure) {
            AstraEngine.LOGGER.error("Could not load actual-endpoint clouds; using direct transport", failure);
        }
    }

    private static ShaderInstance load(RegisterShadersEvent event, String name) throws IOException {
        return new ShaderInstance(event.getResourceProvider(),
                ResourceLocation.fromNamespaceAndPath(AstraEngine.MOD_ID, name), DefaultVertexFormat.POSITION);
    }

    /**
     * Prepares only the next synchronous Bloom scene draw. The caller proves canonical Sol,
     * last-body Earth/atmosphere ownership and no lens. Final display opacity remains in Bloom.
     * Source uniforms are copied before returning; no mutable extraction matrices are retained.
     */
    boolean prepare(ShaderInstance cosmos, Matrix4f inverseViewProjection, Matrix3f systemToBody,
                    EarthCloudState state, SpaceVector bodyKm, double radiusKm, SpaceVector bodySun,
                    boolean calendarEarth, float tilt, float spin,
                    SpaceVector systemObserverKm, SpaceVector systemSun, float sunRadius, int quality,
                    int width, int height, CloudNoiseAtlas noise, EarthAtmosphereCache optics, CosmosRenderer weatherOwner) {
        RenderSystem.assertOnRenderThread();
        finishFrame();
        cosmos.safeGetUniform("EarthEndpointCapture").set(0);
        double altitudeErrorKm = 0.0000019073523 * (bodyKm.length() + radiusKm);
        if (transport == null || resolve == null || allocationFailed
                || cosmos.getUniform("EarthEndpointCapture") == null || state.cover() == 0
                || radiusKm <= 0 || !Double.isFinite(bodyKm.length())
                || bodyKm.length() - radiusKm <= 8.5 + Math.max(.01, altitudeErrorKm)
                || width <= 0 || height <= 0 || noise.texture() == 0 || !optics.readyFor(radiusKm)) {
            retireTargets();
            return false;
        }
        this.width = width;
        this.height = height;
        for (int index = 0; index < 2; index++) {
            ShaderInstance program = index == 0 ? transport : resolve;
            program.safeGetUniform("InverseViewProjection").set(inverseViewProjection);
            program.safeGetUniform("CloudSystemToBody").set(systemToBody);
            program.safeGetUniform("CloudCalendar").set(calendarEarth ? 1 : 0);
            program.safeGetUniform("CloudSurfaceAngles").set(tilt, spin);
            program.safeGetUniform("ScreenSize").set((float) width, (float) height);
            program.safeGetUniform("OrbitalScenePixels").set((float) width, (float) height);
            program.safeGetUniform("Detail").set(quality + 3);
            program.safeGetUniform("AtmosphereObserver").set((float) systemObserverKm.x(),
                    (float) systemObserverKm.y(), (float) systemObserverKm.z(), (float) radiusKm);
            program.safeGetUniform("SunDirection").set((float) systemSun.x(),
                    (float) systemSun.y(), (float) systemSun.z());
            program.safeGetUniform("SunRadius").set(sunRadius);
            EarthCloudUniforms.bind(program, state, bodyKm, radiusKm, FlightOrientation.IDENTITY, bodySun);
            program.setSampler("CloudNoise", noise.texture());
            optics.bind(program);
            weatherOwner.bindEarthWeather(program, "EarthWeatherSystems");
        }
        preparedCosmos = cosmos;
        return true;
    }

    /** Null means Bloom must draw the normal source. Never authorizes a stale attachment. */
    Runnable sceneProducer() { return preparedCosmos == null ? null : sceneProducer; }

    private void drawScene() {
        RenderSystem.assertOnRenderThread();
        ShaderInstance cosmos = preparedCosmos;
        if (cosmos == null) { throw new IllegalStateException("Endpoint producer used without this frame's source"); }
        try (var saved = new FullscreenPass(12); var colors = new CelestialBloomPipeline.ColorState()) {
            int destination = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
            int[] viewport = new int[4];
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            if (transport == null || resolve == null || viewport[2] != width || viewport[3] != height) {
                cosmos.safeGetUniform("EarthEndpointCapture").set(0);
                FullscreenPass.draw(cosmos);
                return;
            }
            try {
                ensureTargets();
            } catch (IllegalStateException failure) {
                retireTargets();
                allocationFailed = true;
                AstraEngine.LOGGER.error("Could not allocate actual-endpoint clouds; using direct transport until reload", failure);
                GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, destination);
                RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
                cosmos.safeGetUniform("EarthEndpointCapture").set(0);
                FullscreenPass.draw(cosmos);
                return;
            }
            bindFinalPresentation(cosmos);
            base.bind();
            cosmos.safeGetUniform("OrbitalCloudReady").set(0);
            cosmos.safeGetUniform("EarthEndpointCapture").set(1);
            try {
                FullscreenPass.draw(cosmos, true);
            } finally {
                cosmos.safeGetUniform("EarthEndpointCapture").set(0);
            }
            transport.setSampler("EarthEndpointDepth", base.depth());
            clouds.bind();
            FullscreenPass.draw(transport, true);
            resolve.setSampler("EarthBaseColor", base.color());
            resolve.setSampler("EarthEndpointDepth", base.depth());
            resolve.setSampler("EarthCloudColor", clouds.color());
            resolve.setSampler("EarthCloudDepth", clouds.depth());
            GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, destination);
            RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            FullscreenPass.draw(resolve);
        }
    }

    // These are set after prepare by the main extraction. Copy them at the synchronous draw,
    // preserving the same current frame and the original post-cloud horizon/display order.
    private void bindFinalPresentation(ShaderInstance cosmos) {
        var horizon = cosmos.getUniform("SurfaceHorizon").getFloatBuffer();
        resolve.safeGetUniform("SurfaceHorizon").set(horizon.get(0), horizon.get(1), horizon.get(2), horizon.get(3));
        var fog = cosmos.getUniform("SurfaceFog").getFloatBuffer();
        resolve.safeGetUniform("SurfaceFog").set(fog.get(0), fog.get(1), fog.get(2));
        resolve.safeGetUniform("Exposure").set(cosmos.getUniform("Exposure").getFloatBuffer().get(0));
        int index = cosmos.getUniform("EvolutionIndex").getIntBuffer().get(0);
        if (index >= 0) {
            var sun = cosmos.getUniform("BodyDirectionRadius[" + index + "]").getFloatBuffer();
            resolve.safeGetUniform("SurfaceSun").set(sun.get(0), sun.get(1), sun.get(2), 1.0f);
        } else { resolve.safeGetUniform("SurfaceSun").set(0.0f, 0.0f, 0.0f, 0.0f); }
    }

    private void ensureTargets() {
        if (base != null && base.width == width && base.height == height) { return; }
        retireTargets();
        base = new EarthCloudTarget(width, height, GL30.GL_RGBA32F);
        clouds = new EarthCloudTarget(width, height);
    }

    /** Called after every attempted scene draw, including the ordinary LDR fallback. */
    void finishFrame() {
        if (preparedCosmos != null) { preparedCosmos.safeGetUniform("EarthEndpointCapture").set(0); }
        preparedCosmos = null;
    }

    /** Ends eligibility immediately; old attachments cannot be sampled or retained across unrelated views. */
    void deactivate() {
        finishFrame();
        retireTargets();
    }

    private void retireTargets() {
        if (base != null) { base.close(); base = null; }
        if (clouds != null) { clouds.close(); clouds = null; }
    }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        deactivate();
        allocationFailed = false;
    }
}
