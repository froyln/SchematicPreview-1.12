# Earlier preview rendering improvements (historical)

This file records the earlier rendering, browser, and export work. The newer
browser/fullscreen requirements are specified in
[`docs/browser-fullscreen-rework-plan.md`](docs/browser-fullscreen-rework-plan.md)
and take precedence where they differ. In particular, this file's old image
brightness/gamma filter and preset-only controls are historical behavior; the
new rework replaces them with schematic lightmap controls and editable fields.

## Earlier fullscreen controls and transparent GIF work — completed

Implemented: fullscreen now uses a responsive collapsible panel with Camera,
Appearance, and Export groups, including Tab/Shift+Tab focus and Enter/Space
activation. GIF export captures transparency, applies a documented binary-alpha
cutoff, reserves palette index zero for transparency, and clears prior frames
between captures. The pinned-JDK build and encoded GIF check pass. Runtime
validation in the authorized isolated instance's `test` world completed: the
panel worked at windowed and fullscreen sizes, keyboard collapse worked, and the
crop selection survived panel collapse and resizing. Fit, Current, and Crop
GIFs exported at 512×512 with 25 frames, 200 ms delays, infinite looping,
transparency index 0, and disposal method 2. Cancellation removed its temporary
file. The final isolated runtime pass also completed a resource reload (F3+T)
and rendered the largest available schematic in browser and fullscreen preview.
Preserve the existing preview, camera, and export behavior while replacing the
fullscreen toolbar with a modern, compact control panel built from the existing
MaLiLib widgets and the addon's own styling. Do not introduce a web UI or another
UI dependency.

1. Inspect the current controls and sketch the panel before implementation.
   Keep the scene dominant. Use a collapsible side panel with grouped Camera,
   Appearance, and Export sections; give the preview the remaining space.
2. Replace cycling buttons with clearly labeled selectors, numeric fields, and
   sliders where existing widgets support them. Show selected preset, brightness,
   gamma, rotation speed/direction, framing, dimensions, FPS, and duration directly.
   Keep Reset, Save PNG, Copy, and Export GIF easy to find.
3. Make layout responsive to window size and GUI scale. Use a scrollable panel
   when needed, readable spacing, consistent colors, visible hover/focus states,
   keyboard navigation, and tooltips. Preserve crop coordinates and camera state
   while collapsing, scrolling, or resizing the panel.
4. Show export readiness, progress, cancel, success, and actionable errors within
   the Export section. Disable unavailable actions with an explanation. Keep the
   controls visible throughout capture and encoding.
5. Make exported GIF backgrounds transparent by default. Reuse the transparent
   capture path, reserve a palette entry for transparency, and set the GIF
   transparency metadata. GIF has binary alpha: choose and document an alpha
   cutoff for water/glass/antialiased edges, preserving visible block colors as
   closely as possible. PNG continues to support partial alpha.
6. Ensure each GIF frame clears the previous frame using the correct disposal
   method, so rotation leaves no trails. Keep palette colors distinct from the
   transparent entry and verify Fit, Current, and Crop framing, looping, and
   cancellation with bounded buffering.

Acceptance: the panel is readable at small and large window sizes, every current
render/export option remains accessible, and camera/crop settings survive panel
layout changes. Exported GIFs have genuinely transparent background pixels in
every frame and loop without trails when composited over both light and dark
backgrounds. Check the real encoded alpha/palette/disposal metadata, not only the
preview appearance. Build with pinned JDK 8 and test only the isolated
`1.12.2-ai-masabehavior` instance's local `test` world with networking blocked.

Historical earlier-task instruction: the newer browser/fullscreen rework was
implemented directly in this checkout, as requested. The final isolated pass
below covers the resource reload and oversized-schematic checks from the prior
work.

## Previous implementation and evidence

Status: implemented. Renderer fixes, fullscreen controls, fixed-size PNG/GIF capture,
crop framing, and GIF encoding are integrated. The pinned-JDK build and GIF math,
sequence, and lifecycle checks pass. The requested isolated
`1.12.2-ai-masabehavior` instance runs SchematicPreview 1.0.1 with MaLiLib 0.54.0.
Its X11 window is accessible through `DISPLAY=:1`, despite the empty CUA inventory.
Runtime checks exercised chests, water/glass, end portals, fixed-size PNGs,
brightness/gamma, GIF completion/cancellation, side-panel hiding, Fit and Crop
exports, and crop movement. A real capture failure was found and fixed: LWJGL 2
requires 16-element buffers for the viewport/scissor glGetInteger calls. The
final isolated retest produced a 768x512, 25-frame looping opaque GIF and a
512x512 transparent PNG.

