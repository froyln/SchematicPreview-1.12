package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;

import fi.dy.masa.litematica.gui.util.SchematicInfoCache;
import fi.dy.masa.litematica.gui.widget.SchematicInfoWidget;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.gui.util.ScreenContext;
import fi.dy.masa.malilib.gui.widget.ContainerWidget;
import fi.dy.masa.malilib.gui.widget.IconWidget;
import fi.dy.masa.malilib.gui.widget.InteractableWidget;
import fi.dy.masa.malilib.gui.widget.list.BaseFileBrowserWidget;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.BrowserSelectionRefresh;
import dev.froyln.schematicpreview.gui.PreviewWidget;
import dev.froyln.schematicpreview.gui.SchematicInfoCacheExt;
import dev.froyln.schematicpreview.render.PreviewCache;
import dev.froyln.schematicpreview.render.PreviewRenderUtils;

/**
 * Replaces the vanilla 2D thumbnail in the schematic info panel with a live 3D
 * {@link PreviewWidget}, and offloads uncached schematic selection parses off the render thread.
 * {@code extends ContainerWidget} is the usual trick to reach inherited protected members
 * without shadows.
 */
@Mixin(SchematicInfoWidget.class)
public abstract class SchematicInfoWidgetMixin extends ContainerWidget
{
    @Shadow(remap = false) protected SchematicInfoCache infoCache;
    @Shadow(remap = false) @Nullable protected SchematicInfoCache.SchematicInfo currentInfo;

    @Shadow(remap = false) protected abstract void reCreateSubWidgets();

    @Unique private PreviewWidget schematicpreview_previewWidget;
    @Unique @Nullable private Path schematicpreview_pendingPath;
    @Unique @Nullable private CompletableFuture<PreviewCache.LoadedSchematic> schematicpreview_pendingFuture;

    private SchematicInfoWidgetMixin(int width, int height)
    {
        super(width, height);
    }

    @Inject(method = "onSelectionChange", at = @At("HEAD"), cancellable = true, remap = false)
    private void schematicpreview$asyncSelectionLoad(@Nullable BaseFileBrowserWidget.DirectoryEntry entry, CallbackInfo ci)
    {
        this.schematicpreview_pendingPath = null;
        this.schematicpreview_pendingFuture = null;

        if (Configs.Generic.ENABLED.getBooleanValue() == false || entry == null)
        {
            return;
        }

        if (entry.getType() != BaseFileBrowserWidget.DirectoryEntryType.FILE)
        {
            this.currentInfo = null;
            this.reCreateSubWidgets();
            ci.cancel();
            return;
        }

        Path file = entry.getFullPath();
        SchematicInfoCacheExt cacheExt = (SchematicInfoCacheExt) this.infoCache;

        if (cacheExt.schematicpreview$hasCachedEntry(file))
        {
            return;
        }

        ISchematic cached = PreviewCache.getFreshCachedSchematic(file);

        if (cached != null)
        {
            cacheExt.schematicpreview$putSchematic(file, cached);

            if (cacheExt.schematicpreview$hasCachedEntry(file))
            {
                return;
            }
        }

        // Parse off-thread instead of stalling the render thread in SchematicInfoCache.
        this.currentInfo = null;
        this.schematicpreview$closePreviewWidget();
        this.clearWidgets();
        this.schematicpreview_pendingPath = file;
        this.schematicpreview_pendingFuture = PreviewCache.getLoadedSchematic(file);
        ci.cancel();
    }

    @Override
    public void renderAt(int x, int y, float z, ScreenContext ctx)
    {
        this.schematicpreview$pollPendingSelection();
        super.renderAt(x, y, z, ctx);

        if (this.schematicpreview_pendingPath != null && this.getWidth() > 8 && this.getHeight() > 8)
        {
            PreviewRenderUtils.renderPlaceholder(x + 4, y + 4, this.getWidth() - 8, this.getHeight() - 8,
                    z + 1f, "schematicpreview.label.preview.loading", ctx);
        }
    }

