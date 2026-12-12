package dev.lexawhatt.astraengine.surface;

import dev.lexawhatt.astraengine.cosmos.SpaceVector;

/** An abandoned channel on a low-gradient floodplain. All local distances and the fixed water head are in meters. */
record FloodplainLake(SpaceVector origin, SpaceVector along, SpaceVector across, double offset,
                      double radius, double stretch, double width, double head, double depth) {
    private static final double PLANET_RADIUS = ContinentalTerrain.RADIUS_METERS;

    static FloodplainLake[] prepare(RiverAtlas drainage, long seed) {
        var lakes = new FloodplainLake[drainage.cellCount()];
        for (int cell = 0; cell < lakes.length; cell++) {
            long pattern = (seed ^ (cell * 0x9E3779B97F4A7C15L));
            pattern = (pattern ^ (pattern >>> 30)) * 0xBF58476D1CE4E5B9L;
            if ((pattern & 7) != 0 || !drainage.river(cell)) { continue; }
            var curve = drainage.curve(cell);
            double fall = drainage.waterMeters(cell) - drainage.waterMeters(drainage.downstream(cell));
            if (fall > .001 * curve.endpointDistanceMeters()) { continue; }
            double t = .32 + ((pattern >>> 8) & 255) / 710.0;
            var origin = curve.point(t);
            var base = ContinentalTerrainV3.base(origin, seed);
            var channel = drainage.shape(origin, base);
            double head = channel.waterMeters();
            if (!channel.river() || head < 4 || head > 1000 || base.moisture() < .30 || base.mountainMask() > .25) { continue; }
            var forward = curve.point(t + .001).subtract(curve.point(t - .001));
            var along = forward.subtract(origin.multiply(origin.dot(forward))).normalized();
            var across = new SpaceVector(origin.y() * along.z() - origin.z() * along.y(),
                    origin.z() * along.x() - origin.x() * along.z(), origin.x() * along.y() - origin.y() * along.x());
            if ((pattern & 16) != 0) { across = across.multiply(-1); }
            double bank = drainage.channelHalfWidthMeters(cell);
            var lake = new FloodplainLake(origin, along, across, bank + 110, Math.clamp(bank * 2.7, 120, 440),
                    1.1 + ((pattern >>> 20) & 255) / 480.0, Math.clamp(bank * .45, 14, 55), head,
                    Math.clamp(bank * .04, 2, 6));
            if (lake.hasFloodplain(drainage, seed)) { lakes[cell] = lake; }
        }
        return lakes;
    }

    /** Reject incised valleys, intersecting active channels and terrain below the proposed water table. */
    private boolean hasFloodplain(RiverAtlas drainage, long seed) {
        for (int i = 0; i <= 8; i++) {
            var point = arcPoint(Math.PI * i / 8);
            var existing = drainage.shape(point, ContinentalTerrainV3.base(point, seed));
            double rise = existing.heightMeters() - head;
            if (existing.water() || rise < .5 || rise > 28) { return false; }
        }
        return true;
    }

    SpaceVector arcPoint(double angle) {
        return origin.add(along.multiply(radius * stretch * Math.cos(angle) / PLANET_RADIUS))
                .add(across.multiply((offset + radius * Math.sin(angle)) / PLANET_RADIUS)).normalized();
    }

    ContinentalTerrain.Sample shape(SpaceVector normal, ContinentalTerrain.Sample existing) {
        if (existing.water() || existing.heightMeters() < head) { return existing; }
        // Reject the antipodal hemisphere before projecting onto the lake's tangent plane.
        if (normal.dot(origin) < .9999999) { return existing; }
        double x = normal.dot(along) * PLANET_RADIUS / stretch;
        double y = normal.dot(across) * PLANET_RADIUS - offset;
        if (Math.abs(x) > radius + 2 * width || y < -2 * width || y > radius + 2 * width) { return existing; }
        double distance = y >= 0 ? Math.abs(Math.hypot(x, y) - radius) : Math.hypot(Math.abs(x) - radius, y);
        if (distance >= width * 2) { return existing; }
        double u = distance / width;
        double bed = u < 1 ? head - depth * (1 - u * u)
                : head + (existing.heightMeters() - head) * (u - 1) * (u - 1) * (5 - 2 * u);
        var climate = ContinentalTerrainV3.climate(existing, bed, Math.max(head, bed));
        return new ContinentalTerrain.Sample(climate.heightMeters(), climate.temperature(),
                Math.max(climate.moisture(), existing.moisture() + Math.max(0, .68 - existing.moisture()) * (1 - u / 2)),
                existing.continentality(), existing.mountainMask(), climate.waterMeters(), bed < head);
    }
}
