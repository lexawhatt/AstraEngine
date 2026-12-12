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

/**
 * Cosmos-owned spatial cloud transport, sampled only by the matching frame's canonical Earth material.
 * It borrows immutable source values and existing optical/noise textures, retains no world or temporal history,
 * and leaves registered shader disposal to Minecraft. Every unavailable path uses the direct material.
 */
final class EarthOrbitalCloudPass implements AutoCloseable {
    private ShaderInstance shader;
    private EarthCloudTarget target;
    private boolean failed;

    void registerShaders(RegisterShadersEvent event) {
        close();
        failed = false;
        shader = null;
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(AstraEngine.MOD_ID, "earth_orbital_clouds"),
                    DefaultVertexFormat.POSITION), loaded -> shader = loaded);
        } catch (IOException failure) {
            AstraEngine.LOGGER.error("Could not load orbital cloud transport; using direct clouds", failure);
        }
    }

    /** Draws current transport before Cosmos; false never authorizes sampling an older target. */
    boolean render(ShaderInstance cosmos, Matrix4f inverseViewProjection, Matrix3f systemToBody,
                   EarthCloudState state, SpaceVector bodyKm, double radiusKm, SpaceVector bodySun,
                   SpaceVector systemObserverKm, SpaceVector systemSun, boolean foregroundAir,
                   float sunRadius, int quality, int width, int height, CloudNoiseAtlas noise,
                   EarthAtmosphereCache optics, CosmosRenderer weatherOwner) {
        RenderSystem.assertOnRenderThread();
        cosmos.safeGetUniform("OrbitalCloudReady").set(0);
        if (shader == null || failed || state.cover() == 0 || bodyKm.length() - radiusKm <= 24
                || width <= 0 || height <= 0) {
            retireTarget();
            return false;
        }
        try (var saved = new FullscreenPass(12); var colorState = new CelestialBloomPipeline.ColorState()) {
            int targetWidth = Math.max(1, (width + 1) / 2);
            int targetHeight = Math.max(1, (height + 1) / 2);
            try {
                if (target == null || target.width != targetWidth || target.height != targetHeight) {
                    retireTarget();
                    target = new EarthCloudTarget(targetWidth, targetHeight);
                }
            } catch (IllegalStateException failure) {
                retireTarget();
                failed = true;
                AstraEngine.LOGGER.error("Could not allocate orbital cloud transport; using direct clouds until reload", failure);
                return false;
            }
            shader.safeGetUniform("InverseViewProjection").set(inverseViewProjection);
            shader.safeGetUniform("CloudSystemToBody").set(systemToBody);
            shader.safeGetUniform("ScreenSize").set((float) width, (float) height);
            shader.safeGetUniform("OrbitalScenePixels").set((float) width, (float) height);
            shader.safeGetUniform("TransportSize").set((float) targetWidth, (float) targetHeight);
            shader.safeGetUniform("Detail").set(quality + 3);
            shader.safeGetUniform("CloudForegroundAir").set(foregroundAir ? 1 : 0);
            shader.safeGetUniform("AtmosphereObserver").set((float) systemObserverKm.x(),
                    (float) systemObserverKm.y(), (float) systemObserverKm.z(), (float) radiusKm);
            shader.safeGetUniform("SunDirection").set((float) systemSun.x(), (float) systemSun.y(), (float) systemSun.z());
            shader.safeGetUniform("SunRadius").set(sunRadius);
            EarthCloudUniforms.bind(shader, state, bodyKm, radiusKm, FlightOrientation.IDENTITY, bodySun);
            shader.setSampler("CloudNoise", noise.texture());
            optics.bind(shader);
            weatherOwner.bindEarthWeather(shader, "EarthWeatherSystems");
            target.bind();
            FullscreenPass.draw(shader, true);
            // These legacy tiles are unused only in the canonical continental Earth branch.
            cosmos.setSampler("EarthHeightTile1", target.color());
            cosmos.setSampler("EarthHeightTile2", target.depth());
            cosmos.safeGetUniform("OrbitalCloudReady").set(1);
            return true;
        }
    }

    /** Deactivation invalidates the current frame and releases attachments without destroying registered programs. */
    void deactivate(ShaderInstance cosmos) {
        cosmos.safeGetUniform("OrbitalCloudReady").set(0);
        retireTarget();
    }

    private void retireTarget() {
        if (target != null) { target.close(); target = null; }
    }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        retireTarget();
        failed = false;
    }
}
