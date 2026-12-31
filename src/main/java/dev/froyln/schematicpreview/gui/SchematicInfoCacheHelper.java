package dev.froyln.schematicpreview.gui;

import java.lang.reflect.Constructor;
import javax.annotation.Nullable;

import net.minecraft.client.renderer.OpenGlHelper;
import net.minecraft.client.renderer.texture.DynamicTexture;

import fi.dy.masa.litematica.gui.util.SchematicInfoCache;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.util.data.Identifier;

import dev.froyln.schematicpreview.config.Configs;

/**
 * Helper outside the mixin package for constructing Litematica's protected
 * {@link SchematicInfoCache.SchematicInfo} and checking whether the live 3D side panel
 * replaces Litematica's 2D thumbnail.
 */
public final class SchematicInfoCacheHelper
{
    @Nullable private static final Constructor<SchematicInfoCache.SchematicInfo> INFO_CONSTRUCTOR = resolveConstructor();

    private SchematicInfoCacheHelper()
    {
    }

    private static Constructor<SchematicInfoCache.SchematicInfo> resolveConstructor()
    {
        try
        {
            Constructor<SchematicInfoCache.SchematicInfo> ctor = SchematicInfoCache.SchematicInfo.class
                    .getDeclaredConstructor(ISchematic.class, Identifier.class, DynamicTexture.class);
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
               OpenGlHelper.isFramebufferEnabled();
    }

    @Nullable
    public static SchematicInfoCache.SchematicInfo createInfo(ISchematic schematic, Identifier iconName,
                                                              @Nullable DynamicTexture texture)
    {
        if (INFO_CONSTRUCTOR == null)
        {
            return null;
        }

        try
        {
            return INFO_CONSTRUCTOR.newInstance(schematic, iconName, texture);
        }
        catch (Throwable t)
        {
            org.apache.logging.log4j.LogManager.getLogger("SchematicPreview")
                    .warn("Could not instantiate SchematicInfo", t);
            return null;
        }
    }
}
