# Virtual flight and navigation

The logical server stores a flight pose in double-precision meters relative to
the current system. While in space, the physical player occupies the bounded
`astraengine:flight` dimension. On a canonical planetary surface, inspection moves
the real player through persistent blocks. Sol contains the Sun, eight planets
and 21 major moons at physical scale. The procedural catalog derives system
definitions from the universe seed and sector coordinates.

## Session transitions

| Operation | Server behavior |
| --- | --- |
| Enter inspection on a bound surface | Retains the current geographic position. Ascent through 100 km radial altitude prepares the transfer to space. |
| Enter flight from an unbound world | Records the departure and prepares the staging dimension. The first flight begins near Earth. |
| Request orbit from a bound surface | Prepares a pose 150 km above the same geographic location and retains selected speed. Braking cancels preparation. A veto leaves the player on the surface. |
| Leave inspection | On the surface, retains the reached location. In space, recovers to the saved physical departure. |

Flight and orbit requests are available to ordinary players. Manual descent
enters [supported solid surfaces](PLANET_SURFACES.md) at their physical boundary.
Stars and gas giants use a protective flight envelope. Older bounded landing
patches have a [separate travel contract](SURFACE_TRAVEL.md).

## Manual flight

The client uses a first-person camera and restores the previous camera mode on
exit. Translation follows all three rotated local axes. Rotation crosses the
poles and supports manual roll. Releasing movement, braking, opening a screen
or losing focus requests a stop. The server sets manual velocity to zero on
stop. Frame-time smoothing applies to camera rotation.

Manual speed starts at 100 m/s and ranges from 1 m/s to 10,000 light-years/s.
A wheel step scales the selected speed by a factor of 1.5. Fractional input
accumulates, with at most one step applied per four client ticks during a burst.

For an unringed planet or moon, approach targets two physical radii from the
center, subject to minimum clearance. For supported solid bodies the target is
at least 1 km outside the entry envelope after accounting for player eye height.
Stars, rings, black holes, supernova remnants and pulsars have distinct viewing
clearances. Physical radii and orbital elements are preserved.

The manual flight envelope extends one million light-years from the current
system origin. Swept movement tests the entire segment against body clearances.
For supported solid bodies the boundary is 100 km above the reference radius.
Crossing requires a prepared real destination. Approach planning uses the same
per-body clearance. Other bodies use a protection radius of
`1.03 * body radius + 10 km`.

