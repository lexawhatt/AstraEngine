package dev.lexawhatt.astraengine.surface;

import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.Collectors;

/**
 * Version-one permanent storage chart of the continental Earth. Six cube faces each contain disjoint altitude
 * bands; host Y is translated, never scaled. Horizontal coordinates are gnomonic chart meters, not an equal-area
 * or globally unit-metric block grid. This immutable value owns no worlds, chunks, clocks or transfer state.
 */
public record EarthChart(CubeFace face, int band, int terrainVersion) implements CubeStorageChart {
    public static final int VERSION = 1;
    public static final int MIN_Y = -2032;
    public static final int HEIGHT = 4064;
    public static final int MIN_BAND = -2;
    public static final int MAX_BAND = 25;
    /** Original preset worlds remain mandatory; upper empty-air bands are allocated only when requested. */
    public static final int PRESET_MAX_BAND = 3;
    public static final double RADIUS_METERS = ContinentalTerrain.RADIUS_METERS;
    public static final String GEOGRAPHY_ID = "astraengine:sol/earth/continental_v1";
    private static final PlanetaryTopology TOPOLOGY = new PlanetaryTopology(PlanetaryTopology.VERSION, 12, RADIUS_METERS);
    public static final List<EarthChart> ALL = Stream.of(CubeFace.values()).flatMap(face ->
            IntStream.rangeClosed(MIN_BAND, PRESET_MAX_BAND).mapToObj(band -> new EarthChart(face, band))).toList();

    private static final List<EarthChart> SECOND_GENERATION = ALL.stream()
            .map(value -> new EarthChart(value.face(), value.band(), 2)).toList();

    private static final List<EarthChart> THIRD_GENERATION = ALL.stream()
            .map(value -> new EarthChart(value.face(), value.band(), 3)).toList();

    private static final List<EarthChart> FOURTH_GENERATION = ALL.stream()
            .map(value -> new EarthChart(value.face(), value.band(), 4)).toList();

    private static final List<EarthChart> FIFTH_GENERATION = ALL.stream()
            .map(value -> new EarthChart(value.face(), value.band(), 5)).toList();

    // Immutable identities only. Per-frame dimension lookup must not construct every possible chart and path.
    private static final List<Map<String, EarthChart>> DIMENSIONS = IntStream.rangeClosed(1, ContinentalTerrain.CURRENT_VERSION)
            .mapToObj(version -> Stream.of(CubeFace.values()).flatMap(face ->
                    IntStream.rangeClosed(MIN_BAND, MAX_BAND).mapToObj(band -> new EarthChart(face, band, version)))
                    .collect(Collectors.toUnmodifiableMap(EarthChart::dimensionId, value -> value))).toList();

    /** Retains the original version-one geography for existing callers and saved identities. */
    public EarthChart(CubeFace face, int band) { this(face, band, ContinentalTerrain.VERSION); }

    /** Complete storage coverage for one supported saved terrain version. */
    public static List<EarthChart> all(int terrainVersion) {
        if (terrainVersion == ContinentalTerrain.VERSION) { return ALL; }
        ContinentalTerrain.requireVersion(terrainVersion);
        return terrainVersion == 2 ? SECOND_GENERATION : terrainVersion == 3 ? THIRD_GENERATION
                : terrainVersion == 4 ? FOURTH_GENERATION : FIFTH_GENERATION;
    }

    public EarthChart {
        if (face == null || band < MIN_BAND || band > MAX_BAND
                || (terrainVersion < ContinentalTerrain.VERSION || terrainVersion > ContinentalTerrain.CURRENT_VERSION)) {
            throw new IllegalArgumentException("Earth storage requires a cube face and altitude band in [-2,25]");
        }
    }

    /** Permanent dimension identity. The new Earth preset binds positive-X band zero to Overworld. */
    public String dimensionId() {
        return face == CubeFace.POSITIVE_X && band == 0 ? "minecraft:overworld"
                : "astraengine:earth/" + face.id() + "/" + (band < 0 ? "below_" : "above_") + Math.abs(band);
    }

