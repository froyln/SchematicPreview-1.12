package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import fi.dy.masa.litematica.gui.util.SchematicInfoCache;

@Mixin(SchematicInfoCache.class)
public abstract class SchematicInfoCacheMixin
{
    @Shadow(remap = false)
    public abstract SchematicInfoCache.SchematicInfo getSchematicInfo(Path path);

    @Unique private BasicFileAttributes schematicpreview$readingRevision;

    @Inject(method = "cacheSchematicInfo", at = @At("HEAD"), remap = false)
    private void schematicpreview$beginRead(Path path, CallbackInfo ci)
    {
        this.schematicpreview$readingRevision = this.getSchematicInfo(path) == null ?
                SchematicFileRevision.read(path) : null;
    }

    @Inject(method = "cacheSchematicInfo", at = @At("RETURN"), remap = false)
    private void schematicpreview$rememberRevision(Path path, CallbackInfo ci)
    {
        BasicFileAttributes revision = this.schematicpreview$readingRevision;
        this.schematicpreview$readingRevision = null;
        SchematicInfoCache.SchematicInfo info = this.getSchematicInfo(path);

        if (info != null && info.schematic != null && SchematicFileRevision.matches(path, revision))
        {
            SchematicFileRevision.remember(info.schematic, revision);
        }
    }
}
