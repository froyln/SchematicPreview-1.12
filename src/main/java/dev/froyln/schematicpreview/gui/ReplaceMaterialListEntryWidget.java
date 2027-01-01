package dev.froyln.schematicpreview.gui;

import malilib.util.data.EnabledCondition;
import java.util.Collection;
import litematica.gui.widget.list.entry.MaterialListEntryWidget;
import litematica.materials.MaterialListBase;
import litematica.materials.MaterialListEntry;
import litematica.materials.MaterialListPlacement;
import litematica.materials.MaterialListSchematic;
import litematica.schematic.ISchematic;
import litematica.schematic.placement.SchematicPlacement;
import litematica.schematic.placement.SubRegionPlacement;
import malilib.gui.BaseScreen;
import malilib.gui.widget.button.GenericButton;
import malilib.gui.widget.list.entry.DataListEntryWidgetData;
import malilib.overlay.message.MessageDispatcher;
import net.minecraft.block.Block;
import net.minecraft.item.ItemStack;
import dev.froyln.schematicpreview.materials.BlockReplacer;
import dev.froyln.schematicpreview.materials.MaterialListAccessors;

/**
 * {@code MaterialListEntryWidget} plus a Replace button that swaps every block of this row's
 * type, in the schematic backing the material list, for a block picked from
 * {@link BlockSelectScreen}.
 */
public class ReplaceMaterialListEntryWidget extends MaterialListEntryWidget
{
    private final GenericButton replaceButton;

    public ReplaceMaterialListEntryWidget(MaterialListEntry data, DataListEntryWidgetData constructData, MaterialListBase materialList)
    {
        super(data, constructData, materialList);

        this.replaceButton = GenericButton.create(18, "schematicpreview.gui.replace_block", this::openBlockSelect);
    }

    @Override
    public void reAddSubWidgets()
    {
        super.reAddSubWidgets();

        this.addWidget(this.replaceButton);
    }

    @Override
    public void updateSubWidgetPositions()
    {
        super.updateSubWidgetPositions();

        this.replaceButton.setRight(this.ignoreButton.getX() - 2);
        this.replaceButton.centerVerticallyInside(this);
    }

    private void openBlockSelect()
    {
        ItemStack oldStack = this.data.getStack();

        BaseScreen.openScreenWithParent(new BlockSelectScreen("schematicpreview.gui.replace_block.title",
                oldStack.getHoverName(), (newStack) -> this.replaceWith(oldStack, newStack)));
    }

    private void replaceWith(ItemStack oldStack, ItemStack newStack)
    {
        ISchematic schematic;
        Collection<String> regionNames;
        SchematicPlacement placement = null;

        if (this.materialList instanceof MaterialListSchematic)
        {
            MaterialListSchematic list = (MaterialListSchematic) this.materialList;
            schematic = MaterialListAccessors.getSchematic(list);
            regionNames = MaterialListAccessors.getRegions(list);
        }
        else
        {
            placement = MaterialListAccessors.getPlacement((MaterialListPlacement) this.materialList);
            schematic = placement.getSchematic();
            regionNames = placement.getSubRegionBoxes(EnabledCondition.ENABLED).keySet();
        }

        Block newBlock = Block.byItem(newStack.getItem());
        long count = BlockReplacer.replace(oldStack, newBlock, newStack.getMetadata(), schematic, regionNames, placement);

        this.materialList.reCreateMaterialList();
        this.listWidget.refreshEntries();

        MessageDispatcher.success().translate("schematicpreview.gui.replace_block.result", count, newStack.getHoverName());
    }
}
