package dev.froyln.schematicpreview.gui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.annotation.Nullable;

import net.minecraft.item.ItemStack;
import net.minecraft.util.text.TextFormatting;

import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListSchematic;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.gui.BaseListScreen;
import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.util.ElementOffset;
import fi.dy.masa.malilib.gui.util.ScreenContext;
import fi.dy.masa.malilib.gui.widget.ItemStackWidget;
import fi.dy.masa.malilib.gui.widget.LabelWidget;
import fi.dy.masa.malilib.gui.widget.button.GenericButton;
import fi.dy.masa.malilib.gui.widget.list.DataListWidget;
import fi.dy.masa.malilib.gui.widget.list.entry.BaseDataListEntryWidget;
import fi.dy.masa.malilib.gui.widget.list.entry.DataListEntryWidgetData;
import fi.dy.masa.malilib.overlay.message.MessageDispatcher;
import fi.dy.masa.malilib.render.text.StyledTextLine;
import fi.dy.masa.malilib.render.text.StyledTextUtils;
import fi.dy.masa.malilib.render.text.TextStyle;
import fi.dy.masa.malilib.util.StringUtils;
import fi.dy.masa.malilib.util.data.LeftRight;

import dev.froyln.schematicpreview.materials.InventoryNbtReplacer;
import dev.froyln.schematicpreview.materials.InventoryReplacer;
import dev.froyln.schematicpreview.materials.InventoryReplacer.InventoryItemEntry;
import dev.froyln.schematicpreview.materials.MaterialListAccessors;
import dev.froyln.schematicpreview.materials.SchematicSaver;

/**
 * Lists every distinct item (grouped by item id, variant, and exact NBT) found inside a
 * schematic's inventories (block entities, minecart containers, nested shulker boxes) and item
 * frames, with a per-row Replace button mirroring the block Material List.
 */
public class InventoryReplaceScreen extends BaseListScreen<DataListWidget<InventoryItemEntry>>
{
    private final MaterialListBase materialList;
    private final GenericButton refreshButton;
    @Nullable private final GenericButton saveButton;
    @Nullable private final GenericButton saveAsButton;
    private final LabelWidget summaryLabel;
    private List<InventoryItemEntry> currentEntries = Collections.emptyList();

    public InventoryReplaceScreen(MaterialListBase materialList)
    {
        super(10, 44, 20, 54);

        this.materialList = materialList;
        this.setTitle("schematicpreview.gui.inventory_replace.title", materialList.getName());

        this.refreshButton = GenericButton.create(18, "schematicpreview.gui.inventory_replace.refresh", this::refreshList);

        ISchematic savable = this.savableSchematic();

        if (savable != null)
        {
            this.saveButton = GenericButton.create(18, "schematicpreview.gui.save_schematic", () -> {
                ISchematic current = this.savableSchematic();
                if (current != null)
                {
                    SchematicSaver.save(current);
                }
            });
            this.saveAsButton = GenericButton.create(18, "schematicpreview.gui.save_schematic_as", () -> {
                ISchematic current = this.savableSchematic();
                if (current != null)
                {
                    SchematicSaver.saveAs(current);
                }
            });
        }
        else
        {
            this.saveButton = null;
            this.saveAsButton = null;
        }

        this.summaryLabel = new LabelWidget();
        this.rescanEntries();
    }

    @Override
    protected void reAddActiveWidgets()
    {
        super.reAddActiveWidgets();

        this.addWidget(this.refreshButton);

        if (this.saveButton != null && this.saveAsButton != null)
        {
            this.addWidget(this.saveButton);
            this.addWidget(this.saveAsButton);
        }

        this.addWidget(this.summaryLabel);
    }

    @Override
    protected void updateWidgetPositions()
    {
        super.updateWidgetPositions();

        int x = this.x + 10;
        int y = this.y + 22;

        this.refreshButton.setPosition(x, y);
        int rightOfButtons = this.refreshButton.getRight();

        if (this.saveButton != null && this.saveAsButton != null)
        {
            this.saveButton.setPosition(rightOfButtons + 2, y);
            this.saveAsButton.setPosition(this.saveButton.getRight() + 2, y);
            rightOfButtons = this.saveAsButton.getRight();
        }

        this.updateSummaryLabel();
        this.positionSummaryLabel();
    }

    @Override
    protected DataListWidget<InventoryItemEntry> createListWidget()
    {
        DataListWidget<InventoryItemEntry> listWidget = new DataListWidget<>(() -> this.currentEntries, true);
        listWidget.setListEntryWidgetFixedHeight(22);
        listWidget.addDefaultSearchBar();
        listWidget.setEntryFilterStringFunction(InventoryReplaceScreen::searchTermsFor);
        listWidget.setDataListEntryWidgetFactory((data, constructData) ->
                new InventoryItemEntryWidget(data, constructData, this::openReplacePicker));

        return listWidget;
    }

