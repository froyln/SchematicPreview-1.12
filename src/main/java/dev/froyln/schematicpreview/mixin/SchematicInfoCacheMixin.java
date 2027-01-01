package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import javax.annotation.Nullable;
import litematica.gui.util.AbstractSchematicInfoCache;
import litematica.schematic.ISchematic;
import litematica.schematic.SchematicMetadata;
import malilib.util.FileNameUtils;
import malilib.util.data.Identifier;
import net.minecraft.client.render.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import dev.froyln.schematicpreview.gui.SchematicInfoCacheExt;
import dev.froyln.schematicpreview.gui.SchematicInfoCacheHelper;

/**
 * Lets the info widget fill the cache with schematics that {@code PreviewCache} parsed off the
 * render thread. Only the path-keyed cache gets entries this way.
 */
@Mixin(AbstractSchematicInfoCache.class)
public abstract class SchematicInfoCacheMixin implements SchematicInfoCacheExt
{
    @Shadow(remap = false) @Final
    protected HashMap<Object, AbstractSchematicInfoCache.SchematicInfo> cachedData;

    @Shadow(remap = false)
    protected abstract DynamicTexture createPreviewImage(Identifier iconName, SchematicMetadata meta);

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

        // The same texture name that SchematicInfoCacheByPath uses
        Identifier iconName = new Identifier("litematica", FileNameUtils.generateSimpleSafeFileName(
                path.toAbsolutePath().toString().toLowerCase(Locale.ROOT)));
        AbstractSchematicInfoCache.SchematicInfo info = SchematicInfoCacheHelper.createInfo(schematic, iconName,
                this.createPreviewImage(iconName, schematic.getMetadata()));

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
}
