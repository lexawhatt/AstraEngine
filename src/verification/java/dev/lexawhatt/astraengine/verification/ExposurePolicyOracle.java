package dev.lexawhatt.astraengine.verification;

/** Independent double-precision grouped-pixel expectations for the candidate camera policy. */
final class ExposurePolicyOracle {
    private ExposurePolicyOracle() { }

    static Statistics of(double[] counts, double[] radiances) {
        double logSum = 0, flux = 0, weights = 0, pixels = 0;
        for (int i = 0; i < counts.length; i++) {
            double radiance = radiances[i];
            double weight = Math.sqrt(radiance);
            logSum += counts[i] * weight * Math.log(Math.max(radiance, 1e-12)) / Math.log(2);
            flux += counts[i] * radiance;
            weights += counts[i] * weight;
            pixels += counts[i];
        }
        double mean = flux / pixels;
        double geometric = weights > 0 ? Math.pow(2, logSum / weights) : 0;
        double ratio = mean / Math.max(geometric, 1e-12);
        double confidence = Math.clamp((ratio - .001) / .049, 0., 1.);
        confidence = confidence * confidence * (3 - 2 * confidence);
        double metered = Math.max(geometric * confidence, mean * .25);
        double target = Math.clamp(Math.log(.18 / Math.max(metered, 1e-12)) / Math.log(2), -20, 20);
        return new Statistics(logSum, flux, weights, pixels, metered, target);
    }

    record Statistics(double logSum, double flux, double weights, double pixels,
                      double metered, double targetEv) { }
}
