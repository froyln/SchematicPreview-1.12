package dev.froyln.schematicpreview.mixin;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import javax.annotation.Nullable;
import litematica.gui.util.AbstractSchematicInfoCache;
import litematica.gui.widget.AbstractSchematicInfoWidget;
import litematica.schematic.ISchematic;
import malilib.gui.util.ScreenContext;
import malilib.gui.widget.ContainerWidget;
import malilib.gui.widget.IconWidget;
import malilib.gui.widget.LabelWidget;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import net.minecraft.client.Minecraft;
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
@Mixin(AbstractSchematicInfoWidget.class)
public abstract class SchematicInfoWidgetMixin extends ContainerWidget
{
    @Shadow(remap = false) @Final protected AbstractSchematicInfoCache<Object> infoCache;
    @Shadow(remap = false) @Final protected LabelWidget descriptionLabel;
    @Shadow(remap = false) @Final protected LabelWidget infoTextLabel;
    @Shadow(remap = false) @Final protected IconWidget iconWidget;
    @Shadow(remap = false) @Nullable protected AbstractSchematicInfoCache.SchematicInfo currentInfo;
    @Shadow(remap = false) protected boolean hasDescription;

    @Shadow(remap = false) protected abstract void onPostSelectionChange();

    /** The file behind {@code currentInfo}, which itself only has the metadata. */
    @Unique @Nullable private Path schematicpreview_currentPath;
    @Unique private PreviewWidget schematicpreview_previewWidget;
    @Unique @Nullable private Path schematicpreview_pendingPath;
    @Unique @Nullable private CompletableFuture<PreviewCache.LoadedSchematic> schematicpreview_pendingFuture;

    private SchematicInfoWidgetMixin(int width, int height)
    {
        super(width, height);
    }

    /** The entry is a file path in the schematic browsers, and a schematic in the loaded schematics list. */
    @Inject(method = "onSelectionChange", at = @At("HEAD"), cancellable = true, remap = false)
    private void schematicpreview$asyncSelectionLoad(@Nullable Object entry, CallbackInfo ci)
    {
        this.schematicpreview_pendingPath = null;
        this.schematicpreview_pendingFuture = null;
        this.schematicpreview_currentPath = null;

        if (Configs.Generic.ENABLED.getBooleanValue() == false || entry == null)
        {
            return;
        }

        if (entry instanceof ISchematic)
        {
            ISchematic schematic = (ISchematic) entry;
            this.schematicpreview_currentPath = schematic.getFile();

            if (this.schematicpreview_currentPath != null)
            {
                PreviewCache.useLoadedSchematic(this.schematicpreview_currentPath, schematic);
            }

            return;
        }

        if ((entry instanceof Path) == false)
        {
            return;
        }

        ci.cancel();
        Path file = (Path) entry;

        if (Files.isRegularFile(file) == false)
        {
            this.currentInfo = null;
            this.onPostSelectionChange();
            return;
        }

        SchematicInfoCacheExt cacheExt = (SchematicInfoCacheExt) this.infoCache;

        if (cacheExt.schematicpreview$hasCachedEntry(file) == false)
        {
            ISchematic cached = PreviewCache.getFreshCachedSchematic(file);

            if (cached != null)
            {
                cacheExt.schematicpreview$putSchematic(file, cached);
            }
        }

        if (cacheExt.schematicpreview$hasCachedEntry(file))
        {
            this.schematicpreview$showCachedInfo(file);
            return;
        }

        // Parse off-thread instead of stalling the render thread in the info cache.
        this.currentInfo = null;
        this.schematicpreview_pendingPath = file;
        this.schematicpreview_pendingFuture = PreviewCache.getLoadedSchematic(file);
        this.onPostSelectionChange();
    }

    @Unique
    private void schematicpreview$showCachedInfo(Path file)
    {
        this.currentInfo = this.infoCache.getSchematicInfo(file);
        this.schematicpreview_currentPath = file;
        this.onPostSelectionChange();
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

        Minecraft mc = Minecraft.getInstance();

        if (mc.screen instanceof BrowserSelectionRefresh)
        {
            ((BrowserSelectionRefresh) mc.screen).schematicpreview$refreshSelectionIfMatches(path);
            return;
        }

        this.schematicpreview$showCachedInfo(path);
    }

    @Inject(method = "reAddSubWidgets", at = @At("TAIL"), remap = false)
    private void schematicpreview$addPreview(CallbackInfo ci)
    {
        if (this.schematicpreview_previewWidget != null)
        {
            this.addWidget(this.schematicpreview_previewWidget);
        }
    }

    @Inject(method = "updateSubWidgetPositions", at = @At("TAIL"), remap = false)
    private void schematicpreview$updatePreview(CallbackInfo ci)
    {
        Path file = this.schematicpreview_currentPath;

        if (Configs.Generic.ENABLED.getBooleanValue() == false || this.currentInfo == null || file == null)
        {
            this.schematicpreview$closePreviewWidget();
            return;
        }

        boolean wantsLivePreview = Configs.Menu.SHOW_SIDE_PANEL_PREVIEW.getBooleanValue() &&
                net.minecraft.client.render.platform.GLX.useFbo();
        boolean hasThumbnail = this.iconWidget.getIcon() != null;
        LabelWidget anchor = this.hasDescription ? this.descriptionLabel : this.infoTextLabel;
        int x = this.getX() + 4;
        int y = anchor.getBottom() + 4;
        int width = this.getWidth() - 8;
        // Litematica puts its own thumbnail at the bottom of the panel
        int height = (hasThumbnail ? this.iconWidget.getY() : this.getBottom()) - y - 4;

        int widgetX;
        int widgetY;
        int widgetWidth;
        int widgetHeight;
        boolean buttonOnly;

        if (wantsLivePreview && width >= 24 && height >= 24)
        {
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
        else if (this.getWidth() >= 34 && this.getHeight() >= 20)
        {
            // Only fall back to the panel's top-right corner, left of the config button, when there is no room below the
            // metadata / 2D thumbnail (e.g. a very short window).
            widgetX = this.getRight() - 32;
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

        if (this.subWidgets.contains(this.schematicpreview_previewWidget) == false)
        {
            this.addWidget(this.schematicpreview_previewWidget);
        }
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
            this.removeWidget(this.schematicpreview_previewWidget);
            this.schematicpreview_previewWidget.close();
            this.schematicpreview_previewWidget = null;
        }
    }
}
