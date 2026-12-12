# AstraEngine visual lighting and environments

Client presentation for Minecraft 1.21.1 / NeoForge 21.1.252. This layer renders
shader sky bodies and lights real local geometry. It never changes vanilla
block light, mob spawning, stellar resources or the system's saved evolution.

The [in-game scene and GLSL editor](EDITOR.md) authors local analytic objects,
lights and a user-compiled final fragment effect. Its shape pass precedes opaque
lighting; its optional custom GLSL pass follows final composition. These are
client drafts, separate from authoritative stellar descriptors. The ordinary
pass order below applies without an active Iris shader pack;
[shader-pack ownership](COMPATIBILITY.md) changes sky, lighting and overlay stages.

The physical-scale [Rocket cosmos renderer](COSMOS.md) owns the flight dimension's
sky independently. It shares the quality setting, uses meter-based descriptors
and shares celestial exposure and bloom controls with the Overworld sky. The local
geometry-lighting pipeline and analytic scene shapes are bypassed there. The
explicit GLSL final-effect editor remains available. Environment overrides do
not replace the Rocket sky.

## Try it

In a creative test world, use the client commands:

```text
/astra-render environment planet
/astra-render flashlight true
/astra-render quality balanced
/astra-render status
```

**F8** toggles the flashlight (rebindable in Controls), including in the automatic
Overworld without selecting a preview profile. It has a 64-block soft cone, ignores
menu key presses and resets on disconnect. Active Iris packs own opaque lighting,
so the engine flashlight is unavailable with a pack active.

Walk into an enclosed, unlit space: the planetary profile darkens the view;
the flashlight follows the camera and illuminates the visible wall/floor with a
soft cone. `environment auto` restores automatic environment selection;
`environment off` disables Astra sky/lighting/composition. In the normal Overworld,
auto now uses the dedicated [solar sky](SOLAR_SKY.md): a [seasonal atmosphere](SEASONS.md), procedural clouds and Moon, a more visible
Overworld Sun, and the shared server-authored Sol event.
`environment off` restores vanilla Overworld sky/fog/lightmap behavior; it does
not pause the server's solar cycle. Explicit named previews remain available.

With server command permission, `/time set 6000`, `/time set 11800` and
`/time set 18000` show noon, sunset and night. The same sun direction drives the
sky, directional lighting and the ringed planet's shadow. These commands change
Minecraft's world time, not the engine's occupied-system evolution counter.
Planetary preview changes presentation of the current world; it does not generate
a planet surface or move the player into a new world.

Other session-local controls:

```text
/astra-render flashlight false
/astra-render lighting false
/astra-render bloom false
/astra-render quality low
/astra-render quality high
/astra-render environment astraengine:space
```

The quality budgets include the built-in sun and flashlight:

| Quality | Selected lights per frame | Contact-shadow samples per light |
| --- | ---: | ---: |
| low | 4 | 0 |
| balanced (default) | 8 | 8 |
| high | 16 | 16 |

Up to 256 submissions are considered per frame. IDs are unique within the frame;
first submission wins duplicate IDs. Directional sources rank first; local
sources rank by intensity, range and camera distance, with IDs breaking ties.
A local source can illuminate visible geometry even when its range does not
reach the camera. Sources beyond the view radius plus their own range are culled.
Budgets bound work; they are not a promise of a particular frame rate.

## Spatial galaxies and regions

The [universe atlas](UNIVERSE.md) supplies immutable galaxy transforms and named
region geometry to the same celestial pass as the body renderer. Different
oriented spiral, elliptical and irregular galaxies coexist in one coordinate
space. Emission/absorbing nebulae, stellar clusters, remnant shells and quasar
regions use those descriptors instead of following the camera as sky decorations.
Nuclear stellar light and structured dust replace the earlier smooth core.

Shared galactic coordinates are light-years; local body projection stays in
camera-relative meters. Public atlas geometry is derived from the saved seed
and generation version, while visits/navigation remain server-owned. The
renderer does not spawn worlds, mutate the catalog or unlock travel. The
supermassive black hole remains a physical-scale local body. Unresolved stellar
emission is a bounded representation, not every individual star in the galaxy.

