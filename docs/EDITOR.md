# Client scene and shader authoring

The local authoring interface is available in a loaded world through
`/astra-editor` (default binding F7). The client owns the draft, its undo
history and the compiled shader. Closing the editor retains the draft and
returns camera control. The server continues to run.

## Scene model

A draft contains up to 16 analytic shapes and 16 lights. Hidden objects count
toward the limit for their type. New objects start six blocks ahead
of the camera. A property edit validates all submitted fields before changing
the scene. History retains up to 64 changes. A new edit clears redo history.

| Property | Representation and bounds |
| --- | --- |
| Position | Blocks in the draft's dimension |
| Rotation | Degrees about local X, Y and Z, composed as `Rz * Ry * Rx` |
| Scale | Half-extents for sphere, box, ring and disk geometry |
| Ring and disk | Local XZ plane. Ring inner radius is a fraction of the outer radius in `0..0.95` |
| Color and glow | RGB components in `0..1`. Glow increases shape color before lighting and bloom |
| Lights | Point, spot or directional. Intensity `0..16`, local range `0.1..256` blocks |
| Direction | A spot points along local `+Z`. A directional vector points toward the source |
| Spot cone | The outer angle exceeds the inner angle and is below 90 degrees |

Opaque shapes respect scene depth and supply depth to the lighting pass. Local
illumination requires a light source. Draft lights share the per-frame selection
budget of 4, 8 or 16 with built-in and consumer lights. In the automatic
environment an active scene enables lighting and retains the default sky.
Disabling the Astra environment disables shapes and lighting. The fragment
effect has a separate enable state. See [rendering](RENDERING.md).

## Presets and lifetime

Version 1 JSON presets reside in `config/astraengine/scenes/<name>.json` under
the game directory. Names use lowercase ASCII letters, digits, underscores and
hyphens. The size limit is 1 MiB. Saves atomically replace the named preset.
Background reads validate the file and dimension before applying a result.
A rejected read or validation error preserves the current scene.

Changing dimension hides the preview. Returning to its dimension restores it.
A new scene starts an empty draft in the current dimension. Disconnect clears
unsaved changes and history. Loading a saved preset requires explicit selection,
including when different saves use the same dimension ID.

## Fragment shader interface

The engine supplies the vertex stage. The editable GLSL 150 fragment stage
runs after world composition and bloom and before the hand and HUD. Applying
source compiles and enables the effect in the current dimension. A failed
compile or incompatible interface retains the last valid program and reports
the driver diagnostic.

| Name | Type / meaning |
| --- | --- |
| `texCoord` | `in vec2`, UV 0–1 with a bottom-left origin |
| `clipPosition` | `in vec2`, screen coordinates −1…1 |
| `SceneColor` | `uniform sampler2D`, copy of the color before the effect |
| `SceneDepth` | `uniform sampler2D`, nonlinear OpenGL depth 0–1 |
| `Time` | `uniform float`, seconds since the last Apply |
| `ScreenSize` | `uniform vec2`, framebuffer size in pixels |
| `InverseViewProjection` | `uniform mat4`, reconstructs camera-relative position |
| `ViewProjection` | `uniform mat4`, transforms back into clip space |
| `fragColor` | `out vec4`, final color |

Only declared and active built-ins with matching types can be bound. Additional
active uniforms and built-in uniform arrays are rejected. The example reads
the composed color, reduces saturation and preserves alpha.

```glsl
#version 150
uniform sampler2D SceneColor;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec4 source = texture(SceneColor, texCoord);
    float gray = dot(source.rgb, vec3(0.2126, 0.7152, 0.0722));
    fragColor = vec4(mix(source.rgb, vec3(gray), 0.65), source.a);
}
```

Shader presets are UTF-8 `.fsh` files under `config/astraengine/shaders/`
with a 64 KiB size limit. Loading replaces the editor text. Applying the text
is a separate operation. A resource reload releases the compiled program and
retains the source for recompilation. A dimension change hides the effect
outside its owning dimension. Disconnect discards unsaved text.

The fragment shader executes on the local GPU without an execution-cost bound.
Contact shadows are screen-space. Composition with transparent geometry and
shader packs requires validation on the target renderer.
