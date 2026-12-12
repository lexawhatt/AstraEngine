# Persistent solid-planet surfaces

Solid planets and moons use the same geographic storage and transition contracts as the new Earth. A `SolidPlanetProfile` pins a whole-body terrain realization to a system/body identity. Its serialized radius comes from the physical descriptor; the renderer does not enlarge it or create a small substitute surface patch.

## Ownership and persistence

`PlanetChart` represents one cube face and one 4,064-meter altitude band. Latitude/longitude and radial altitude identify canonical positions independently of the currently loaded host dimension. Six faces cover the sphere. A chart extension can observe neighboring storage, but cannot hold a second writable copy of its blocks.

The logical server owns `PlanetSurfaceBindings`, stored as `astraengine_planet_surfaces.dat`. Each binding includes the exact generator codec, full versioned profile, face and band. A dimension has a stable namespaced key derived from the profile identity and its chart address. Its blocks, entities and inventories remain ordinary Minecraft save data in that unique directory. Leaving, unloading chunks, reloading renderer resources, or opening another body never recycles this storage.

Dynamic levels are restored from this manifest before login. Allocation adds only the requested band; it does not allocate a 100-kilometer column of empty sections. Existing Earth ground bands retain their original preset ownership; upper Earth air bands use the same dynamic manifest. The current dynamic allocation limit is 96 charts per save. Reaching it refuses a new allocation before the player changes worlds. It never evicts an older chart.

Above Earth band 3 the base terrain contains only air. The noise stage retains
the host's existing sections and biomes and initializes the two generation
heightmaps. Subsequent feature placement, block edits and chunk saves use
their ordinary paths.

Unknown versions, conflicting identities, unreadable existing manifests and missing historical Earth worlds fail explicitly. They are not replaced with generated defaults. Custom system definitions are synchronized before referring to their profiles. Client chart context contains only discovered systems and the player's occupied generic world; allocating a private body does not reveal it to other players.

## Shared geography and presentation

`SolidPlanetTerrain` samples a body-fixed unit direction. Host columns, globe height/color maps and nearby landscape meshes call that same field. Poles and face boundaries do not choose separate terrain seeds.

New Astra Earth worlds select continental terrain v6. Its river network uses the v4 regional drainage graph,
joining its nodes with cubic Hermite curves. Main tributaries and outgoing channels share geographic
tangent directions at confluences. Water levels are prepared against the curved route and decrease
toward ocean outlets. Overlapping tributaries share a bounded hydraulic head, so changing the nearest
tributary cannot drain a channel or create an uphill water step. Conservative curve bounds cover
overlap and local reversals; closest-point queries consider all stationary distances of the normalized
cubic instead of assuming one coarse bracket. Narrower sloped valley walls replace wide flat incision shelves,
and localized moisture prevents an incised cool dry upland from becoming an artificial desert strip.
An immutable per-tile list of overlapping curve bounds accelerates those queries for block generation and rendering.
It preserves the original curve order and the exact per-point valley tests, including at cube seams.
Native blocks, biomes and orbital materials use the same revised sample. Saved v1-v3 generators remain
pinned to their original routes, climate and geography; existing worlds are not silently migrated or
repainted. This is bounded regional routing, not a fine-grained hydraulic erosion simulation.

Version five adds oxbow lakes beside selected inland rivers. A seeded survey selects moist floodplains
with shallow river grades and checks the adjacent land for room to hold water. An abandoned curved
channel has a horizontal water surface referenced to the adjacent river, a bed up to six meters
below that surface, sloping banks and a dry neck. The ordinary active channel remains connected
to its downstream reach. Lake columns supply freshwater to native blocks, biome selection and
surface materials. The same geographic query supplies nearby and orbital renderers. Lakes narrower
than the sampling footprint may disappear at a distance. Existing v4 saves keep their original
terrain, including around newly generated chunks. This generation stage models standing water
at world creation. It has no seasonal flooding, sediment transport or changing river courses.

Version six fills selected inland depressions against their surveyed spill elevations.
The wet stage connects the lake to a regional river. When local climate holds the
stage below the sill, the basin has no active outlet. Stored v5 worlds retain their
original heights, moisture and oxbows. The
[Earth generator contract](EARTH_WORLD.md) describes the catchment survey and limits.