    /** Exact physical sea-level altitude to add to host Y, in meters. */
    public int altitudeOriginMeters() { return band * HEIGHT; }

    @Override public double radiusMeters() { return RADIUS_METERS; }
    @Override public int minY() { return MIN_Y; }
    @Override public int height() { return HEIGHT; }
    @Override public Optional<CubeStorageChart> chart(CubeFace targetFace, int targetBand) {
        if (targetFace == null) { throw new IllegalArgumentException("An Earth face is required"); }
        return targetBand >= MIN_BAND && targetBand <= MAX_BAND
                ? Optional.of(new EarthChart(targetFace, targetBand, terrainVersion)) : Optional.empty();
    }

    /** Exact connection-authorized identity lookup, including lazily allocated upper atmosphere bands. */
    public static Optional<EarthChart> forDimension(String dimensionId, int terrainVersion) {
        ContinentalTerrain.requireVersion(terrainVersion);
        if (dimensionId == null) { throw new IllegalArgumentException("A dimension identity is required"); }
        return Optional.ofNullable(DIMENSIONS.get(terrainVersion - 1).get(dimensionId));
    }

    @Override public String geographyId() { return "astraengine:sol/earth/continental_v" + terrainVersion; }
    @Override public PlanetaryTopology topology() { return TOPOLOGY; }

    /**
     * Rotates a geographic east/up/south direction into this face's local radial tangent axes. The observer
     * may lie in the chart's visual extension but must face its outward hemisphere. Rotation preserves units;
     * unlike velocity conversion this is an orthonormal camera/light transform, not a position differential.
     */
    public SpaceVector localSkyDirection(GeographicPosition observer, SpaceVector direction) {
        if (observer == null || direction == null || observer.normal().dot(face.outward()) <= 0) {
            throw new IllegalArgumentException("Sky direction requires an observer in the chart hemisphere");
        }
        SpaceVector up = observer.normal();
        double latitude = observer.latitudeRadians(), longitude = observer.longitudeRadians();
        SpaceVector east = new SpaceVector(-Math.sin(longitude), 0, -Math.cos(longitude));
        SpaceVector south = new SpaceVector(Math.sin(latitude) * Math.cos(longitude), -Math.cos(latitude),
                -Math.sin(latitude) * Math.sin(longitude));
        SpaceVector body = east.multiply(direction.x()).add(up.multiply(direction.y())).add(south.multiply(direction.z()));
        SpaceVector chartX = face.u().subtract(up.multiply(up.dot(face.u()))).normalized();
        SpaceVector chartZ = PlanetaryFrame.cross(chartX, up);
        return new SpaceVector(body.dot(chartX), body.dot(up), body.dot(chartZ));
    }

    /** Unit body-fixed direction. Supports chart extensions for projection, without granting storage ownership. */
    public SpaceVector normal(double hostX, double hostZ) {
        if (!Double.isFinite(hostX) || !Double.isFinite(hostZ)) {
            throw new IllegalArgumentException("Earth chart coordinates must be finite");
        }
        return face.outward().multiply(RADIUS_METERS).add(face.u().multiply(hostX))
                .add(face.v().multiply(hostZ)).normalized();
    }

    /**
     * Camera tangent frame at chart X/Z and physical altitude in meters. Unlike storage ownership this also
     * accepts the observer's eye just across a band edge. It neither resolves nor loads another chart.
     */
    public PlanetaryFrame tangentFrame(double hostX, double hostZ, double altitudeMeters) {
        if (!Double.isFinite(altitudeMeters) || RADIUS_METERS + altitudeMeters <= 0) {
            throw new IllegalArgumentException("Earth camera altitude must be finite and outside the center");
        }
        SpaceVector up = normal(hostX, hostZ);
        SpaceVector east = face.u().subtract(up.multiply(up.dot(face.u()))).normalized();
        return new PlanetaryFrame(up.multiply(RADIUS_METERS + altitudeMeters), east, up,
                PlanetaryFrame.cross(east, up));
    }

