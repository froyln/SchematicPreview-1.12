package dev.froyln.schematicpreview.gui;

import java.nio.file.Path;
import javax.annotation.Nullable;

import fi.dy.masa.litematica.schematic.ISchematic;

/**
 * Plain (non-mixin) interface implemented by {@code SchematicInfoCacheMixin} so callers outside
 * the mixin package can query and populate Litematica's info cache without triggering a
 * synchronous disk read on the render thread.
 */
public interface SchematicInfoCacheExt
{
    boolean schematicpreview$hasCachedEntry(Path path);

    void schematicpreview$putSchematic(Path path, @Nullable ISchematic schematic);
}
