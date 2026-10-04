package dev.lexawhatt.astraengine.client.render;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.systems.RenderSystem;
import dev.lexawhatt.astraengine.AstraEngine;
import java.io.IOException;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterShadersEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.opengl.GL30;

/**
 * Render-thread orbital camera meter. A bounded GPU reduction and two one-pixel histories
 * adapt one multiplier for the entire HDR scene; no GPU readback or simulation state is involved.
 * Radiance is renderer-relative, not a calibrated photographic luminance measurement.
 */
public final class CelestialExposure implements AutoCloseable {
    private final RenderOptions frameOptions;
    private HdrColorTarget backdrop;
    private HdrColorTarget foreground;
    private float foregroundOpacity;
    private int frameState;
    private boolean frameOpen;
    private boolean frameRejected;
    private ShaderInstance meter;
    private ShaderInstance adapt;
    private HdrColorTarget[] levels = new HdrColorTarget[0];
    private HdrColorTarget[] history = new HdrColorTarget[0];
    private int previous;
    private int sourceWidth;
    private int sourceHeight;
    private long lastFrame;
    private boolean initialized;
    private boolean allocationFailed;

    /** Creates an immediate single-scene meter for an independently owned celestial renderer. */
    public CelestialExposure() { frameOptions = null; }

    /**
     * Creates the shared client camera. The client entry point owns its shader registration,
     * frame events and disposal; renderers borrow it and never advance it independently.
     */
    public CelestialExposure(RenderOptions options) {
        if (options == null) { throw new IllegalArgumentException("Shared camera requires render options"); }
        frameOptions = options;
    }

    /** Starts one host frame, retaining a single gain for every celestial composition in that frame. */
    public void beginFrame(RenderFrameEvent.Pre event) {
        RenderSystem.assertOnRenderThread();
        if (frameOptions == null) { return; }
        if (!frameOptions.autoExposure()) { close(); }
        backdrop = null;
        foreground = null;
        foregroundOpacity = 1;
        frameRejected = false;
        frameOpen = true;
        frameState = initialized ? history[previous].texture() : 0;
    }

    /** Measures submitted celestial radiance once, preparing the next frame's camera response. */
    public void endFrame(RenderFrameEvent.Post event) {
        RenderSystem.assertOnRenderThread();
        if (!frameOpen) { return; }
        try {
            if (!frameRejected && backdrop != null && frameOptions.autoExposure()) {
                HdrColorTarget source = foreground == null ? backdrop : foreground;
                HdrColorTarget background = foreground == null ? null : backdrop;
                float opacity = foreground == null ? 1 : foregroundOpacity;
                try (var saved = new FullscreenPass(2); var masks = new CelestialBloomPipeline.ColorState()) {
                    render(source, background, opacity);
                }
            } else { lastFrame = 0; }
        } finally {
            backdrop = null;
            foreground = null;
            frameOpen = false;
        }
    }

    /** Current frame's locked camera gain; zero means fixed exposure, including the first reset frame. */
    int frameTexture() { return frameOpen && frameOptions != null && frameOptions.autoExposure() ? frameState : 0; }

    /** Borrows existing scene storage only until endFrame; no new full-frame blend target is needed. */
    int submit(HdrColorTarget source, float opacity) {
        if (!frameOpen || !frameOptions.autoExposure()) { return 0; }
        if (frameRejected) { return frameState; }
        if (opacity <= 0) { return frameState; }
        if (backdrop == null || opacity >= 1) {
            backdrop = source;
            foreground = null;
            foregroundOpacity = 1;
        } else if (foreground == null && backdrop.width == source.width && backdrop.height == source.height) {
            foreground = source;
            foregroundOpacity = opacity;
        } else {
            // The production path has at most a ground sky followed by its orbital transition.
            // Retain this frame's gain if an unexpected extra pass cannot be measured faithfully.
            frameRejected = true;
            backdrop = null;
            foreground = null;
        }
        return frameState;
    }

    /** A pipeline releases only its own targets; invalid borrowed inputs cannot survive disposal. */
    void retire(HdrColorTarget source) {
        if (source != null && (backdrop == source || foreground == source)) {
            backdrop = null;
            foreground = null;
            frameRejected = true;
        }
    }

