package dev.lexawhatt.astraengine.client.render;

import dev.lexawhatt.astraengine.client.sky.EarthCloudState;
import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.surface.ContinentalLandscape;
import org.joml.Matrix4f;
import org.joml.Vector4f;

/** Conservative full-frame rejection for planetary passes. A grazing or ambiguous view keeps the draw. */
final class PlanetaryViewCulling {
    private PlanetaryViewCulling() { }

    static boolean aboveCloudsLookingAway(Matrix4f inverse, SpaceVector bodyKm, FlightOrientation localToBody) {
        return aboveCloudsLookingAway(inverse, new SpaceVector(bodyKm.dot(localToBody.left()),
                bodyKm.dot(localToBody.up()), bodyKm.dot(localToBody.forward())), 6371.0);
    }

    /** The observer vector and the unprojected directions must use the same coordinate frame. */
    static boolean aboveCloudsLookingAway(Matrix4f inverse, SpaceVector observerKm, double groundRadiusKm) {
        double radiusKm = observerKm.length();
        // Keep a 100 m margin beyond the physical cloud shell for the float ray/sphere path.
        if (!(radiusKm > groundRadiusKm + EarthCloudState.TOP_KM + .1)) { return false; }
        double upX = observerKm.x() / radiusKm;
        double upY = observerKm.y() / radiusKm;
        double upZ = observerKm.z() / radiusKm;
        var corner = new Vector4f();
        for (int x = -1; x <= 1; x += 2) {
            for (int y = -1; y <= 1; y += 2) {
                inverse.transform(corner.set(x, y, 1, 1));
                double dot = upX * corner.x + upY * corner.y + upZ * corner.z;
                double length = Math.sqrt((double) corner.x * corner.x + (double) corner.y * corner.y
                        + (double) corner.z * corner.z);
                // The far-plane coordinates are affine. Positive w and an outward dot
                // at all four corners also bound every ray between them.
                if (!(corner.w > 0 && dot > .01 * length)) { return false; }
            }
        }
        return true;
    }

    static boolean behindEye(ContinentalLandscape.Bounds box, Matrix4f clip) {
        // Clip-space w is affine over the box. Pick its largest corner value, with
        // room for float arithmetic at planetary distances in the vertex shader.
        double x = clip.m03() * (double) (clip.m03() >= 0 ? box.maxX() : box.minX());
        double y = clip.m13() * (double) (clip.m13() >= 0 ? box.maxY() : box.minY());
        double z = clip.m23() * (double) (clip.m23() >= 0 ? box.maxZ() : box.minZ());
        double magnitude = Math.abs(x) + Math.abs(y) + Math.abs(z) + Math.abs(clip.m33());
        return x + y + z + clip.m33() < -(16 + magnitude * 1e-5);
    }
}