The v4 revision passes model checks over every regional branch and independent curve
projection/bound tests. A fresh seven-view native check confirms the canonical river bed/water in actual
chunks and the geographic layer ownership. Natural-river visual acceptance remains open: narrow channels
can disappear between coarse mesh samples. On v4, the initial mesh tests dry edges from 16 to 4,096 meters for a routed channel.
It samples midpoints and quarter points, plus eighth points on edges longer than 256 meters.
Adjacent triangles share each confirmed wet vertex. New dry diagonals are checked on the
next shoreline pass. After the four shoreline passes, up to
two additional passes refine mixed river-bank edges at most 512 meters long. The complete
mesh retains its 60,000-vertex limit. Channels below the sampling resolution can still
disappear. Distant vegetation uses its average material. A complete host verification batch for the final hydraulic revision is also pending.
Broad warm arid regions remain actual desert terrain; they are distinct from the narrow low-elevation
beach class and are not repainted for orbital presentation.

Orbital material filtering classifies each sampled column before averaging its host-derived color and
liquid coverage. This prevents an interpolated climate from inventing an intermediate material absent
from its source columns. Height interpolation remains unchanged. An actual GPU check covers mixed
desert/jungle and ice/liquid cells; filtering does not introduce vegetation, a new climate map or distant trees.

The first profile version has three solid families:

- Rocky bodies: broad basins, mountain ridges, crater bowls and rims, stone and regolith.
- Icy bodies: folded relief, narrow cracks, packed ice and elevated snow.
- Ocean bodies: connected global continental relief, a physical zero-altitude water surface, and climate-dependent materials.

These are deterministic procedural approximations, not observational planetary maps or a tectonic simulation. Rotation is pinned with the profile: satellite periods follow their descriptor orbit, while unspecified primary rotation uses a deterministic period. A profile must receive a new version if its geographic realization changes.

Gas giants, stars, black holes and the Solar System ice giants have no invented solid floor. Supported descriptor radii remain physical meters. Very small solid bodies scale nearby landscape rings and texture coverage with their radius.

For a solid body whose center falls inside the supported storage depth, the innermost valid radial block forms a bedrock core at least one meter from the mathematical center. Lower cells have no canonical writable owner. A read-only collision boundary also protects this cutoff if creative editing removes its bedrock; ordinary movement cannot enter a singular negative-radius coordinate. Host generation and base-column queries share this cutoff.

The client owns a bounded globe atlas and three local detail tiles. The detail tiles share one GPU texture; the complete celestial pass uses eleven samplers, within Minecraft 1.21.1's twelve tracked texture units. Resource reload retires GPU objects and stale sampling jobs without changing connection descriptors or saved world definitions.

Generic surface skies use the shared celestial pass in the actual body frame, including ordinary walking views. Atmospheric density decreases with physical altitude; airless bodies have no atmospheric haze or vanilla clouds. Direct and reflected sunlight use the synchronized stellar state. Visual lightmap correction preserves local block emission.

## Host integration

Distant terrain uses the native geographic landscape and bounded orbital caches.
The former Distant Horizons generators, converter hooks and rendering adapters
have been retired. Use a profile without DH for planetary worlds. Source samples
and render caches do not grant block ownership or replace actual host collision.

During a prepared client handoff, the destination receives observed block,
biome and light data at their original section indices. The temporary packet
encodes unobserved sections using the host's default section representation.
Normal chunk packets subsequently replace the prepared data. The orbital edit
atlas retains its texture when a completed transaction leaves the visible
cells and body slots unchanged. Removing the last visible edit releases the
texture and resets the height bounds.

Saving an unchanged uniform section created by Astra generation reuses an exact host-codec NBT template for one of eight fixed vanilla materials. The same path applies to exact vanilla palettes loaded from disk in tall Earth/planetary chunks, after proving their current singleton membership under the host guard. Every save receives an independent copy. Mixed palettes, other materials, foreign container implementations and other encoding operations follow the normal host path. The bounded block templates retain no worlds, biomes, registries or mutable palettes.

Uniform biome palettes in those tall chunks reuse at most sixteen original-codec templates during one synchronous chunk write. This cache uses the writing registry, returns independent NBT and is discarded when that write returns; it cannot cross worlds, reloads or save invocations. Later block and biome edits still serialize normally. Neither optimization changes the chunk format, save ownership or mod block entities. Actual tall-chunk write/read/resave tests compare the original codecs and preserve later block and biome changes.
For single-entry palettes, biome names and property-free block names reuse the
immutable string from the original codec output. Each save owns every mutable
list and compound. Palettes with properties or additional fields use a full
copy of the original encoding.


