# Browser thumbnails and fullscreen controls rework

Status: implementation is present; acceptance verification remains in progress.
The status table at the end of this document is authoritative. This is the
newer browser/fullscreen rework and supersedes the earlier plan's completed
fullscreen controls where they conflict. Browser entries use embedded Litematica
images by default without creating a schematic or renderer. The Menu setting
“Enable browser entry 3D previews” opts into cached live previews and defaults
off; in List Preview mode it also enables the taller row. `272_trencher.litematic`
contains a 140×140 image; the reader limit is 256×256 and build plus direct
decode checks pass. Static-image behavior and opt-in 3D rendering of
`272_trencher.litematic` were verified in the authorized isolated Prism instance
and `test` world, including tile layout. Missing-image fallbacks and custom
directory icons remain unchecked. The fullscreen “Save schematic thumbnail”
action is implemented. A disposable copy was saved, reopened, and its embedded
image and block metadata were checked; stale-file and write-failure handling
remain unchecked. The original schematic remained byte-identical.
This plan supersedes the earlier plan's fullscreen image-brightness/gamma behavior
and preset-only numeric controls. Preserve unrelated renderer and export fixes.

## 1. Static browser thumbnails

Use the image stored inside the schematic for browser entry visuals by default.
Add a Menu setting, off by default, that opts into cached live 3D previews in list
and tile entries, including directory schematic visuals. When disabled, list rows
use normal spacing and embedded images (or the normal file icon when absent).
Keep the selected-schematic side preview and fullscreen 3D preview available.
Directory item icons remain.

First inspect the pinned Litematica 0.31.4 metadata/thumbnail read and write APIs,
the normal browser row sizing, and supported schematic formats. Reuse native
metadata handling. Avoid parsing full block containers merely to list images
where a metadata-only route is possible. Cache decoded images with bounded
resources and invalidate them when a file changes, is saved, or resources reload.
Do not call tessellation or allocate scene FBOs for browser thumbnails. Check tile
layouts explicitly so missing images never show an empty preview placeholder;
retain tile navigation without inventing a rendered fallback.

Acceptance: with the setting off, browsing uses stored images only and files
without images have normal list-row spacing. With it on, eligible entry previews
render cached 3D previews in list and tile layouts. Directory icons remain usable
in both modes. Broken images or unsupported/oversized schematics fall back safely
without breaking the browser.

## 2. Save a thumbnail into the schematic

Implemented: fullscreen captures the selected view, scales it to Litematica's
140×140 embedded-image format, confirms the write (with replacement wording when
an image already exists), and saves through the loaded Litematica schematic.
The action is limited to an existing `.litematic` file and checks its file stamp
before overwrite. The pinned-JDK build and disposable-copy round trip passed;
stale-file refusal and write-failure behavior remain unchecked.

Add a clearly labeled “Save schematic thumbnail” action to fullscreen, distinct
from Save PNG, Copy, and Export GIF. Capture the current view using the existing
capture path, convert it to the native embedded image dimensions/encoding, and
store it inside the selected schematic. Reuse Litematica metadata and saving
facilities rather than introducing an external image association database.

Verify support before enabling the action. Explain unavailable formats or unsaved
schematics. Confirm replacement of an existing thumbnail. Preserve every other
schematic field and avoid overwriting unrelated edits or an externally changed
file. Report write failures and refresh the browser image after success. Confirm
how metadata changes interact with already loaded schematic/placement objects.

Acceptance: reopen the file and see the saved image in native Litematica and in
our browser. Schematic blocks, entities, regions, and other metadata survive the
round trip. Unsupported formats and failed writes cannot corrupt the source.

## 3. Redesign fullscreen interface

This is a visual and interaction redesign, including custom widget styling,
not merely moving the existing buttons into a different layout. Replace the
current wall of cycling buttons with a polished inspector beside the scene.

### Visual direction

Preserve the existing interface colors and Minecraft/MaLiLib visual language.
The redesign should feel modern through better use of space, clear hierarchy,
and intuitive interaction. Do not introduce a new palette, floating-panel theme,
decorative shadows, or rounded-card styling.

