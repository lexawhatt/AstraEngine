package dev.lexawhatt.astraengine.client.render;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.lexawhatt.astraengine.AstraEngine;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.surface.ContinentalMap;
import dev.lexawhatt.astraengine.surface.ContinentalTerrain;
import dev.lexawhatt.astraengine.surface.SurfaceHeightTile;
import java.nio.FloatBuffer;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.Util;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/**
 * Render-thread-owned continental globe and four local height/climate tiles (about 32.1 MiB RGBA32F including derived height bounds).
 * One cancellable immutable CPU bake runs on the host worker pool. A completed result is uploaded only
 * while still owned; movement retains the last valid data. No callback waits for an unfinished request.
 */
final class ContinentalSurfaceCache implements AutoCloseable {
    private ContinentalTerrain terrain;
    private static final int SIZE = 513;
    private static final double[] SPACING = {4, 32, 256, 1024};
    private int globe;
    private boolean globeBounds;
    private boolean tileBounds;
    private int[] tiles = new int[4];
    private SurfaceHeightTile.Grid grid;
    private int tileScale = 1;
    private long completedBakes;
    private long lastBakeNanos;
    private long lastBakeTexels;
    private long installedBakeSequence;
    private long installedBakeNanos;
    private long installedBakeTexels;
    private Pending pending;
    private boolean failed;

    /** Null requests the global map only; otherwise the body-fixed observer also requests local detail. */
    void update(int terrainVersion, SpaceVector nearbyObserver) {
        RenderSystem.assertOnRenderThread();
        if (terrain == null || terrain.version() != terrainVersion) {
            close();
            terrain = new ContinentalTerrain(terrainVersion, ContinentalTerrain.SEED);
        }
        ContinentalTerrain source = terrain;
        if (nearbyObserver == null) { retireTiles(); }
        int desiredScale = nearbyObserver == null ? 1 : detailScale(
                nearbyObserver.length() - ContinentalTerrain.RADIUS_METERS,
                pending != null && pending.grid() != null ? pending.scale() : tileScale);
        if (pending != null && pending.grid() != null && pending.scale() != desiredScale) {
            pending.cancelled().set(true);
        }
        if (pending != null && pending.future().isDone()) {
            Pending complete = pending;
            pending = null;
            try {
                if (!complete.cancelled().get()) {
                    Bake baked = complete.future().join();
                    completedBakes++; lastBakeNanos = baked.elapsedNanos();
                    lastBakeTexels = java.util.Arrays.stream(baked.maps()).mapToLong(map -> (long) map.width() * map.height()).sum();
                    if (complete.grid() == null) { installGlobe(baked.maps()[0]); }
                    else if (nearbyObserver != null && complete.scale() == desiredScale
                            && outerContains(complete.grid(), complete.scale(), nearbyObserver, .8)) {
                        installTiles(baked, complete.grid(), complete.scale(), completedBakes);
                    }
                }
            } catch (CancellationException exception) {
                // The discarded request owns no textures or world resources.
            } catch (CompletionException | IllegalStateException exception) {
                failed = true;
                AstraEngine.LOGGER.error("Continental surface bake failed; retaining the last valid map", exception);
            }
        }
        if (pending != null || failed) { return; }
        if (globe == 0) {
            AtomicBoolean cancelled = new AtomicBoolean();
            pending = new Pending(null, 1, cancelled, CompletableFuture.supplyAsync(() -> {
                long started = System.nanoTime();
                var maps = new ContinentalMap[] {ContinentalMap.globe(source, SIZE, cancelled::get)};
                return new Bake(maps, System.nanoTime() - started);
            }, Util.backgroundExecutor()));
        } else if (nearbyObserver != null && (grid == null || tileScale != desiredScale || !grid.contains(nearbyObserver, .45))) {
            var desired = SurfaceHeightTile.Grid.at(nearbyObserver, ContinentalTerrain.RADIUS_METERS, SIZE, SPACING[0] * desiredScale);
            AtomicBoolean cancelled = new AtomicBoolean();
            pending = new Pending(desired, desiredScale, cancelled, CompletableFuture.supplyAsync(() -> {
                long started = System.nanoTime();
                ContinentalMap[] maps = new ContinentalMap[4];
                // Broad coverage is uploaded with the fine levels as one consistent basis.
                for (int i = 0; i < maps.length; i++) {
                    var mapping = new SurfaceHeightTile.Grid(desired.up(), desired.east(), desired.south(),
                            desired.radiusMeters(), SIZE, SPACING[i]);
                    maps[i] = ContinentalMap.tile(source, mapping, desiredScale, cancelled::get);
                }
                return new Bake(maps, System.nanoTime() - started);
            }, Util.backgroundExecutor()));
        }
    }

