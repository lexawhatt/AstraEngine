package dev.lexawhatt.astraengine.client.render;

import dev.lexawhatt.astraengine.cosmos.CosmosGenerator;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StellarRadiometryTest {
    @Test
    void oneAuDiscSuppliesTheSameIrradianceAsTheEarthMaterialReference() {
        assertEquals(CosmosGenerator.sol().bodies().stream().filter(body -> body.id().equals("sun"))
                .findFirst().orElseThrow().radiusMeters(), StellarRadiometry.SOLAR_RADIUS_METERS);
        double flux = StellarRadiometry.irradiance(StellarRadiometry.SOLAR_RADIUS_METERS, CosmosGenerator.AU);
        assertEquals(StellarRadiometry.REFERENCE_IRRADIANCE, flux, 1e-14);
        assertTrue(StellarRadiometry.SOLAR_MEAN_RADIANCE > 40_000);
        assertTrue(StellarRadiometry.SOLAR_MEAN_RADIANCE < 50_000);
        // Independent projected-solid-angle integration of the angular disc.
        double radius = Math.asin(StellarRadiometry.SOLAR_RADIUS_METERS / CosmosGenerator.AU);
        double integral = 0;
        int steps = 10_000;
        for (int i = 0; i < steps; i++) {
            double theta = radius * (i + .5) / steps;
            integral += StellarRadiometry.SOLAR_MEAN_RADIANCE * Math.cos(theta) * Math.sin(theta)
                    * 2 * Math.PI * radius / steps;
        }
        assertEquals(flux, integral, 1e-10);
    }

    @Test
    void catalogFluxFollowsAreaAndInverseSquareWithoutBrightnessCaps() {
        double radius = StellarRadiometry.SOLAR_RADIUS_METERS;
        double flux = StellarRadiometry.irradiance(radius, CosmosGenerator.LIGHT_YEAR);
        assertEquals(flux / 4, StellarRadiometry.irradiance(radius, CosmosGenerator.LIGHT_YEAR * 2), 1e-22);
        assertEquals(flux * 4, StellarRadiometry.irradiance(radius * 2, CosmosGenerator.LIGHT_YEAR), 1e-22);
        // The magnitude convention predicts exactly five magnitudes for tenfold distance.
        double farther = StellarRadiometry.irradiance(radius, CosmosGenerator.LIGHT_YEAR * 10);
        assertEquals(5, -2.5 * Math.log10(farther / flux), 1e-12);
        assertTrue(flux > 1e-10 && flux < 1e-9);
        assertTrue(StellarRadiometry.irradiance(radius, radius) < Float.MAX_VALUE);
    }

    @Test
    void invalidExternalObserverCannotReachGpuExtraction() {
        assertThrows(IllegalArgumentException.class, () -> StellarRadiometry.irradiance(0, 1));
        assertThrows(IllegalArgumentException.class, () -> StellarRadiometry.irradiance(2, 1));
        assertThrows(IllegalArgumentException.class, () -> StellarRadiometry.irradiance(Double.NaN, 1));
        assertThrows(IllegalArgumentException.class, () -> StellarRadiometry.irradiance(1, Double.POSITIVE_INFINITY));
    }
}
