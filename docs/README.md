# AstraEngine documentation

## API and ownership

| Reference | Contract |
| --- | --- |
| [Engine scope](ENGINE_SCOPE.md) | Responsibilities of the host, engine and consumer mods |
| [Server API](API.md) | Thread ownership, extraction, operation identifiers and immutable snapshots |
| [Celestial definitions](CELESTIAL_API.md) | System creation, body definitions, private discovery and synchronization limits |
| [Navigation](NAVIGATION_API.md) | Operator policy, server validation and client map replacement |
| [Ship rendering](SHIP_RENDERING.md) | Consumer-supplied visual snapshots and preview resources |
| [Legacy construction data](ROCKET_EDITOR.md) | Retained registry identities and opaque save records |

## Catalog and flight

| Reference | Subject |
| --- | --- |
| [Virtual flight](COSMOS.md) | Coordinate units, approach, manual arrival, transit and recovery |
| [Universe atlas](UNIVERSE.md) | Galaxy and region identities, catalog population and chart requests |
| [Solar reference](SOLAR_REFERENCE.md) | Physical radii, parent-relative orbits and reference data |

## Planetary worlds

| Reference | Subject |
| --- | --- |
| [Solid-planet surfaces](PLANET_SURFACES.md) | Surface eligibility, terrain profiles, storage and transfer |
| [Astra Earth](EARTH_WORLD.md) and [Mars](MARS_SURFACE.md) | World generation, surface materials and saved versions |
| [Surface model](SURFACE_MODEL.md) and [geography](PLANETARY_GEOGRAPHY.md) | Planet-fixed coordinates and canonical block addresses |
| [Surface frames](SURFACE_FRAMES.md) and [horizon](PLANETARY_HORIZON.md) | Local transforms and physical-scale rendering |
| [Highlands](PLANETARY_TERRAIN.md) and [continental inspection worlds](CONTINENTAL_WORLDS.md) | Opt-in terrain generators and their elevation ranges |
| [Legacy surface travel](SURFACE_TRAVEL.md) | Bounded landing patches and prepared transfers in existing worlds |

## Client rendering and verification

| Reference | Subject |
| --- | --- |
| [Rendering](RENDERING.md) and [compatibility](COMPATIBILITY.md) | Pass ownership, light budgets, optional Sodium and Iris integration |
| [Earth atmosphere](EARTH_ATMOSPHERE.md) | Atmospheric transport and exposure |
| [Seasonal sky](SEASONS.md) and [solar evolution](SOLAR_SKY.md) | Orbital geometry, Overworld time and the server-authored solar event |
| [Scene and shader authoring](EDITOR.md) | Dimension-scoped drafts, file formats and the GLSL interface |
| [Verification](VERIFICATION.md) | Gradle tasks, native fixture phases and evidence |
