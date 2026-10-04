package dev.lexawhatt.astraengine.verification;

import com.google.gson.JsonParser;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import dev.lexawhatt.astraengine.client.render.CosmosRenderer;
import dev.lexawhatt.astraengine.client.render.FullscreenPass;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL21;
import org.lwjgl.opengl.GL30;
import org.lwjgl.system.MemoryUtil;

/** Current-source mapped-hit oracle and same-frame linear color/cloud comparison. No retained previous-frame inputs. */
final class EarthEndpointVerification implements AutoCloseable {
    private static final float CLOUD_RGB_GATE = .03f;
    private static final float CLOUD_TRANSMISSION_GATE = .005f;

    enum Mode {
        PREVIOUS_CLEAR(true, false), CURRENT_CLEAR(true, false),
        DIRECT(true, false), ENDPOINT(true, true), INTERVAL_ENDPOINT(true, true), HALF_ENDPOINT(true, true), CLOUD_REFERENCE(false, true),
        CLOUD_RECONSTRUCTED(false, true), INTERVAL_CLOUD_RECONSTRUCTED(false, true),
        HALF_CLOUD_RECONSTRUCTED(false, true), DEPTH_ORACLE(false, false);
        final boolean timed;
        final boolean endpoint;
        Mode(boolean timed, boolean endpoint) { this.timed = timed; this.endpoint = endpoint; }
    }

    private final ShaderInstance retainedSource;
    private final ShaderInstance depthOracle;
    private final ShaderInstance directCloud;
    private final ShaderInstance reconstructedCloud;
    private final String hashes;
    private final boolean fullResolutionControl, intervalReuseControl;
    private final ShaderInstance intervalTransport;
    private boolean intervalExact = true;
    private int intervalComparisons;
    private final EndpointPassTiming timing;
    private final java.util.List<ShaderInstance> ownedPrograms = new java.util.ArrayList<>();
    private final ShaderInstance fullTransport, fullResolve, halfTransport, halfResolve, halfCloud;
    private boolean measuring;
    private Object registeredFull, registeredHealthy, registeredTransport, registeredResolve;
    private boolean epochRecorded;
    private CosmosRenderer renderer;
    private ShaderInstance extracted;
    private Mode mode;
    private boolean closed;
    private float[] directScene, endpointScene, endpointDepth, cloudReference;
    private final Map<Mode, float[]> firstImages = new java.util.EnumMap<>(Mode.class);
    private final Map<String, CloudComparison> cloudComparisons = new LinkedHashMap<>();

    EarthEndpointVerification() throws IOException { this(false); }

    EarthEndpointVerification(boolean fullResolutionControl) throws IOException { this(fullResolutionControl, false); }

    EarthEndpointVerification(boolean fullResolutionControl, boolean intervalReuseControl) throws IOException {
        require(!intervalReuseControl || fullResolutionControl, "Interval control requires the full endpoint path");
        this.fullResolutionControl = fullResolutionControl;
        this.intervalReuseControl = intervalReuseControl;
        timing = fullResolutionControl ? new EndpointPassTiming() : null;
        var programs = programs(fullResolutionControl, intervalReuseControl);
        hashes = programs.hashes;
        try {
            retainedSource = own(timing == null ? load(programs.provider, "endpoint_retained_source")
                    : timing.shader(programs.provider, "endpoint_retained_source", EndpointPassTiming.Pass.BASE));
            depthOracle = own(load(programs.provider, "endpoint_depth_oracle"));
            directCloud = own(load(programs.provider, "endpoint_direct_cloud"));
            reconstructedCloud = own(load(programs.provider, "endpoint_reconstructed_cloud"));
            fullTransport = timing == null ? null : own(timing.shader(programs.provider,
                    "endpoint_full_timed_transport", EndpointPassTiming.Pass.CLOUD));
            fullResolve = timing == null ? null : own(timing.shader(programs.provider,
                    "endpoint_full_timed_resolve", EndpointPassTiming.Pass.RESOLVE));
            intervalTransport = !intervalReuseControl ? null : own(timing.shader(programs.intervalProvider,
                    "endpoint_interval_timed_transport", EndpointPassTiming.Pass.CLOUD));
            halfTransport = timing == null || intervalReuseControl ? null : own(timing.shader(programs.provider,
                    "endpoint_half_timed_transport", EndpointPassTiming.Pass.CLOUD));
            halfResolve = timing == null || intervalReuseControl ? null : own(timing.shader(programs.provider,
                    "endpoint_half_timed_resolve", EndpointPassTiming.Pass.RESOLVE));
            halfCloud = timing == null || intervalReuseControl ? null : own(load(programs.provider, "endpoint_half_cloud"));
        } catch (IOException | RuntimeException failure) {
            for (ShaderInstance shader : ownedPrograms) { shader.close(); }
            if (timing != null) { timing.close(); }
            throw failure;
        }
    }

    private ShaderInstance own(ShaderInstance shader) { ownedPrograms.add(shader); return shader; }
    void measuring(boolean value) { measuring = value; }
    void resetTiming() { if (timing != null) { timing.reset(); } }
    String timingReport(Path directory, String name) throws IOException {
        return timing == null ? "" : timing.report(directory, name, measuredMode(mode));
    }
    private boolean measuredMode(Mode value) {
        return fullResolutionControl && (value == Mode.CURRENT_CLEAR || value == Mode.ENDPOINT
                || value == Mode.INTERVAL_ENDPOINT || value == Mode.HALF_ENDPOINT);
    }
    private static boolean halfMode(Mode value) {
        return value == Mode.HALF_ENDPOINT || value == Mode.HALF_CLOUD_RECONSTRUCTED;
    }

