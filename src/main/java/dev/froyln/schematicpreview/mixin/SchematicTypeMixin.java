package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import litematica.schematic.ISchematic;
import litematica.schematic.SchematicType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import dev.froyln.schematicpreview.materials.SchematicFileRevision;

@Mixin(SchematicType.class)
public abstract class SchematicTypeMixin
{
    @Unique private static final ThreadLocal<BasicFileAttributes> schematicpreview$reading = new ThreadLocal<>();

    @Inject(method = "tryCreateSchematicFrom(Ljava/nio/file/Path;)Llitematica/schematic/ISchematic;",
            at = @At("HEAD"), remap = false)
    private static void schematicpreview$beginRead(Path path, CallbackInfoReturnable<ISchematic> cir)
    {
        schematicpreview$reading.set(SchematicFileRevision.read(path));
    }

    @Inject(method = "tryCreateSchematicFrom(Ljava/nio/file/Path;)Llitematica/schematic/ISchematic;",
            at = @At("RETURN"), remap = false)
    private static void schematicpreview$associateRevision(Path path, CallbackInfoReturnable<ISchematic> cir)
    {
        BasicFileAttributes revision = schematicpreview$reading.get();
        schematicpreview$reading.remove();

        if (cir.getReturnValue() != null && SchematicFileRevision.matches(path, revision))
        {
            SchematicFileRevision.remember(cir.getReturnValue(), revision);
        }
    }
}
