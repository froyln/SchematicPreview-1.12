package dev.froyln.schematicpreview.gui;

import java.nio.file.Path;
import javax.annotation.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.icon.FileBrowserIconProvider;
import fi.dy.masa.malilib.gui.util.ScreenContext;
import fi.dy.masa.malilib.gui.widget.list.BaseFileBrowserWidget;
import fi.dy.masa.malilib.gui.widget.list.BaseFileBrowserWidget.DirectoryEntry;
import fi.dy.masa.malilib.gui.widget.list.BaseFileBrowserWidget.DirectoryEntryType;
import fi.dy.masa.malilib.gui.widget.list.entry.DataListEntryWidgetData;
import fi.dy.masa.malilib.gui.widget.list.entry.DirectoryEntryWidget;
import fi.dy.masa.malilib.render.ItemRenderUtils;
import fi.dy.masa.malilib.render.text.StyledTextLine;
import fi.dy.masa.malilib.render.text.StyledTextUtils;
import fi.dy.masa.malilib.util.data.LeftRight;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.config.PreviewType;
import dev.froyln.schematicpreview.data.DirectoryIconStore;
import dev.froyln.schematicpreview.data.IconPosition;
import dev.froyln.schematicpreview.render.PreviewCache;

/**
 * A {@link DirectoryEntryWidget} that draws embedded schematic images in preview layouts;
 * directories keep their custom icon ({@link DirectoryIconStore}) and may show a child image.
 */
public class PreviewDirectoryEntryWidget extends DirectoryEntryWidget
{
    private static final int TILE_TEXT_STRIP_HEIGHT = 12;
    private static final int PREVIEW_PADDING = 2;

    private final PreviewType previewType;
    private final DirectoryEntryType entryType;
    @Nullable private final DirectoryIconStore.Entry iconEntry;
    @Nullable private final Path firstSchematicInDir;
    private final boolean showBigVisual;
    @Nullable private StyledTextLine clampedTileName;

    public PreviewDirectoryEntryWidget(DirectoryEntry entry, DataListEntryWidgetData constructData,
                                       BaseFileBrowserWidget fileBrowserWidget,
                                       @Nullable FileBrowserIconProvider iconProvider, PreviewType previewType)
    {
        super(entry, constructData, fileBrowserWidget, iconProvider);

        this.previewType = previewType;
        this.entryType = entry.getType();
        this.iconEntry = this.entryType == DirectoryEntryType.DIRECTORY ? DirectoryIconStore.get(entry.getFullPath()) : null;

        boolean wantsSchematicVisual = previewType.hasPreview() &&
                (this.iconEntry == null || this.iconEntry.position == IconPosition.DEFAULT_WITH_SCHEMATIC);
        this.firstSchematicInDir = (this.entryType == DirectoryEntryType.DIRECTORY && wantsSchematicVisual)
                ? PreviewCache.getFirstSchematicIn(entry.getFullPath(), BrowserWidgetAccessors.getFileFilter(fileBrowserWidget)) : null;

        boolean directoryBigIcon = this.iconEntry != null && this.iconEntry.position == IconPosition.CENTER;
        boolean directorySchematicVisual = this.entryType == DirectoryEntryType.DIRECTORY &&
                wantsSchematicVisual && this.firstSchematicInDir != null;

        this.showBigVisual = (this.entryType == DirectoryEntryType.FILE && previewType.hasPreview()) ||
                              directoryBigIcon || directorySchematicVisual;

        if (this.entryType == DirectoryEntryType.DIRECTORY)
        {
            this.translateAndAddHoverString("schematicpreview.button.change_directory_icon");
        }

        // The vanilla type icon is kept as the fallback for whatever nothing draws over.
        if (this.showBigVisual)
        {
            if (previewType.isTile())
            {
                int maxWidth = this.getWidth() - PREVIEW_PADDING * 2;
                this.clampedTileName = StyledTextUtils.clampStyledTextToMaxWidth(this.fullNameText, maxWidth, LeftRight.RIGHT, " ...");
            }
            else if (previewType == PreviewType.LIST_PREVIEW && Configs.Menu.ENABLE_ENTRY_3D_PREVIEWS.getBooleanValue())
            {
                this.textOffset.setXOffset(this.listPreviewWidth() + PREVIEW_PADDING + 1);
            }
            else if (directoryBigIcon)
            {
                this.textOffset.setXOffset(16 + PREVIEW_PADDING + 3);
            }
        }
    }

    @Override
    protected boolean onMouseClicked(int mouseX, int mouseY, int mouseButton)
    {
        if (mouseButton == 1 && this.entryType == DirectoryEntryType.DIRECTORY && this.isIconAreaClick(mouseX, mouseY))
        {
            BaseScreen.openScreenWithParent(new DirectoryIconEditScreen(this.data.getFullPath()));
            return true;
        }

        return super.onMouseClicked(mouseX, mouseY, mouseButton);
    }

