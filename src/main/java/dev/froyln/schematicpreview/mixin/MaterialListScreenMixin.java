package dev.froyln.schematicpreview.mixin;

import java.util.ArrayList;
import java.util.List;
import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import fi.dy.masa.litematica.gui.MaterialListScreen;
import fi.dy.masa.litematica.materials.MaterialListBase;
import fi.dy.masa.litematica.materials.MaterialListEntry;
import fi.dy.masa.litematica.materials.MaterialListPlacement;
import fi.dy.masa.litematica.materials.MaterialListSchematic;
import fi.dy.masa.litematica.schematic.ISchematic;
import fi.dy.masa.malilib.gui.BaseScreen;
import fi.dy.masa.malilib.gui.widget.IntegerEditWidget;
import fi.dy.masa.malilib.gui.widget.button.GenericButton;
import fi.dy.masa.malilib.gui.widget.list.DataListWidget;

import dev.froyln.schematicpreview.config.Configs;
import dev.froyln.schematicpreview.gui.InventoryReplaceScreen;
import dev.froyln.schematicpreview.gui.ReplaceMaterialListEntryWidget;
import dev.froyln.schematicpreview.materials.MaterialListAccessors;
import dev.froyln.schematicpreview.materials.SchematicSaver;

/**
 * Adds the Replace button and Inventories button to schematic- or placement-backed material lists
 * (not the area analyzer), and Save/Save as buttons when the schematic has a backing file.
 * {@code extends BaseScreen} is the usual trick to reach the inherited {@code addWidget}.
 */
@Mixin(MaterialListScreen.class)
public abstract class MaterialListScreenMixin extends BaseScreen
{
    @Shadow(remap = false) protected MaterialListBase materialList;
    @Shadow(remap = false) protected GenericButton exportButton;
    @Shadow(remap = false) protected GenericButton hudButton;
    @Shadow(remap = false) protected IntegerEditWidget multiplierEditor;

    @Unique private GenericButton schematicpreview_inventoriesButton;
    @Unique private GenericButton schematicpreview_saveButton;
    @Unique private GenericButton schematicpreview_saveAsButton;

    @Inject(method = "createListWidget", at = @At("RETURN"), remap = false)
    private void schematicpreview$installReplaceButton(CallbackInfoReturnable<DataListWidget<MaterialListEntry>> cir)
    {
        MaterialListBase materialList = this.materialList;

        if (this.schematicpreview$supportsReplace())
        {
            cir.getReturnValue().setDataListEntryWidgetFactory(
                    (data, constructData) -> new ReplaceMaterialListEntryWidget(data, constructData, materialList));
        }
    }

    @Inject(method = "reAddActiveWidgets", at = @At("TAIL"), remap = false)
    private void schematicpreview$addSaveButtons(CallbackInfo ci)
    {
        if (this.schematicpreview$supportsReplace())
        {
            if (this.schematicpreview_inventoriesButton == null)
            {
                this.schematicpreview_inventoriesButton = GenericButton.create(18, "schematicpreview.gui.inventories",
                        () -> BaseScreen.openScreenWithParent(new InventoryReplaceScreen(this.materialList)));
                this.schematicpreview_inventoriesButton.translateAndAddHoverString("schematicpreview.hover.inventories");
            }

            this.addWidget(this.schematicpreview_inventoriesButton);
        }

        ISchematic schematic = this.schematicpreview$savableSchematic();

        if (schematic == null)
        {
            return;
        }

        if (this.schematicpreview_saveButton == null)
        {
            this.schematicpreview_saveButton = GenericButton.create(18, "schematicpreview.gui.save_schematic", () -> {
                ISchematic current = this.schematicpreview$savableSchematic();
                if (current != null)
                {
                    SchematicSaver.save(current);
                }
            });
            this.schematicpreview_saveAsButton = GenericButton.create(18, "schematicpreview.gui.save_schematic_as", () -> {
                ISchematic current = this.schematicpreview$savableSchematic();
                if (current != null)
                {
                    SchematicSaver.saveAs(current);
                }
            });
        }

        this.addWidget(this.schematicpreview_saveButton);
        this.addWidget(this.schematicpreview_saveAsButton);
    }

    @Inject(method = "updateWidgetPositions", at = @At("TAIL"), remap = false)
    private void schematicpreview$positionSaveButtons(CallbackInfo ci)
    {
        List<GenericButton> buttons = new ArrayList<>(3);

        if (this.schematicpreview_inventoriesButton != null && this.schematicpreview$supportsReplace())
        {
            buttons.add(this.schematicpreview_inventoriesButton);
        }

        if (this.schematicpreview_saveButton != null && this.schematicpreview_saveAsButton != null &&
            this.schematicpreview$savableSchematic() != null)
        {
            buttons.add(this.schematicpreview_saveButton);
            buttons.add(this.schematicpreview_saveAsButton);
        }

        if (buttons.isEmpty())
        {
            return;
        }

        int neededWidth = 0;

        for (GenericButton button : buttons)
        {
            neededWidth += button.getWidth() + 2;
        }

        int row2X = this.exportButton.getRight() + 2;
        int startX;
        int y;

        if (this.multiplierEditor != null && row2X + neededWidth > this.multiplierEditor.getX() && this.hudButton != null)
        {
            // Avoid colliding with the right-aligned multiplier widget on narrow screens.
            startX = this.hudButton.getRight() + 2;
            y = this.hudButton.getY();
        }
        else
        {
            startX = row2X;
            y = this.exportButton.getY();
        }

        int x = startX;

        for (GenericButton button : buttons)
        {
            button.setPosition(x, y);
            x = button.getRight() + 2;
        }
    }

    @Unique
    private boolean schematicpreview$supportsReplace()
    {
        return Configs.Generic.ENABLED.getBooleanValue() &&
               (this.materialList instanceof MaterialListSchematic || this.materialList instanceof MaterialListPlacement);
    }

    /**
     * The schematic to save, or {@code null} if this list isn't schematic-backed or that
     * schematic has no file to write to (e.g. one created fresh and never saved).
     */
    @Unique
    @Nullable
    private ISchematic schematicpreview$savableSchematic()
    {
        if (Configs.Generic.ENABLED.getBooleanValue() == false || (this.materialList instanceof MaterialListSchematic) == false)
        {
            return null;
        }

        ISchematic schematic = MaterialListAccessors.getSchematic((MaterialListSchematic) this.materialList);

        return schematic != null && schematic.getFile() != null ? schematic : null;
    }
}
