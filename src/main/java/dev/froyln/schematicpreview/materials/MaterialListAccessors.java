package dev.froyln.schematicpreview.materials;

import com.google.common.collect.ImmutableList;
import dev.froyln.schematicpreview.mixin.MaterialListPlacementAccessor;
import dev.froyln.schematicpreview.mixin.MaterialListSchematicAccessor;
import litematica.materials.MaterialListPlacement;
import litematica.materials.MaterialListSchematic;
import litematica.schematic.ISchematic;
import litematica.schematic.placement.SchematicPlacement;

/**
 * Plain call sites for {@code MaterialListSchematicAccessor}/{@code MaterialListPlacementAccessor}.
 * See {@code gui.BrowserWidgetAccessors} for why this can't live in the mixin package or inside
 * a mixin's own injected method.
 */
public final class MaterialListAccessors
{
    private MaterialListAccessors()
    {
    }

    public static ISchematic getSchematic(MaterialListSchematic materialList)
    {
        return ((MaterialListSchematicAccessor) materialList).schematicpreview$getSchematic();
    }

    public static ImmutableList<String> getRegions(MaterialListSchematic materialList)
    {
        return ((MaterialListSchematicAccessor) materialList).schematicpreview$getRegions();
    }

    public static SchematicPlacement getPlacement(MaterialListPlacement materialList)
    {
        return ((MaterialListPlacementAccessor) materialList).schematicpreview$getPlacement();
    }
}