    private boolean isIconAreaClick(int mouseX, int mouseY)
    {
        if (this.previewType.isTile())
        {
            int previewHeight = this.getHeight() - TILE_TEXT_STRIP_HEIGHT;
            return mouseY - this.getY() < previewHeight;
        }

        return mouseX - this.getX() < this.textOffset.getXOffset();
    }

    @Override
    public void renderAt(int x, int y, float z, ScreenContext ctx)
    {
        super.renderAt(x, y, z, ctx);

        if (this.entryType == DirectoryEntryType.DIRECTORY)
        {
            this.renderDirectoryVisual(x, y, z);
        }
        else if (this.showBigVisual)
        {
            this.renderPreviewBox(this.data.getFullPath(), x, y, z);
        }
    }

    /**
     * The rectangle {@code {x, y, width, height}} a schematic preview or a centered directory
     * icon is drawn into: the whole cell above the name strip for tiles, a padded square at
     * the left of the row for lists.
     */
    private int[] previewBox(int x, int y)
    {
        if (this.previewType.isTile())
        {
            return new int[] { x, y, this.getWidth(), this.getHeight() - TILE_TEXT_STRIP_HEIGHT };
        }

        if (this.previewType == PreviewType.LIST_PREVIEW && Configs.Menu.ENABLE_ENTRY_3D_PREVIEWS.getBooleanValue())
        {
            int previewHeight = this.getHeight() - PREVIEW_PADDING * 2;
            return new int[] { x + PREVIEW_PADDING, y + PREVIEW_PADDING, this.listPreviewWidth(), previewHeight };
        }

        int size = Math.min(16, this.getHeight() - PREVIEW_PADDING * 2);
        return new int[] { x + PREVIEW_PADDING, y + PREVIEW_PADDING, size, size };
    }

    private int listPreviewWidth()
    {
        int height = Math.max(1, this.getHeight() - PREVIEW_PADDING * 2);
        return Math.max(1, Math.min(this.getWidth() * 2 / 3, Math.round(height * 1.6f)));
    }

    private void renderPreviewBox(Path schematicPath, int x, int y, float z)
    {
        int[] box = this.previewBox(x, y);
        if (Configs.Menu.ENABLE_ENTRY_3D_PREVIEWS.getBooleanValue() == false ||
            PreviewCache.renderSmallPreview(schematicPath, box[0], box[1], box[2], box[3], z + 0.5f) == false)
        {
            SchematicThumbnailCache.render(schematicPath, box[0], box[1], box[2], box[3]);
        }
    }

    private void renderDirectoryVisual(int x, int y, float z)
    {
        if (this.iconEntry == null)
        {
            if (this.firstSchematicInDir != null)
            {
                this.renderPreviewBox(this.firstSchematicInDir, x, y, z);
            }

            return;
        }

        Item item = Item.getByNameOrId(this.iconEntry.itemId);

        if (item == null)
        {
            return;
        }

        if (this.iconEntry.position == IconPosition.DEFAULT_WITH_SCHEMATIC && this.firstSchematicInDir != null)
        {
            this.renderPreviewBox(this.firstSchematicInDir, x, y, z);
        }

        ItemStack stack = new ItemStack(item);

        if (this.iconEntry.position == IconPosition.CENTER)
        {
            int[] box = this.previewBox(x, y);
            int scale = Math.max(1, Math.min(box[2], box[3]) / 20);
            int drawX = box[0] + (box[2] - 16 * scale) / 2;
            int drawY = box[1] + (box[3] - 16 * scale) / 2;
            ItemRenderUtils.renderStackAt(stack, drawX, drawY, z + 0.6f, scale, this.mc);
        }
        else
        {
            ItemRenderUtils.renderStackAt(stack, x + 2, y + (this.getHeight() - 16) / 2, z + 0.6f, 1f, this.mc);
        }
    }

    @Override
    protected void renderInfoColumns(int x, int y, float z, ScreenContext ctx)
    {
        if (this.showBigVisual && this.previewType.isTile())
        {
            if (this.clampedTileName != null)
            {
                int textY = y + this.getHeight() - TILE_TEXT_STRIP_HEIGHT + 2;
                int textX = x + Math.max(0, (this.getWidth() - this.clampedTileName.renderWidth) / 2);
                this.renderTextLine(textX, textY, z + 0.5f, this.getTextSettings().getTextColor(), this.clampedTileName, ctx);
            }

            return;
        }

        super.renderInfoColumns(x, y, z, ctx);
    }
}