    /** Sets all readiness flags each frame; no unready texture is sampled by the shader. */
    void bind(ShaderInstance shader) {
        shader.safeGetUniform("ContinentalReady").set(globe == 0 ? 0 : 1);
        shader.safeGetUniform("ContinentalTilesReady").set(grid == null ? 0 : 1);
        shader.safeGetUniform("ContinentalBoundsReady").set(globeBounds && (grid == null || tileBounds) ? 1 : 0);
        shader.setSampler("ContinentalGlobe", globe);
        for (int i = 0; i < tiles.length; i++) { shader.setSampler("ContinentalTile" + i, tiles[i]); }
        if (grid == null) { return; }
        vector(shader, "ContinentalUp", grid.up());
        vector(shader, "ContinentalEast", grid.east());
        vector(shader, "ContinentalSouth", grid.south());
        shader.safeGetUniform("ContinentalSpacing").set((float) (SPACING[0] * tileScale), (float) (SPACING[1] * tileScale),
                (float) (SPACING[2] * tileScale), (float) (SPACING[3] * tileScale));
    }

    /** Presentation coverage heuristic only; never a conservative height/visibility bound. */
    static int detailScale(double altitudeMeters, int previous) {
        if (!Double.isFinite(altitudeMeters) || previous < 1 || previous > 16 || Integer.bitCount(previous) != 1) {
            throw new IllegalArgumentException("Finite altitude and bounded power-of-two previous scale required");
        }
        double altitude = Math.clamp(altitudeMeters, 0, 520_000);
        double horizon = Math.sqrt(altitude * (2 * ContinentalTerrain.RADIUS_METERS + altitude));
        // A planar guard covers modest relief/centering error, not every potentially visible mountain.
        double desiredHalfWidth = horizon + 32_000;
        double baselineInterior = SPACING[3] * (SIZE - 1) * .5 * .8;
        int result = previous;
        while (result < 16 && desiredHalfWidth > baselineInterior * result) { result *= 2; }
        // A finer set must have 20% spare room before shrinking, avoiding repeated bakes at a height threshold.
        while (result > 1 && desiredHalfWidth < baselineInterior * (result / 2) * .8) { result /= 2; }
        return result;
    }

    private static boolean outerContains(SurfaceHeightTile.Grid basis, int scale, SpaceVector observer, double fraction) {
        var direction = observer.normalized();
        double forward = direction.dot(basis.up());
        if (forward <= 0) { return false; }
        double extent = SPACING[3] * scale * (SIZE - 1) * .5 * fraction;
        return Math.abs(basis.radiusMeters() * direction.dot(basis.east()) / forward) <= extent
                && Math.abs(basis.radiusMeters() * direction.dot(basis.south()) / forward) <= extent;
    }

    private void installGlobe(ContinentalMap map) {
        int replacement = upload(map);
        if (globe != 0) { TextureUtil.releaseTextureId(globe); }
        globe = replacement;
        globeBounds = map.bounds().isPresent();
    }