    private static ShaderInstance load(ResourceProvider provider, String name) throws IOException {
        return new ShaderInstance(provider, id(name), DefaultVertexFormat.POSITION);
    }

    String sourceHashes() { return hashes; }
    ShaderInstance extractedShader() { return extracted; }
    String cloudQualitySummary(int expectedPoses) {
        require(fullResolutionControl, "Aggregate cloud quality is only defined for the full/half control");
        var report = new StringBuilder();
        Mode secondVariant = intervalReuseControl ? Mode.INTERVAL_CLOUD_RECONSTRUCTED : Mode.HALF_CLOUD_RECONSTRUCTED;
        for (Mode variant : new Mode[] {Mode.CLOUD_RECONSTRUCTED, secondVariant}) {
            long count = cloudComparisons.values().stream().filter(value -> value.mode() == variant).count();
            long failures = cloudComparisons.values().stream()
                    .filter(value -> value.mode() == variant && !value.accepted()).count();
            require(count == expectedPoses, "Incomplete cloud quality matrix for " + variant);
            report.append("cloudQualitySummary variant=").append(variant)
                    .append(" comparisons=").append(count).append(" failures=").append(failures)
                    .append(" status=").append(failures == 0 ? "PASS" : "FAIL").append('\n');
        }
        if (intervalReuseControl) {
            require(intervalComparisons == expectedPoses, "Incomplete interval reuse exact comparison");
            report.append("intervalExactSummary comparisons=").append(intervalComparisons)
                    .append(" status=").append(intervalExact ? "PASS" : "FAIL").append('\n');
        }
        cloudComparisons.forEach((name, value) -> {
            if (!value.accepted()) { report.append(value.report(name)); }
        });
        return report.toString();
    }

    boolean cloudQualityAccepted() {
        return !cloudComparisons.isEmpty() && cloudComparisons.values().stream().allMatch(CloudComparison::accepted)
                && (!intervalReuseControl || intervalExact);
    }

    void resetPose() {
        directScene = null; endpointScene = null; endpointDepth = null; cloudReference = null;
        firstImages.clear();
    }

    void render(CosmosRenderer owner, Mode requested, Runnable draw) throws ReflectiveOperationException {
        require(!closed, "Endpoint diagnostic is closed");
        require(dev.lexawhatt.astraengine.client.solar.SolarVisual.HEALTHY.equals(field(owner, "solar")),
                "Retained canonical/quiet source oracle requires the frozen healthy source");
        renderer = owner; mode = requested;
        Object endpoint = field(owner, "endpointClouds"), legacy = field(owner, "orbitalClouds");
        Field sourceField = declared(CosmosRenderer.class, "shader");
        Field legacyShader = declared(legacy.getClass(), "shader");
        Field transportField = declared(endpoint.getClass(), "transport");
        Field resolveField = declared(endpoint.getClass(), "resolve");
        Object source = sourceField.get(owner), oldLegacy = legacyShader.get(legacy);
        Object transport = transportField.get(endpoint), resolve = resolveField.get(endpoint);
        require(transport != null && resolve != null, "Endpoint programs are unavailable");
        if (fullResolutionControl) { verifyRegisteredEpoch(owner, transport, resolve); }
        Object options = field(owner, "options");
        Field coverField = declared(options.getClass(), "cloudCover");
        Object previousCover = coverField.get(options);
        boolean timingComplete = false;
        if (timing != null) { timing.beginFrame(measuring && measuredMode(requested), requested.endpoint); }
        try {
            if (fullResolutionControl && requested.endpoint) {
                ensureCloudResolution(endpoint, halfMode(requested));
                sourceField.set(owner, retainedSource);
                boolean candidate = requested == Mode.INTERVAL_ENDPOINT || requested == Mode.INTERVAL_CLOUD_RECONSTRUCTED;
                require(!candidate || intervalTransport != null, "Interval candidate program is unavailable");
                transportField.set(endpoint, candidate ? intervalTransport : halfMode(requested) ? halfTransport : fullTransport);
                resolveField.set(endpoint, halfMode(requested) ? halfResolve : fullResolve);
            }
            if (requested == Mode.PREVIOUS_CLEAR || requested == Mode.CURRENT_CLEAR) { coverField.setFloat(options, 0); }
            legacyShader.set(legacy, null);
            if (!requested.endpoint) { transportField.set(endpoint, null); }
            if (requested == Mode.DEPTH_ORACLE) { sourceField.set(owner, depthOracle); }
            if ((!fullResolutionControl && requested == Mode.PREVIOUS_CLEAR)
                    || (fullResolutionControl && requested == Mode.CURRENT_CLEAR)) {
                sourceField.set(owner, retainedSource);
            }
            if (requested == Mode.CLOUD_REFERENCE) { resolveField.set(endpoint, directCloud); }
            if (requested == Mode.CLOUD_RECONSTRUCTED || requested == Mode.INTERVAL_CLOUD_RECONSTRUCTED) {
                resolveField.set(endpoint, reconstructedCloud);
            }
            if (requested == Mode.HALF_CLOUD_RECONSTRUCTED) { resolveField.set(endpoint, halfCloud); }
            draw.run();
            if (timing != null) { timing.endFrame(); }
            timingComplete = true;
            extracted = (ShaderInstance) sourceField.get(owner);
            require(extracted.getUniform("EarthEndpointCapture") == null
                    || extracted.getUniform("EarthEndpointCapture").getIntBuffer().get(0) == 0,
                    "Capture flag escaped its synchronous scene draw");
        } finally {
            if (timing != null && !timingComplete) { timing.abortFrame(); }
            coverField.set(options, previousCover);
            try { sourceField.set(owner, source); }
            finally {
                try { legacyShader.set(legacy, oldLegacy); }
                finally {
                    try { transportField.set(endpoint, transport); }
                    finally { resolveField.set(endpoint, resolve); }
                }
            }
        }
    }

