# SchematicPreview for LiteLoader 1.12.2

A [Litematica](https://github.com/maruohon/litematica) addon for Minecraft 1.12.2 /
[LiteLoader](https://www.liteloader.com/) that brings the features of the Fabric mod
[DimasKama/SchematicPreview](https://github.com/DimasKama/SchematicPreview) to 1.12.2,
re-implemented from scratch:

- **Schematic previews** — live 3D preview of the selected schematic in the browser side
  panel (drag to rotate, scroll to zoom, freecam and fullscreen modes) plus embedded
  thumbnails or opt-in cached 3D previews in list or 3/4/5-column tile layouts.
- **Fullscreen inspector & export** — collapsible side panel with camera presets, auto-rotation
  (configurable speed and direction), schematic block lighting (brightness & gamma override),
  arbitrary rectangular crop, transparent **Save PNG** / **Copy** / **Export GIF**, and
  **Save schematic thumbnail** (writes the current view into a `.litematic`'s 140×140 embedded
  thumbnail).
- **Directory icons** — right-click a folder to give it any item as icon.
- **Replace button** in the material list — swap every block of one type in the schematic.
- **Inventories replace** in the material list — view and mass-replace items inside
  containers (chests, hoppers, droppers, dispensers, furnaces, brewing stands, shulker boxes
  including nested ones), minecart chests/hoppers, and item frames, with NBT/custom-name
  separation and optional custom name editing or removal.
- **Save / Save as** in the material list — write a schematic edited with Replace back to
  disk (overwrite or new file) without loading or placing it first.
- **Open schematics folder** button in Litematica's main menu — opens the schematics
  directory in your file manager.

## Screenshots

| Browser side panel | Fullscreen preview & inspector |
|---|---|
| ![side panel](docs/images/side-panel.png) | ![fullscreen](docs/images/fullscreen.png) |

| Tile layout browser | Material list with Replace / Save / Save as |
|---|---|
| ![tiles](docs/images/tiles.png) | ![replace](docs/images/replace.png) |

## Usage

- **Config screen:** `Right Shift + F8` (rebindable) or LiteLoader's mod panel. Tabs Generic /
  Menu / Preview / Hotkeys.
- **Side-panel preview:** select a schematic in any Litematica browser. Drag = rotate,
  scroll = zoom, the two buttons in the preview's top-right corner open **fullscreen** and
  toggle **freecam** (in freecam, drag pans instead of orbiting). Can be toggled off via
  `showSidePanelPreview` while keeping the fullscreen button reachable.
- **Fullscreen inspector:**
  - **Camera:** 7 view presets (`Front`, `Back`, `Left`, `Right`, `Top`, `Bottom`, `Isometric`),
    `Reset`, `Rotate` and `Clockwise` toggles, and a continuous `Speed` slider/field (`0–180 °/s`).
  - **Lighting:** block light `Brightness` (`0–15`), `Gamma override` toggle (preview lightmap
    only — does not alter game gamma), and `Reset lighting`.
  - **Export:** custom output dimensions (`px`), `Fit` / `Current` / `Crop` framing (in `Crop`
    mode, drag on the preview or enter exact dimensions), `FPS` and `Duration` for transparent
    rotating **Export GIF**, **Save PNG**, **Copy** (Wayland desktops need `wl-copy` on `PATH`),
    and **Save schematic thumbnail** for `.litematic` files.
  - Click **Hide** to collapse the inspector and view the schematic across the full screen.
- **Preview type:** the grid icon at the right end of the browser's navigation bar cycles
  List / List Preview / Tile (5 / 4 / 3 cols) (right-click cycles backwards). Browser entries
  display embedded `.litematic` thumbnails by default; enable `enableEntry3DPreviews` in the
  Menu config tab for cached 3D entry previews (skipped above `previewMaxVolume`, default
  125 000 blocks).
- **Directory icons:** right-click a folder's icon in the browser, type an item id
  (`minecraft:diamond_block`), pick a position. Stored in `config/schematicpreview_icons.json`.
- **Replace:** open a material list (browser → *Material list*, or Loaded Schematics), click
  **Replace** on a row, pick a block. Keeps orientation properties the two blocks share.
- **Inventories:** in a material list, click **Inventories** to list every distinct item
  (separated by item, variant, and custom name/NBT) stored inside containers, nested shulker
  boxes, minecart inventories, and item frames. Click **Replace** on a row to swap it with
  any item (optionally editing or clearing its custom name) or remove it, then **Save** /
  **Save as**.
- **Save / Save as:** in a schematic-backed material list, next to *Export*. *Save* overwrites
  the file after a confirmation; *Save as* asks for a name and never overwrites.
- **Open schematics folder:** in Litematica's main menu, under *Configuration menu*. Opens
  the folder Litematica loads schematics from (`schematics/` in the game directory).

Design notes: `docs/development.md`, `docs/port-design.md`.

## Requirements (runtime)

| Mod | Version |
|-----|---------|
| Minecraft | 1.12.2 |
| LiteLoader | 1.12.2 |
| MaLiLib (LiteLoader) | 0.53.0 or 0.54.0 |
| Litematica (LiteLoader) | 0.31.4 |

MaLiLib and Litematica for 1.12.2 are on [masa's download page](https://masa.dy.fi/mcmods/client_mods/?mcver=1.12.2),
[Modrinth](https://modrinth.com/mod/litematica/version/0.31.4) and CurseForge.

## Building

Toolchain is the same as Litematica 1.12.2: ForgeGradle 2.3 + Gradle 2.14.1 wrapper, **JDK 8**.

```bash
python3 tools/setup-build-deps.py    # once: fetches a pinned JDK 8 into .jdk-cache/ and
                                      # litematica's .litemod (repacked) into libs/
export JAVA_HOME=$PWD/.jdk-cache/jdk8u302-b08

./gradlew build                  # first run is slow: downloads + deobfuscates MC 1.12.2
                                  # → build/libs/schematicpreview-liteloader-1.12.2-<version>.litemod
./gradlew runClient              # dev client, run dir ./minecraft
```

**Use the pinned JDK, not your system's JDK 8** if it's a recent build (8u402+): ForgeGradle
2.3's deobfuscator hits a real `java.util.zip.ZipException` on newer JDK 8 point releases.
See `docs/development.md` → Gotchas for why, and `tools/setup-build-deps.py` for the fix.

Litematica LiteLoader isn't published to a Maven repo, hence the script — it downloads
`litematica-liteloader-1.12.2-<version>.litemod` from
[masa's mod page](https://masa.dy.fi/mcmods/litematica/) and repacks it. Alternative: build
Litematica from source (`maruohon/litematica`, branch `liteloader_1.12.2`, commit `1db931a6`)
and publish it to your local Maven.

## License

[LGPL-3.0](LICENSE), same as Litematica and MaLiLib. This is a clean-room reimplementation:
the original Fabric mod is "All rights reserved" and no code or assets from it are used here.