    private void installTiles(Bake baked, SurfaceHeightTile.Grid replacementGrid, int replacementScale, long sequence) {
        ContinentalMap[] maps = baked.maps();
        int[] replacement = new int[4];
        try {
            for (int i = 0; i < maps.length; i++) { replacement[i] = upload(maps[i]); }
            int[] previous = tiles;
            tiles = replacement;
            replacement = previous;
            grid = replacementGrid; tileScale = replacementScale;
            installedBakeSequence = sequence;
            installedBakeNanos = baked.elapsedNanos();
            installedBakeTexels = java.util.Arrays.stream(maps).mapToLong(map -> (long) map.width() * map.height()).sum();
            tileBounds = java.util.Arrays.stream(maps).allMatch(map -> map.bounds().isPresent());
        } finally {
            for (int texture : replacement) { if (texture != 0) { TextureUtil.releaseTextureId(texture); } }
        }
    }

    private static int upload(ContinentalMap map) {
        int texture = 0;
        int previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS,
                GL11.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES,
                GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_UNPACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        FloatBuffer buffer = MemoryUtil.memAllocFloat(map.width() * map.height() * 4);
        try (FullscreenPass state = new FullscreenPass()) {
            map.writeTo(buffer); buffer.flip();
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int parameter : parameters) { GL11.glPixelStorei(parameter, parameter == GL11.GL_UNPACK_ALIGNMENT ? 4 : 0); }
            texture = TextureUtil.generateTextureId();
            RenderSystem.activeTexture(GL13.GL_TEXTURE0);
            RenderSystem.bindTexture(texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, map.width(), map.height(), 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, buffer);
            if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) != map.width()) {
                throw new IllegalStateException("Could not allocate continental surface texture");
            }
            var bounds = map.bounds();
            if (bounds.isPresent()) {
                var hierarchy = bounds.get();
                for (int level = 1; level <= hierarchy.levelCount(); level++) {
                    buffer.clear(); hierarchy.writeRgba(level, buffer); buffer.flip();
                    GL11.glTexImage2D(GL11.GL_TEXTURE_2D, level, GL30.GL_RGBA32F,
                            hierarchy.width(level), hierarchy.height(level), 0, GL11.GL_RGBA, GL11.GL_FLOAT, buffer);
                    if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, level, GL11.GL_TEXTURE_WIDTH) != hierarchy.width(level)) {
                        throw new IllegalStateException("Could not allocate continental height bounds mip " + level);
                    }
                }
            }
            int result = texture;
            texture = 0;
            return result;
        } finally {
            MemoryUtil.memFree(buffer);
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousBuffer);
        }
    }

    private static void vector(ShaderInstance shader, String name, SpaceVector value) {
        shader.safeGetUniform(name).set((float) value.x(), (float) value.y(), (float) value.z());
    }

    private void retireTiles() {
        // Keep the handle until completion so a retired worker cannot overlap a newly requested bake.
        if (pending != null && pending.grid() != null) { pending.cancelled().set(true); }
        for (int i = 0; i < tiles.length; i++) {
            if (tiles[i] != 0) { TextureUtil.releaseTextureId(tiles[i]); tiles[i] = 0; }
        }
        grid = null; tileScale = 1; tileBounds = false;
        installedBakeSequence = installedBakeNanos = installedBakeTexels = 0;
    }

    /** Cancels pending work and releases owned GL resources on reload, logout or source retirement. */
    @Override
    public void close() {
        RenderSystem.assertOnRenderThread();
        retireTiles();
        // Retain the cancelled handle across reload/source changes too. The next update drains completion
        // before scheduling a replacement, and the cancelled old source can never publish into this owner.
        if (pending != null) {
            pending.cancelled().set(true);
            if (pending.future().isDone()) { pending = null; }
        }
        if (globe != 0) { TextureUtil.releaseTextureId(globe); globe = 0; }
        globeBounds = false;
        failed = false;
        terrain = null;
    }

    private record Bake(ContinentalMap[] maps, long elapsedNanos) {}
    private record Pending(SurfaceHeightTile.Grid grid, int scale, AtomicBoolean cancelled,
            CompletableFuture<Bake> future) {}
}