- Give related controls a shared area with a clear heading and enough space
  between sections. Align labels and fields consistently; avoid a wall of
  equally prominent buttons.
- Use the existing font, colors, borders, and hover/focus treatments. Establish
  hierarchy through placement, spacing, labels, and control size.
- Show each value directly beside its slider or field. Keep units visible and
  make the relationship between a control and its effect obvious.
- Use recognizable sliders, editable number fields, and On/Off toggles. Keep
  their appearance consistent with the existing interface; do not rely on color
  alone to indicate state.
- Give frequently used actions comfortable click targets. Keep secondary actions
  quieter through placement and size using the existing styling.
- Avoid decoration and ornamental motion. Every interface change should improve
  finding, understanding, or operating a control.

### Panel structure and scene interaction

- Target an approximately 280-GUI-pixel panel on normal windows, with 12-pixel
  outer padding, 8-pixel row gaps, and controls around 22–24 pixels tall. Adapt
  dimensions to the available GUI size instead of clipping text or the scene.
- Header: truncated schematic name with full-name tooltip,
  and a clearly visible collapse control. Keep an unobtrusive reopen handle
  available while collapsed.
- Three visually distinct collapsible sections: Camera, Lighting, and Export.
  Default to expanded; retain their states while this screen is open. On short
  windows, scroll the section content while keeping the header and export
  status/action area reachable. No overlapping controls or horizontal scrolling.
- Keep the schematic unobstructed in the remaining viewport. Show a concise
  interaction hint (drag to orbit, scroll to zoom) without covering the model.
  Panel clicks/scrolls must never rotate or zoom the schematic underneath.
- Preserve camera, crop, field values, scroll position, and section states during
  resize/collapse. Tab order follows visible controls; Enter commits numeric
  edits, Escape restores an unfinished field edit before closing the screen.

### Camera controls

- Present the existing Front/Back/Left/Right/Top/Bottom/Isometric views as a
  compact, labeled preset grid; indicate the active preset. Manual camera
  movement clears that indication. Keep a separate Reset view action.
- “Auto rotate” is an On/Off toggle. “Clockwise” is another On/Off toggle,
  replacing the current direction-cycling button.
- “Speed” is one row with slider and editable number, labeled °/s. Support
  decimal speeds, including values such as 7.5 or 42; do not snap to the old
  preset list. Zero stops motion. Reject negative values because direction
  belongs to the Clockwise control.
- Slider and field update the same value immediately after a valid edit.
  Keep the chosen speed/direction when auto rotation is switched off and on.
  Determine the safe upper bound from the renderer and document it in the UI.

### Lighting controls

- Rename Appearance to Lighting so the section describes what actually changes.
- “Brightness” uses the same slider-plus-number pattern, with a visible unit/range
  matching the implemented Minecraft lighting model. It adjusts block lighting.
- “Gamma override” is an On/Off toggle with a short explanation that it lifts
  dark schematic lighting. Remove the image-gamma number and image-exposure
  controls. Do not change the user's Minecraft settings.
- “Reset lighting” restores documented defaults without resetting the camera,
  crop, or export settings. Preview and every capture use the same lighting.

### Export controls and feedback

- “Output size” has adjacent Width and Height number fields with px units and
  a multiplication separator; accept arbitrary safe integers (e.g. 900 × 600).
- FPS and Duration have editable fields labeled frames/s and seconds. Accept
  fractional duration where the encoder supports it; report the effective frame
  count and timing rather than implying GIF timing has unlimited precision.
- Fit / Current / Crop is a segmented selector with the active choice visible.
  Crop reveals its own dimensions and Reset crop action. No cyclic selector.
- Group Save PNG and Copy image together; place Save schematic thumbnail in a
  separate labeled row so it cannot be confused with exporting an external file.
- Export GIF is the clearly placed primary action using existing button colors. While running, show frame progress
  followed by encoding status, with a clearly reachable Cancel action. Disable
  conflicting capture/settings actions and explain why; keep panel navigation
  and cancellation available.
- Show success with the saved filename and failures with an actionable message
  beside the relevant action. Invalid fields get a concise inline explanation;
  retain the last valid value internally while the user is typing. Validate on
  commit and before capture, never silently substitute an old preset.

