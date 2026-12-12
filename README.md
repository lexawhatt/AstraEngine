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
