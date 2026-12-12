package dev.lexawhatt.astraengine.client.render;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GraphicsQualityTest {
    @Test
    void legacyCommandsAndTheFourPresetsHaveStableMeanings() {
        var presets = List.of(RenderOptions.Quality.values());
        assertEquals(List.of("LOW", "MEDIUM", "HIGH", "ULTRA"), presets.stream().map(Enum::name).toList());
        assertEquals(RenderOptions.Quality.MEDIUM, RenderOptions.Quality.parse("Balanced"));
        assertThrows(IllegalArgumentException.class, () -> RenderOptions.Quality.parse("unknown"));
        assertEquals(List.of(640, 960, 1281, 1281), presets.stream().map(p -> p.orbitalPixels(1281)).toList());
        assertEquals(List.of(1, 1, 1, 1), presets.stream().map(p -> p.orbitalPixels(1)).toList());
        assertEquals(List.of(6, 4, 2, 1), presets.stream().map(p -> p.cloudDivisor).toList());
    }
}
