package dev.lexawhatt.astraengine.surface;

import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.util.Arrays;
import java.util.function.Function;

/** Local triangular relief survey. Water fills one connected depression below its lowest escape saddle. */
final class LakeBasin {
    private static final int SIDE = 33;
    private static final int COUNT = SIDE * SIDE;
    private static final double RADIUS = ContinentalTerrain.RADIUS_METERS;
    private static final double SPACING = 200; // Gnomonic chart meters per sample.
    private static final int[][] ADJACENT = neighbors();
    private static final int[] FLOOD_NEIGHBORS = floodNeighbors();
    private final CubeFace face;
    private final double left, top;
    private final double[] elevation;
    private final boolean[] pool, smooth;
    private final OutletReach[] channel;
    private final double[] flowLevel;
    final int bottom, saddle, mouth;
    final double level, spill;

    private LakeBasin(CubeFace face, double left, double top, double[] elevation, boolean[] pool, boolean[] smooth,
                      OutletReach[] channel, double[] flowLevel, int bottom, int saddle, int mouth, double level, double spill) {
        this.face = face;
        this.left = left;
        this.top = top;
        this.elevation = elevation;
        this.pool = pool;
        this.smooth = smooth;
        this.channel = channel;
        this.flowLevel = flowLevel;
        this.bottom = bottom;
        this.saddle = saddle;
        this.mouth = mouth;
        this.level = level;
        this.spill = spill;
    }

    private static int[][] neighbors() {
        var result = new int[COUNT][];
        int[][] steps = {{-1, -1}, {0, -1}, {-1, 0}, {1, 0}, {0, 1}, {1, 1}};
        for (int i = 0; i < COUNT; i++) {
            int[] adjacent = new int[6];
            int n = 0;
            for (int[] step : steps) {
                int x = i % SIDE + step[0], z = i / SIDE + step[1];
                if (x >= 0 && x < SIDE && z >= 0 && z < SIDE) { adjacent[n++] = z * SIDE + x; }
            }
            result[i] = Arrays.copyOf(adjacent, n);
        }
        return result;
    }

    private static int[] floodNeighbors() {
        int[] result = new int[COUNT * 8];
        for (int i = 0; i < COUNT; i++) {
            Arrays.fill(result, i * 8, i * 8 + 8, i);
            System.arraycopy(ADJACENT[i], 0, result, i * 8, ADJACENT[i].length);
        }
        return result;
    }

    /** A disjoint index of surveyed patches in the existing regional cube tiles; no per-world cache. */
    static LakeBasin[] prepare(long seed, RiverAtlas rivers, FloodplainLake[] oxbows) {
        Function<SpaceVector, ContinentalTerrain.Sample> previous = normal ->
                rivers.applyLakes(normal, rivers.shape(normal, ContinentalTerrainV3.base(normal, seed)), oxbows);
        var atlas = new LakeBasin[rivers.cellCount()];
        for (int i = 0; i < atlas.length; i++) {
            long hash = (seed ^ (i * 0x9E3779B97F4A7C15L)) * 0xBF58476D1CE4E5B9L;
            if (((hash ^ (hash >>> 31)) & 127) != 0 || !rivers.river(i) || rivers.waterMeters(i) < 12) { continue; }
            var center = rivers.point(i, .5);
            var face = CubeFace.containing(center);
            double scale = RADIUS / center.dot(face.outward());
            double x = center.dot(face.u()) * scale, z = center.dot(face.v()) * scale;
            double half = (SIDE / 2) * SPACING;
            int tile = tile(face, x, z);
            if (atlas[tile] != null || Math.abs(x) + half >= RADIUS || Math.abs(z) + half >= RADIUS
                    || tile(face, x - half, z - half) != tile || tile(face, x + half, z + half) != tile) { continue; }
            atlas[tile] = survey(previous, face, x - half, z - half);
        }
        return atlas;
    }

    private static int tile(CubeFace face, double x, double z) {
        int side = RiverAtlas.RESOLUTION;
        int ix = Math.clamp((int) ((x / RADIUS + 1) * .5 * side), 0, side - 1);
        int iz = Math.clamp((int) ((z / RADIUS + 1) * .5 * side), 0, side - 1);
        return (face.ordinal() * side + iz) * side + ix;
    }