All nine galaxy bounds are considered. Low/balanced/high quality uses 12/20/28
samples for an intersected disk and 10/14/18 for its nuclear population. Named
regions are ranked by angular importance, faded at the selection boundary and
limited to 12/18/24; intersected volumes use 12/18/24 samples. Remnant shells use
two analytic surfaces, and quasar jets use an analytic transverse integral to
avoid separated sampling bands. Local statistical stars traverse at most 40
spatial cells. These bounds do not establish a frame-rate guarantee.

The unresolved quasar core fades out near its local system, where the physical
black hole and disk supply the close view. Jet integration excludes a launch
cavity and uses only forward ray segments; entering the nucleus does not turn
the distant core's glow into an all-sky white field.

A connection-owned cache queries at most 27 nearby system descriptors per
four-light-year cell and draws up to 24 actual catalog star points. Legacy
points use the absolute Sol-centered 64-light-year zone, fading over four
light-years at its boundary; outside it, the shared galaxy population supplies
points. Selection depends on absolute position, so rebasing a flight origin does
not replace the neighborhood. Named cluster density also applies outside the
main galactic disk. Unresolved light and statistical stars represent the rest
of the population. Volume composition is approximately ordered from far to
near; this is artistic radiative transfer, not a full physical light solver.

## Celestial HDR and bloom

Rocket cosmos and the automatic Overworld sky render into owned linear RGBA32F
attachments. Scene, bloom and camera-meter storage retain both faint stellar radiance
and the bright solar disc. Cloud transport targets remain RGBA16F. A soft-knee bright
extract feeds a 4/5/6-level downsample/upsample pyramid at low/balanced/high quality.
Composition applies exposure once, then a per-channel highlight shoulder and display
conversion. Strong highlights can approach white. The foreground transport bridge
uses the matching inverse for already shaded host display pixels; geographic
material colors are decoded separately as bounded reflectance.
Physical catalog radii stay unchanged. The Overworld has an explicit apparent
Sun scale (default 3); Rocket Mode retains physical angular sizes. Bloom is a
separate image-space optical effect.

Bloom transfers a bounded fraction of extracted light into the blurred image:
`Lout = Lscene + 0.01 * strength * (blur(extract) - extract)`. It does not add a
second copy of the bright source. Extraction occurs before downsampling, and the
same extraction function removes light from the source during composition.
The default strength redistributes 0.65 percent; the maximum redistributes 4 percent.
Screen-edge clamping limits global flux conservation for offscreen halos.
The coarsest reconstruction uses a circular wing in full-frame pixel units, including
odd and rectangular targets. Its boundary mapping folds negative coordinates before
integer remainder, avoiding undefined GLSL behavior and mirrored secondary highlights.

The healthy Sol view has a separately registered shader compiled from the same shared
material, with unreachable eruption, black-hole and pulsar paths excluded. Only an exact
match to the immutable canonical Sol descriptor and the synchronized healthy source
selects it. Depletion, collapse, the flash, remnants, historical Sol definitions and
other systems use the complete program. A missing optimized program falls back to the
complete material; Minecraft owns both programs and replaces them on resource reload.

The private cosmos HDR attachment uses alpha as bloom eligibility. Geographic
Earth materials are excluded from bright extraction so reflected snow does not
become an emissive halo. Actual observed block emission retains separate eligibility.
Other celestial inputs retain eligibility one, and final sky composition
still writes opaque alpha. This metadata is not host-world transparency. Sunlight,
atmosphere and exposure continue to shade the non-emissive surface.

```text
/astra-render bloom true
/astra-render bloom-strength 0.65
/astra-render bloom-threshold 1.0
/astra-render bloom-radius 0.65
/astra-render exposure 1.0
```

These are defaults. Strength accepts 0..4, threshold 0.1..16, radius 0..1, exposure
0.1..4. `/astra-render bloom false` disables glow while keeping the same HDR scene
and exposure, for a direct comparison. `/astra-flight exposure` and the map's
Exposure button update this same value. Controls are session-local.

Without an active Iris pack, the celestial pass finishes before opaque terrain
and the HUD, so foreground blocks normally occlude its glow and HUD text does
not bloom. With a pack active, cosmos and resource-profile skies use late
clear-depth composition in other dimensions; the pack owns the Overworld sky even
when an Astra environment preview is forced. Resource reload,
resize, quality changes and logout release/recreate owned attachments; Minecraft
owns registered programs. Missing shaders or failed HDR allocation fall back to
the direct celestial shader. Strong optical bloom may scatter accretion-disc light
into a black hole silhouette. It is not a mask preserving every black pixel.

