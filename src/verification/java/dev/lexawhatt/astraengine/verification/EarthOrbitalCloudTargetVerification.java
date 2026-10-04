package dev.lexawhatt.astraengine.verification;

import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

/** Actual owned attachment allocation/disposal under a foreign short unpack PBO and unusual unpack layout. */
final class EarthOrbitalCloudTargetVerification {
    private EarthOrbitalCloudTargetVerification() { }

    static String verify() throws Exception {
        Class<?> type = Class.forName("dev.lexawhatt.astraengine.client.render.EarthCloudTarget");
        Constructor<?> constructor = type.getDeclaredConstructor(int.class, int.class); constructor.setAccessible(true);
        int previousBuffer = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int[] names = {GL11.GL_UNPACK_ALIGNMENT, GL11.GL_UNPACK_ROW_LENGTH, GL11.GL_UNPACK_SKIP_ROWS,
                GL11.GL_UNPACK_SKIP_PIXELS, GL12.GL_UNPACK_IMAGE_HEIGHT, GL12.GL_UNPACK_SKIP_IMAGES};
        int[] before = new int[names.length];
        for (int i = 0; i < names.length; i++) { before[i] = GL11.glGetInteger(names[i]); }
        int[] dirty = {8, 37, 3, 5, 41, 2};
        int buffer = GL15.glGenBuffers();
        try (var state = new FullscreenPass(12)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, buffer);
            GL15.glBufferData(GL21.GL_PIXEL_UNPACK_BUFFER, 4, GL15.GL_STATIC_DRAW);
            for (int i = 0; i < names.length; i++) { GL11.glPixelStorei(names[i], dirty[i]); }
            for (int[] size : new int[][] {{7, 5}, {13, 9}}) {
                Object target = constructor.newInstance(size[0], size[1]);
                int color = integer(target, "color"), depth = integer(target, "depth");
                try {
                    require(GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING) == buffer, "Cloud allocation stole host unpack buffer");
                    for (int i = 0; i < names.length; i++) {
                        require(GL11.glGetInteger(names[i]) == dirty[i], "Cloud allocation changed host unpack layout");
                    }
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, color);
                    require(GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT) == GL30.GL_RGBA16F,
                            "Cloud color is not a linear RGBA16F attachment");
                    GL11.glBindTexture(GL11.GL_TEXTURE_2D, depth);
                    require(GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT) == GL30.GL_DEPTH_COMPONENT32F,
                            "Cloud endpoint is not a 32-bit float depth attachment");
                    require(GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER) == GL30.GL_FRAMEBUFFER_COMPLETE,
                            "Cloud target is incomplete");
                    require(GL11.glGetError() == GL11.GL_NO_ERROR, "Cloud allocation inherited a short foreign PBO");
                } finally { ((AutoCloseable) target).close(); }
                require(!GL11.glIsTexture(color) && !GL11.glIsTexture(depth), "Cloud close retained owned textures");
                ((AutoCloseable) target).close();
                require(integer(target, "color") == 0 && integer(target, "depth") == 0 && integer(target, "framebuffer") == 0,
                        "Repeated cloud close retained resource handles");
            }
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, previousBuffer);
            for (int i = 0; i < names.length; i++) { GL11.glPixelStorei(names[i], before[i]); }
            GL15.glDeleteBuffers(buffer);
        }
        return "cloudTargetGPU oddSizes=7x5,13x9 color=RGBA16F depth=DEPTH32F dirtyShortUnpackPbo/restoration/repeatedClose PASS\n";
    }

    private static int integer(Object target, String name) throws ReflectiveOperationException {
        Field field = target.getClass().getDeclaredField(name); field.setAccessible(true); return field.getInt(target);
    }
    private static void require(boolean condition, String message) { if (!condition) { throw new IllegalStateException(message); } }
}