When loading tall Earth or solid-planet chunks, missing heightmaps use the same exact palette-aware priming as generation. Sections which cannot satisfy the requested host opacity predicate are skipped; retained saved maps remain unchanged. An empty repair request does no column scan. This path reads actual blocks, fluids and leaves before the host publishes the chunk, without generating terrain, changing the save format or retaining a cache. Other generators keep the original read path.

Ordinary and cross-chart writes reject noncanonical cells. A block-item placement whose destination is in a loaded neighboring chart is routed before NeoForge begins block-snapshot capture. The original item use path owns placement events, cancellation, components, block-entity data and inventory consumption. The temporary player coordinate scope restores its numeric pose in `finally`; actual teleport or removal exits every nested scope first. Scoped support-state reads observe existing neighboring chunks without allocating aliases.

Cross-chart mining validates the current server eye ray, range, loaded owner, held item and block state. Survival progress advances on host ticks. Client observations allow a small bounded network-latency window, but do not authorize a stale target. Chest menus forward the actual canonical inventory and validate geographic reach; they do not copy inventory contents into a second world.

Neighbor observations include a fixed open/closed visual bit for each block. Vanilla normal, trapped and ender chests use Minecraft's baked chest geometry, atlas textures, facing and single/double state in the existing boundary mesh. The server retains real geographic menu users in the host opener lifecycle, including lid state and trapped-chest signals. No inventory, loot data or arbitrary block-entity NBT is sent through the observation channel. The visual bit has a bounded refresh interval and does not reproduce the host's interpolated lid animation. Positional sound audiences retain the host's dimension rules. Other mods' custom block-entity renderers and custom menus require their own geographic integration; a successful vanilla chest test does not establish that parity.

Neighbor observations contain blocks, biomes and captured light, not a second tracked entity world. Players can share a canonical chest from adjacent charts, but players, mobs, projectiles and item entities in another chart are not projected into the current view. Ordinary entity tracking resumes when both participants occupy the same host dimension. The player crossing contract does not establish general entity migration through chart boundaries.

Light values are sampled from the canonical chunk and refreshed with its observation. Minecraft's light engines remain separate per host dimension: a lamp in the adjacent chart does not propagate block light into the current chart, and the observation mesh does not add such light to mob spawning or gameplay. Positional sounds and particles also retain their dimension-local delivery; an observed chest can visibly open without its opening sound reaching a listener in another chart. These limits apply equally to Earth and other solid bodies. Arbitrary cross-chart fluid, redstone and mod machine networks require additional host integration; canonical block placement and shared vanilla inventories do not imply those systems are continuous.

The pinned host can repeatedly enqueue an unload callback when its save dependency has completed but a generation reference is still held. For bound chart worlds, the retry is deferred to the next host unload tick through a per-`ChunkMap` queue. The pending holder and original host save routine remain authoritative; this permits generation handoffs to finish instead of spinning inside one unload callback. No blocks or block entities are skipped to accelerate shutdown.

On Earth, new columns with a single registered biome across every horizontal quart sample
use an independent single-entry biome palette in each generated section. Mixed-biome columns
use the ordinary sampler. Existing chunk data retains its original biome values.

The client can omit the geographic landscape when its flat and curved bounds both lie behind
the camera. Above the physical cloud shell it can also omit cloud transport and composition
when the entire view points away from Earth. The orbital renderer then draws its direct sky
without constructing intermediate cloud images. Horizon and downward views retain cloud sampling.
Turning back restores the visible passes using the current camera and installed landscape.

## Verification scenarios

`solid-planets-create` and `solid-planets-restart` use disposable actual Moon and Europa dimensions, separate block edits and chest inventories, and a Moon/Europa/Moon return route. They verify persistent ownership, renderer effects and OpenGL status. Focused pure tests cover profile identity, geographic round trips, material fields and exact map sampling. Dedicated GameTests exercise real generated columns, manifest/wire round trips and canonical interaction scopes.

The full alpha acceptance also requires the shared crossing and surface/space transition scenarios. A successful profile or save test alone does not demonstrate a seamless transition or a performance target.