    private void verifyRegisteredEpoch(CosmosRenderer owner, Object transport, Object resolve)
            throws ReflectiveOperationException {
        Object full = field(owner, "fullShader"), healthy = field(owner, "healthyShader");
        require(full != null && healthy != null, "Endpoint control requires registered source programs");
        Object selected = field(owner, "shader");
        require(selected == full || selected == healthy, "Another diagnostic borrowed the endpoint source program");
        if (!epochRecorded) {
            registeredFull = full; registeredHealthy = healthy;
            registeredTransport = transport; registeredResolve = resolve;
            epochRecorded = true;
        } else {
            require(registeredFull == full && registeredHealthy == healthy
                    && registeredTransport == transport && registeredResolve == resolve,
                    "Resource reload changed the frozen endpoint source programs");
        }
    }

    private void ensureCloudResolution(Object pass, boolean half) throws ReflectiveOperationException {
        int width = Minecraft.getInstance().getWindow().getWidth();
        int height = Minecraft.getInstance().getWindow().getHeight();
        int cloudWidth = half ? Math.max(1, (width + 1) / 2) : width;
        int cloudHeight = half ? Math.max(1, (height + 1) / 2) : height;
        Field baseField = declared(pass.getClass(), "base"), cloudField = declared(pass.getClass(), "clouds");
        Object base = baseField.get(pass), cloud = cloudField.get(pass);
        boolean replaceBase = base == null || (int) field(base, "width") != width || (int) field(base, "height") != height;
        boolean replaceCloud = replaceBase || cloud == null || (int) field(cloud, "width") != cloudWidth
                || (int) field(cloud, "height") != cloudHeight;
        if (!replaceCloud) { return; }
        require(!measuring, "Endpoint attachment allocation entered a measured window");
        Class<?> target = Class.forName("dev.lexawhatt.astraengine.client.render.EarthCloudTarget");
        var constructor = target.getDeclaredConstructor(int.class, int.class, int.class);
        constructor.setAccessible(true);
        try (var saved = new FullscreenPass(12)) {
            if (replaceBase) {
                invoke(pass, "retireTargets");
                baseField.set(pass, constructor.newInstance(width, height, GL30.GL_RGBA32F));
            } else if (cloud != null) {
                invoke(cloud, "close");
                cloudField.set(pass, null);
            }
            cloudField.set(pass, constructor.newInstance(cloudWidth, cloudHeight, GL30.GL_RGBA16F));
        }
    }

    private static void invoke(Object owner, String method) throws ReflectiveOperationException {
        var call = owner.getClass().getDeclaredMethod(method); call.setAccessible(true); call.invoke(owner);
    }

    boolean ready() throws ReflectiveOperationException {
        if (renderer == null || extracted == null) { return false; }
        if (!mode.endpoint) { return true; }
        Object pass = field(renderer, "endpointClouds");
        return field(pass, "base") != null && field(pass, "clouds") != null;
    }

