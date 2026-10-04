package dev.lexawhatt.astraengine.client.render;

import com.mojang.blaze3d.platform.TextureUtil;
import com.mojang.blaze3d.systems.RenderSystem;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;

/** Render-thread owned cloud radiance/transmittance and nominal ray endpoint; never host scene depth. */
final class EarthCloudTarget implements AutoCloseable {
    final int width;
    final int height;
    private int framebuffer;
    private int color;
    private int depth;

    /** Allocation requires an enclosing FullscreenPass and leaves foreign unpack-buffer ownership intact. */
    EarthCloudTarget(int width, int height) { this(width, height, GL30.GL_RGBA16F); }

    /** The source scene uses32F; spatial cloud transport retains its existing16F storage. */
    EarthCloudTarget(int width, int height, int colorFormat) {
        RenderSystem.assertOnRenderThread();
        if (width <= 0 || height <= 0) { throw new IllegalArgumentException("Cloud target size must be positive"); }
        if (colorFormat != GL30.GL_RGBA16F && colorFormat != GL30.GL_RGBA32F) {
            throw new IllegalArgumentException("Cloud color requires linear RGBA16F or RGBA32F");
        }
        this.width = width;
        this.height = height;
        int unpack = GL11.glGetInteger(GL21.GL_PIXEL_UNPACK_BUFFER_BINDING);
        try {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, 0);
            color = allocate(colorFormat, GL11.GL_RGBA);
            depth = allocate(GL30.GL_DEPTH_COMPONENT32F, GL11.GL_DEPTH_COMPONENT);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL14.GL_TEXTURE_COMPARE_MODE, GL11.GL_NONE);
            framebuffer = GL30.glGenFramebuffers();
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_COLOR_ATTACHMENT0,
                    GL11.GL_TEXTURE_2D, color, 0);
            GL30.glFramebufferTexture2D(GL30.GL_FRAMEBUFFER, GL30.GL_DEPTH_ATTACHMENT,
                    GL11.GL_TEXTURE_2D, depth, 0);
            int status = GL30.glCheckFramebufferStatus(GL30.GL_FRAMEBUFFER);
            if (status != GL30.GL_FRAMEBUFFER_COMPLETE) {
                throw new IllegalStateException("Incomplete orbital cloud framebuffer: " + status);
            }
        } catch (RuntimeException failure) {
            close();
            throw failure;
        } finally {
            GL15.glBindBuffer(GL21.GL_PIXEL_UNPACK_BUFFER, unpack);
        }
    }

    private int allocate(int internalFormat, int format) {
        int texture = TextureUtil.generateTextureId();
        try {
            RenderSystem.bindTexture(texture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, internalFormat, width, height, 0,
                    format, GL11.GL_FLOAT, 0L);
            if (GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH) != width) {
                throw new IllegalStateException("Could not allocate orbital cloud attachment");
            }
            return texture;
        } catch (RuntimeException failure) {
            TextureUtil.releaseTextureId(texture);
            throw failure;
        }
    }

    void bind() {
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        RenderSystem.viewport(0, 0, width, height);
    }

    int color() { return color; }
    int depth() { return depth; }

    @Override public void close() {
        RenderSystem.assertOnRenderThread();
        if (framebuffer != 0) { GL30.glDeleteFramebuffers(framebuffer); framebuffer = 0; }
        if (color != 0) { TextureUtil.releaseTextureId(color); color = 0; }
        if (depth != 0) { TextureUtil.releaseTextureId(depth); depth = 0; }
    }
}
