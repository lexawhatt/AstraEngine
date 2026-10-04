package dev.lexawhatt.astraengine.client.render;

import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;

/** Relative linear-light calibration shared by resolved solar discs and unresolved catalog stars. */
final class StellarRadiometry {
    // Keep the established Earth material reference (earth_optics.glsl), not a new SI luminance claim.
    static final double REFERENCE_IRRADIANCE = Math.PI * (1.35 / 1.354);
    static final double SOLAR_RADIUS_METERS = 695_700_000;
    static final double SOLAR_MEAN_RADIANCE = REFERENCE_IRRADIANCE
            / (Math.PI * Math.pow(SOLAR_RADIUS_METERS / CosmosGenerator.AU, 2));

    private StellarRadiometry() { }

    /**
     * Projected-solid-angle irradiance at the observer. Descriptors without a luminosity field
     * use solar-equivalent surface brightness; authored RGB is a tint, not a measured spectrum.
     * Both arguments are finite positive meters and the observer must be outside the star.
     */
    static double irradiance(double radiusMeters, double distanceMeters) {
        if (!Double.isFinite(radiusMeters) || !Double.isFinite(distanceMeters)
                || radiusMeters <= 0 || distanceMeters < radiusMeters) {
            throw new IllegalArgumentException("Stellar irradiance requires a positive radius and external observer");
        }
        double angularSine = radiusMeters / distanceMeters;
        return Math.PI * SOLAR_MEAN_RADIANCE * angularSine * angularSine;
    }

}