### Visual review and acceptance

Before implementation, create a concrete mockup using the existing colors with
realistic labels and values: normal desktop size, short window with scrolling,
and active Crop/export states. Review the actual appearance, then build using
existing MaLiLib controls and styling. The mockup must demonstrate readable
spacing, intuitive control relationships, and reachable actions.

The finished screen must be easier to understand and operate than the current
panel while retaining its colors: clear sliders/fields/toggles, readable grouping,
balanced spacing, and a clear primary action. Compare in-game screenshots against the mockup.
Verify hover, keyboard focus, selected, disabled, invalid, and running states.
Exact typed values survive layout changes; every control remains usable at small
and large windows/GUI scales. Confirm examples: 7.5 °/s, 900 × 600 output, and a
wide rectangular crop. Do not call the redesign complete based on compilation
or widget placement alone.

## 4. Implement schematic lighting rather than image filtering

Investigate SchematicBlockAccess's current full-bright values, baked VBO light
coordinates, preview lightmap handling, and tile-entity rendering. Define the
brightness range from the supported Minecraft lighting path. Apply brightness
and gamma override before/during scene rendering, not as an RGB curve over the
finished framebuffer or captured pixels. Gamma override changes the preview's
lightmap response; it does not recolor textures or add bloom/exposure effects.

Reuse Minecraft lighting facilities where appropriate. Restore global lightmap,
gamma, and GL state after each render. Changing lighting must affect geometry
and tile entities consistently, and exports must capture the same result.
Remove obsolete image-adjustment controls and code only after tracing callers.
No new simulation of sunlight propagation, shadows, or world time is requested.
If static full-bright mesh data prevents meaningful lighting controls, resolve
that in the shared renderer rather than disguising image filtering as lighting.

Acceptance: blocks respond to lighting without washing out the completed image;
gamma override lifts dark lighting as intended. Other previews and the game keep
their own settings. Preview, PNG, embedded thumbnail, and GIF agree.

## 5. Arbitrary rectangular crop and output

Allow free rectangular selection, movement, and independent edge/corner resizing.
Do not force a square or lock selection to output aspect ratio. Provide editable
crop width/height with explicit units, separate from output width/height. Preserve
normalized selection across viewport/panel resize. Adapt CaptureCropMath and its
existing checks instead of duplicating crop calculations.

When crop and output aspect ratios differ, preserve proportions and use
transparent padding rather than stretching or silently cutting selected content.
Show the resulting output framing before export. Validate output dimensions,
FPS, duration, frame count, GPU texture limits, and memory limits together.
Freeze camera/lighting/crop/output settings for each running export.

Acceptance: wide/tall rectangles work with mouse and exact dimension entry;
exports include the selected region without distortion. Resizing the window
retains the selection. PNG and GIF respect arbitrary safe output dimensions.
Cancellation and transparent GIF behavior remain intact.

## Implementation order and touched areas

1. Verify native image metadata APIs and file safety; replace browser entry live
   previews (PreviewDirectoryEntryWidget, row/tile sizing, PreviewCache and any
   new native image cache justified by the API).
2. Add embedded-thumbnail capture/save (PreviewFullscreenScreen, PreviewWidget,
   SchematicSaver/native metadata handling, cache invalidation).
3. Implement lighting (SchematicBlockAccess, PreviewRenderer, PreviewWidget,
   PreviewRenderUtils and capture snapshots).
4. Replace panel controls and crop behavior (PreviewFullscreenScreen,
   PreviewWidget, CaptureCropMath, GifCaptureMath/GifExportJob where needed).
5. Update affected configs, English labels/tooltips, and documentation; remove
   obsolete preset arrays and image-adjustment code after caller checks.

## Verification

