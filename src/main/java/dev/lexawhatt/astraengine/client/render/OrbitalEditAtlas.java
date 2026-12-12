package dev.lexawhatt.astraengine.client.render;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.lexawhatt.astraengine.client.surface.orbit.OrbitalSummaryClient;
import dev.lexawhatt.astraengine.surface.orbit.OrbitalHash;
import dev.lexawhatt.astraengine.surface.orbit.OrbitalPatch;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.ShaderInstance;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/** Render-owned 4.3 MiB sparse material/height/emission atlas; connection-owned CPU observations survive resource reload. */
public final class OrbitalEditAtlas implements AutoCloseable {
    private static final int ROWS = 33;
    private OrbitalSummaryClient source;
    private int texture;
    private long revision = -1;
    private String system = "";
    private List<String> bodies = List.of();
    // Contents are keyed in shader body-slot order. Different transport revisions or
    // reordered unrelated bodies can still yield exactly the same sampled atlas.
    private Map<Key, List<OrbitalPatch.Cell>> installedCells = Map.of();
    private int probes;
    private float[] heightBounds = new float[24];

    /** Binds one connection owner; never takes ownership of its lifetime or authoritative state. */
    public void setSource(OrbitalSummaryClient source) {
        if (source == null) { throw new IllegalArgumentException("Orbital connection owner is required"); }
        this.source = source; revision = -1;
    }

    /** Body order must exactly match the current celestial uniform arrays. Render thread only. */
    public void bind(ShaderInstance shader, String systemId, List<String> bodyIds) {
        RenderSystem.assertOnRenderThread();
        if (source != null && (revision != source.revision() || !system.equals(systemId) || !bodies.equals(bodyIds))) {
            upload(systemId, bodyIds);
            revision = source.revision(); system = systemId; bodies = List.copyOf(bodyIds);
        }
        shader.safeGetUniform("OrbitalEditsReady").set(texture == 0 ? 0 : 1);
        shader.safeGetUniform("OrbitalEditsProbes").set(Math.max(1, probes));
        // Atlas pixels and metadata publish together only after a successful replacement upload.
        // Every uploaded empty cell starts at height zero: blurred empty-to-observed cells must include zero too.
        shader.safeGetUniform("OrbitalHeightBoundsReady").set(revision >= 0 ? 1 : 0);
        for (int body = 0; body < 12; body++) {
            shader.safeGetUniform("OrbitalHeightBounds[" + body + "]").set(heightBounds[body * 2], heightBounds[body * 2 + 1]);
        }
        shader.setSampler("OrbitalEdits", texture);
    }

