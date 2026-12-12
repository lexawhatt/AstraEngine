# Engine scope

AstraEngine provides celestial simulation, navigation, persistent planetary
geography and client rendering as one NeoForge mod. Minecraft supplies the
game loop, registries, dimension lifecycle and block storage.

## Ownership

| Domain | AstraEngine | Consumer mod |
| --- | --- | --- |
| Celestial systems | Identity, seeds, body parameters, generation, evolution and events | Authored systems and gameplay responses to events |
| Navigation | Virtual position, discovery, visits, routes, safe stopping and recovery | Travel costs, fuel and progression |
| Planetary worlds | Geographic coordinates, versioned terrain, canonical block addresses and storage allocation | Resource extensions, machines and structures |
| Sky and lighting | Rotation, seasonal geometry, atmosphere, visual lighting and solar sonification | Crop, biome and other seasonal gameplay rules |
| Ships | Rendering of submitted geometry, transforms and motion | Part catalog, assembly, construction saves, propulsion and engineering calculations |

The logical server owns discoveries, virtual positions and evolution. The client
renders snapshots and owns its GPU resources. The default Overworld sky reads
Minecraft's saved time. Its light correction preserves local block emission.
See [server APIs](API.md), [seasonal sky](SEASONS.md) and [rendering](RENDERING.md).

## World and navigation lifecycle

Creating a celestial descriptor stores its identity and parameters. A supported
solid body acquires surface storage on demand, subject to the per-save chart
limit. Existing worlds retain their saved generator versions. The fixed
`alpha` and `beta` worlds have a separate extraction and evolution contract.
See [celestial creation](CELESTIAL_API.md), [planetary storage](PLANET_SURFACES.md)
and [legacy patches](SURFACE_TRAVEL.md).

In space the player occupies a bounded staging dimension. The server updates
the virtual flight pose and prepares the real destination for surface entry.
Under the default navigation policy, manual first arrival records a visit,
reveals neighboring systems and unlocks fast travel. A consumer can grant
private discovery. Operators can override the first-visit requirement and travel
duration. A replacement client map submits requests to the same server checks.
See [flight](COSMOS.md) and [navigation policy](NAVIGATION_API.md).

## Consumer boundary

SolarTech is a planned consumer. Its construction model, mass, thrust, fuel and
energy calculations belong to that project. AstraEngine accepts immutable ship
visuals through its [rendering API](SHIP_RENDERING.md). Legacy construction
identifiers preserve opaque records across load and save. See
[legacy save compatibility](ROCKET_EDITOR.md).

The provisional [public API](API.md) identifies the supported entry points.
Server implementation classes and payload formats are internal. Custom celestial
creation does not bind bodies to the diagnostic extraction ledger.
