package dev.froyln.schematicpreview.gui;

import java.lang.reflect.Constructor;
import javax.annotation.Nullable;
import litematica.gui.util.AbstractSchematicInfoCache.SchematicInfo;
import litematica.schematic.ISchematic;
import litematica.schematic.SchematicMetadata;
import malilib.util.data.Identifier;
import net.minecraft.client.render.platform.GLX;
import net.minecraft.client.render.texture.DynamicTexture;
import dev.froyln.schematicpreview.config.Configs;

/**
 * Helper outside the mixin package for constructing Litematica's protected
 * {@link SchematicInfo} and checking whether the live 3D side panel
 * replaces Litematica's 2D thumbnail.
 */
public final class SchematicInfoCacheHelper
{
    @Nullable private static final Constructor<SchematicInfo> INFO_CONSTRUCTOR = resolveConstructor();

    private SchematicInfoCacheHelper()
    {
    }

    private static Constructor<SchematicInfo> resolveConstructor()
    {
        try
        {
            Constructor<SchematicInfo> ctor = SchematicInfo.class
                    .getDeclaredConstructor(SchematicMetadata.class, Identifier.class, DynamicTexture.class);
            ctor.setAccessible(true);
            return ctor;
        }
        catch (Throwable t)
        {
            org.apache.logging.log4j.LogManager.getLogger("SchematicPreview")
                    .warn("Could not resolve SchematicInfo constructor", t);
            return null;
        }
    }

    public static boolean shouldSkipVanillaThumbnail()
    {
        return Configs.Generic.ENABLED.getBooleanValue() &&
               Configs.Menu.SHOW_SIDE_PANEL_PREVIEW.getBooleanValue() &&
               GLX.useFbo();
    }

    @Nullable
    public static SchematicInfo createInfo(ISchematic schematic, Identifier iconName,
                                                              @Nullable DynamicTexture texture)
    {
        if (INFO_CONSTRUCTOR == null)
        {
            return null;
        }

        try
        {
            return INFO_CONSTRUCTOR.newInstance(schematic.getMetadata(), iconName, texture);
        }
        catch (Throwable t)
        {
            org.apache.logging.log4j.LogManager.getLogger("SchematicPreview")
                    .warn("Could not instantiate SchematicInfo", t);
            return null;
        }
    }
}