    private static LakeBasin survey(Function<SpaceVector, ContinentalTerrain.Sample> previous, CubeFace face, double left, double top) {
        double[] bed = new double[COUNT];
        boolean[] drain = new boolean[COUNT], river = new boolean[COUNT];
        for (int i = 0; i < COUNT; i++) {
            var sample = previous.apply(point(face, left, top, i));
            // Keep earlier lakes and marine coastlines outside the new basin realization.
            if (sample.lake() || sample.waterMeters() < 2) { return null; }
            bed[i] = sample.waterMeters();
            river[i] = sample.river();
            drain[i] = river[i] || margin(i) == 0;
        }
        var routing = PriorityFlood.route(bed, FLOOD_NEIGHBORS, drain);
        int[] parent = routing.downstream(), root = new int[COUNT];
        double[] heads = new double[COUNT];
        int bottom = -1;
        double depth = 4;
        for (int i : routing.order()) {
            int p = parent[i];
            root[i] = p < 0 ? i : root[p];
            heads[i] = p < 0 ? bed[i] : Math.max(bed[i], heads[p]);
            double d = heads[i] - bed[i];
            if (river[root[i]] && margin(i) >= 3 && d > depth) { bottom = i; depth = d; }
        }
        if (bottom < 0) { return null; }
        double spill = heads[bottom];
        var source = previous.apply(point(face, left, top, bottom));
        double aridity = Math.clamp((.42 - source.moisture()) * 4 + Math.max(0, source.temperature() - 18) * .015, 0, 1);
        double level = spill - aridity * .65 * depth;
        var pool = new boolean[COUNT];
        int[] queue = new int[COUNT];
        int end = 1;
        queue[0] = bottom;
        pool[bottom] = true;
        for (int j = 0; j < end; j++) {
            int i = queue[j];
            if (drain[i] || margin(i) < 2) { return null; }
            for (int n : ADJACENT[i]) {
                if (bed[n] < level && !pool[n]) { queue[end++] = n; pool[n] = true; }
            }
        }
        if (end < 5) { return null; }
        boolean[] smooth = pool.clone();
        for (int j = 0; j < end; j++) {
            for (int n : ADJACENT[queue[j]]) {
                if (river[n]) { return null; }
                smooth[n] = true;
            }
        }
        int beforeSill = bottom;
        while (parent[beforeSill] >= 0 && bed[parent[beforeSill]] < spill) { beforeSill = parent[beforeSill]; }
        int saddle = parent[beforeSill];
        if (saddle < 0 || drain[saddle]) { return null; }
        var channel = new OutletReach[COUNT];
        if (level == spill) {
            double upstream = spill;
            double receiver = bed[root[bottom]];
            int previousNode = beforeSill;
            for (int i = beforeSill; parent[i] >= 0; i = parent[i]) {
                if (margin(i) < 1 || margin(parent[i]) < 1) { return null; }
                if (i != beforeSill && i != saddle) {
                    if (bed[i] < receiver - 1) { return null; }
                    upstream = Math.clamp(bed[i], receiver, upstream);
                }
                heads[i] = upstream;
                int next = parent[i], after = parent[next] < 0 ? next : parent[next];
                channel[i] = new OutletReach(previousNode, i, next, after);
                previousNode = i;
            }
        }
        return new LakeBasin(face, left, top, bed, pool, smooth, channel, heads, bottom, saddle, root[bottom], level, spill);
    }

    private static int margin(int i) {
        int x = i % SIDE, z = i / SIDE;
        return Math.min(Math.min(x, z), SIDE - 1 - Math.max(x, z));
    }

    private static SpaceVector point(CubeFace face, double left, double top, int i) {
        return face.outward().add(face.u().multiply((left + i % SIDE * SPACING) / RADIUS))
                .add(face.v().multiply((top + i / SIDE * SPACING) / RADIUS)).normalized();
    }

    SpaceVector point(int i) { return point(face, left, top, i); }
    int nextOutletNode(int i) { return channel[i] == null ? -1 : channel[i].end; }

    SpaceVector outletPoint(int i, double t) {
        var reach = channel[i];
        int k = Math.min(OutletReach.PIECES - 1, (int) (t * OutletReach.PIECES));
        double u = t * OutletReach.PIECES - k;
        double x = reach.x[k] + u * (reach.x[k + 1] - reach.x[k]);
        double z = reach.z[k] + u * (reach.z[k + 1] - reach.z[k]);
        return face.outward().add(face.u().multiply((left + x * SPACING) / RADIUS))
                .add(face.v().multiply((top + z * SPACING) / RADIUS)).normalized();
    }

    /** Shared Hermite tangents round the grid route while keeping the sill and receiver on the centerline. */
    private static final class OutletReach {
        static final int PIECES = 8;
        final int end;
        final double[] x = new double[PIECES + 1], z = new double[PIECES + 1];

        OutletReach(int previous, int start, int end, int after) {
            this.end = end;
            for (int k = 0; k <= PIECES; k++) {
                double t = (double) k / PIECES;
                x[k] = interpolate(previous % SIDE, start % SIDE, end % SIDE, after % SIDE, t);
                z[k] = interpolate(previous / SIDE, start / SIDE, end / SIDE, after / SIDE, t);
            }
        }

