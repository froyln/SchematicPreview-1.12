package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HashMap;
import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import net.minecraft.client.renderer.texture.DynamicTexture;

import fi.dy.masa.litematica.gui.util.SchematicInfoCache;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.litematica.schematic.SchematicMetadata;
import fi.dy.masa.malilib.util.data.Identifier;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.SchematicInfoCacheExt;
import dev.froyln.schematicpreview.gui.SchematicInfoCacheHelper;
import dev.froyln.schematicpreview.materials.SchematicFileRevision;
import dev.froyln.schematicpreview.render.PreviewCache;

@Mixin(SchematicInfoCache.class)
public abstract class SchematicInfoCacheMixin implements SchematicInfoCacheExt
{
    @Shadow(remap = false)
    protected HashMap<Path, SchematicInfoCache.SchematicInfo> cachedData;

    @Shadow(remap = false)
    public abstract SchematicInfoCache.SchematicInfo getSchematicInfo(Path path);

    @Shadow(remap = false)
    protected abstract DynamicTexture createPreviewImage(Identifier iconName, SchematicMetadata meta);

    @Unique private BasicFileAttributes schematicpreview$readingRevision;

    @Override
    public boolean schematicpreview$hasCachedEntry(Path path)
    {
        return this.cachedData.containsKey(path);
    }

    @Override
    public void schematicpreview$putSchematic(Path path, @Nullable ISchematic schematic)
    {
        if (schematic == null)
        {
            this.cachedData.put(path, null);
            return;
        }

        Identifier iconName = new Identifier("litematica", path.toAbsolutePath().toString());
        DynamicTexture texture = SchematicInfoCacheHelper.shouldSkipVanillaThumbnail()
                ? null
                : this.createPreviewImage(iconName, schematic.getMetadata());
        SchematicInfoCache.SchematicInfo info = SchematicInfoCacheHelper.createInfo(schematic, iconName, texture);

        if (info != null)
        {
            this.cachedData.put(path, info);
        }
    }

    @Inject(method = "createPreviewImage", at = @At("HEAD"), cancellable = true, remap = false)
    private void schematicpreview$skipUnusedThumbnail(Identifier iconName, SchematicMetadata meta,
                                                      CallbackInfoReturnable<DynamicTexture> cir)
    {
        if (SchematicInfoCacheHelper.shouldSkipVanillaThumbnail())
        {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "cacheSchematicInfo", at = @At("HEAD"), cancellable = true, remap = false)
    private void schematicpreview$beginRead(Path path, CallbackInfo ci)
    {
        if (this.cachedData.containsKey(path))
        {
            this.schematicpreview$readingRevision = null;
            return;
        }

        if (Configs.Generic.ENABLED.getBooleanValue())
        {
            ISchematic cached = PreviewCache.getFreshCachedSchematic(path);

            if (cached != null)
            {
                this.schematicpreview$putSchematic(path, cached);

                if (this.cachedData.containsKey(path))
                {
                    this.schematicpreview$readingRevision = null;
                    ci.cancel();
                    return;
                }
            }
        }

        this.schematicpreview$readingRevision = SchematicFileRevision.read(path);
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