    String capture(Path directory, String name) throws Exception {
        var report = new StringBuilder();
        Object bloom = field(renderer, "bloom"), scene = field(bloom, "scene");
        require(scene != null, "Endpoint comparison requires actual HDR scene");
        int width = (int) field(scene, "width"), height = (int) field(scene, "height");
        float[] actual = readTexture((int) field(scene, "texture"), width, height, GL11.GL_RGBA, 4);
        float[] previous = firstImages.putIfAbsent(mode, actual);
        if (previous != null) {
            require(Arrays.equals(previous, actual), "Forward/reverse linear scene changed for " + name);
            report.append(name).append(" reverseLinearExact=true\n");
        }
        try {
            for (float value : actual) { require(Float.isFinite(value), "Nonfinite current linear image"); }
            if (mode == Mode.CURRENT_CLEAR) {
                float[] old = firstImages.get(Mode.PREVIOUS_CLEAR);
                report.append(compareScene(name, old, actual));
                for (int i = 0; i < actual.length; i++) {
                    require(Math.abs(actual[i] - old[i]) <= 0.000001f + 0.00001f * Math.max(Math.abs(actual[i]), Math.abs(old[i])),
                            "Depth-output declaration changed the ordinary clear scene beyond float rounding");
                }
            }
            if (mode == Mode.DIRECT) { directScene = actual; }
            if (mode == Mode.ENDPOINT || mode == Mode.INTERVAL_ENDPOINT || mode == Mode.HALF_ENDPOINT) {
                endpointScene = actual;
                Object pass = field(renderer, "endpointClouds");
                Object base = field(pass, "base"), clouds = field(pass, "clouds");
                endpointDepth = readTexture((int) field(base, "depth"), width, height, GL11.GL_DEPTH_COMPONENT, 1);
                int cw = (int) field(clouds, "width"), ch = (int) field(clouds, "height");
                float[] sampled = readTexture((int) field(clouds, "depth"), cw, ch, GL11.GL_DEPTH_COMPONENT, 1);
                // Retain the actual attachments, not reconstructed full-resolution proxies, for failed-gate analysis.
                writeFloats(directory.resolve(name + "-endpoint-depth.r32f.gz"), endpointDepth);
                boolean fullCloud = fullResolutionControl && !halfMode(mode);
                require(!fullCloud || (cw == width && ch == height),
                        "Full-resolution control is not using a full-pixel cloud attachment");
                require(fullCloud || (cw == (width + 1) / 2 && ch == (height + 1) / 2),
                        "Half-resolution control is not using corresponding half-size attachments");
                String scaleName = fullCloud ? "full" : "half";
                writeFloats(directory.resolve(name + "-" + scaleName + "-depth.r32f.gz"), sampled);
                writeFloats(directory.resolve(name + "-" + scaleName + "-cloud.rgba32f.gz"),
                        readTexture((int) field(clouds, "color"), cw, ch, GL11.GL_RGBA, 4));
                report.append(name).append(" retainedCloudAttachments=").append(cw).append('x').append(ch)
                        .append(" sampling=").append(scaleName).append('\n');
                int sampleStride = fullCloud ? 1 : 2;
                for (int y = 0; y < ch; y++) {
                    for (int x = 0; x < cw; x++) {
                        float expected = endpointDepth[Math.min(height - 1, y * sampleStride) * width + Math.min(width - 1, x * sampleStride)];
                        require(Float.floatToRawIntBits(expected) == Float.floatToRawIntBits(sampled[y * cw + x]),
                                "Cloud endpoint is not the corresponding current full-pixel endpoint");
                    }
                }
                report.append(name).append(" anchoredDepthExactPixels=").append(sampled.length).append('\n');
                report.append(compareScene(name, directScene, endpointScene));
            }
            if (mode == Mode.CLOUD_REFERENCE) { cloudReference = actual; }
            if (mode == Mode.CLOUD_RECONSTRUCTED || mode == Mode.INTERVAL_CLOUD_RECONSTRUCTED
                    || mode == Mode.HALF_CLOUD_RECONSTRUCTED) {
                require(cloudReference != null && cloudReference.length == actual.length,
                        "Missing same-frame direct cloud reference");
                float[] relative = new float[actual.length / 4], transmission = new float[relative.length];
                int rgbFailures = 0, transmissionFailures = 0;
                for (int i = 0; i < relative.length; i++) {
                    float denominator = Math.max(.05f, Math.max(cloudReference[i * 4],
                            Math.max(cloudReference[i * 4 + 1], cloudReference[i * 4 + 2])));
                    for (int c = 0; c < 3; c++) {
                        relative[i] = Math.max(relative[i], Math.abs(actual[i * 4 + c] - cloudReference[i * 4 + c]) / denominator);
                    }
                    transmission[i] = Math.abs(actual[i * 4 + 3] - cloudReference[i * 4 + 3]);
                    require(Float.isFinite(relative[i]) && Float.isFinite(transmission[i]),
                            "Nonfinite cloud comparison error");
                    if (relative[i] > CLOUD_RGB_GATE) { rgbFailures++; }
                    if (transmission[i] > CLOUD_TRANSMISSION_GATE) { transmissionFailures++; }
                }
                report.append(distribution(name, "cloudRgbRelativeFloor.05", relative));
                report.append(distribution(name, "cloudTransmissionAbs", transmission));
                var comparison = new CloudComparison(mode, max(relative), max(transmission),
                        rgbFailures, transmissionFailures);
                report.append(comparison.report(name));
                if (mode == Mode.INTERVAL_CLOUD_RECONSTRUCTED) {
                    float[] baseline = firstImages.get(Mode.CLOUD_RECONSTRUCTED);
                    require(baseline != null && baseline.length == actual.length, "Missing original FULL cloud image");
                    int changed = 0; float rgbMaximum = 0, transmissionMaximum = 0;
                    for (int i = 0; i < actual.length; i++) {
                        float error = Math.abs(actual[i] - baseline[i]);
                        require(Float.isFinite(error), "Nonfinite interval reuse comparison");
                        if (Float.floatToRawIntBits(actual[i]) != Float.floatToRawIntBits(baseline[i])) { changed++; }
                        if (i % 4 == 3) { transmissionMaximum = Math.max(transmissionMaximum, error); }
                        else { rgbMaximum = Math.max(rgbMaximum, error); }
                    }
                    intervalComparisons++; intervalExact &= changed == 0;
                    report.append(name).append(" intervalExactCloud status=").append(changed == 0 ? "PASS" : "FAIL")
                            .append(" changedChannels=").append(changed).append(" rgbAbsMax=").append(rgbMaximum)
                            .append(" transmissionAbsMax=").append(transmissionMaximum).append('\n');
                }
                if (fullResolutionControl) {
                    require(cloudComparisons.size() < 6 && cloudComparisons.putIfAbsent(name, comparison) == null,
                            "Unexpected repeated or excessive cloud comparison");
                }
                // Only finite RGB/T quality failures are deferred in the full/half control. All other
                // invariants and the historical phase still fail immediately; final acceptance is mandatory.
                require(fullResolutionControl || comparison.accepted(),
                        "Endpoint spatial cloud reconstruction exceeds RGB3% or T.005 gate");
            }
            if (mode == Mode.DEPTH_ORACLE) {
                require(endpointDepth != null, "Missing captured actual endpoint");
                float radius = actual[3];
                require(radius > 6000 && radius < 6500, "Depth oracle did not retain actual Earth radius");
                float[] errors = new float[endpointDepth.length];
                long hits = 0, sky = 0;
                for (int i = 0; i < endpointDepth.length; i++) {
                    float distance = actual[i * 4], encoded = endpointDepth[i];
                    if (actual[i * 4 + 1] > .5f) {
                        hits++;
                        require(encoded > 0 && encoded < 1, "Captured endpoint lost an actual mapped hit");
                        float decoded = radius * encoded / (1 - encoded);
                        errors[i] = Math.abs(decoded - distance);
                        require(errors[i] <= .00001f + 0.000002f * Math.max(distance, decoded),
                                "Captured endpoint differs from retained post-mappedEarthHit distance");
                    } else {
                        sky++;
                        require(encoded == 1, "Captured endpoint converted actual sky to terrain");
                    }
                }
                report.append(distribution(name, "endpointKmError", errors));
                report.append(name).append(" originalMappedHits=").append(hits).append(" originalSky=").append(sky).append('\n');
                require(hits > 0 && sky > 0, "Depth oracle did not cover both mapped terrain and sky");
            }
            require(GL11.glGetError() == GL11.GL_NO_ERROR, "Endpoint capture left GL error");
            return report.toString();
        } finally {
            // A failed numerical gate retains its available distribution and full linear output.
            Files.writeString(directory.resolve(name + "-linear-report.txt"), report);
            writeFloats(directory.resolve(name + "-linear.rgba32f.gz"), actual);
        }
    }

