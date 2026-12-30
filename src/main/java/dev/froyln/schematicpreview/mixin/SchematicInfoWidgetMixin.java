package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import fi.dy.masa.litematica.gui.util.SchematicInfoCache;
import fi.dy.masa.litematica.gui.widget.SchematicInfoWidget;
import fi.dy.masa.malilib.gui.widget.ContainerWidget;
import fi.dy.masa.malilib.gui.widget.IconWidget;
import fi.dy.masa.malilib.gui.widget.InteractableWidget;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.PreviewWidget;
import dev.froyln.schematicpreview.render.PreviewCache;

/**
 * Replaces the vanilla 2D thumbnail in the schematic info panel with a live 3D
 * {@link PreviewWidget}. {@code extends ContainerWidget} is the usual trick to reach
 * inherited protected members without shadows.
 */
@Mixin(SchematicInfoWidget.class)
public abstract class SchematicInfoWidgetMixin extends ContainerWidget
{
    @Shadow(remap = false) @Nullable protected SchematicInfoCache.SchematicInfo currentInfo;

    @Unique private PreviewWidget schematicpreview_previewWidget;

    private SchematicInfoWidgetMixin(int width, int height)
    {
        super(width, height);
    }

    @Inject(method = "reCreateSubWidgets", at = @At("TAIL"), remap = false)
    private void schematicpreview$addPreview(CallbackInfo ci)
    {
        if (this.schematicpreview_previewWidget != null)
        {
            this.schematicpreview_previewWidget.close();
            this.schematicpreview_previewWidget = null;
        }

        if (Configs.Generic.ENABLED.getBooleanValue() == false || this.currentInfo == null)
        {
            return;
        }

        Path file = this.currentInfo.schematic.getFile();

        if (file == null || this.subWidgets.isEmpty())
        {
            return;
        }

        InteractableWidget last = this.subWidgets.get(this.subWidgets.size() - 1);
        boolean wantsLivePreview = Configs.Menu.SHOW_SIDE_PANEL_PREVIEW.getBooleanValue() &&
                net.minecraft.client.renderer.OpenGlHelper.isFramebufferEnabled();
        boolean hasThumbnail = last instanceof IconWidget && this.subWidgets.size() > 1;
        InteractableWidget anchor = wantsLivePreview && hasThumbnail ? this.subWidgets.get(this.subWidgets.size() - 2) : last;
        int x = this.getX() + 4;
        int y = anchor.getBottom() + 4;
        int width = this.getWidth() - 8;
        int height = this.getBottom() - y - 4;

        PreviewCache.useLoadedSchematic(file, this.currentInfo.schematic);

        if (wantsLivePreview && width >= 24 && height >= 24)
        {
            if (hasThumbnail)
            {
                this.removeWidget(last);
            }

            this.schematicpreview_previewWidget = new PreviewWidget(x, y, width, height, file, true, false);
        }
        else if (width >= 16 && height >= 16)
        {
            this.schematicpreview_previewWidget = new PreviewWidget(x, y, width, height, file, true, true);
        }
        else if (this.getWidth() >= 20 && this.getHeight() >= 20)
        {
            // Only fall back to the panel's top-right corner when there is no room below the
            // metadata / 2D thumbnail (e.g. a very short window).
            this.schematicpreview_previewWidget = new PreviewWidget(this.getRight() - 18, this.getY() + 2, 16, 16, file, true, true);
        }
        else
        {
            return;
        }

        this.addWidget(this.schematicpreview_previewWidget);
    }

    @Inject(method = "clearCache", at = @At("TAIL"), remap = false)
    private void schematicpreview$clearCache(CallbackInfo ci)
    {
        if (this.schematicpreview_previewWidget != null)
        {
            this.schematicpreview_previewWidget.close();
            this.schematicpreview_previewWidget = null;
        }

        PreviewCache.close();
    }
}
