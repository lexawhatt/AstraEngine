# Verification

AstraEngine has model tests, dedicated-server GameTests and a phased native
client fixture. The integration fixtures use the verification source set under
`src/verification/`. Commands below run from the repository root.

## Model and server

```sh
./gradlew test
./gradlew runVerifyServer -PverifyServerDirectory=Workflow/verification/server-01
```

Use a fresh server directory. The Gradle task rejects an existing world and
requires a completed, nonempty GameTest report. Coverage includes serialization,
payload validation and transfer recovery. Minecraft 1.21.1's GameTestServer
omits datapack dimensions during world creation. The client fixture exercises
travel across real dimensions and persistence of placed blocks.

## Native client

Use a fresh directory for each independent scenario. Run related phases in the
listed order with the same directory so later launches reopen the original
save. For example, the connected planetary journey requires two launches.

```sh
./gradlew runVerifyClient -PverifyDirectory=Workflow/verification/journey-01 -PverifyPhase=earth-journey-create
./gradlew runVerifyClient -PverifyDirectory=Workflow/verification/journey-01 -PverifyPhase=earth-journey-restart
```

The first phase crosses an Earth seam, ascends to space, reaches the Moon,
places a block and returns to the original Earth build. Restart checks the
saved edits and returned pose. The task requires a fresh completion marker for
the selected phase. Screenshots are written under the fixture's `evidence/`
directory when the scenario captures them.

| Subsystem | Phase or ordered sequence | Coverage |
| --- | --- | --- |
| Fixed persistent worlds | `create`, `restart`, `interrupt`, `recover` | Evolution, isolation, modified blocks and interrupted transit |
| Planetary topology | `earth-crossings` | Walking across faces, poles and altitude bands |
| Surface entry | `earth-space-boundaries`, `earth-space-rotating`, `earth-space-pack` (independent) | Free crossing, rotation and active-pack composition respectively |
| Earth block operations | `earth-interactions`, `earth-interactions-restart` | Real neighboring blocks and persistence |
| Solid bodies | `solid-planets-create`, `solid-planets-restart` | Independent Moon and Europa terrain and inventories |
| Distant rivers | `earth-rivers-distant` | Native v4 channel views at 5, 10 and 15 km mesh-anchor offsets |
| Collision | `earth-platform-collision` | Platform collision below an altitude seam during inspection and ordinary gravity |
| Local lighting | `lighting` | Profile rejection, light budgets, reload, resize and graphics-mode changes |
| Scene authoring | `editor`, `editor-restart` | Draft editing, GLSL compilation and saved presets |
| Flight session | `cosmos`, `cosmos-restart` | Scale, discovery, saved navigation and recovery |
| Body approach | `approach` | Camera alignment, cancellation and return to manual control |
| Celestial API | `celestial-api`, `celestial-api-restart` | Public creation, private discovery and retained definitions |
| Galactic navigation | `galactic`, `galactic-restart` | Swept manual arrival, fast-travel authorization and exact saved pose |
| Atlas | `atlas`, `atlas-restart` | Public chart requests, first visits, region interiors and persistence |
| Celestial rendering | `celestial` | Lensing, disk orientation, overlapping bodies, reload and resize |
| Satellites and evolution | `celestial-polish` | Moon approach, satellite framing and controlled solar samples |
| Pulsars | `pulsar-create`, `pulsar-restart` | Manual entry from a staged nearby position and saved return |
| Lunar and pulsar visuals | `lunar-pulsar` | Controlled lunar phases, beam angles and bloom comparisons |
| Solar event | `solar`, `solar-restart` | Overworld rendering and persistent evolution |
| Ship rendering | `ship-visual` | Consumer geometry, preview picking, depth and reload |
| Orbital surface edits | `earth-orbital-edits-create`, `earth-orbital-edits-restart` | Saved landmark color and emission on a clear line of sight, atlas reuse, removal and reload |
| Camera | `camera`, `camera-restart` | Free-camera and HDR behavior |
| Solar audio | `audio` | Playback requests, single impact and voice cleanup |
| Iris | `render-compat` | Active-pack ownership, toggles, shadow isolation and preview depth |
| Earth rendering | `earth-core-occlusion`, `earth-relief-cost` (independent) | Coverage at the limb and controlled GPU timing comparisons |

Select `-PverifyGraphics=fabulous` for a Fabulous run or
`-PverifyHeap=12G` to override the default 4 GiB fixture heap. Pack-dependent
phases require the optional mods and pack in their own test profile. Follow the
[compatibility setup](COMPATIBILITY.md#reproduce-the-native-scenario).

### Earth flight frame profile

`earth-space-profile-rotating` runs the same two rotating Earth crossings as
`earth-space-uncapped-rotating`. Both select a 260 FPS limit and disable VSync
in the fixture. The profiling phase additionally writes `evidence/flight.jfr`.
`astra.FlightFrame` records the end-to-end frame interval, client render callback
duration and dimension changes. `astra.FlightGpuSpan` records the elapsed GPU
timestamp interval between render callbacks. Match the records by body, stage
and frame index. Body 0 is the lowland route and body 1 is the ocean route.
Stage 6 is ascent and stage 9 is return. The GPU interval can include idle time
between submitted commands. Queries are read only when available. A missing GPU record
means no timing was collected for that frame. JVM execution samples and GC
pause events share the recording clock. The profile also records weighted JVM
allocation samples, chunk generation stages and region-file reads and writes.
Concurrent chunk events describe worker activity. Their durations can overlap.

To compare the same route after saving, run the first phase to completion and
append `-restart` to its phase name on the next launch. Use the same
`verifyDirectory`, heap, mod set and graphics settings. The restart requires
the first phase's completion marker and world. It writes its measurements and
screenshots under `evidence/revisit/`. Run the uncapped pair in its own
directory for frame pacing without profiling overhead. For the 30-45 FPS
flight target, report the shares of frames exceeding 33.33 and 22.22 ms,
p95, p99 and the longest frame for each measured route.
The rotating flight fixtures accept `-PverifyFlightQuality=low` or
`-PverifyFlightQuality=medium` for the standard 1280x720 comparison. The report
records the active quality and actual window dimensions. Use the same values
on each launch in a comparison. Count complete one-second intervals with fewer
than 30 frames to distinguish isolated stalls from sustained slow flight. On Java 21,
`-PverifyFlightZgc=true` selects generational ZGC in the test client JVM and
enables its GC log. The default uses the JVM's ordinary collector. For example,
use `-PverifyHeap=12G -PverifyFlightQuality=low -PverifyFlightZgc=true`
on both launches to repeat the Low-quality comparison. With
`-PverifyFlightDescent=true`, the lowland run continues inward from the shell
at 2,560 m/s, requests 320 m/s below 4 km, and records a separate interval
distribution until it reaches the last 64 m above the locally loaded host surface.

## Interpretation

Functional travel scenarios establish state, collision and recovery behavior.
They do not measure frame-time percentiles or checkpoint latency. The Earth
occlusion timing comparison disables clouds. For performance comparisons,
record the scenario, world, source revision, heap, graphics settings, mod set,
hardware and sample distribution alongside the result.

Flight performance qualification uses Low and Medium separately. High and Ultra are image-quality profiles.