    private record CloudComparison(Mode mode, float rgbMaximum, float transmissionMaximum,
                                   int rgbFailures, int transmissionFailures) {
        boolean accepted() { return rgbMaximum <= CLOUD_RGB_GATE && transmissionMaximum <= CLOUD_TRANSMISSION_GATE; }

        String report(String name) {
            return name + " cloudQuality variant=" + mode + " status=" + (accepted() ? "PASS" : "FAIL")
                    + " rgbGate=" + CLOUD_RGB_GATE + " rgbMax=" + rgbMaximum + " rgbFailedPixels=" + rgbFailures
                    + " transmissionGate=" + CLOUD_TRANSMISSION_GATE + " transmissionMax=" + transmissionMaximum
                    + " transmissionFailedPixels=" + transmissionFailures + "\n";
        }
    }

    private static String compareScene(String name, float[] expected, float[] actual) {
        require(expected != null && expected.length == actual.length, "Missing same-pose direct scene");
        float[] errors = new float[actual.length / 4];
        for (int i = 0; i < errors.length; i++) {
            for (int c = 0; c < 3; c++) {
                errors[i] = Math.max(errors[i], Math.abs(actual[i * 4 + c] - expected[i * 4 + c]));
            }
            require(Float.floatToRawIntBits(actual[i * 4 + 3]) == Float.floatToRawIntBits(expected[i * 4 + 3]),
                    "Cloud resolve changed original bloom alpha");
        }
        return distribution(name, "sceneRgbAbs", errors) + name + " bloomAlphaExactPixels=" + errors.length + "\n";
    }

    private static String distribution(String name, String metric, float[] data) {
        float[] sorted = data.clone(); Arrays.sort(sorted);
        double sum = 0; for (float value : sorted) { sum += value; }
        return name + " " + metric + " n=" + sorted.length + " mean=" + sum / sorted.length
                + " p95=" + sorted[(int) Math.ceil(sorted.length * .95) - 1]
                + " p99=" + sorted[(int) Math.ceil(sorted.length * .99) - 1] + " max=" + sorted[sorted.length - 1] + "\n";
    }
    private static float max(float[] values) { float max = 0; for (float x : values) { max = Math.max(max, x); } return max; }