    private void refreshList()
    {
        this.rescanEntries();
        this.getListWidget().refreshEntries();
        this.positionSummaryLabel();
    }

    private void positionSummaryLabel()
    {
        int y = this.y + 22;
        int rightOfButtons = this.saveAsButton != null ? this.saveAsButton.getRight() : this.refreshButton.getRight();
        int availableWidth = this.getRight() - 10 - (rightOfButtons + 8);

        if (availableWidth < this.summaryLabel.getWidth())
        {
            this.summaryLabel.setVisible(false);
        }
        else
        {
            this.summaryLabel.setVisible(true);
            this.summaryLabel.setPosition(this.getRight() - 10 - this.summaryLabel.getWidth(), y + 5);
        }
    }

    private void rescanEntries()
    {
        InventoryReplacer.SchematicContext ctx = InventoryReplacer.resolveContext(this.materialList);

        if (ctx == null)
        {
            this.currentEntries = Collections.emptyList();
        }
        else
        {
            this.currentEntries = InventoryReplacer.scan(ctx.schematic, ctx.regionNames, ctx.placement);
        }

        this.updateSummaryLabel();
    }

    private void updateSummaryLabel()
    {
        if (this.currentEntries.isEmpty())
        {
            this.summaryLabel.setLabelText("schematicpreview.gui.inventory_replace.empty");
            return;
        }

        long totalItems = 0;

        for (InventoryItemEntry entry : this.currentEntries)
        {
            totalItems += entry.totalItems;
        }

        this.summaryLabel.setLabelText("schematicpreview.gui.inventory_replace.summary",
                this.currentEntries.size(), totalItems);
    }

    private void openReplacePicker(InventoryItemEntry entry)
    {
        BaseScreen.openScreenWithParent(new ItemSelectScreen(
                entry,
                (newStack, customName) -> this.applyReplacement(entry, newStack, customName),
                () -> this.applyRemoval(entry)));
    }

    private void applyReplacement(InventoryItemEntry entry, ItemStack newStack, String customName)
    {
        InventoryReplacer.SchematicContext ctx = InventoryReplacer.resolveContext(this.materialList);

        if (ctx == null)
        {
            return;
        }

        InventoryNbtReplacer.ReplacementSpec spec = InventoryReplacer.specForStack(newStack, customName);
        InventoryNbtReplacer.ReplaceResult result = InventoryReplacer.replace(
                entry.key, spec, ctx.schematic, ctx.regionNames, ctx.placement);

        this.refreshList();

        if (result.replacedSlots == 0)
        {
            MessageDispatcher.warning().translate("schematicpreview.gui.replace_inventory_item.unchanged");
            return;
        }

        String targetLabel = customName.isEmpty()
                ? newStack.getDisplayName()
                : formatCustomName(customName) + " (" + newStack.getDisplayName() + ")";
        MessageDispatcher.success().translate("schematicpreview.gui.replace_inventory_item.result",
                result.replacedItems, result.replacedSlots, targetLabel);
    }

    private void applyRemoval(InventoryItemEntry entry)
    {
        InventoryReplacer.SchematicContext ctx = InventoryReplacer.resolveContext(this.materialList);

        if (ctx == null)
        {
            return;
        }

        InventoryNbtReplacer.ReplaceResult result = InventoryReplacer.replace(
                entry.key, InventoryNbtReplacer.ReplacementSpec.remove(),
                ctx.schematic, ctx.regionNames, ctx.placement);

        this.refreshList();

        MessageDispatcher.success().translate("schematicpreview.gui.replace_inventory_item.removed",
                result.replacedItems, result.replacedSlots);
    }

    @Nullable
    private ISchematic savableSchematic()
    {
        if ((this.materialList instanceof MaterialListSchematic) == false)
        {
            return null;
        }

        ISchematic schematic = MaterialListAccessors.getSchematic((MaterialListSchematic) this.materialList);
        return schematic != null && schematic.getFile() != null ? schematic : null;
    }

    private static List<String> searchTermsFor(InventoryItemEntry entry)
    {
        List<String> terms = new ArrayList<>(4);
        terms.add(entry.displayStack.getDisplayName());
        terms.add(entry.baseItemName);
        terms.add(entry.key.itemId);

        String customName = entry.key.getCustomName();

        if (customName != null)
        {
            terms.add(customName);
        }

        return terms;
    }

    static String formatCustomName(String customName)
    {
        return customName.trim().isEmpty() ? "\"" + customName + "\"" : customName;
    }

    private static final class InventoryItemEntryWidget extends BaseDataListEntryWidget<InventoryItemEntry>
    {
        private static final TextStyle STYLE_ITALIC_WHITE = TextStyle.italic(0xFFFFFFFF);
        private static final TextStyle STYLE_GRAY = TextStyle.normal(0xFFAAAAAA);
        private static final TextStyle STYLE_DARK_GRAY = TextStyle.normal(0xFF555555);

