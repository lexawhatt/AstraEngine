package dev.lexawhatt.astraengine.surface;

import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Bounded conforming edge bisection at wet/dry transitions; neighbors share every inserted vertex. */
final class ShorelineRefinement {
    private static final int MAX_VERTICES = 60_000;
    private static final double MAX_CHANNEL_PROBE_METERS = 4096;
    private static final int SHORE_PASSES = 4;
    private static final int CHANNEL_BANK_PASSES = 2;
    private static final double MAX_BANK_EDGE_METERS = 512;

    record Mesh(SpaceVector[] directions, ContinentalTerrain.Sample[] samples, int[] triangles) { }
    private ShorelineRefinement() { }

    static Mesh refine(SpaceVector[] source, int[] indices, ContinentalTerrain terrain, BooleanSupplier cancelled) {
        var directions = new ArrayList<>(Arrays.asList(source));
        var samples = new ArrayList<ContinentalTerrain.Sample>(source.length);
        for (int i = 0; i < source.length; i++) {
            if (i % 256 == 0 && cancelled.getAsBoolean()) { throw new CancellationException("Shoreline sampling retired"); }
            samples.add(terrain.sample(source[i]));
        }
        RiverAtlas channels = terrain.version() >= 4 ? terrain.rivers().orElseThrow() : null;
        int passes = channels == null ? SHORE_PASSES : SHORE_PASSES + CHANNEL_BANK_PASSES;
        int firstNewVertex = 0;
        for (int pass = 0; pass < passes; pass++) {
            if (cancelled.getAsBoolean()) { throw new CancellationException("Shoreline refinement retired"); }
            int previousSize = directions.size();
            var midpoints = new HashMap<Long, Integer>();
            for (int i = 0; i < indices.length; i += 3) {
                if (i % 3072 == 0 && cancelled.getAsBoolean()) { throw new CancellationException("Shoreline retired"); }
                for (int side = 0; side < 3; side++) {
                    int a = indices[i + side], b = indices[i + (side + 1) % 3];
                    boolean sameCover = samples.get(a).water() == samples.get(b).water();
                    // A split can introduce a new dry diagonal across the channel. Only new
                    // edges need discovery on subsequent passes; unchanged dry edges were tested.
                    if (sameCover && (channels == null || samples.get(a).water()
                            || pass >= SHORE_PASSES || Math.max(a, b) < firstNewVertex)) { continue; }
                    if (directions.size() >= MAX_VERTICES || midpoints.containsKey(edge(a, b))) { continue; }
                    double meters = directions.get(a).distance(directions.get(b)) * ContinentalTerrain.RADIUS_METERS;
                    if (meters < 16 || meters > (sameCover ? MAX_CHANNEL_PROBE_METERS : 250_000)) { continue; }
                    if (pass >= SHORE_PASSES && (meters > MAX_BANK_EDGE_METERS
                            || !samples.get(a).freshwater() && !samples.get(b).freshwater())) { continue; }
                    var first = directions.get(Math.min(a, b));
                    var second = directions.get(Math.max(a, b));
                    var middle = first.add(second).normalized();
                    // Keep shared edges deterministic. An off-center channel can pass between dry
                    // banks and a dry midpoint. Only split it at a measured wet location.
                    int probes = 1;
                    if (sameCover) { probes = meters > 256 ? 7 : 3; }
                    for (int probe = 0; probe < probes; probe++) {
                        var point = switch (probe) {
                            case 1 -> first.add(middle).normalized();
                            case 2 -> second.add(middle).normalized();
                            case 3, 4, 5, 6 -> {
                                double fraction = (2 * (probe - 3) + 1) / 8.0;
                                yield first.multiply(1 - fraction).add(second.multiply(fraction)).normalized();
                            }
                            default -> middle;
                        };
                        if (sameCover && !channels.mayContainChannel(point)) { continue; }
                        var observation = terrain.sample(point);
                        if (sameCover && !observation.freshwater()) { continue; }
                        midpoints.put(edge(a, b), directions.size());
                        directions.add(point);
                        samples.add(observation);
                        break;
                    }
                }
            }
            firstNewVertex = previousSize;
            if (midpoints.isEmpty()) { break; }
            var result = new ArrayList<Integer>(indices.length + midpoints.size() * 6);
            for (int i = 0; i < indices.length; i += 3) {
                int a = indices[i], b = indices[i + 1], c = indices[i + 2];
                int ab = midpoints.getOrDefault(edge(a, b), -1), bc = midpoints.getOrDefault(edge(b, c), -1);
                int ca = midpoints.getOrDefault(edge(c, a), -1);
                if (ab >= 0 && bc >= 0 && ca >= 0) {
                    add(result, a, ab, ca); add(result, ab, b, bc); add(result, ca, bc, c); add(result, ab, bc, ca);
                } else if (ab >= 0 && ca >= 0) { two(result, a, b, c, ab, ca); }
                else if (ab >= 0 && bc >= 0) { two(result, b, c, a, bc, ab); }
                else if (bc >= 0 && ca >= 0) { two(result, c, a, b, ca, bc); }
                else if (ab >= 0) { one(result, a, b, c, ab); }
                else if (bc >= 0) { one(result, b, c, a, bc); }
                else if (ca >= 0) { one(result, c, a, b, ca); }
                else { add(result, a, b, c); }
            }
            indices = result.stream().mapToInt(Integer::intValue).toArray();
        }
        return new Mesh(directions.toArray(SpaceVector[]::new), samples.toArray(ContinentalTerrain.Sample[]::new), indices);
    }

    private static long edge(int a, int b) { return (long) Math.min(a, b) << 32 | Math.max(a, b); }
    private static void add(ArrayList<Integer> result, int a, int b, int c) { result.add(a); result.add(b); result.add(c); }
    private static void one(ArrayList<Integer> result, int a, int b, int c, int ab) {
        add(result, a, ab, c); add(result, ab, b, c);
    }
    private static void two(ArrayList<Integer> result, int a, int b, int c, int ab, int ca) {
        add(result, a, ab, ca); add(result, ab, b, c); add(result, ab, c, ca);
    }
}