Run focused existing math/encoding checks, adding narrow checks for new crop,
validation, and file-preservation logic. Run ./gradlew build with pinned JDK 8.
Then test only the existing Prism instance 1.12.2-ai-masabehavior and its test
world, with the required network namespace and game boundaries in AGENTS.md.
Never use runClient or create another instance. Validate images present/missing,
thumbnail round trip, no list tessellation, directory icons, tile layouts,
custom values, GUI scaling, lighting isolation, crop shapes, PNG/GIF consistency,
transparency, cancellation, and write failure handling. Use a disposable test
schematic inside the authorized instance for writes. Check supported MaLiLib
0.53/0.54 widget compatibility. Runtime blockers are reported, not bypassed.

Open technical details to resolve during investigation: native thumbnail format
and size, supported writable schematic formats, metadata-only image loading
cost, lighting/speed bounds, GIF timing precision, and numeric crop units. The
visual direction above is the proposed design, not an already implemented UI.


## Current implementation and verification status

The requested clean-room rework has been implemented directly in this checkout.
The mockup was updated and rendered before the fullscreen code changes. Existing
colors and flat MaLiLib styling are retained. The earlier completed work in
`plan.md` remains historical context and does not satisfy these newer acceptance
checks by itself.

| Requirement | Status | Verified evidence and remaining checks |
| --- | --- | --- |
| 1. Static browser thumbnails and opt-in live entry previews | Implemented but unverified | Embedded-image decoding and tile rendering were exercised in the authorized instance; static thumbnail and opt-in live-preview behavior were also observed earlier. Still verify missing-image fallback and directory custom icons across list and tile layouts. |
| 2. Save embedded schematic thumbnail | Implemented but unverified | Replaced the thumbnail on a disposable copy of `272_trencher.litematic`, reopened it, and saw the new image. Region count (8), volume (2,694), block count (514), and size (288×7×288) matched the source; the original file hash did not change. Runtime write-failure and changed-file refusal remain unchecked. |
| 3. Fullscreen interface | Implemented but unverified | The revised mockup preceded implementation. At 598×952, Camera/Lighting/Export scrolling, collapse/reopen, and the bottom GIF action remained usable without overlap. Decimal value 7.5 survived collapse/reopen. GIF progress, completion, cancellation, and hover feedback were observed. Other GUI scales/window sizes and the full keyboard/focus/invalid/disabled matrix remain unchecked. |
| 4. Camera | Implemented but unverified | Presets, separate Auto rotate and Clockwise controls, and speed slider/field were exercised. Entered 7.5°/s; the slider reflected it and the field value survived collapse/reopen. Resize and focus preservation remain unchecked. |
| 5. Lighting | Implemented but unverified | Brightness changed schematic geometry lighting and Gamma Override changed the preview lightmap response in the authorized runtime. Code scopes lightmap state to preview rendering. A joint parity pass across tile entities, PNG, embedded thumbnail, GIF, and before/after game settings remains unchecked. |
| 6. Export and crop | Implemented but unverified | Math, thumbnail-reader, GIF-sequence/transparency checks, and the pinned-JDK build pass. Runtime produced fixed-size transparent PNG/GIF captures; encoded GIF metadata was checked earlier. The final runtime showed progress and completion labels, then cancellation feedback with no new output file. Crop resize across viewport changes, crop/output parity, and runtime resource-limit failures remain unchecked. |

Verification completed for this revision: pinned JDK 8u302 `./gradlew build`
passed after the final fixes; crop math, GIF math, GIF encoding/transparency,
schematic thumbnail reader, and `git diff --check` passed. Runtime tests used
only the existing `1.12.2-ai-masabehavior` instance and its `test` world under
`bwrap --unshare-net`. Each game Java process had the exact instance `minecraft`
cwd and an empty network route table. The saved thumbnail copy reopened with its
image and unchanged block metadata. GIF progress, completion, cancellation, and
the collapsed panel were checked in game. The test world was saved and the
client quit. The temporary schematic and Oct 8 test exports were removed, the
instance settings were restored to `list_preview` with entry previews enabled,
and the original installed mod SHA-256 matches the pre-test backup. Runtime was
available with MaLiLib 0.54.0; MaLiLib 0.53.0 is the build dependency, but no
0.53.0 runtime jar was available. No other save or server was accessed.

Do not mark this plan complete until each remaining verification item above is
covered. All six newer requirements remain implemented but not fully verified.