Evidence: `/tmp/capture-recovery-evidence/` contains screenshots, exported images,
GIFs, artifact hashes, build logs, and schematic palette coverage. The earlier
runtime checks exposed overlapping fullscreen controls, disappearing controls
during GIF capture, crop shrinkage on repeated resize layouts, and unintended
GIF alpha. These are tracked as observed defects, not compilation failures.

Available rendering cases in the requested isolated instance are `gray glass temp .litematic`,
`nether_portal_fbs.litematic`, and several chest-hall schematics. The earlier
`kisde Bulk 1.46M.litematic` path is not present there, so it was not loaded from
the normal instance. The supplied screenshots show glass and water overlap
artifacts and tiny redstone torches; their different camera angles make the
brightness difference inconclusive. Blocks use the shared
`BlockRendererDispatcher` VBO path.

Implement the steps below in order. Reuse the existing renderer, preview cache,
camera controls, and render-frame capture path. Keep Java 8 and LiteLoader 1.12.2
compatibility, and follow the clean-room rules in docs/development.md.

## 1. Investigate and fix texture glitches

1. Reproduce the reported glitches with a small schematic containing glass,
   water, leaves, redstone, slabs, chests, and end portals. The supplied views
   show glass/water overlap artifacts, a thin line in a front view, and a
   redstone torch that becomes unreliable when the whole schematic is framed
   small. The torch may be a separate subpixel-resolution issue.
2. Compare browser previews, fullscreen previews, and saved PNGs while rotating
   the same schematic. Record affected blocks and conditions before choosing a
   fix. The screenshot pair uses different views, so directional face shading
   remains a possible explanation for the brightness difference.
3. Trace all callers of the affected rendering code. Investigate block VBO
   attributes, cutout rendering, texture filtering, neighboring block states,
   and GL state handling; these are hypotheses, not confirmed causes.
4. Fix each confirmed cause in the shared rendering path, preserving the existing
   safeguards around texture units, alpha testing, tile entities, and capture.

Acceptance: reported glitches no longer reproduce in any preview or export.
Opening or capturing a preview leaves the surrounding GUI and world rendering
correct.

## 2. Preserve sharpness when resizing

Finding: the fullscreen/side-panel `PreviewWidget` already sizes its FBO by the
Minecraft GUI scale factor, but shared list/tile previews rendered at logical
GUI dimensions and stretched that lower-resolution texture. `PreviewCache` now
renders and blits those thumbnails at physical pixel dimensions. The change is
compiled but still needs a GUI-scale/window-resize check in-game.

1. Reproduce quality loss while resizing the Minecraft window and changing GUI
   scale, in both the browser and fullscreen.
2. Inspect framebuffer dimensions, resize handling, and blit filtering for
   undersized buffers, stretching, or reuse of stale dimensions.
3. Match preview framebuffer resolution to its displayed size in physical pixels
   and recreate it when those dimensions change.
4. Preserve Minecraft's appropriate texture filtering and mipmap behavior.
5. Keep export dimensions independent of window size, using the capture controls
   introduced in step 6.

Acceptance: resizing introduces no extra blur, unintended pixelation, or stale
low-resolution frames. A smaller preview necessarily contains fewer pixels, but
remains sharp at that size. Shrinking the window does not reduce a fixed-size
export's resolution.

## 3. Render connected chests correctly

**Confirmed root cause:** Minecraft 1.12's `TileEntityChestRenderer` skips both
metadata/facing lookup and `checkForAdjacentChests()` when a chest tile entity
has no `World`. Preview tile entities are intentionally created with
`TileEntity.create(null, tag)`, so the renderer uses metadata `0` and always
chooses the single-chest model. Merely returning adjacent chests from
`SchematicBlockAccess` cannot fix this, because the vanilla renderer never asks
the schematic access for neighbors.

Implemented: `PreviewRenderer` sorts translucent quads from the active camera
before drawing and uses vanilla `ModelChest` and
`ModelLargeChest` directly for schematic chest blocks, deriving facing and
compatible neighbors from schematic block states. Build passes; visual checks
for pair alignment, trapped-chest texture, and region-boundary pairs remain.

1. Trace chest positions, facing, and neighboring tile entities from schematic
   data through `SchematicBlockAccess` into the tile entity renderer.
2. Confirmed the null-world tile entity path skips vanilla chest neighbor
   discovery; the preview now derives chest pairs from schematic states.
3. Resolve valid chest connections from schematic blocks, including connections
   across region boundaries. Reuse vanilla chest models and rendering.
4. Test single and double chests in every direction, normal and trapped chests,
   and adjacent incompatible chest types.

Acceptance: connected chests have the correct combined model, texture, and
orientation in browser previews, fullscreen, and exports. Single chests remain
correct, and unrelated chests are not joined.

## 4. Hide the small browser preview without losing fullscreen