    private static float[] readTexture(int texture, int width, int height, int format, int channels) {
        int pack = GL11.glGetInteger(GL21.GL_PIXEL_PACK_BUFFER_BINDING);
        int[] names = {GL11.GL_PACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SKIP_ROWS,
                GL11.GL_PACK_SKIP_PIXELS, GL12.GL_PACK_IMAGE_HEIGHT, GL12.GL_PACK_SKIP_IMAGES,
                GL11.GL_PACK_SWAP_BYTES, GL11.GL_PACK_LSB_FIRST};
        int[] before = new int[names.length];
        for (int i = 0; i < names.length; i++) { before[i] = GL11.glGetInteger(names[i]); }
        FloatBuffer data = MemoryUtil.memAllocFloat(width * height * channels);
        try (var saved = new FullscreenPass(12)) {
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, 0);
            for (int parameter : names) { GL11.glPixelStorei(parameter, parameter == GL11.GL_PACK_ALIGNMENT ? 4 : 0); }
            com.mojang.blaze3d.systems.RenderSystem.activeTexture(org.lwjgl.opengl.GL13.GL_TEXTURE0);
            com.mojang.blaze3d.systems.RenderSystem.bindTexture(texture);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, format, GL11.GL_FLOAT, data);
            float[] result = new float[data.capacity()]; data.get(result);
            return result;
        } finally {
            MemoryUtil.memFree(data);
            GL15.glBindBuffer(GL21.GL_PIXEL_PACK_BUFFER, pack);
            for (int i = 0; i < names.length; i++) { GL11.glPixelStorei(names[i], before[i]); }
        }
    }

    private static void writeFloats(Path path, float[] data) throws IOException {
        java.nio.ByteBuffer bytes = java.nio.ByteBuffer.allocate(65536).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        try (var output = new java.util.zip.GZIPOutputStream(Files.newOutputStream(path,
                java.nio.file.StandardOpenOption.CREATE_NEW), 65536)) {
            for (float value : data) {
                if (bytes.remaining() < 4) { output.write(bytes.array(), 0, bytes.position()); bytes.clear(); }
                bytes.putFloat(value);
            }
            output.write(bytes.array(), 0, bytes.position());
        }
    }

    /** Removes only the declared endpoint changes; every other byte must match the staged base. */
    private static String stripEndpointCapture(String source) {
        source = once(source, "uniform int HdrOutput;\nuniform int EarthEndpointCapture;\nfloat earthEndpointDepth = 0.0;\nuniform vec2 ScreenSize;\n", "uniform int HdrOutput;\nuniform vec2 ScreenSize;\n");
        source = once(source, "#moj_import <astraengine:celestial_display.glsl>\n#moj_import <astraengine:earth_surface_horizon.glsl>\n#moj_import <astraengine:black_hole.glsl>\n", "#moj_import <astraengine:celestial_display.glsl>\n#moj_import <astraengine:black_hole.glsl>\n");
        source = once(source, "                : length(CloudPlanet.xyz) + CloudPlanet.w + CloudLayer.y;\n        bool captureEndpoint = EarthEndpointCapture != 0 && !isnan(limitKm) && !isinf(limitKm)\n                && limitKm > 0.0 && !isnan(hit) && !isinf(hit);\n        if (captureEndpoint) {\n            // Zero is reserved for a pixel that already retained the original direct cloud path.\n            // One is sky. Positive actual hits include relief and observed edits from this exact draw.\n            earthEndpointDepth = hit > 0.0 ? limitKm / (limitKm + CloudPlanet.w) : 1.0;\n        } else {\n            vec3 cloudRay = mappedSurfaceCoordinates(ray, tilt, BodySpin[index], BodyGeography[index]);\n            reconstructedClouds = earthOrbitalCloudLookup(cloudRay, hit > 0.0 ? limitKm : -1.0,\n                    pixelAngle, cloudTransportValue);\n            if (!reconstructedClouds) {\n                cloudTransportValue = earthCloudTransport(CloudPlanet.xyz, cloudRay, limitKm, pixelAngle,\n                        Detail >= 5 ? 32 : Detail >= 4 ? 24 : 16, cloudDistance);\n            }\n        }\n", "                : length(CloudPlanet.xyz) + CloudPlanet.w + CloudLayer.y;\n        vec3 cloudRay = mappedSurfaceCoordinates(ray, tilt, BodySpin[index], BodyGeography[index]);\n        reconstructedClouds = earthOrbitalCloudLookup(cloudRay, hit > 0.0 ? limitKm : -1.0,\n                pixelAngle, cloudTransportValue);\n        if (!reconstructedClouds) {\n            cloudTransportValue = earthCloudTransport(CloudPlanet.xyz, cloudRay, limitKm, pixelAngle,\n                    Detail >= 5 ? 32 : Detail >= 4 ? 24 : 16, cloudDistance);\n        }\n");
        source = once(source, "    #endif\n    if (EarthEndpointCapture == 0 || earthEndpointDepth <= 0.0) {\n        color = earthSurfaceHorizonColor(color, ray, AtmosphereObserver, SurfaceHorizon, SurfaceFog, Exposure,\n                EvolutionIndex >= 0 ? vec4(BodyDirectionRadius[EvolutionIndex].xyz, 1.0) : vec4(0.0));\n    }\n    // Only the private endpoint capture enables depth writes; host sky depth remains untouched.\n    gl_FragDepth = earthEndpointDepth;\n    // Preserve linear radiance until the HDR bloom pipeline performs its single display transform.\n", "    #endif\n    if (SurfaceHorizon.w > 0.5) {\n        float elevation = dot(ray, SurfaceHorizon.xyz);\n        float heightKm = max(0.0, length(AtmosphereObserver.xyz) - AtmosphereObserver.w);\n        float haze = exp(-pow(elevation / 0.035, 2.0) - heightKm / 8.0) * 0.92;\n        float sunlight = EvolutionIndex >= 0 ? dot(ray, BodyDirectionRadius[EvolutionIndex].xyz) : -1.0;\n        haze *= 1.0 - smoothstep(0.9998, 0.99997, sunlight);\n        color = mix(color, celestialRadiance(SurfaceFog) / max(Exposure, 0.1), haze);\n    }\n    // Preserve linear radiance until the HDR bloom pipeline performs its single display transform.\n");
        require(hash(source).equals("10d65d2d185d5b8383c6cfe1e4e918af767c32d9c9c2f8ef0153dd9d7579ce8c"), "Endpoint retained-source anchor changed outside the declared patch");
        return source;
    }

    private static Programs programs(boolean fullResolutionControl, boolean intervalReuseControl) throws IOException {
        var host = Minecraft.getInstance().getResourceManager();
        var overrides = new LinkedHashMap<ResourceLocation, Resource>();
        var hashes = new StringBuilder();
        Resource source = host.getResourceOrThrow(asset("shaders/core/cosmos.fsh"));
        String original = read(source);
        // Historical pre-endpoint hash/gates remain unchanged in the original phase.
        // The new control compares current ordinary direct rendering against a kernel split.
        String retained = fullResolutionControl ? original : stripEndpointCapture(original);
        cloneProgram(host, overrides, "cosmos_healthy", "endpoint_retained_source",
                once(retained, "#version 150", "#version 150\n#define ASTRA_QUIET_SOLAR\n#define ASTRA_CANONICAL_SOL"), hashes);
        String oracle = once(original, "#version 150", "#version 150\n#define ASTRA_QUIET_SOLAR\n#define ASTRA_CANONICAL_SOL\nvec4 endpointOracle = vec4(0.0);");
        oracle = once(oracle, "    float cloudDistance = 0.0;", "    if (canonicalEarth) { endpointOracle = vec4(hit > 0.0 ? hit * (BodyGeography[index].z + BodyGeography[index].y) * 0.001 : -1.0, hit > 0.0 ? 1.0 : 0.0, discCoverage, CloudPlanet.w); }\n    float cloudDistance = 0.0;");
        oracle = once(oracle, "    fragColor = vec4(HdrOutput == 1 ?", "    fragColor = endpointOracle; return;\n    fragColor = vec4(HdrOutput == 1 ?");
        cloneProgram(host, overrides, "cosmos_healthy", "endpoint_depth_oracle", oracle, hashes);
        String resolve = read(host.getResourceOrThrow(asset("shaders/core/earth_endpoint_resolve.fsh")));
        String color = once(resolve, "fragColor = vec4(color, base.a);", "fragColor = cloud;");
        color = once(color, "fragColor = base;", "fragColor = vec4(0, 0, 0, 1);");
        cloneProgram(host, overrides, "earth_endpoint_resolve", "endpoint_reconstructed_cloud", color, hashes);
        if (fullResolutionControl) {
            String direct = read(host.getResourceOrThrow(id("endpoint_full_reference/resolve.fsh")));
            direct = once(direct, "fragColor = vec4(color, base.a);", "fragColor = cloud;");
            direct = once(direct, "fragColor = base;", "fragColor = vec4(0, 0, 0, 1);");
            direct = once(direct, "if (!earthEndpointLookup(gl_FragCoord.xy, ray, projectiveLength, encoded, cloud)) {", "if (true) {");
            cloneProgram(host, overrides, "retained_full_pixel_resolve", "endpoint_direct_cloud", direct, hashes,
                    host.getResourceOrThrow(id("endpoint_full_reference/resolve.json")));
            String halfResolve = read(host.getResourceOrThrow(id("endpoint_full_reference/resolve.fsh")));
            Resource halfMetadata = host.getResourceOrThrow(id("endpoint_full_reference/resolve.json"));
            cloneProgram(host, overrides, "earth_endpoint_clouds", "endpoint_full_timed_transport",
                    read(host.getResourceOrThrow(asset("shaders/core/earth_endpoint_clouds.fsh"))), hashes);
            cloneProgram(host, overrides, "earth_endpoint_resolve", "endpoint_full_timed_resolve", resolve, hashes);
            cloneProgram(host, overrides, "retained_half_transport", "endpoint_half_timed_transport",
                    read(host.getResourceOrThrow(id("endpoint_full_reference/transport.fsh"))), hashes,
                    host.getResourceOrThrow(id("endpoint_full_reference/transport.json")));
            cloneProgram(host, overrides, "retained_half_resolve", "endpoint_half_timed_resolve", halfResolve, hashes, halfMetadata);
            String halfColor = once(halfResolve, "fragColor = vec4(color, base.a);", "fragColor = cloud;");
            halfColor = once(halfColor, "fragColor = base;", "fragColor = vec4(0, 0, 0, 1);");
            cloneProgram(host, overrides, "retained_half_resolve", "endpoint_half_cloud", halfColor, hashes, halfMetadata);
            if (!intervalReuseControl) {
                hashes.append("qualification=full-half-current-source-control legacyAnchorUnchanged=true\n");
            }
        } else {
            cloneProgram(host, overrides, "earth_endpoint_resolve", "endpoint_direct_cloud",
                    once(color, "if (!earthEndpointLookup(gl_FragCoord.xy, ray, projectiveLength, encoded, cloud)) {", "if (true) {"), hashes);
        }
        hashes.append("currentCosmosSHA256=").append(hash(original)).append('\n');
        for (String include : new String[] {"earth_endpoint_transport", "earth_endpoint_reconstruct", "earth_clouds", "earth_cloud_weather", "earth_optics", "earth_material", "cloud_density", "celestial_display"}) {
            hashes.append(include).append("SHA256=").append(hash(read(host.getResourceOrThrow(asset("shaders/include/" + include + ".glsl"))))).append('\n');
        }
        Map<ResourceLocation, Resource> intervalIncludes = new LinkedHashMap<>();
        if (intervalReuseControl) {
            // Freeze BOTH imports for the original transport, base and direct oracle. Only the
            // candidate transport's private provider substitutes the candidate pair.
            for (String name : new String[] {"earth_clouds", "earth_cloud_weather"}) {
                ResourceLocation key = asset("shaders/include/" + name + ".glsl");
                Resource originalInclude = host.getResourceOrThrow(id("endpoint_interval_reference/" + name + ".glsl"));
                Resource candidateInclude = host.getResourceOrThrow(id("endpoint_interval_candidate/" + name + ".glsl"));
                String referenceText = read(originalInclude), candidateText = read(candidateInclude);
                require(hash(referenceText).equals(hash(read(host.getResourceOrThrow(key)))),
                        "Current cloud source changed from the retained interval reference: " + name);
                overrides.put(key, originalInclude);
                intervalIncludes.put(key, candidateInclude);
                hashes.append("intervalReference ").append(name).append(" SHA256=").append(hash(referenceText)).append('\n');
                hashes.append("intervalCandidate ").append(name).append(" SHA256=").append(hash(candidateText)).append('\n');
            }
            cloneProgram(host, overrides, "earth_endpoint_clouds", "endpoint_interval_timed_transport",
                    read(host.getResourceOrThrow(asset("shaders/core/earth_endpoint_clouds.fsh"))), hashes);
            hashes.append("qualification=isolated-interval-reuse onlyCandidateTransportOverridesIncludes=true\n");
        }
        ResourceProvider provider = id -> overrides.containsKey(id) ? Optional.of(overrides.get(id)) : host.getResource(id);
        ResourceProvider intervalProvider = id -> intervalIncludes.containsKey(id)
                ? Optional.of(intervalIncludes.get(id)) : provider.getResource(id);
        return new Programs(provider, intervalProvider, hashes.toString());
    }

    private static void cloneProgram(ResourceProvider host, Map<ResourceLocation, Resource> output,
            String source, String name, String fragment, StringBuilder hashes) throws IOException {
        cloneProgram(host, output, source, name, fragment, hashes,
                host.getResourceOrThrow(asset("shaders/core/" + source + ".json")));
    }

    private static void cloneProgram(ResourceProvider host, Map<ResourceLocation, Resource> output,
            String source, String name, String fragment, StringBuilder hashes, Resource metadata) throws IOException {
        String metadataText = read(metadata);
        var json = JsonParser.parseString(metadataText).getAsJsonObject();
        var vertexName = ResourceLocation.parse(json.get("vertex").getAsString());
        Resource vertex = host.getResourceOrThrow(ResourceLocation.fromNamespaceAndPath(vertexName.getNamespace(),
                "shaders/core/" + vertexName.getPath() + ".vsh"));
        json.addProperty("vertex", "astraengine_verify:" + name); json.addProperty("fragment", "astraengine_verify:" + name);
        output.put(id("shaders/core/" + name + ".json"), replacement(metadata, json.toString()));
        output.put(id("shaders/core/" + name + ".fsh"), replacement(metadata, fragment));
        output.put(id("shaders/core/" + name + ".vsh"), replacement(vertex, read(vertex)));
        hashes.append(source).append(" metadataSHA256=").append(hash(metadataText))
                .append(" candidateSHA256=").append(hash(fragment)).append('\n');
    }
    private static ResourceLocation id(String name) { return ResourceLocation.fromNamespaceAndPath("astraengine_verify", name); }
    private static ResourceLocation asset(String name) { return ResourceLocation.fromNamespaceAndPath("astraengine", name); }
    private static Resource replacement(Resource original, String text) { return new Resource(original.source(), () -> new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))); }
    private static String read(Resource resource) throws IOException { try (var input = resource.open()) { return new String(input.readAllBytes(), StandardCharsets.UTF_8); } }
    private static String once(String input, String from, String to) {
        int at = input.indexOf(from);
        require(at >= 0 && input.indexOf(from, at + from.length()) < 0, "Endpoint source anchor changed: " + from);
        return input.substring(0, at) + to + input.substring(at + from.length());
    }
    private static String hash(String input) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException(failure); }
    }
    private static Field declared(Class<?> type, String name) throws ReflectiveOperationException { var field = type.getDeclaredField(name); field.setAccessible(true); return field; }
    private static Object field(Object owner, String name) throws ReflectiveOperationException { return declared(owner.getClass(), name).get(owner); }
    private static void require(boolean value, String message) { if (!value) { throw new IllegalStateException(message); } }
    private record Programs(ResourceProvider provider, ResourceProvider intervalProvider, String hashes) { }

    @Override public void close() {
        if (closed) { return; } closed = true;
        if (timing != null) { timing.close(); }
        try {
            if (fullResolutionControl && renderer != null) { invoke(field(renderer, "endpointClouds"), "deactivate"); }
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Could not retire verification endpoint attachments", failure);
        } finally {
            for (ShaderInstance shader : ownedPrograms) { shader.close(); }
            resetPose();
        }
    }
}