        private static double interpolate(int p, int a, int b, int q, double t) {
            double u = 1 - t;
            return u * u * (1 + 2 * t) * a + t * t * (3 - 2 * t) * b
                    + .5 * t * u * (u * (b - p) - t * (q - a));
        }
    }

    static ContinentalTerrain.Sample apply(LakeBasin[] atlas, SpaceVector normal, ContinentalTerrain.Sample original) {
        if (original.water()) { return original; }
        var face = CubeFace.containing(normal);
        double scale = RADIUS / normal.dot(face.outward());
        double x = normal.dot(face.u()) * scale, z = normal.dot(face.v()) * scale;
        var basin = atlas[tile(face, x, z)];
        return basin == null ? original : basin.shape((x - basin.left) / SPACING, (z - basin.top) / SPACING, original);
    }

    private ContinentalTerrain.Sample shape(double x, double z, ContinentalTerrain.Sample original) {
        if (x < 0 || z < 0 || x >= SIDE - 1 || z >= SIDE - 1) { return original; }
        int ix = (int) x, iz = (int) z, a = iz * SIDE + ix, c = a + SIDE + 1;
        double dx = x - ix, dz = z - iz;
        int b = dx >= dz ? a + 1 : a + SIDE;
        double wc = Math.min(dx, dz), wb = Math.abs(dx - dz), wa = 1 - wc - wb;
        double influence = (smooth[a] ? wa : 0) + (smooth[b] ? wb : 0) + (smooth[c] ? wc : 0);
        double wetWeight = (pool[a] ? wa : 0) + (pool[b] ? wb : 0) + (pool[c] ? wc : 0);
        double bed = original.heightMeters();
        if (influence > 0) {
            double surveyedBed = wa * elevation[a] + wb * elevation[b] + wc * elevation[c];
            bed += influence * (surveyedBed - bed);
            // Restore sub-grid relief at shores. Connected submerged survey edges keep a wet corridor.
            double detail = (original.heightMeters() - surveyedBed) * Math.min(1, 4 * wetWeight);
            double rise = .8 * Math.max(0, level - surveyedBed) + 12 * (1 - wetWeight);
            bed += Math.min(detail, rise);
        }
        boolean lake = (pool[a] || pool[b] || pool[c]) && bed < level;
        double water = lake ? level : bed;
        // A low shore stays locally moist. The survey fringe and height above the lake taper the effect.
        double bankMoisture = influence * Math.clamp(1 - Math.max(0, bed - level) / 10, 0, 1);
        if (level == spill) {
            // Every outlet edge connects adjacent vertices. Its banks extend less than one grid interval.
            double nearest = 2, riverLevel = 0;
            for (int row = Math.max(0, iz - 1); row <= Math.min(SIDE - 1, iz + 2); row++) {
                for (int col = Math.max(0, ix - 1); col <= Math.min(SIDE - 1, ix + 2); col++) {
                    int start = row * SIDE + col;
                    var reach = channel[start];
                    if (reach == null) { continue; }
                    for (int k = 0; k < OutletReach.PIECES; k++) {
                        double vx = reach.x[k + 1] - reach.x[k], vz = reach.z[k + 1] - reach.z[k];
                        double px = x - reach.x[k], pz = z - reach.z[k];
                        double u = Math.clamp((px * vx + pz * vz) / (vx * vx + vz * vz), 0, 1);
                        double distance = Math.hypot(px - u * vx, pz - u * vz) / .16;
                        if (distance < nearest) {
                            nearest = distance;
                            double t = (k + u) / OutletReach.PIECES;
                            riverLevel = flowLevel[start] + t * (flowLevel[reach.end] - flowLevel[start]);
                        }
                    }
                }
            }
            bankMoisture = Math.max(bankMoisture, 1 - nearest * .5);
            if (nearest < 1) {
                double streamBed = riverLevel - 2.5 * (1 - nearest * nearest);
                bed = lake ? Math.min(bed, streamBed) : streamBed;
                water = lake ? level : riverLevel;
            } else if (nearest < 2) {
                double edge = nearest - 1;
                double bank = riverLevel + (bed - riverLevel) * edge * edge * (3 - 2 * edge);
                bed = lake ? Math.min(bed, bank) : bank;
                if (!lake) { water = bed; }
            }
        }
        if (bed == original.heightMeters() && !lake && water <= bed && bankMoisture == 0) { return original; }
        double moisture = original.moisture() + .24 * (1 - original.moisture()) * bankMoisture;
        return new ContinentalTerrain.Sample(bed, original.temperature() + (original.heightMeters() - bed) * .0065,
                moisture, original.continentality(), original.mountainMask(), Math.max(water, bed), lake);
    }
}