    private void upload(String systemId, List<String> bodyIds) {
        var merged = new HashMap<Key, List<OrbitalPatch.Cell>>();
        for (var patch : source.patches()) {
            if (!patch.surface().systemId().equals(systemId) || !patch.visible()) { continue; }
            int body = bodyIds.indexOf(patch.surface().bodyId()); if (body < 0 || body >= 12) { continue; }
            int marker = OrbitalHash.marker(body, patch.surface().face().ordinal(), patch.level());
            var key = new Key(marker, patch.x(), patch.z());
            var cells = merged.computeIfAbsent(key, ignored -> new ArrayList<>(java.util.Collections.nCopies(16, OrbitalPatch.Cell.EMPTY)));
            for (int i = 0; i < 16; i++) {
                var old = cells.get(i); var value = patch.cells().get(i);
                // Altitude bands are separate canonical worlds but only the highest observed top is visible from orbit.
                if (value.coverage() > 0 && (old.coverage() == 0 || value.altitudeMeters() > old.altitudeMeters())) {
                    cells.set(i, value);
                }
            }
        }
        // A complete empty transaction has exact zero height bounds. The shader's readiness
        // flag bypasses lookup, so it needs no hash table or backing texture.
        if (installedCells.equals(merged)) { return; }
        if (merged.isEmpty()) {
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            texture = 0;
            installedCells = Map.of();
            probes = 0;
            Arrays.fill(heightBounds, 0f);
            return;
        }
        int[] occupied = new int[OrbitalHash.SLOTS];
        FloatBuffer data = MemoryUtil.memCallocFloat(OrbitalHash.SLOTS * ROWS * 4);
        int replacementProbes = 0;
        float[] replacementBounds = new float[24];
        try {
            for (var entry : merged.entrySet()) {
                var key = entry.getKey(); int initial = OrbitalHash.slot(key.x, key.z, key.marker), slot = initial;
                int probe = 0;
                while (occupied[slot] != 0 && probe < OrbitalHash.MAX_PROBES) {
                    probe++; slot = (initial + probe) & (OrbitalHash.SLOTS - 1);
                }
                if (probe == OrbitalHash.MAX_PROBES) { throw new IllegalStateException("Orbital atlas collision budget exhausted"); }
                replacementProbes = Math.max(replacementProbes, probe + 1); occupied[slot] = key.marker;
                put(data, slot, 0, key.x, key.z, key.marker, 0);
                for (int i = 0; i < 16; i++) {
                    var cell = entry.getValue().get(i); int rgb = cell.rgb();
                    int body = (key.marker - 1) / 12;
                    replacementBounds[body * 2] = Math.min(replacementBounds[body * 2], cell.altitudeMeters());
                    replacementBounds[body * 2 + 1] = Math.max(replacementBounds[body * 2 + 1], cell.altitudeMeters());
                    put(data, slot, i * 2 + 1, ((rgb >>> 16) & 255) / 255f, ((rgb >>> 8) & 255) / 255f,
                            (rgb & 255) / 255f, cell.altitudeMeters());
                    put(data, slot, i * 2 + 2, cell.emission(), cell.coverage(), 0, 0);
                }
            }
            int replacement = uploadTexture(data);
            int old = texture;
            texture = replacement;
            installedCells = merged; probes = replacementProbes; heightBounds = replacementBounds;
            if (old != 0) { TextureUtil.releaseTextureId(old); }
        } finally { MemoryUtil.memFree(data); }
    }

    private static int uploadTexture(FloatBuffer data) {
        int replacement = 0;
        int previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] parameters = {GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS,
                GL11.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES,
                GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_UNPACK_LSB_FIRST};
        int[] previous = new int[parameters.length];
        for (int i = 0; i < parameters.length; i++) { previous[i] = GL11.glGetInteger(parameters[i]); }
        try (FullscreenPass state = new FullscreenPass()) {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int parameter : parameters) { GL11.glPixelStorei(parameter, parameter == GL11.GL_UNPACK_ALIGNMENT ? 4 : 0); }
            replacement = TextureUtil.generateTextureId();
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture(replacement);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL30.GL_RGBA32F, OrbitalHash.SLOTS, ROWS, 0,
                    GL11.GL_RGBA, GL11.GL_FLOAT, data);
            if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) != OrbitalHash.SLOTS) {
                throw new IllegalStateException("Could not allocate observed orbital atlas");
            }
            int result = replacement; replacement = 0; return result;
        } finally {
            if (replacement != 0) { TextureUtil.releaseTextureId(replacement); }
            for (int i = 0; i < parameters.length; i++) { GL11.glPixelStorei(parameters[i], previous[i]); }
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousBuffer);
        }
    }

    private static void put(FloatBuffer data, int slot, int row, float x, float y, float z, float w) {
        int offset = (row * OrbitalHash.SLOTS + slot) * 4;
        data.put(offset, x); data.put(offset + 1, y); data.put(offset + 2, z); data.put(offset + 3, w);
    }

    /** Releases only owned GPU storage. Calling again is harmless; the CPU owner is intentionally retained. */
    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        if (texture != 0) { TextureUtil.releaseTextureId(texture); texture = 0; }
        revision = -1; installedCells = Map.of(); probes = 0; heightBounds = new float[24]; system = ""; bodies = List.of();
    }
    private record Key(int marker, int x, int z) { }
}
