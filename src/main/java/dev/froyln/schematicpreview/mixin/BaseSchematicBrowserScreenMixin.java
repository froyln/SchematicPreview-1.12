package dev.froyln.schematicpreview.mixin;

import java.nio.file.Path;
import java.util.Arrays;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import fi.dy.masa.litematica.gui.BaseSchematicBrowserScreen;
import fi.dy.masa.litematica.gui.util.SchematicBrowserIconProvider;
import fi.dy.masa.malilib.gui.BaseListScreen;
import fi.dy.masa.malilib.gui.widget.button.GenericButton;
import fi.dy.masa.malilib.gui.widget.list.BaseFileBrowserWidget;
import fi.dy.masa.malilib.gui.widget.list.BaseFileBrowserWidget.DirectoryEntry;
import fi.dy.masa.malilib.gui.widget.list.entry.DataListEntryWidgetFactory;
import fi.dy.masa.malilib.util.StringUtils;
import fi.dy.masa.malilib.util.data.EdgeInt;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.config.PreviewType;
import dev.froyln.schematicpreview.gui.BrowserSelectionRefresh;
import dev.froyln.schematicpreview.gui.BrowserWidgetAccessors;
import dev.froyln.schematicpreview.gui.PreviewDirectoryEntryWidget;
import dev.froyln.schematicpreview.gui.SchematicPreviewIcons;
import dev.froyln.schematicpreview.gui.TileEntryWidgetFactory;
import dev.froyln.schematicpreview.render.PreviewCache;

/**
 * Installs preview-aware entry widgets/factory and a preview-type cycle button into every
 * schematic browser screen; all subclasses funnel through {@code createListWidget()} and
 * {@code updateWidgetPositions()}.
 */
@Mixin(BaseSchematicBrowserScreen.class)
public abstract class BaseSchematicBrowserScreenMixin extends BaseListScreen<BaseFileBrowserWidget> implements BrowserSelectionRefresh
{
    @Unique private static final int SCHEMATICPREVIEW_BUTTON_SIZE = 14;

    @Shadow(remap = false) protected SchematicBrowserIconProvider cachingIconProvider;

    @Shadow(remap = false) public abstract void onSelectionChange(DirectoryEntry entry);

    @Unique private GenericButton schematicpreview_previewTypeButton;
    @Unique private int schematicpreview_lastTileRowHeight;

    private BaseSchematicBrowserScreenMixin(int listX, int listY, int totalListMarginX, int totalListMarginY)
    {
        super(listX, listY, totalListMarginX, totalListMarginY);
    }

    @Override
    public void schematicpreview$refreshSelectionIfMatches(Path path)
    {
        BaseFileBrowserWidget listWidget = this.getListWidget();

        if (listWidget != null)
        {
            DirectoryEntry selected = listWidget.getLastSelectedEntry();

            if (selected != null && path.equals(selected.getFullPath()))
            {
                this.onSelectionChange(selected);
            }
        }
    }

    @Inject(method = "createListWidget", at = @At("RETURN"), remap = false)
    private void schematicpreview$installPreviewEntries(CallbackInfoReturnable<BaseFileBrowserWidget> cir)
    {
        if (Configs.Generic.ENABLED.getBooleanValue() == false)
        {
            return;
        }

        PreviewCache.invalidateDirectories();

        BaseFileBrowserWidget listWidget = cir.getReturnValue();
        BrowserWidgetAccessors.setAreEntriesFixedHeight(listWidget, false);
        this.schematicpreview_lastTileRowHeight = 0;

        GenericButton button = GenericButton.create(
                SCHEMATICPREVIEW_BUTTON_SIZE, SCHEMATICPREVIEW_BUTTON_SIZE, SchematicPreviewIcons.PREVIEW_TYPE);
        button.setAutomaticWidth(false);
        button.setPlayClickSound(false);
        button.setHoverStringProvider("preview_type", () -> Arrays.asList(
                StringUtils.translate("schematicpreview.button.preview_type"),
                StringUtils.translate("schematicpreview.button.preview_type.current",
                        Configs.Menu.PREVIEW_TYPE.getValue().getDisplayName())));
        button.setActionListener((mouseButton, widget) -> {
            if (mouseButton != 0 && mouseButton != 1)
            {
                return false;
            }

            Configs.Menu.PREVIEW_TYPE.cycleValue(mouseButton == 1);
            this.schematicpreview$applyPreviewType(listWidget, true);
            listWidget.refreshFilteredEntries();
            button.updateHoverStrings();
            return true;
        });
        this.schematicpreview_previewTypeButton = button;

        // Reserve space at the right end of the directory navigation bar so the preview-type
        // button sits cleanly inside the browser frame beside the search/info icons, and
        // survives any initListWidget() / reAddSubWidgets() rebuild.
        listWidget.setSearchBarPositioner((navWidget, defaultX, defaultY, defaultWidth) -> {
            EdgeInt margin = navWidget.getMargin();
            int x = defaultX + margin.getLeft();
            int y = defaultY + margin.getTop();
            int navWidth = Math.max(20, defaultWidth - SCHEMATICPREVIEW_BUTTON_SIZE - 2);

            navWidget.setPosition(x, y);
            navWidget.setWidth(navWidth);

            listWidget.removeWidget(button);
            listWidget.addWidget(button);
            button.setPosition(navWidget.getRight() + 1, y);
            button.updateHoverStrings();
        });

        this.schematicpreview$applyPreviewType(listWidget, false);
    }

