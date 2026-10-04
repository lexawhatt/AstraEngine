package dev.lexawhatt.astraengine.client.render;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.AstraEngine;
import dev.lexawhatt.astraengine.client.sky.CloudNoiseField;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.io.IOException;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL30;

/**
 * Render-thread owner of bounded local directional coefficients for Earth's six fixed weather systems.
 * No world, clock, radiance, source or host resource is retained. Consumers borrow the last complete
 * geographical patch; absent/out-of-domain lookups retain procedural weather. Minecraft owns registered programs.
 */
final class EarthWeatherSystemCache implements AutoCloseable {
    private static final int TILE = 128;
    private static final double EXTENT = Math.tan(750.0 / 6371.0);
    private final int resolution;
    private ShaderInstance shader;
    private Patch ready;
    private Patch pending;
    private int noiseTexture;
    private boolean failed;

    EarthWeatherSystemCache() { this(512); }

    /** Alternate resolution is confined to the independent verification comparison, never selected adaptively. */
    private EarthWeatherSystemCache(int resolution) {
        if (resolution != 512 && resolution != 1024) {
            throw new IllegalArgumentException("Weather cache resolution must be512 or1024");
        }
        this.resolution = resolution;
    }

    void registerShaders(RegisterShadersEvent event) {
        close(); shader = null;
        try {
            event.registerShader(new ShaderInstance(event.getResourceProvider(),
                    ResourceLocation.fromNamespaceAndPath(AstraEngine.MOD_ID, "earth_weather_cache"),
                    DefaultVertexFormat.POSITION), loaded -> shader = loaded);
        } catch (IOException failure) {
            AstraEngine.LOGGER.error("Could not load weather coefficient cache; retaining procedural weather", failure);
        }
    }

    /**
     * Advances at most one128-square bake tile. Call once per rendered frame before any consuming pass.
     * The direction is normalize(actualBodyPoint + actualWindOffset), supplied from the same extraction
     * used for direct weather. Pending work is not restarted for camera motion; a complete old patch
     * remains valid at its own body coordinates. Only reload/noise replacement invalidates its coefficients.
     */
    void update(SpaceVector advectedBodyPointKm, double radiusKm, CloudNoiseAtlas noise) {
        RenderSystem.assertOnRenderThread();
        if (advectedBodyPointKm == null || advectedBodyPointKm.length() == 0 || noise == null) {
            throw new IllegalArgumentException("Actual nonzero body direction and cloud atlas required");
        }
        if (!Double.isFinite(radiusKm) || Math.abs(radiusKm - 6371) >= .01) { close(); return; }
        if (shader == null) { return; }
        try (var state = new FullscreenPass(2); var masks = new CelestialBloomPipeline.ColorState()) {
            noise.ensureUploaded();
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            if (noiseTexture != noise.texture()) {
                retire(); noiseTexture = noise.texture();
            }
            if (failed) { return; }
            SpaceVector center = advectedBodyPointKm.normalized();
            if (pending == null && (ready == null || ready.edge(center) > .55)) {
                try { pending = new Patch(center, resolution); }
                catch (IllegalStateException failure) {
                    failed = true;
                    AstraEngine.LOGGER.error("Could not allocate bounded weather cache; retaining procedural weather", failure);
                    return;
                }
            }
            if (pending == null) { return; }
            pending.uniforms(shader);
            shader.setSampler("CloudNoise", noise.texture());
            shader.safeGetUniform("CloudPlanet").set(0.0f, 0.0f, 0.0f, 6371.0f);
            shader.safeGetUniform("CloudNoiseLayout").set((float) CloudNoiseField.PERIOD,
                    (float) CloudNoiseField.TILE_SIZE, (float) CloudNoiseField.ATLAS_SIZE,
                    (float) CloudNoiseField.TILES_PER_ROW);
            int columns = (pending.width + TILE - 1) / TILE;
            int rows = (pending.height + TILE - 1) / TILE;
            int x = pending.tile % columns * TILE, y = pending.tile / columns * TILE;
            pending.target.bind();
            RenderSystem.viewport(x, y, Math.min(TILE, pending.width - x), Math.min(TILE, pending.height - y));
            FullscreenPass.draw(shader);
            pending.tile++;
            if (pending.tile == columns * rows) {
                if (ready != null) { ready.close(); }
                ready = pending; pending = null;
            }
        }
    }

    /** Caller supplies its existing/free sampler name; this owner never changes the twelve-unit host budget. */
    void bind(ShaderInstance consumer, String sampler) {
        consumer.safeGetUniform("EarthWeatherReady").set(ready == null ? 0 : 1);
        if (ready == null) { return; }
        ready.uniforms(consumer);
        consumer.setSampler(sampler, ready.target.texture());
    }

    private void retire() {
        if (pending != null) { pending.close(); pending = null; }
        if (ready != null) { ready.close(); ready = null; }
    }

    /** Releases both owned patches on reload/logout; registered shaders and the borrowed noise atlas stay host-owned. */
    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        retire(); noiseTexture = 0; failed = false;
    }

    private static final class Patch implements AutoCloseable {
        final SpaceVector center;
        final SpaceVector east;
        final SpaceVector north;
        final int resolution;
        final int width;
        final int height;
        final HdrColorTarget target;
        int tile;

        Patch(SpaceVector center, int resolution) {
            this.center = center;
            SpaceVector tangent = new SpaceVector(-center.z(), 0, center.x());
            east = tangent.length() < .00001 ? new SpaceVector(1, 0, 0) : tangent.normalized();
            north = new SpaceVector(east.y() * center.z() - east.z() * center.y(),
                    east.z() * center.x() - east.x() * center.z(),
                    east.x() * center.y() - east.y() * center.x()).normalized();
            this.resolution = resolution;
            // Two endpoint planes cover only the validated small-footprint domain. Larger queries stay procedural.
            width = 2 * (resolution + 2);
            height = resolution + 2;
            target = new HdrColorTarget(width, height, GL30.GL_RGBA32F);
        }

        double edge(SpaceVector direction) {
            double facing = direction.dot(center);
            return facing <= 0 ? Double.POSITIVE_INFINITY
                    : Math.max(Math.abs(direction.dot(east)), Math.abs(direction.dot(north))) / (facing * EXTENT);
        }

        void uniforms(ShaderInstance consumer) {
            consumer.safeGetUniform("EarthWeatherCenter").set((float) center.x(), (float) center.y(),
                    (float) center.z(), (float) EXTENT);
            consumer.safeGetUniform("EarthWeatherEast").set((float) east.x(), (float) east.y(), (float) east.z());
            consumer.safeGetUniform("EarthWeatherNorth").set((float) north.x(), (float) north.y(), (float) north.z());
            consumer.safeGetUniform("EarthWeatherResolution").set((float) resolution);
            consumer.safeGetUniform("EarthWeatherFootprints").set(0.0f, 4.0f, 4.0f, 4.0f);
        }

        @Override public void close() { target.close(); }
    }
}
