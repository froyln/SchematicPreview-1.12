package dev.froyln.schematicpreview.mixin;

import com.google.common.collect.ImmutableList;
import litematica.materials.MaterialListSchematic;
import litematica.schematic.ISchematic;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the schematic and sub-region names a {@code MaterialListSchematic} was built from, so
 * the Replace button knows what to mutate.
 */
@Mixin(MaterialListSchematic.class)
public interface MaterialListSchematicAccessor
{
    @Accessor(value = "schematic", remap = false)
    ISchematic schematicpreview$getSchematic();

    @Accessor(value = "regions", remap = false)
    ImmutableList<String> schematicpreview$getRegions();
}