    @Inject(method = "onScreenClosed", at = @At("TAIL"), remap = false)
    private void schematicpreview$cancelEntryWorkOnClose(CallbackInfo ci)
    {
        PreviewCache.cancelEntryWork();
    }

    @Inject(method = "updateWidgetPositions", at = @At("TAIL"), remap = false)
    private void schematicpreview$updatePreviewLayout(CallbackInfo ci)
    {
        if (Configs.Generic.ENABLED.getBooleanValue() == false)
        {
            return;
        }

        BaseFileBrowserWidget listWidget = this.getListWidget();
        PreviewType type = Configs.Menu.PREVIEW_TYPE.getValue();

        if (type.isTile())
        {
            boolean removedHeader = BrowserWidgetAccessors.getHeaderWidget(listWidget) != null;

            if (removedHeader)
            {
                BrowserWidgetAccessors.setHeaderWidget(listWidget, null);
                listWidget.reAddSubWidgets();
                listWidget.updateSubWidgetPositions();
            }

            int rowHeight = this.schematicpreview$computeTileRowHeight(listWidget, type);

            if (rowHeight > 0 && (rowHeight != this.schematicpreview_lastTileRowHeight || removedHeader))
            {
                this.schematicpreview_lastTileRowHeight = rowHeight;
                listWidget.setListEntryWidgetFixedHeight(rowHeight);
                listWidget.reCreateListEntryWidgets();
            }
        }
    }

    @Unique
    private void schematicpreview$applyPreviewType(BaseFileBrowserWidget listWidget, boolean updateHeader)
    {
        PreviewType type = Configs.Menu.PREVIEW_TYPE.getValue();
        DataListEntryWidgetFactory<DirectoryEntry> entryFactory = (data, constructData) ->
                new PreviewDirectoryEntryWidget(data, constructData, listWidget, this.cachingIconProvider, type);
        listWidget.setDataListEntryWidgetFactory(entryFactory);

        if (type.isTile())
        {
            int rowHeight = this.schematicpreview$computeTileRowHeight(listWidget, type);
            this.schematicpreview_lastTileRowHeight = rowHeight;

            if (rowHeight > 0)
            {
                listWidget.setListEntryWidgetFixedHeight(rowHeight);
            }

            listWidget.setListEntryWidgetFactory(new TileEntryWidgetFactory(listWidget, entryFactory, type));

            if (updateHeader && BrowserWidgetAccessors.getHeaderWidget(listWidget) != null)
            {
                BrowserWidgetAccessors.setHeaderWidget(listWidget, null);
                listWidget.reAddSubWidgets();
                listWidget.updateSubWidgetPositions();
            }
        }
        else
        {
            this.schematicpreview_lastTileRowHeight = 0;
            // LIST / LIST_PREVIEW heights don't depend on the width.
            listWidget.setListEntryWidgetFixedHeight(type.getHeight(0));
            listWidget.setListEntryWidgetFactory(listWidget);

            if (updateHeader && BrowserWidgetAccessors.getHeaderWidget(listWidget) == null)
            {
                listWidget.initListWidget();
            }
        }
    }

    @Unique
    private int schematicpreview$computeTileRowHeight(BaseFileBrowserWidget listWidget, PreviewType type)
    {
        int columns = type.getColumns();
        int gapX = Configs.Menu.ENTRY_GAP_X.getIntegerValue();
        int gapY = Configs.Menu.ENTRY_GAP_Y.getIntegerValue();
        int entryWidth = listWidget.getEntryWidgetWidth();

        if (entryWidth <= 0)
        {
            return 0;
        }

        int cellWidth = (entryWidth - (columns - 1) * gapX) / columns;

        if (cellWidth <= 0)
        {
            return 0;
        }

        return Math.max(1, type.getHeight(cellWidth)) + gapY;
    }
}
