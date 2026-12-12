package dev.lexawhatt.astraengine.client.render;

import dev.lexawhatt.astraengine.cosmos.FlightOrientation;
import dev.lexawhatt.astraengine.cosmos.SpaceVector;
import dev.lexawhatt.astraengine.surface.ContinentalLandscape;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlanetaryViewCullingTest {
    @Test
    void wholeFrustumMustPointOutwardAboveTheCloudShell() {
        var orientation = FlightOrientation.IDENTITY;
        var high = new SpaceVector(0, 6403, 0);
        var projection = new Matrix4f().perspective((float) Math.toRadians(75), 16f / 9f, .1f, 1024f);
        var up = new Matrix4f(projection).rotateX((float) -Math.PI / 2).invert();
        var level = new Matrix4f(projection).invert();
        var tilted = new Matrix4f(projection).rotateX((float) Math.toRadians(-25)).invert();
        var down = new Matrix4f(projection).rotateX((float) Math.PI / 2).invert();
        assertTrue(PlanetaryViewCulling.aboveCloudsLookingAway(up, high, orientation));
        assertFalse(PlanetaryViewCulling.aboveCloudsLookingAway(up, new SpaceVector(0, 6378, 0), orientation));
        assertFalse(PlanetaryViewCulling.aboveCloudsLookingAway(up, new SpaceVector(0, 6379.55, 0), orientation));
        assertFalse(PlanetaryViewCulling.aboveCloudsLookingAway(level, high, orientation));
        assertFalse(PlanetaryViewCulling.aboveCloudsLookingAway(tilted, high, orientation));
        assertFalse(PlanetaryViewCulling.aboveCloudsLookingAway(down, high, orientation));
        assertFalse(PlanetaryViewCulling.aboveCloudsLookingAway(up, high, FlightOrientation.fromAngles(0, 180, 0)));
    }

    @Test
    void landscapeBoxMustLieStrictlyBehindTheEye() {
        var clip = new Matrix4f().perspective((float) Math.toRadians(60), 16f / 9f, 1, 4_000_000);
        var box = new ContinentalLandscape.Bounds(-900, -200, 25, 300, 110, 1000);
        assertTrue(PlanetaryViewCulling.behindEye(box, clip));
        assertFalse(PlanetaryViewCulling.behindEye(box, new Matrix4f(clip).translate(0, 0, -100)));
        assertFalse(PlanetaryViewCulling.behindEye(box, new Matrix4f(clip).translate(0, 0, -24)));
        assertFalse(PlanetaryViewCulling.behindEye(box, new Matrix4f()));
    }
}