In canonical Earth charts without an active Iris pack, the surface sky blends into
that same physical cosmos view between16km and48km of physical altitude. The blend
acts on the final display image, after each celestial pass has completed exposure
and bloom; it does not attenuate scene radiance or repurpose the HDR alpha metadata.
Above48km the hidden low-altitude cloud pass is skipped. The background terrain
mesh remains valid across altitude-band transfers on the same cube face. The
camera and observer position use the chart offset and the synchronized Earth
rotation, including during inspection flight. Planetary opacity does not change
physical body radii. An active pack retains ownership of the Overworld sky.
Native composition skips the expensive galaxy background only for rays proven to
be completely covered by canonical Earth. Near-orbit and surface views use the
same conservative relief shell, pixel-coverage bounds and floating-point margin;
uncertain rays retain the full background. This changes no terrain or cloud sample
budget. Each draw explicitly selects its render context, and active shader packs
retain the previous distant-only eligibility.
In separate upper Earth chart dimensions, the same16-to48km blend runs after pack
finalization. It mixes complete display colors only where host depth is clear;
pack terrain and other written depth remain untouched. Partial opacity is applied
against the captured host image, so it cannot darken the transition by blending
the orbital sky against an empty black target.

This HDR path is specific to celestial rendering. The separate profile-based
opaque-world lighting/editor pipeline below still consumes Minecraft's LDR color;
it does not gain deferred materials, transparent relighting or GI from this change.

## Planetary atmosphere and camera exposure

The [Earth optical model](EARTH_ATMOSPHERE.md) integrates the spherical air column
and solar transmission before display composition. Bound Earth charts use the
same optical coefficients, physical radius, spherical horizon and solar source
as orbit, including when clouds are disabled. Unbound host worlds retain their
existing atmosphere presentation. Canonical Earth clouds share
a body-fixed density field between the surface sky, distant terrain and orbit.
Their shadows affect the analytic and distant planetary surface, while their
volume obscures the host scene using its copied depth. Individual Minecraft
blocks do not yet receive spatial cloud shadows. Local block emission remains
owned by the host and is not darkened as a substitute for those shadows.

The surface sky and orbital view share an optional camera meter:

```text
/astra-render auto-exposure true
/astra-render exposure 1.0
```

Fixed exposure remains the default. When enabled, the meter measures the complete
celestial HDR image before bloom and applies one exposure to the image and its bloom
at final composition. The manual exposure value becomes compensation; it is never
applied separately to the stars, atmosphere, clouds or terrain. The hand, HUD,
Minecraft block rendering and shader-pack materials retain their own rendering.
`auto-exposure false` restores fixed exposure and retires the adaptation history.

One client-owned camera locks its gain at the beginning of a host frame. Surface
sky, orbital sky, owned distant Earth materials and foreground cloud radiance use
that same gain. At frame end,
the meter samples the linear blend of the two celestial HDR sources using the
actual surface-transition opacity and adapts once for the next frame. It borrows
the existing scene textures; no extra full-frame blend target is allocated. The
first frame after resetting history uses fixed exposure. The existing transition
still blends completed display images; this does not make the host LDR path a
single physical HDR composition.

Earth's captured material palette is a display-encoded reflectance proxy, not
an already shaded camera image. Its gamma-2.2 decode is bounded at 0.90; the
neutral cloud-particle coefficient is 0.95. Both consume the same relative solar
irradiance. These are declared renderer approximations, not measured spectral
albedos. The native distant Earth mesh uses the orbital Sun direction, direct
transmission, diffuse sky irradiance and water reflection before the shared
display transform. It borrows existing optical storage and camera history.
The nearby voxel join retains host display lighting and transitions to the owned
material between 0.9 and 1.8 times the host far plane. Native landscape remains
an LDR target, retains its earlier display-space haze approximation, and does not
contribute a complete linear terrain image to the celestial meter. These limits
remain part of visual qualification.

