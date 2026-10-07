# Preview rendering improvements

## Next work: modern render control panel and transparent GIF export

Planning only: do not implement this section until the user requests it.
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

Orchestrate implementation with OpenCode workers per AGENTS.md: panel work and
GIF transparency can proceed in separate worktrees after assigning ownership of
shared PreviewWidget/capture methods. Integrate and review both before the final
runtime check. Resource-pack reload and oversized-schematic checks from the prior
work remain outstanding and should be covered in that validation pass.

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
compatibility, and follow the clean-room rules in AGENTS.md.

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

## 5. Add fullscreen brightness and gamma controls

Implemented: fullscreen now exposes brightness and gamma cycles plus
Reset. A post-process shader adjusts the completed preview image, including tile
entities; PNG captures apply the equivalent per-channel curve and retain alpha.
The adjustments are local to the fullscreen widget. Build and visual checks,
including comparison between the live image and PNG, are pending.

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

Scope: these controls adjust image brightness and gamma. The current renderer is
full-bright; realistic light propagation and shadows are not part of this step.
Brightness controls must not conceal unresolved rendering defects from step 1.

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
and PNG share dimensions and Fit/Current/Crop framing. Math and encoded-sequence
checks pass; in-game export/cancel checks remain pending.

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
6. Default to an opaque background: GIF cannot preserve PNG-style partial alpha.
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

Remaining verification: resource-pack reloads and oversized schematics were not
repeated in the final isolated pass. The final build and focused runtime capture
checks passed; no server connection was used.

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