        private final ItemStackWidget iconWidget;
        private final GenericButton replaceButton;
        private final StyledTextLine fullLabel;
        private final StyledTextLine countText;
        private final StyledTextLine slotsText;

        InventoryItemEntryWidget(InventoryItemEntry data,
                                 DataListEntryWidgetData constructData,
                                 java.util.function.Consumer<InventoryItemEntry> onReplace)
        {
            super(data, constructData);

            this.iconWidget = new ItemStackWidget(data.displayStack);
            this.replaceButton = GenericButton.create(18, "schematicpreview.gui.replace_block",
                    () -> onReplace.accept(this.data));

            this.fullLabel = buildRowLabel(data);
            this.setText(this.fullLabel);
            this.getTextOffset().setXOffset(22);

            this.countText = StyledTextLine.raw(String.valueOf(data.totalItems));
            String slotKey = data.slotCount == 1
                    ? "schematicpreview.gui.inventory_replace.slot_single"
                    : "schematicpreview.gui.inventory_replace.slot_plural";
            this.slotsText = StyledTextLine.rawWithStyle(StringUtils.translate(slotKey, data.slotCount), STYLE_GRAY);

            this.setHoverStringProvider("inventory_item_info", () -> buildHoverLines(data));
        }

        @Override
        public void reAddSubWidgets()
        {
            super.reAddSubWidgets();

            this.addWidget(this.iconWidget);
            this.addWidget(this.replaceButton);
        }

        @Override
        public void updateSubWidgetPositions()
        {
            super.updateSubWidgetPositions();

            this.iconWidget.setX(this.getX() + 2);
            this.iconWidget.centerVerticallyInside(this);

            this.replaceButton.setRight(this.getRight() - 2);
            this.replaceButton.centerVerticallyInside(this);

            int reservedRight = this.getRight() - this.replaceButton.getX() + 8 +
                    this.slotsText.renderWidth + 10 + this.countText.renderWidth + 8;
            int maxLabelWidth = Math.max(40, this.getWidth() - 22 - reservedRight);
            this.setText(StyledTextUtils.clampStyledTextToMaxWidth(this.fullLabel, maxLabelWidth, LeftRight.RIGHT, "..."));
        }

        @Override
        public void renderAt(int x, int y, float z, ScreenContext ctx)
        {
            super.renderAt(x, y, z, ctx);

            int textY = y + ElementOffset.getCenteredElementOffset(this.getHeight(), 8);
            float textZ = z + 0.0125f;

            int slotsRightX = this.replaceButton.getX() - 8;
            int countRightX = slotsRightX - this.slotsText.renderWidth - 10;

            if (countRightX > x + 120)
            {
                this.renderTextLineRightAligned(slotsRightX, textY, textZ, 0xFFFFFFFF, true, this.slotsText, ctx);
                this.renderTextLineRightAligned(countRightX, textY, textZ, 0xFFFFFFFF, true, this.countText, ctx);
            }
            else if (slotsRightX > x + 120)
            {
                this.renderTextLineRightAligned(slotsRightX, textY, textZ, 0xFFFFFFFF, true, this.countText, ctx);
            }
        }

        private static StyledTextLine buildRowLabel(InventoryItemEntry entry)
        {
            String customName = entry.key.getCustomName();
            StyledTextLine line;

            if (customName != null)
            {
                line = StyledTextLine.rawWithStyle(formatCustomName(customName), STYLE_ITALIC_WHITE)
                        .append(StyledTextLine.rawWithStyle(" (" + entry.baseItemName + ")", STYLE_GRAY));
            }
            else
            {
                line = StyledTextLine.raw(entry.displayStack.getDisplayName());
            }

            if (entry.key.hasExtraNbt())
            {
                line = line.append(StyledTextLine.rawWithStyle(" [NBT]", STYLE_DARK_GRAY));
            }

            return line;
        }

        private static List<String> buildHoverLines(InventoryItemEntry entry)
        {
            List<String> lines = new ArrayList<>(ItemSelectScreen.safeGetTooltip(entry.displayStack));

            String customName = entry.key.getCustomName();

            if (customName != null)
            {
                lines.add(TextFormatting.GRAY +
                        StringUtils.translate("schematicpreview.hover.inventory_replace.custom_name",
                                formatCustomName(customName)) + TextFormatting.RESET);
            }

            String idLine = entry.key.damage != 0
                    ? entry.key.itemId + ":" + entry.key.damage
                    : entry.key.itemId;
            lines.add(TextFormatting.DARK_GRAY + idLine + TextFormatting.RESET);

            lines.add(TextFormatting.AQUA +
                    StringUtils.translate("schematicpreview.hover.inventory_replace.counts",
                            entry.totalItems, entry.slotCount, entry.holderCount) +
                    TextFormatting.RESET);

            return lines;
        }
    }
}