Implemented: the Menu setting `Show browser side-panel preview`
now hides the side-panel scene while leaving the fullscreen button in place.
It updates live when the setting changes. Build passes; visual checks remain.

1. Add a `Show browser side-panel preview` option to the addon's Menu settings,
   accessible through the existing Litematica configuration flow.
2. When disabled, omit the live side-panel render and retain an `Open fullscreen
   preview` button for the selected schematic.
3. Make fullscreen opening independent of creating a small preview first.
4. Keep list/tile thumbnails controlled by their existing layout setting.
5. Refresh the browser when the option changes and release resources owned by
   the removed widget without invalidating resources still in use.
6. Add the config category entry and English name/comment translations.

Acceptance: the small side-panel render can be disabled while fullscreen remains
available. Selection changes, directory navigation, and toggling the option work
correctly.

## 5. Earlier image brightness and gamma controls (superseded)

This earlier image-filter implementation was replaced by the newer plan's
schematic lightmap controls. Do not use its post-process behavior as the current
acceptance target.

1. Add brightness and gamma controls plus a Reset button to fullscreen.
2. Apply adjustments only to that fullscreen preview and its exports; preserve
   Minecraft's own gamma, world lighting, and browser thumbnail appearance.
3. Use a common adjustment path for block geometry and tile entity rendering,
   preserving alpha for transparent PNG captures.
4. Preserve control values during resizing and define a predictable reset when
   opening another preview.
5. Add translated labels, tooltips, and any persisted config entries required.

Acceptance: adjustments are consistent between the fullscreen image and exports,
with no lighting changes leaking into the game or other previews.

Earlier scope: these controls adjusted image brightness and gamma. The current
specification instead requires the preview's actual lightmap stage.

## 6. Add capture sizing, framing, cropping, and preset views

Implemented: fullscreen has fixed output dimensions, Fit/Current/Crop framing,
a visible crop selection, and Front/Back/Left/Right/Top/Bottom/Isometric/Reset
views. Presets fit the current aspect ratio and refit on resize until the camera
is manually adjusted. Build passes; layout and visual checks remain pending.

1. Add fullscreen Capture settings with output width and height independent of
   screen resolution. Validate dimensions against safe memory and GPU limits.
2. Offer Fit entire schematic, Current view, and Crop area modes.
3. In Crop area mode, allow dragging and resizing a rectangle over the preview
   to select the zone to export.
4. Show the capture boundary before saving so zoom, framing, aspect ratio, and
   padding can be adjusted deliberately.
5. Render directly at the chosen output resolution rather than enlarging a
   low-resolution screen capture.
6. Share framing and dimensions between PNG and GIF exports. Preserve transparent
   backgrounds for PNG.
7. Add one-click camera presets: Front, Back, Left, Right, Top, Bottom, and
   Isometric. Use schematic axes for consistent orientation and center each
   preset on the schematic bounds.
8. Fit the entire schematic to the selected output aspect ratio when choosing
   a preset. Keep manual zoom, rotation, and panning available afterward, with
   a Reset view action to return to the selected preset.
9. Use the selected preset for PNG captures and as the starting view for GIF
   rotation. Keep the chosen preset and framing during window resizing.

Acceptance: a small schematic can be exported tightly framed at, for example,
256 × 256 pixels, or a selected section can be exported without the whole
fullscreen canvas. Fixed-size exports remain independent of window resizing.
Preset views make common render angles available without manually positioning
the camera; fitting and resetting work for both tall and wide schematics.

## 7. Add rotation animation

Implemented: fullscreen has an auto-rotate toggle, 15/30/60°/s speed cycle,
and direction toggle. Rotation advances by elapsed time and pauses during drag
or free-camera mode. In-game checks remain pending.

1. Add a fullscreen Auto-rotate toggle, speed control, and direction control.
2. Orbit around the existing schematic target while preserving zoom and tilt.
3. Base interactive rotation on elapsed time so speed does not depend on FPS.
4. Pause auto-rotation during manual camera interaction and free-camera mode.
5. Preserve animation settings during resizing and add translated controls.

Acceptance: rotation is smooth and controllable without interfering with existing
camera controls or selected capture framing.

## 8. Export rotating GIFs

Implemented: GIF capture uses the client render thread, deterministic frame
angles, bounded two-frame buffering, Java's built-in GIF sequence writer,
looping metadata, progress/cancel feedback, and incomplete-file cleanup. GIF
and PNG share dimensions and Fit/Current/Crop framing. Math, encoded-sequence,
in-game export, and cancellation checks pass; see the runtime evidence above.

1. Add Export GIF with resolution, FPS, and duration controls; default to one
   complete revolution and reuse step 6's framing settings.
2. Wait for tessellation to finish before starting, then snapshot camera,
   lighting, and export settings for the job.