The client exposes inspection, chart, orbit and scan requests through
`/astra-flight`. The `speed` argument accepts a numeric value in meters per
second or a preset. The `smoothness` range is `0..0.95`, where zero gives
direct response. Exposure accepts a multiplier in `0.1..4`, shared with
`/astra-render exposure`. In automatic mode its base-two logarithm is exposure
compensation in stops. Manual mode applies the multiplier directly. Exposure,
bloom and camera smoothing belong to the client session.
See [celestial HDR and bloom](RENDERING.md#celestial-hdr-and-bloom).

Speed presets are `local` = 10 AU/s, `interstellar` = 1 light-year/s, and
`galactic` = 10000 light-years/s. A numeric value is meters per second. They are
inspection-camera speeds, not a physical spacecraft simulation. Requests are
validated by the server and only affect the sender's active free-flight session.
Automatic local approach retains its previous speed envelope; raising manual
speed does not turn approach into an interstellar autopilot.

## Multiple players

The server owns a separate flight session, speed, input epoch, discovery set and
saved virtual pose for each player. Controls, approach cancellation and disconnect
recovery affect only their sender. Private custom-system descriptors are sent only
to players authorized to observe them. One pilot leaving inspection does not stop
another pilot's movement.

The physical staging room is shared infrastructure. Its colocated player entities
are hidden in the cosmos view because their host positions are not their virtual
positions. Remote pilot avatars or ships are not yet projected into virtual space;
independent multiplayer flight does not currently provide mutual visual presence.
On the surface, ordinary entity visibility follows host dimension tracking; see
[chart-boundary scope](PLANET_SURFACES.md#host-integration).

## Map and discoveries

The following discovery requirements describe the default policy. Operators may
override them with `astraFreeNavigation`; `astraTravelSeconds` fixes approach/jump
duration in game seconds. See [navigation rules and the consumer map API](NAVIGATION_API.md).

The current-system chart projects bodies and parent-relative satellite orbits
onto the system XZ plane. Tracking reports distance to the selected body's
center. Selecting, tracking, framing and aiming change client presentation.
An approach is a separate server navigation request.

A new pilot has visited Sol and has chart entries for its neighbors. A scan
covers the current visited system's sector and its adjacent sectors, including
diagonals, for at most 27 sector positions. Repeated scans preserve existing
entries and visit state.

The server checks the whole manual movement segment for entry into a charted
system, so a high-speed step cannot skip the arrival sphere. Its radius is
1.5 times the outermost orbital/collision extent, clamped to **64-4096 AU**.
Entry requires an outside-to-inside crossing. A custom system whose region
already contains the observer requires leaving and reentering; overlapping
regions do not repeatedly transfer the observer.
On entry the server expresses the reached position relative to the destination,
preserves heading, stops motion and caps the selected speed at 10 AU/s. The
visit unlocks fast travel and reveals the destination's neighborhood. Discovery
is per system. Nearby-sector scans cover generated systems. Custom definitions
require a [consumer discovery grant](CELESTIAL_API.md). Public atlas anchors
use a separate [chart request](UNIVERSE.md).

## Approach and transit

A local approach begins with 40 server ticks of aiming. The server then advances
the virtual pose along a checked route and decelerates near the observation
point. Roll stays continuous through the poles. Distance and route geometry
determine the default duration independently of manual speed. Routes that exceed
72,000 ticks or lack a safe path can be refused. An obstruction encountered
during travel stops the route at a safe pose.

Guidance owns aiming and translation until completion or cancellation. Canceling
preserves the reached position and restores manual control. Opening the map
leaves the route active. Leaving flight follows the session recovery contract.

Under the default policy the server rejects fast travel to unvisited systems.
A pilot outside the current system's arrival region can request a return to
its origin. Interstellar transit lasts 80 server ticks by default. The system
and observation point change at completion. Each session admits one route at
a time. A chart holds up to 256 systems per player, with at most 4096 player
records per world catalog. Full charts preserve prior discoveries.

## Physical scale and visibility

Radii, semi-major axes, periods, eccentricities, and inclinations for the initial
Solar System are listed in the [parameter table with NASA sources](SOLAR_REFERENCE.md).
"1:1" means there is no gameplay size or distance factor; the measurements retain
the precision of the published tables. Orbits are independent Kepler ellipses
with selected initial phases, not ephemerides for today's planetary positions.
The additive satellite catalog includes 21 major Solar System moons; minor bodies
are not included. The Overworld Moon shares its material with the catalog Moon,
but retains the host's approximate phases and opposite-Sun motion rather than
following the catalog orbit.

The Sun has an angular diameter of approximately **0.533 degrees** at 1 AU.
A distant planet can be smaller than a pixel even without distance culling.
A close view requires approaching it; Approach body does exactly that. Optical
halos and markers help locate and perceive objects without replacing the physical
radii of their discs.

Minecraft's chunk render distance does not clip the astronomical sky. The server
stores system coordinates in `double` meters and galactic coordinates separately
in light-years. Rendering subtracts the observer position from the body position
in `double`, then uploads a unit direction and `radius / distance` ratio to the
GPU. Minecraft geometry stays near the local origin, and the shader does not
have to resolve small objects using enormous `float` coordinates.

This does not draw the entire galaxy at once: each frame extracts at most
**12 bodies from a catalog of up to 64 in the current system**. The primary and
nearest black hole are retained, then bodies are selected by apparent size
(including ring/atmosphere extent). The full catalog remains selectable on the map;
approaching a moon brings it into the visible set. Distant stars and nebulae are a procedural
background, not an exact projection of every galactic catalog record. Interstellar
navigation uses the map. Catalog size and visible object counts do not imply
unlimited computation or unlimited render distance for ordinary blocks.

## Procedural generation and appearance

System/body descriptors are procedural, including rare black holes and visual
supernova remnants. The Milky Way now has a spatial procedural disk, bulge, spiral
arms, and dust. The [cosmic atlas](UNIVERSE.md) adds eight seeded galaxies and
63 named nuclei, nebulae, clusters and remnant regions with navigable systems.
The same descriptors guide the renderer and density-conditioned local population.
Unresolved background stars are not one-to-one entries in the navigation catalog.

The original system generator version 1 uses the seed and a canonical sector ID.
Results do not depend on visit order. Each legacy four-light-year sector contains one system;
`sol` is fixed at the origin. Template weights are **78% single-star, 18% binary,
2% black-hole, and 2% visual supernova-remnant systems**. These are gameplay
weights, not real astronomical frequencies. A new system has 2-9 planets, with
materials and rings determined by the same seed. Identity and unit details are
in the [generator reference](SOLAR_REFERENCE.md). An independent version-one
satellite pass adds 0-2 moons around rocky/ocean/ice planets and 1-4 around gas
giants, subject to conservative orbital spacing bounds. It preserves all legacy
parent descriptors, IDs and indices. Consumer-authored systems gain moons only
when their author explicitly supplies parented bodies.

The shader draws stars at several scales, a galactic light band, dark dust lanes,
and colored nebulae. Surface materials include rocky bodies, oceans with land
and clouds, gas bands and storms, and ice patterns. Atmospheres highlight disc
edges. The star with the largest apparent size as seen from a planet determines
its lit side. A binary system uses one selected star for this purpose; systems
without stars use a fixed fallback light direction. Planets occlude their rings
and cast analytic shadows onto them. Solar glow includes granulation and a corona.

Earth has real dimensions and orbital parameters, but its appearance is
procedural: **its continents do not reproduce Earth's geographic map**.
Clouds, material rotation, luminosity, color, and ring extents are artistic.
The ice material also represents Uranus and Neptune; there is no separate detailed
ice-giant atmosphere model yet.

A black hole bends the background star field and images of more distant bodies.
Its layered accretion disc has a bright, hot inner region, dark bands, and smoothly
fading outer layers. The far side produces curved images above and below the
dark silhouette; viewing angle changes their shape, while rotation determines
brightness asymmetry. Nearly edge-on views retain a small visual disc thickness.
Bloom spreads its light without changing the object's physical radius.

To inspect one, select a charted black-hole system and use **Aim at system**
for its first manual visit; later trips can use **Jump to system**.
**Approach body** for its primary places the camera at
24 horizon radii. Q/E provide rolled views of the disc. Compare the image with
and without glow using `/astra-render bloom false|true`.

**Lensing is an artistic analytic approximation**, without integration of
relativistic ray trajectories. One nearest black hole is used per frame; the
current generator creates at most one per system. Its visible shadow accounts
for light capture and is wider than the physical horizon, whose catalog radius
stays unchanged. Nearby bodies occlude the lens; real Minecraft blocks render
over the sky and are not gravitationally distorted. This is not a general solver
for multiple lenses or intersecting translucent rings. The supernova remnant is
a seeded volume of gas layers, filaments and knots. Its mature structure does not
pulse with shader time or trigger an explosion, destroy buildings, or complete
gameplay progression. These visual catalog templates are
separate from resource evolution in the first API slice.

The Sun in `sol` has a separate [controlled evolution cycle](SOLAR_SKY.md), shared
with the Overworld sky. `/astra sun demo` gradually depletes a diagnostic resource,
then starts collapse, supernova, and a persistent remnant. This is a fictional
scenario, not a real prediction for the Sun. The healthy Sun retains its original
1:1 scale; envelope expansion and the subsequent outburst are artistic, without
changing the canonical radius or orbits. No automatic extraction occurs until
an operator starts the cycle. Sol's planetary illumination also follows the Sun's
visual luminosity; server block light remains unchanged.

Set quality with `/astra-render quality low|balanced|high`. The astronomical
shader uses 3, 4, or 5 procedural noise octaves respectively; low omits the finest
star layer. The body limit is the same at every setting. These settings bound
workload rather than guarantee FPS on any GPU. The sky renders into RGBA16F with
multilevel bloom and one final exposure transform. Low/balanced/high use 4/5/6
bloom levels. HDR controls and limits are described in the
[rendering documentation](RENDERING.md); full global illumination and physical
ray tracing are not implemented.

Above canonical Earth's 100 km boundary, the renderer omits distant galaxy work
only where a conservative bound establishes full opaque surface coverage. The
limb and uncertain rays retain the complete background, and star derivatives
are evaluated before that branch. Terrain intersections, clouds, atmospheric
transport and material quality keep their existing budgets. Ground views,
other bodies and lensing retain the ordinary path.

## Galactic reference frame

The sky uses the observer's galactic position and one stable galaxy seed, so
changing the current system does not choose a different galaxy background.
Inside the disk it surrounds the observer; far outside, the same structure appears
as a finite spiral with a bright central bulge and dark dust lanes. The local star
field fades away outside the disk instead of following the camera forever.

The artistic disk is 100000 light-years across, with Sol 26000 light-years from
its center. These approximate scales follow [NASA's Milky Way overview](https://science.nasa.gov/universe/exoplanets/our-milky-way-galaxy-how-big-is-space/)
and [JPL's galactic-center description](https://www.jpl.nasa.gov/news/stars-gather-in-downtown-milky-way/).
Its particular spiral arms, dust, colors and coordinate orientation are authored
procedural content, not an observational reconstruction or a stellar census.

`/astra-flight galaxy aim` changes the heading toward the nearest galaxy center.
Position, chart entries and visits are preserved.

## State ownership and persistence

The server owns virtual position and velocity, the selected system, discoveries,
and transitions. The client sends bounded requests and control axes; the server
validates session ownership, sequence, and message rate. Starting, completing,
or cancelling approach changes the navigation epoch, as does interstellar
arrival: delayed controls from a prior epoch cannot overwrite the new heading.
The client interpolates received positions and camera orientation without creating
an independent trajectory. An open map does not pause the server.

The catalog is saved in the main world's `data/astraengine_exploration.dat`.
Format **v7** pins the universe atlas, additive satellite and pulsar versions and retains private visited IDs,
known IDs, up to 64 immutable
custom system definitions, quaternion orientation, and speed in m/s. Readable
v1-v6 records retain their exact prior position, known systems, definitions and
speed. Existing v4-v6 visits remain exact. For v1-v3, only charted Sol and the current
system are inferred as visited on migration:
an old scan is not proof of physical travel. Old neighbors stay on the map, and
the current neighborhood is refreshed on login. Malformed data is rejected.
Navigation snapshots use protocol v9, actions v7, controls v4, numeric speed v1, and custom
definition synchronization v3, so client and server need matching mod versions. Only a player's
discovered custom definitions are sent, before navigation refers to them; client
resource reload retains them and logout clears them. The aggregate custom
descriptor wire budget is 900 KiB; creation rejects additions exceeding that
budget before persistence or synchronization. The catalog contains format
and generator versions, a seed, custom definitions, a shared orbital clock, and personal navigation
records. An active approach route belongs to the current session: leaving ends
it, and reconnecting does not resume it automatically. Discoveries, system, and
the reached virtual position survive logout and restart. After interrupted flight,
login returns the player to the original real world; re-entering Rocket mode uses
the saved navigation record. An unreadable existing catalog is not replaced by
an empty one.

The occupied navigation clock advances while at least one living player is in Rocket
mode or an implemented surface world. It pauses when none are present. Legacy worlds
and generated/custom systems sample orbits from this clock. On the bound Astra Earth
preset, Sol instead derives its orbital epoch and full Earth rotation from the saved
Overworld calendar/profile (365 game days per Earth revolution by default). Navigation
v9 and surface-context v2 carry the matching signed orbital epoch, Earth quaternion
and discontinuity epoch with each camera snapshot. Rendering interpolates them together;
it never substitutes an independently predicted client date. Material animation remains
on the occupied clock. This does not modify the separate stellar resource-evolution clock.

With the bound Earth calendar, nearby free inspection follows the nearest body's orbital translation within six
physical radii, extended to the 100 km boundary and its 250 km preparation region
for smaller supported solids. This follows translation without rotating the camera
or adding inertial drift. Guided approaches
predict the same calendar, including frozen daylight. Calendar or orbital-profile jumps
cancel guidance safely rather than sweeping the camera through a discontinuous orbit.
The client resets interpolation at that discontinuity; ordinary input ownership and
navigation epochs retain their existing purpose.

Extraction and stage state in the [first-slice API](API.md) remain a separate
contract. The diagnostic Sun state is stored in `data/astraengine_solar.dat`:
its clock advances only with a living Overworld or Sol surface observer, or an
active Rocket pilot in `sol`. Pilots in other systems can advance the occupied
navigation clock without advancing the solar supernova.

A procedural descriptor does not allocate a new dimension. The persistent
`alpha` and `beta` building worlds belong to the first slice; binding an arbitrary
discovered solid planet to a persistent geographic world now uses the versioned
surface profile and permanent binding manifest. Celestial overlap is approximately sorted by center distance, not
handled by a general intersecting-object tracer. Compatibility with third-party
shader packs and performance on other hardware need separate verification.

Related tools: [Overworld Sun and supernova](SOLAR_SKY.md),
[lighting and environments](RENDERING.md), and
[local scene and GLSL editors](EDITOR.md).

## First surface bindings

Sol Moon and Earth now have permanent bounded local patches, a shared geographic
model and prepared landing/departure. See [surface travel](SURFACE_TRAVEL.md).
The opt-in [Astra Earth world type](EARTH_WORLD.md) binds continental Earth/Overworld
storage to the same orbital height field, with automatic chart/band traversal and
a prepared100km space boundary. [Generic solid profiles](PLANET_SURFACES.md) extend
these contracts to supported generated planets and moons. Definitions alone do not
allocate voxel terrain; only requested neighborhoods use ordinary host chunks.