    /** Geographic feet address; rejects values outside this chart's canonical face or altitude band. */
    public GeographicPosition geographic(SpaceVector feet) {
        if (!contains(feet)) { throw new IllegalArgumentException("Position is outside its Earth storage chart"); }
        var direction = GeographicPosition.fromBody(normal(feet.x(), feet.z()), 1);
        return new GeographicPosition(direction.latitudeRadians(), direction.longitudeRadians(),
                feet.y() + altitudeOriginMeters());
    }

    /** Exact ownership includes face tie-breaking and a half-open vertical interval. Null is never contained. */
    public boolean contains(SpaceVector feet) {
        return feet != null && feet.y() >= MIN_Y && feet.y() < MIN_Y + HEIGHT
                && Math.abs(feet.x()) <= RADIUS_METERS && Math.abs(feet.z()) <= RADIUS_METERS
                && CubeFace.containing(normal(feet.x(), feet.z())) == face;
    }

    /**
     * Resolves a geographic address only in its canonical storage owner. No loading, clipping or fallback.
     * The exact poles are ordinary coordinates in the Y faces. Null is invalid.
     */
    public Optional<SpaceVector> resolve(GeographicPosition address) {
        if (address == null) { throw new IllegalArgumentException("An Earth geographic address is required"); }
        if (!owner(address, terrainVersion).map(this::equals).orElse(false)) { return Optional.empty(); }
        SpaceVector direction = address.normal();
        double forward = direction.dot(face.outward());
        return Optional.of(new SpaceVector(direction.dot(face.u()) * RADIUS_METERS / forward,
                address.altitudeMeters() - altitudeOriginMeters(),
                direction.dot(face.v()) * RADIUS_METERS / forward));
    }

    /** Canonical owner of a finite geographic address; absence means outside the stored physical altitude range. */
    public static Optional<EarthChart> owner(GeographicPosition address) {
        return owner(address, ContinentalTerrain.VERSION);
    }

    /** Canonical owner within a specific supported saved terrain version; no implicit migration. */
    public static Optional<EarthChart> owner(GeographicPosition address, int terrainVersion) {
        ContinentalTerrain.requireVersion(terrainVersion);
        if (address == null) { throw new IllegalArgumentException("An Earth geographic address is required"); }
        // Adding half a band before division can round nextDown(boundary) into the following band.
        // Comparing the original altitude to exact integer boundaries preserves half-open ownership.
        for (int band = MIN_BAND; band <= MAX_BAND; band++) {
            int lower = MIN_Y + band * HEIGHT;
            if (address.altitudeMeters() >= lower && address.altitudeMeters() < lower + HEIGHT) {
                return Optional.of(new EarthChart(CubeFace.containing(address.normal()), band, terrainVersion));
            }
        }
        return Optional.empty();
    }

    /**
     * Physical pose with exact projection differential velocity. Host velocity is chart meters per tick.
     * Face-X projected onto the local tangent plane defines heading, including at the poles. No orbital or
     * spin transport velocity is included. Caller owns logical-side and transfer policy.
     */
    public PlanetaryPose pose(SpaceVector feet, SpaceVector velocity, FlightOrientation orientation) {
        if (!contains(feet) || velocity == null || orientation == null) {
            throw new IllegalArgumentException("Earth pose requires a contained position, velocity and orientation");
        }
        SpaceVector plane = face.outward().multiply(RADIUS_METERS).add(face.u().multiply(feet.x()))
                .add(face.v().multiply(feet.z()));
        SpaceVector up = plane.normalized();
        double radial = RADIUS_METERS + feet.y() + altitudeOriginMeters();
        SpaceVector horizontal = face.u().multiply(velocity.x()).add(face.v().multiply(velocity.z()));
        SpaceVector physicalVelocity = horizontal.subtract(up.multiply(up.dot(horizontal)))
                .multiply(radial / plane.length()).add(up.multiply(velocity.y()));
        var frame = tangentFrame(feet.x(), feet.z(), feet.y() + altitudeOriginMeters());
        return new PlanetaryPose(frame.originMeters(), physicalVelocity, frame.toBodyOrientation(orientation));
    }
}