The GPU reduces every HDR scene pixel through bounded 4-by-4 blocks into one
pixel. Additive statistics retain total linear luminance, pixel count and a
geometric mean weighted by the square root of luminance. This subject-metering
heuristic prevents black space from dominating a resolved planetary scene.
Its effective-coverage estimate smoothly fades subject weighting between 0.1%
and 5%; an all-pixel arithmetic-luminance floor retains tiny bright sources.
These are camera-policy choices, not measured sensor characteristics. Uniform
fields retain their luminance, and scaling an unchanged scene shifts exposure
by the corresponding number of stops. Changing scene composition can also change
the meter's weighting. Odd edge pixels and small sources are never skipped.

Meter gain is bounded to -20..20 stops and adapts in logarithmic stops, with
0.35-second darkening and 1.5-second brightening response constants. Active slow
frames retain elapsed-time response with a one-second suspension ceiling; paused
or unrendered frames do not accumulate adaptation time. Resource reload,
resize and disconnect release its private targets; no production GPU readback is
needed. If allocation fails, the renderer retains fixed exposure until reload.
This follows the [luminance metering approach described by Filament](https://google.github.io/filament/main/filament.html#imagingpipeline/physicallybasedcamera/automaticexposure),
using renderer-relative radiance. It does not claim calibrated ISO, shutter speed,
sensor noise, motion blur or a complete photographic camera model. The existing
stellar background has not become a measured photometric catalog. Resolved stellar
discs and unresolved catalog-star kernels share an integrated-flux convention tied
to the existing Earth solar irradiance reference. Procedural galaxy radiance has an
explicit artistic calibration; it is not a measured sky survey.

When canonical Sol Earth is the final visible body and atmosphere, with no lens
and the observer above the cloud shell, the main terrain draw captures its actual
mapped endpoint and clear-air color together. Cloud transport uses that endpoint
at full viewport resolution, then combines premultiplied radiance and transmittance
with the same-frame surface. It does not march terrain a second time or reconstruct
thin clouds from neighboring low-resolution pixels. The two owned color/depth
targets use about 63.3 MiB at 1920 by 1080. Allocation failure uses direct integration.

Other eligible orbital views retain the conservative nominal half-resolution pass
above 24 km: shell, depth and terrain checks select reconstruction or direct
integration. Uncertain foreground geometry and nearby observers remain on the
appropriate direct path. Both paths share weather, solar source and air transport;
there is no simulation state or temporal history. Resize, reload and logout release
owned targets. These choices preserve coverage, but do not establish a frame-rate
guarantee or complete the ongoing cloud appearance work.

## Celestial lens and disk

CosmosRenderer extracts immutable camera-relative frames on the render thread.
CPU subtraction/normalization uses double meters. The shader receives direction,
physical radius/distance and center distance in units of the nearest black hole's
distance. A single analytic lens bends the procedural background and farther
celestial bodies; direct foreground sphere intersections protect nearer surfaces,
including a larger body whose center lies behind the lens. This is bounded to the
existing twelve-body frame. It is not a general multi-lens or transparency solver.

The black-hole material shares one layered emissive disk between its direct and
inclination-dependent lensed images. Orbital asymmetry follows the disk plane,
and finite visual thickness avoids the disappearing exact edge-on view. Physical
catalog radius remains the horizon radius; the larger apparent capture silhouette
is a presentation calculation. Near/inside-horizon diagnostic views have a finite
dark fallback, while server navigation still prevents normal body entry.

The lens uses Schwarzschild-inspired capture and disk scales, with a bounded
analytic deflection and finite-source image approximation. It does not integrate
null geodesics or claim scientific image accuracy. Ordinary Minecraft geometry,
hands and HUD are drawn later and are not refracted. Non-overlapping celestial
objects retain center-distance painter order outside the primary lens; intersecting
disks/rings do not have a general per-pixel transparency ordering solution.

Star footprints are computed before stochastic branching. Ring material filtering
uses an explicit angular footprint rather than derivatives inside intersection
branches. Interior sphere exits use the exit surface normal, and direction basis
fallbacks cover pole-aligned views. These controls bound numerical edge behavior;
they do not guarantee alias-free images at every distance or on every GPU.

## Profiles supplied by resources

Put a JSON resource at `assets/<namespace>/environments/<name>.json`. It becomes
`<namespace>:<name>` and appears in command suggestions. For automatic application
in a dimension `<namespace>:<path>`, give its profile the same ID. In the absence
of a matching dimension profile, Astra systems use `astraengine:space`, and other
worlds retain their vanilla environment, except for the dedicated automatic
Overworld solar sky described above. Transit retains the space fallback.
The Overworld sky hook yields to an explicit `minecraft:overworld` resource-profile
mapping in auto mode, including its solar fog/lightmap corrections. Explicit named
environment selections also preview their profile instead of the solar sky.

Example `assets/example/environments/ringed_world.json`:

```json
{
  "version": 1,
  "planetary": true,
  "ambient": 0.72,
  "sun_strength": 1.8,
  "exposure": 1.0,
  "bloom": 0.28,
  "cave_floor": 0.015,
  "rings": true,
  "ring_tilt": 0.5
}
```

`planetary` selects the day/night atmosphere and Minecraft day-time sun path;
false selects the space presentation. `ambient` scales the already shaded world
image (0..2), `sun_strength` scales additional sun lighting (0..8), `exposure`
controls final display exposure (0.1..4), and `bloom` controls bright-pass glow
(0..2). `cave_floor` (0..1) is the minimum multiplier for enclosed views.
`ring_tilt` (0.05..1) sets the ring plane's Y component before normalization;
it is a dimensionless artistic parameter, not an angle. Omitted values use the
built-in space or planet defaults. Nonfinite, wrong-type and out-of-range values
are rejected. This version has a fixed procedural ringed-planet appearance;
arbitrary body layout/material definitions are not yet a profile feature.

F3+T reloads profiles and shaders. Up to 256 profiles are supported. Profiles are
parsed off-thread and published together. One invalid profile preserves the
previous entire set and reports a specific error in the log. Removing a selected
custom profile returns that world to vanilla rendering until a valid selection
exists. Profiles contain presentation data only and do not create dimensions.

## Submit a light from another mod

Register the listener only from a physical-client entry point, on
`NeoForge.EVENT_BUS`. The event runs on the render thread once per rendered
Astra environment frame. Submit current lights each frame; do not keep the event,
collector or ClientLevel in a global cache. A consumer owns the persistent identity
and logical lifecycle of its machines/entities; this event only extracts visuals.

```java
NeoForge.EVENT_BUS.addListener((CollectSceneLightsEvent event) -> {
    if (!event.level().dimension().location().toString().equals("astraengine:alpha")) {
        return;
    }
    event.collector().add(SceneLight.point(
            "example:reactor_light",
            new LightVector(8.5, 83.0, 8.5),
            new LightVector(0.1, 0.6, 1.0),
            2.0f,
            16.0f));
});
```

The imports live in `dev.lexawhatt.astraengine.client.lighting`. These classes are
client API, not additions to the common/server `AstraSystems` API. Never register
this listener from common startup on a dedicated server.

`SceneLight` is immutable and validated. Position and range use world blocks;
RGB is a nonnegative source-color coefficient up to 4 per channel; intensity is
0..16. Source values are visual coefficients, not calibrated photometric units.
The current composite augments Minecraft's already shaded display color.
Directions are normalized automatically. A directional light points **toward**
the source. A spot direction points **outward from** its source. Spot inner/outer
half-angles are degrees, `0 <= inner < outer < 90`. Range is at most 256 blocks.
Set `contactShadows` false for sources that should skip screen-space shadowing.

`collector.add` returns whether the light is currently selected; a later stronger
candidate can displace it. Zero-intensity, duplicate, invisible-range and excessive
submissions return false. Invalid numeric input throws. The engine seals the
collector after dispatch; later mutation throws. The built-in flashlight is an
ordinary spot source at the camera. It has a 28-block range, 12/23-degree cone,
and no contact-shadow march because visible surfaces already lie on camera rays.

## Render ownership and limits

The automatic Overworld solar sky uses `DimensionSpecialEffects.renderSky`,
replacing the host celestial draw rather than adding a second Sun after it.
Minecraft retains precipitation, weather scheduling and terrain. Procedural
[volumetric clouds and shafts](SEASONS.md#volumetric-clouds-and-light-shafts) replace
the block-cloud draw while automatic sky is active. The registered Overworld effect
also adjusts visual fog and, when lighting is enabled, subtracts the diminished
sky contribution from the client lightmap while preserving the block-source
contribution. A bounded solar flash follows sky visibility and the Sun's height.
Fully unlit enclosed lightmap cells also lose the pre-gamma ambient boost; block-lit
texels and night vision are preserved. Atmospheric fog follows local sky access.
These changes do not alter server sky/block light, mob spawning or world time.
With an unavailable sky shader, the sky/fog/lightmap follow their vanilla paths.
With an active Iris pack, Astra yields Overworld sky, clouds, fog, lightmap and
aerial transport to the pack, including with a forced environment preview.
The server keeps its seasons and
stellar state, but the pack does not automatically consume them. Other mods
replacing the same Overworld effects need separate compatibility work.

The automatic Overworld first computes reduced-resolution cloud/air transport in
an owned RGBA16F target and composites it into the celestial HDR sky before bloom.
Cloud density uses one immutable CPU noise field and an owned RG8 texture shared
by body, sunlight and shaft rays. Padded tiles contain adjacent Z slices; hardware
XY filtering and explicit Z interpolation preserve periodic borders. The texture
survives attachment resizing, while reload/logout releases it. Allocation retains
pixel-unpack state and uses the existing layered fallback on failure. It is not a
Minecraft-owned registered texture or a source of simulation state.
At `AFTER_WEATHER`, the renderer preserves opaque world depth before Minecraft's
Fabulous transparency resolve can replace it with fullscreen-quad depth.
Native distant terrain receives its cloud transport immediately after its
`AFTER_SKY` draw, before the already-clouded orbital image is blended over it.
This early composition uses only the native terrain's current depth.
At `AFTER_LEVEL`, a second RGBA16F transport target integrates only up to that preserved
opaque scene depth, then composes with depth-aware reconstruction before the local
GLSL editor effect. It never reuses native terrain depth, so the orbital background
does not receive clouds twice during the surface transition. Pixels without host
depth retain their exact color. Both passes reuse the same transport attachments
and frame-locked camera gain. The
renderer owns these two targets plus a full-size color/depth copy, preserves host
depth, and releases attachments on reload, resize, logout and deactivation.
No temporal history or offscreen terrain shadow map is maintained.

The following pass sequence applies to the resource-profile environment layer
and the first persistent Astra worlds when no Iris pack is active:

1. `AFTER_SKY`: a full-screen shader reconstructs view directions without camera
   translation. It draws stars, planets, sun/remnant, atmosphere and rings. A ray
   from each ring fragment toward the sun is intersected with the planet sphere,
   producing a geometric, moving shadow on the ring without entities or chunks.
2. `AFTER_BLOCK_ENTITIES`: copy color and depth to an owned target. Reconstruct
   positions/normals from depth and add directional/point/spot lighting to opaque
   visible surfaces. The pass samples copied attachments, never its output.
3. `AFTER_LEVEL`: copy scene color, run two half-resolution bloom passes, then
   compose exposure/glow into the main target. Hand and HUD render afterward.

Stages and reload registration use NeoForge's public hooks; signatures and order
were checked in the pinned local sources and the upstream
[render event](https://github.com/neoforged/NeoForge/blob/1.21.1/src/main/java/net/neoforged/neoforge/client/event/RenderLevelStageEvent.java)
and [reload event](https://github.com/neoforged/NeoForge/blob/1.21.1/src/main/java/net/neoforged/neoforge/client/event/RegisterClientReloadListenersEvent.java).

The renderer owns three intermediate targets, recreates them on resize, matches
main depth/stencil format, and releases them on reload/logout or deactivation.
Minecraft owns registered shader disposal. Passes restore framebuffer, viewport,
shader/program, texture bindings and depth/cull/blend state. Vanilla's spectator
PostChain is not replaced. A shader-load failure disables its affected passes.

This is an additive visual-light layer, not a deferred material renderer or GI.
Normals come from visible depth. Contact shadows cannot see offscreen occluders
and may show silhouettes/thickness artifacts. Camera skylight approximates cave
exposure; mixed indoor/outdoor views need per-surface visibility for higher fidelity.
Transparent materials, first-person hands and gameplay block light are not relit
by the opaque pass. Existing block emission/night vision are already in the input
image; extreme darkness profiles also attenuate that input. Added illumination
is softly compressed to preserve texture detail on strongly lit surfaces. Bloom uses LDR source
color and cannot recover clipped HDR energy. The celestial ring shadow is analytic
and independent of these screen-space limitations.

The [Sodium/Iris compatibility guide](COMPATIBILITY.md) records the optional
integration and its exact version/pack evidence. Active packs own opaque-world
lighting and profile post-processing; outside the Overworld, Astra draws
resource-profile skies through a depth mask at `AFTER_LEVEL`, then consumer
ships/eligible local shapes and the explicit
GLSL editor effect. These late visuals are not pack materials or shadow casters.
Distant-terrain renderers, unlisted packs, arbitrary hardware and extreme scene
sizes require separate compatibility/performance verification. The current extension
surface is lights and environment profiles; arbitrary user-defined render-pass
graphs, shadow maps, voxel GI and planetary world generation remain future work.


## Consumer-supplied ship visuals

The [ship visual API](SHIP_RENDERING.md) supplies immutable geometry, materials and
transforms to one engine-owned renderer. It intersects cylinders, frustums and
boxes in GLSL and writes scene depth at `AFTER_BLOCK_ENTITIES`, before opaque
lighting. With an active Iris pack, collection and drawing move to `AFTER_LEVEL`
after pack composition and never run during shadow extraction. It also supports
bounded GUI preview and analytic visual picking.

Consumers submit frame snapshots through a client collection event; the renderer
has no construction catalog, engineering statistics, deployment entities or
persistent ship state. Consumer code owns authoritative movement, synchronization
and collisions. The same draw path runs in the physically bounded flight world.
Minecraft owns registered programs; AstraEngine owns preview/world-copy targets.

## Bound Earth distant terrain

`ContinentalLandscape` samples the saved continental field into 128 connected radial
rings with 256 angular sectors. One render-owned request runs on the host background
executor; no worker reads chunks or touches GL. Positions subtract a double-precision
sea-level anchor before narrowing. The same near-chart/far-tangent bridge is retained
through moving-origin rebases. A 128 m movement threshold requests a replacement;
old valid geometry remains visible while it is built. No new terrain identity or
world generation authority is introduced.

The orbital height cache retains four 513-square detail tiles. Their sampling
spacing expands in bounded powers of two with the geometric horizon, with
hysteresis and one cancellable background request. Heights and spacing install
atomically; ground-level sampling is unchanged. Shading normals use the represented
cell size to avoid differentiating the coarse bilinear field at a sub-cell scale.
This changes presentation coverage and shading, not saved heights or collision.

The flat-to-tangent join runs from 512 m to 32.768 km with a smooth weight in
logarithmic radius. At a cube corner the storage chart can stretch radial distances
by three; a smoothstep in linear radius can fold triangles while removing that
stretch. The logarithmic transition keeps the radial strips ordered and prevents
an artificial interior horizon. This is a presentation join, not a change to saved
terrain heights, block ownership or collision.

`EarthLandscapeRenderer` draws that mesh into a private color/depth target at the
main viewport size, using its own 4,000 km far plane. Only covered pixels compose at
AFTER_SKY. Host opaque terrain draws afterward. The host depth buffer
and projection remain unchanged. Atmospheric transport receives a borrowed depth
texture plus its actual inverse projection for this frame; it reconstructs distances
separately and lets host geometry cover the background. Raw depths are never compared.
Reload/logout/context retirement dispose owned mesh/targets and cancel requests.
Program disposal remains Minecraft-owned. Allocation failure falls back to host
terrain until reload. Shader packs keep their existing ownership and suppress this
native background; this is not a general pack terrain/shadow integration.
The near coverage mask excludes land only inside the current storage band and
native far-plane bound. A bounded 16-to-48-meter neighborhood checks existing
client chunks, actual top heightmaps and the host renderer's compiled-section
state before yielding to nearby geometry. Seven row masks cover at most 7 by 7
chunks relative to the eye. Each chunk can yield independently after its four corners
and center have compiled surface sections. Missing/unmeshed terrain retains the
background; these checks never request chunk generation. The far-plane bound is
also capped by native render distance.
Background water remains beneath translucent host fluids. Looking down from an
upper band retains the geographic ground below that band. At or above 48 km, a
ready opaque Earth sky can suppress the hidden geographic background in the same
render event. Its mesh and targets remain available for descent. Missing programs
retain the background, and shader-pack composition never enables this suppression.

Distant Horizons integration is retired. Native geographic geometry and actual
host chunks provide the planetary view; no additional masking fog is introduced.
