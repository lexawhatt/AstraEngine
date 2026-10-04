package dev.lexawhatt.astraengine.verification;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import dev.lexawhatt.astraengine.surface.ContinentalMap;
import java.util.function.BooleanSupplier;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/** GPU mip upload versus independently enumerated original vertices, including unusual host transfer state. */
final class ContinentalBoundsUploadVerification {
    private ContinentalBoundsUploadVerification() { }

    static String verify() throws Exception {
        int[] unpack = {GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS,
                GL11.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES,
                GL11.GL_UNPACK_SWAP_BYTES, GL11.GL_UNPACK_LSB_FIRST};
        int[] pack = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] unusual = {8, 791, 3, 2, 17, 1, 1, 1};
        int[] previousUnpack = snapshot(unpack), previousPack = snapshot(pack);
        int oldUnpackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int oldPackBuffer = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int buffer = 0, texture = 0, verifiedNodes = 0;
        int width = 513, height = 257;
        float[] vertices = new float[width * height * 4];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = (y * width + x) * 4;
                vertices[i] = (float) (300 * Math.sin(x * .007) + 270 * Math.cos(y * .03));
                vertices[i + 1] = x / 512f; vertices[i + 2] = y / 256f; vertices[i + 3] = -1;
            }
        }
        vertices[0] = -7000; vertices[vertices.length - 4] = 9000;
        vertices[(129 * width + 257) * 4] = 8999;
        var constructor = ContinentalMap.class.getDeclaredConstructor(int.class, int.class, float[].class, BooleanSupplier.class);
        constructor.setAccessible(true);
        var map = constructor.newInstance(width, height, vertices, (BooleanSupplier) () -> false);
        var upload = Class.forName("dev.lexawhatt.astraengine.client.render.ContinentalSurfaceCache")
                .getDeclaredMethod("upload", ContinentalMap.class);
        upload.setAccessible(true);
        var readback = MemoryUtil.memAllocFloat(vertices.length);
        try (var state = new FullscreenPass()) {
            buffer = GL15.glGenBuffers(); GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
            GL15.glBufferData(GL21.GL_PIXEL_UNPACK_BUFFER, 64, GL15.GL_STATIC_DRAW);
            restore(unpack, unusual);
            texture = (int) upload.invoke(null, map);
            require(GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) == buffer, "Bounds upload changed unpack PBO");
            for (int i = 0; i < unpack.length; i++) {
                require(GL11.glGetInteger(unpack[i]) == unusual[i], "Bounds upload changed pixel-unpack state");
            }
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int parameter : pack) { GL11.glPixelStorei(parameter, parameter == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            RenderSystem.activeTexture(GL13.GL_TEXTURE0); RenderSystem.bindTexture(texture);
            require(GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER) == GL11.GL_LINEAR
                    && GL11.glGetTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER) == GL11.GL_LINEAR,
                    "Derived mips changed the original material filtering");
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, GL11.GL_FLOAT, readback);
            for (int i = 0; i < vertices.length; i++) {
                require(Float.floatToRawIntBits(vertices[i]) == Float.floatToRawIntBits(readback.get(i)),
                        "Derived hierarchy changed original mip-zero texel " + i);
            }
            for (int level = 1; level <= 9; level++) {
                int w = Math.max(1, width >> level), h = Math.max(1, height >> level), side = 1 << level;
                require(GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, level, GL11.GL_TEXTURE_WIDTH) == w
                        && GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, level, GL11.GL_TEXTURE_HEIGHT) == h
                        && GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, level, GL11.GL_TEXTURE_INTERNAL_FORMAT) == GL30.GL_RGBA32F,
                        "Height hierarchy mip layout mismatch at " + level);
                readback.clear(); GL11.glGetTexImage(GL11.GL_TEXTURE_2D, level, GL11.GL_RGBA, GL11.GL_FLOAT, readback);
                for (int y = 0; y < h; y++) {
                    for (int x = 0; x < w; x++) {
                        float minimum = Float.POSITIVE_INFINITY, maximum = Float.NEGATIVE_INFINITY;
                        for (int vy = y * side; vy <= Math.min((y + 1) * side, height - 1); vy++) {
                            for (int vx = x * side; vx <= Math.min((x + 1) * side, width - 1); vx++) {
                                float v = vertices[(vy * width + vx) * 4]; minimum = Math.min(minimum, v); maximum = Math.max(maximum, v);
                            }
                        }
                        int at = (y * w + x) * 4;
                        float low = readback.get(at), high = readback.get(at + 1);
                        require(Float.isFinite(low) && Float.isFinite(high) && low <= minimum && high >= maximum
                                        && minimum - low < .1 && high - maximum < .1,
                                "GPU hierarchy does not enclose independently enumerated vertices at mip " + level + " cell " + x + "/" + y);
                        require(readback.get(at + 2) == 0 && readback.get(at + 3) == 0, "Unexpected derived material channels");
                        verifiedNodes++;
                    }
                }
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Bounds upload oracle left a GL error");
        } finally {
            if (texture != 0) { TextureUtil.releaseTextureId(texture); }
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, oldUnpackBuffer); GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, oldPackBuffer);
            restore(unpack, previousUnpack); restore(pack, previousPack);
            if (buffer != 0) { GL15.glDeleteBuffers(buffer); }
            MemoryUtil.memFree(readback);
        }
        return "Bounds GPU upload: bit-identical mip0; " + verifiedNodes
                + " min/max nodes independently enumerated; original filters; unusual unpack/PBO restoration PASS\n";
    }

    private static int[] snapshot(int[] names) {
        int[] result = new int[names.length];
        for (int i = 0; i < names.length; i++) { result[i] = GL11.glGetInteger(names[i]); }
        return result;
    }
    private static void restore(int[] names, int[] values) {
        for (int i = 0; i < names.length; i++) { GL11.glPixelStorei(names[i], values[i]); }
    }
    private static void require(boolean value, String message) { if (!value) { throw new IllegalStateException(message); } }
}