    /** Registers the two Minecraft-owned programs once and retires private camera history on reload. */
    public void registerShaders(RegisterShadersEvent event) {
        close();
        allocationFailed = false;
        meter = null;
        adapt = null;
        try {
            event.registerShader(load(event, "meter"), shader -> meter = shader);
            event.registerShader(load(event, "adapt"), shader -> adapt = shader);
        } catch (IOException failure) {
            AstraEngine.LOGGER.error("Could not load celestial exposure programs; using fixed exposure", failure);
        }
    }

    private static ShaderInstance load(RegisterShadersEvent event, String suffix) throws IOException {
        return new ShaderInstance(event.getResourceProvider(), ResourceLocation.fromNamespaceAndPath(
                AstraEngine.MOD_ID, "cosmos_exposure_" + suffix), DefaultVertexFormat.POSITION);
    }

    /** Called inside the parent's saved fullscreen state. Zero denotes fixed-exposure fallback. */
    int render(HdrColorTarget scene) { return render(scene, null, 1); }

    private int render(HdrColorTarget scene, HdrColorTarget background, float opacity) {
        if (meter == null || adapt == null || allocationFailed) { return 0; }
        if (sourceWidth != scene.width || sourceHeight != scene.height) { close(); }
        if (levels.length == 0) {
            try {
                int width = scene.width, height = scene.height, count = 0;
                do {
                    width = Math.ceilDiv(width, 4); height = Math.ceilDiv(height, 4); count++;
                } while (width > 1 || height > 1);
                levels = new HdrColorTarget[count];
                history = new HdrColorTarget[2];
                width = scene.width; height = scene.height;
                for (int i = 0; i < levels.length; i++) {
                    width = Math.ceilDiv(width, 4); height = Math.ceilDiv(height, 4);
                    levels[i] = new HdrColorTarget(width, height, GL30.GL_RGBA32F);
                }
                history[0] = new HdrColorTarget(1, 1, GL30.GL_RGBA32F);
                history[1] = new HdrColorTarget(1, 1, GL30.GL_RGBA32F);
                sourceWidth = scene.width; sourceHeight = scene.height;
            } catch (IllegalStateException failure) {
                close();
                allocationFailed = true;
                AstraEngine.LOGGER.error("Could not allocate orbital exposure meter; using fixed exposure until reload", failure);
                return 0;
            }
        }
        HdrColorTarget input = scene;
        for (int i = 0; i < levels.length; i++) {
            var target = levels[i];
            target.bind();
            meter.setSampler("Source", input.texture());
            meter.setSampler("Backdrop", i == 0 && background != null ? background.texture() : input.texture());
            meter.safeGetUniform("SourceBlend").set(i == 0 && background != null ? opacity : 1);
            meter.safeGetUniform("Extract").set(i == 0 ? 1 : 0);
            FullscreenPass.draw(meter);
            input = target;
        }
        long now = System.nanoTime();
        // Slow active frames retain wall-clock adaptation; a bounded suspension
        // cannot inject an arbitrarily long interval when the camera resumes.
        boolean paused = Minecraft.getInstance().isPaused();
        float seconds = initialized && lastFrame != 0 && !paused
                ? (float) Math.clamp((now - lastFrame) * 1e-9, 0, 1) : 0;
        int next = 1 - previous;
        history[next].bind();
        adapt.setSampler("Meter", input.texture());
        adapt.setSampler("Previous", history[previous].texture());
        adapt.safeGetUniform("Initialized").set(initialized ? 1 : 0);
        adapt.safeGetUniform("FrameSeconds").set(seconds);
        FullscreenPass.draw(adapt);
        previous = next;
        initialized = true;
        // Paused presentation cannot contribute elapsed time to the first resumed
        // sample, even if the window stopped drawing between those two frames.
        lastFrame = paused ? 0 : now;
        return history[previous].texture();
    }

    /** Disconnect, reload, resize and disabling the meter discard owned history and textures. */
    @Override
    public void close() {
        for (var target : levels) { if (target != null) { target.close(); } }
        for (var target : history) { if (target != null) { target.close(); } }
        levels = new HdrColorTarget[0];
        history = new HdrColorTarget[0];
        initialized = false;
        lastFrame = 0;
        previous = 0;
        sourceWidth = 0; sourceHeight = 0;
        backdrop = null;
        foreground = null;
        frameState = 0;
        frameOpen = false;
    }
}
