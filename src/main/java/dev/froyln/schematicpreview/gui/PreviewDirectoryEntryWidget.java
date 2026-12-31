package dev.froyln.schematicpreview.gui;

import java.nio.file.Path;
import javax.annotation.Nullable;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;

import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.icon.FileBrowserIconProvider;
import fi.dy.masa.malilib.gui.icon.Icon;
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
    @Nullable private final Item customIconItem;
    @Nullable private final ItemStack customIconStack;
    @Nullable private final Icon fallbackIcon;
    private final boolean wantsDirectoryPreview;
    private final boolean showBigVisual;
    @Nullable private StyledTextLine clampedTileName;
    private int lastMaxNameWidth = -1;

    public PreviewDirectoryEntryWidget(DirectoryEntry entry, DataListEntryWidgetData constructData,
                                       BaseFileBrowserWidget fileBrowserWidget,
                                       @Nullable FileBrowserIconProvider iconProvider, PreviewType previewType)
    {
        super(entry, constructData, fileBrowserWidget, iconProvider);

        this.previewType = previewType;
        this.entryType = entry.getType();
        this.iconEntry = this.entryType == DirectoryEntryType.DIRECTORY ? DirectoryIconStore.get(entry.getFullPath()) : null;
        this.customIconItem = this.iconEntry != null ? Item.getByNameOrId(this.iconEntry.itemId) : null;
        this.customIconStack = this.customIconItem != null ? new ItemStack(this.customIconItem) : null;
        this.fallbackIcon = this.getIcon();

        this.wantsDirectoryPreview = this.entryType == DirectoryEntryType.DIRECTORY && previewType.hasPreview() &&
                (this.iconEntry == null || this.iconEntry.position == IconPosition.DEFAULT_WITH_SCHEMATIC);

        boolean directoryBigIcon = this.customIconItem != null && this.iconEntry.position == IconPosition.CENTER;

        this.showBigVisual = (this.entryType == DirectoryEntryType.FILE && previewType.hasPreview()) ||
                              directoryBigIcon || this.wantsDirectoryPreview;

        if (this.entryType == DirectoryEntryType.DIRECTORY)
        {
            this.translateAndAddHoverString("schematicpreview.button.change_directory_icon");
        }

        // Suppress the default icon when we control the entry's visual so it never bleeds behind
        // transparent thumbnails, centered tiles, or custom item icons; we draw fallbackIcon only
        // if nothing else renders.
        if (previewType.isTile() || this.showBigVisual || this.customIconItem != null)
        {
            this.setIcon(null);
        }

        if (previewType.isTile())
        {
            int maxWidth = Math.max(8, this.getWidth() - PREVIEW_PADDING * 2);
            this.clampedTileName = StyledTextUtils.clampStyledTextToMaxWidth(this.fullNameText, maxWidth, LeftRight.RIGHT, " ...");
        }
        else if (this.showBigVisual)
        {
            if (previewType == PreviewType.LIST_PREVIEW && Configs.Menu.ENABLE_ENTRY_3D_PREVIEWS.getBooleanValue())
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

        boolean drewVisual = false;

        if (this.entryType == DirectoryEntryType.DIRECTORY)
        {
            drewVisual = this.renderDirectoryVisual(x, y, z);
        }
        else if (this.showBigVisual)
        {
            drewVisual = this.renderPreviewBox(this.data.getFullPath(), x, y, z);
        }

        if (drewVisual == false && this.getIcon() == null && this.fallbackIcon != null)
        {
            this.renderFallbackIcon(x, y, z + 0.5f);
        }
    }

    private void renderFallbackIcon(int x, int y, float z)
    {
        if (this.previewType.isTile())
        {
            int[] box = this.previewBox(x, y);
            int ix = box[0] + (box[2] - this.fallbackIcon.getWidth()) / 2;
            int iy = box[1] + (box[3] - this.fallbackIcon.getHeight()) / 2;
            this.fallbackIcon.renderAt(ix, iy, z);
        }
        else
        {
            int ix = x + 2;
            int iy = y + (this.getHeight() - this.fallbackIcon.getHeight()) / 2;
            this.fallbackIcon.renderAt(ix, iy, z);
        }
    }

    /**
     * The rectangle {@code {x, y, width, height}} a schematic preview or a centered directory
     * icon is drawn into: the whole cell above the name strip for tiles, a padded box at
     * the left of the row for lists.
     */
    private int[] previewBox(int x, int y)
    {
        if (this.previewType.isTile())
        {
            return new int[] { x, y, this.getWidth(), Math.max(0, this.getHeight() - TILE_TEXT_STRIP_HEIGHT) };
        }

        if (this.previewType == PreviewType.LIST_PREVIEW && Configs.Menu.ENABLE_ENTRY_3D_PREVIEWS.getBooleanValue())
        {
            int previewHeight = Math.max(1, this.getHeight() - PREVIEW_PADDING * 2);
            return new int[] { x + PREVIEW_PADDING, y + PREVIEW_PADDING, this.listPreviewWidth(), previewHeight };
        }

        int size = Math.max(1, Math.min(16, this.getHeight() - PREVIEW_PADDING * 2));
        return new int[] { x + PREVIEW_PADDING, y + (this.getHeight() - size) / 2, size, size };
    }

    private int listPreviewWidth()
    {
        int height = Math.max(1, this.getHeight() - PREVIEW_PADDING * 2);
        return Math.max(1, Math.min(this.getWidth() * 2 / 3, Math.round(height * 1.6f)));
    }

    private boolean renderPreviewBox(Path schematicPath, int x, int y, int width, int height, float z)
    {
        if (width <= 0 || height <= 0)
        {
            return false;
        }

        if (Configs.Menu.ENABLE_ENTRY_3D_PREVIEWS.getBooleanValue())
        {
            PreviewCache.SmallPreviewState state = PreviewCache.renderSmallPreview(schematicPath, x, y, width, height, z);

            if (state == PreviewCache.SmallPreviewState.RENDERED)
            {
                return true;
            }

            if (state == PreviewCache.SmallPreviewState.LOADING)
            {
                // Avoid launching a competing GZIP read while disk cache / 3D preview is loading;
                // only display a 2D thumbnail if it is already uploaded in memory.
                return SchematicThumbnailCache.renderIfCached(schematicPath, x, y, width, height, z);
            }
        }

        return SchematicThumbnailCache.render(schematicPath, x, y, width, height, z);
    }

    private boolean renderPreviewBox(Path schematicPath, int x, int y, float z)
    {
        int[] box = this.previewBox(x, y);
        return this.renderPreviewBox(schematicPath, box[0], box[1], box[2], box[3], z + 0.5f);
    }

    private boolean renderDirectoryVisual(int x, int y, float z)
    {
        boolean drew = false;

        if (this.wantsDirectoryPreview)
        {
            Path file = PreviewCache.getFirstSchematicIn(this.data.getFullPath(),
                    BrowserWidgetAccessors.getFileFilter(this.fileBrowserWidget));

            if (file != null)
            {
                drew = this.renderPreviewBox(file, x, y, z);
            }
        }

        if (this.customIconStack == null || this.iconEntry == null)
        {
            return drew;
        }

        ItemStack stack = this.customIconStack;

        if (this.iconEntry.position == IconPosition.CENTER || (this.previewType.isTile() && this.iconEntry.position == IconPosition.DEFAULT))
        {
            int[] box = this.previewBox(x, y);
            int minDim = Math.min(box[2], box[3]);
            float scale = minDim >= 20 ? Math.max(1, minDim / 20) : Math.max(0.5f, minDim / 16f);
            int drawSize = Math.round(16 * scale);
            int drawX = box[0] + (box[2] - drawSize) / 2;
            int drawY = box[1] + (box[3] - drawSize) / 2;
            ItemRenderUtils.renderStackAt(stack, drawX, drawY, z + 0.6f, scale, this.mc);
        }
        else
        {
            int maxIcon = Math.max(8, Math.min(16, this.getHeight() - 2));
            float scale = maxIcon / 16f;
            int drawY = y + (this.getHeight() - maxIcon) / 2;
            ItemRenderUtils.renderStackAt(stack, x + 2, drawY, z + 0.6f, scale, this.mc);
        }

        return true;
    }

    @Override
    protected void renderInfoColumns(int x, int y, float z, ScreenContext ctx)
    {
        if (this.previewType.isTile())
        {
            if (this.clampedTileName != null)
            {
                int textY = y + this.getHeight() - TILE_TEXT_STRIP_HEIGHT + 2;
                int textX = x + Math.max(0, (this.getWidth() - this.clampedTileName.renderWidth) / 2);
                boolean shadow = this.getTextSettings().getTextShadowEnabled();
                this.renderTextLine(textX, textY, z + 0.5f, this.getTextSettings().getTextColor(), shadow, this.clampedTileName, ctx);
            }

            return;
        }

        int extraOffset = this.textOffset.getXOffset() - 20;

        if (extraOffset > 0 && NAME_COLUMN.getWidth() > 0)
        {
            int maxNameWidth = Math.max(16, NAME_COLUMN.getWidth() - this.textOffset.getXOffset() - 4);

            if (maxNameWidth != this.lastMaxNameWidth)
            {
                this.lastMaxNameWidth = maxNameWidth;

                if (this.fullNameText.renderWidth >= maxNameWidth)
                {
                    this.clampedNameText = StyledTextUtils.clampStyledTextToMaxWidth(
                            this.fullNameText, maxNameWidth, LeftRight.RIGHT, " ...");
                }
                else
                {
                    this.clampedNameText = null;
                }
            }
        }

        super.renderInfoColumns(x, y, z, ctx);
    }
}
