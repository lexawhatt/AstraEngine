# AstraEngine

AstraEngine is a NeoForge mod for procedural stellar systems, persistent planetary
surfaces and astronomical rendering. It runs inside Minecraft 1.21.1. Consumer
mods can define celestial bodies, reveal systems to individual players and submit
ship geometry for rendering. The public API is provisional.

## Runtime model

| Subsystem | Owner | Contract |
| --- | --- | --- |
| Celestial catalog | Logical server | Stores system and body identities, generation versions and custom definitions. Charting a system and recording a player's visit are separate operations. |
| Flight | Logical server | Tracks a virtual pose in meters relative to the current system. Galactic positions use light-years. The physical player occupies a bounded staging dimension during spaceflight. |
| Planetary surfaces | Logical server and Minecraft world storage | Maps geographic positions on supported solid bodies to persistent chunks. Builds and inventories survive departure and restart. |
| Rendering | Client | Renders synchronized state relative to the observer. Resource reload rebuilds client resources and preserves authoritative world data. |
| Gameplay | Consumer mod | Defines spacecraft construction, propulsion, energy costs and progression. AstraEngine accepts prepared visual geometry and motion. |

On a bound solid planet, the player crosses between the block world and space at
100 km above the reference surface. The server prepares the destination and
validates the handoff. If preparation fails, the player retains a valid pose.
The same geographic model supplies terrain coordinates on descent. See
[planetary surfaces](docs/PLANET_SURFACES.md) and [flight](docs/COSMOS.md).

New Astra Earth worlds use terrain v6. River floodplains retain their oxbow lakes.
Selected inland depressions hold freshwater up to the lowest surveyed spillway.
In wetter basins the outlet joins a regional river. Drier basins can hold water
below the outlet. Saved worlds retain their geographic version.

## Integration

| Task | Reference |
| --- | --- |
| Create a persistent system and grant discovery | [Celestial API](docs/CELESTIAL_API.md) |
| Read stellar state or request extraction in the fixed diagnostic worlds | [Server API](docs/API.md) |
| Request navigation or replace the client map | [Navigation API](docs/NAVIGATION_API.md) |
| Submit ship geometry or scene lights | [Ship rendering](docs/SHIP_RENDERING.md) and [lighting](docs/RENDERING.md) |
| Determine which responsibilities belong to a consumer | [Engine scope](docs/ENGINE_SCOPE.md) |

The [documentation index](docs/README.md) covers terrain generation, coordinate
frames, save compatibility, atmosphere and renderer integration.

## AstraGraphics

Open **AstraGraphics** from the AstraEngine entry in the Mods menu, or run
`/astra-graphics` in a world. Low and Medium are the flight performance
profiles. High and Ultra prioritize image fidelity. Medium is the default.
The selected preset is stored in the client instance's `config/astragraphics.toml`.

| Preset | Near-Earth orbital image width and height | Ground cloud image width and height | Orbital terrain search steps |
| --- | --- | --- | ---: |
| Low | 50% | 1/6 | 16 |
| Medium | 75% | 1/4 | 24 |
| High | 100% | 1/2 | 32 |
| Ultra | 100% | 100% | 48 |

Percentages apply to Astra's private render targets. Minecraft blocks, menus and
the final framebuffer retain the window resolution. High and Ultra also increase
orbital cloud integration above 24 km to 20 and 32 samples respectively, subject
to the length of the visible cloud interval. `/astra-render quality balanced`
selects Medium for compatibility.

### Performance check

In a world, open `/astra-graphics` and select **Performance check (60 s)**.
Fly the route normally. The report is saved automatically. Alternatively use
`/astra-performance start 120`, `/astra-performance status`, or
`/astra-performance stop`. Share the resulting JSON from
`astraengine/performance/` under the launcher instance's game directory.
On the default macOS launcher this is
`~/Library/Application Support/minecraft/astraengine/performance/`.

The report records end-of-frame wall intervals, average FPS, p50/p95/p99 and
longest frame, counts over the 30/45 FPS budgets, and JVM heap/GC counters.
It includes CPU, GPU/OpenGL, Java, OS, mods and initial graphics settings.
Indexed segments record dimension, framebuffer dimensions, preset and loading,
pause or menu state. Vsync and the configured frame limit stay active.
Files are local. A GPU utilization measurement or per-pass GPU time requires a
separate GPU profiling tool.

## Build

Use the included Gradle 9.2.1 wrapper. The project pins Eclipse Temurin JDK 21,
Minecraft 1.21.1 and NeoForge 21.1.252.

```sh
./gradlew build
./gradlew runClient
```

The build produces `build/libs/astraengine-1.0.0.jar`. The development client
uses `run/` for saves, settings and logs. On Windows use `gradlew.bat`.
The project uses official Mojang mappings with Parchment and retains the
[NeoForge MDK template license](TEMPLATE_LICENSE.txt).

## Verification

`./gradlew test` runs model tests. `runVerifyServer` exercises dedicated-server
integration. `runVerifyClient` exercises a selected scenario in a native client,
including multi-launch scenarios for save recovery. The verification mod is
excluded from the distributed JAR. See the [verification reference](docs/VERIFICATION.md)
for commands, directory requirements and the limits of each check.