    @Unique
    private void schematicpreview$pollPendingSelection()
    {
        CompletableFuture<PreviewCache.LoadedSchematic> future = this.schematicpreview_pendingFuture;
        Path path = this.schematicpreview_pendingPath;

        if (future == null || path == null || future.isDone() == false)
        {
            return;
        }

        this.schematicpreview_pendingFuture = null;
        this.schematicpreview_pendingPath = null;

        PreviewCache.LoadedSchematic loaded = null;

        try
        {
            loaded = future.getNow(null);
        }
        catch (RuntimeException ignored)
        {
        }

        ISchematic schematic = loaded != null ? loaded.schematic : null;
        ((SchematicInfoCacheExt) this.infoCache).schematicpreview$putSchematic(path, schematic);

        Minecraft mc = Minecraft.getMinecraft();

        if (mc.currentScreen instanceof BrowserSelectionRefresh)
        {
            ((BrowserSelectionRefresh) mc.currentScreen).schematicpreview$refreshSelectionIfMatches(path);
            return;
        }

        this.currentInfo = this.infoCache.getSchematicInfo(path);
        this.reCreateSubWidgets();
    }

    @Inject(method = "reCreateSubWidgets", at = @At("TAIL"), remap = false)
    private void schematicpreview$addPreview(CallbackInfo ci)
    {
        if (Configs.Generic.ENABLED.getBooleanValue() == false || this.currentInfo == null)
        {
            this.schematicpreview$closePreviewWidget();
            return;
        }

        Path file = this.currentInfo.schematic.getFile();

        if (file == null || this.subWidgets.isEmpty())
        {
            this.schematicpreview$closePreviewWidget();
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

        int widgetX;
        int widgetY;
        int widgetWidth;
        int widgetHeight;
        boolean buttonOnly;

        if (wantsLivePreview && width >= 24 && height >= 24)
        {
            if (hasThumbnail)
            {
                this.removeWidget(last);
            }

            widgetX = x;
            widgetY = y;
            widgetWidth = width;
            widgetHeight = height;
            buttonOnly = false;
        }
        else if (width >= 16 && height >= 16)
        {
            widgetX = x;
            widgetY = y;
            widgetWidth = width;
            widgetHeight = height;
            buttonOnly = true;
        }
        else if (this.getWidth() >= 20 && this.getHeight() >= 20)
        {
            // Only fall back to the panel's top-right corner when there is no room below the
            // metadata / 2D thumbnail (e.g. a very short window).
            widgetX = this.getRight() - 18;
            widgetY = this.getY() + 2;
            widgetWidth = 16;
            widgetHeight = 16;
            buttonOnly = true;
        }
        else
        {
            this.schematicpreview$closePreviewWidget();
            return;
        }

        // Reuse the existing PreviewWidget (and its FBO + camera state) across layout updates
        // when the selected schematic and display mode have not changed.
        if (this.schematicpreview_previewWidget != null &&
            file.equals(this.schematicpreview_previewWidget.getPath()) &&
            this.schematicpreview_previewWidget.isFullscreenButtonOnly() == buttonOnly)
        {
            this.schematicpreview_previewWidget.setPositionAndSize(widgetX, widgetY, widgetWidth, widgetHeight);
        }
        else
        {
            this.schematicpreview$closePreviewWidget();
            this.schematicpreview_previewWidget = new PreviewWidget(widgetX, widgetY, widgetWidth, widgetHeight, file, true, buttonOnly);
        }

        this.addWidget(this.schematicpreview_previewWidget);
    }

    @Inject(method = "clearCache", at = @At("TAIL"), remap = false)
    private void schematicpreview$clearCache(CallbackInfo ci)
    {
        // Only close the side panel's own PreviewWidget FBO; do NOT wipe PreviewCache here,
        // because BaseSchematicBrowserScreen calls clearCache() on fullscreen switches, child
        // screens, and window resizes. PreviewCache manages its own tiered retention lifecycle.
        this.schematicpreview_pendingPath = null;
        this.schematicpreview_pendingFuture = null;
        this.schematicpreview$closePreviewWidget();
    }

    @Unique
    private void schematicpreview$closePreviewWidget()
    {
        if (this.schematicpreview_previewWidget != null)
        {
            this.schematicpreview_previewWidget.close();
            this.schematicpreview_previewWidget = null;
        }
    }
}