3. Capture through the existing render-frame path on the client thread. Use
   fixed angle increments independent of game FPS, avoiding a duplicated final
   frame at the loop boundary.
4. Prefer Java's built-in GIF writer; verify sequence writing, frame delays,
   palette quality, and loop metadata before adding any dependency.
5. Encode incrementally with bounded memory. Keep OpenGL calls on the render
   thread and provide progress, cancellation, and clear errors.
6. Default to a transparent background. GIF supports binary transparency only;
   pixels below the documented alpha cutoff use the reserved transparent entry.
7. Restore the camera and release capture resources after completion, failure,
   cancellation, or screen closure. Remove incomplete output safely.
8. Save alongside existing preview screenshots with collision-safe filenames.

Acceptance: GIFs loop smoothly, match selected framing and lighting, and export
without accumulating all frames in memory. Cancellation and failures leave no
broken final file or leaked rendering resources.

## 9. Verify the complete change

1. Added runnable assertion checks for capture bounds, GIF frame timing, and
   encoded frame colors/count/delay/loop metadata.
2. `./gradlew build` passes with the pinned JDK 8u302.
3. Started the requested instance with Litematica 0.31.4 and MaLiLib 0.54.0;
   SchematicPreview 1.0.1 registers and initializes without a mod startup error.
   No MaLiLib 0.53.0 runtime jar was found on this machine.
4. Cover repeated opening/closing, directory changes, window resizing, GUI scale
   changes, resource-pack reloads, screenshot export, GIF export/cancellation,
   and oversized schematics.
5. Check resource cleanup and confirm that rendering does not alter the world's
   lighting, GUI colors, or Minecraft gamma.

Final isolated verification: resource reload completed and Minecraft logged a
fresh resource manager and texture atlas; the largest available schematic,
`mainstorge.litematic` (115×55×98; 619,850 volume; 66,538 blocks), rendered in
the browser and fullscreen preview. The `test` world was saved and quit, and the
client was closed. Runtime preview redraw after the resource reload was not
reopened for a second visual comparison. The rebuilt test mod was removed from
the instance and the original 1.0.1 file was restored with a matching SHA-256.
No server connection was used.

## Likely implementation locations

- `render/PreviewRenderer.java`: shared drawing, texture/GL fixes, capture.
- `render/SchematicBlockAccess.java`: block and tile entity lookup, chest neighbors.
- `render/PreviewCache.java`: thumbnail resolution and shared renderer ownership.
- `gui/PreviewWidget.java`: framebuffer resizing, camera, rotation, capture requests.
- `gui/PreviewFullscreenScreen.java`: lighting, capture, animation, and export controls.
- `gui/ScreenshotUtil.java`: existing image export; reuse its destination conventions.
- `mixin/SchematicInfoWidgetMixin.java`: optional small preview and fullscreen entry.
- `config/Configs.java` and `assets/schematicpreview/lang/en_us.lang`: options and labels.

Confirm the responsible layer during implementation. Add only the small helpers
actually needed; plain helpers must remain outside the reserved mixin package.

## Newer browser/fullscreen rework status

See `docs/browser-fullscreen-rework-plan.md` for the current requirements and
acceptance evidence. Earlier implementation results above do not complete these
newer requirements. Current statuses:

| Requirement | Status | Evidence summary |
| --- | --- | --- |
| Browser static thumbnails and opt-in entry previews | Implemented but unverified | Embedded image decoding and tile rendering were exercised; verify missing-image fallback and directory icons across list and tile layouts. |
| Save embedded schematic thumbnail | Implemented but unverified | Disposable-copy save and reopen passed with region/block counts and bounds unchanged; changed-file refusal and write-failure paths remain untested. |
| Fullscreen interface | Implemented but unverified | Mockup reviewed; 598×952 scroll/collapse behavior, separated collapsed GIF action, progress states, and 7.5 field persistence passed. Other scales and full keyboard/focus/error-state coverage remain. |
| Camera | Implemented but unverified | Decimal 7.5°/s entered, reflected by the slider, and preserved through collapse/reopen; resize/focus behavior remains. |
| Schematic brightness and scoped gamma override | Implemented but unverified | Geometry and preview lightmap response changed in runtime; tile-entity/export parity and unchanged game settings need a joint check. |
| Independent rectangular crop/output framing and bounded GIF settings | Implemented but unverified | Focused math/encoding checks and transparent captures passed; progress, completion, and cancellation feedback passed. Crop resize through viewport changes, parity, and runtime resource-limit failures remain. |

The detailed evidence and remaining checks are in
[`docs/browser-fullscreen-rework-plan.md`](docs/browser-fullscreen-rework-plan.md).
The earlier completed work recorded above is historical context; it does not
complete the newer requirements. Do not call the newer plan complete while any
listed verification remains.
