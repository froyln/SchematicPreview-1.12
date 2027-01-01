package dev.froyln.schematicpreview.gui;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.function.BiConsumer;
import javax.annotation.Nullable;
import malilib.gui.BaseListScreen;
import malilib.gui.widget.BaseTextFieldWidget;
import malilib.gui.widget.ItemStackWidget;
import malilib.gui.widget.LabelWidget;
import malilib.gui.widget.button.GenericButton;
import malilib.gui.widget.list.DataListWidget;
import malilib.gui.widget.list.entry.BaseDataListEntryWidget;
import malilib.gui.widget.list.entry.DataListEntryWidgetData;
import malilib.input.Keys;
import malilib.render.text.StyledTextLine;
import malilib.render.text.StyledTextUtils;
import malilib.render.text.TextStyle;
import malilib.util.StringUtils;
import malilib.util.data.LeftRight;
import net.minecraft.client.Minecraft;
import net.minecraft.item.CreativeModeTab;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.item.MusicDiscItem;
import net.minecraft.item.TooltipFlag;
import net.minecraft.resource.Identifier;
import net.minecraft.text.Formatting;
import net.minecraft.util.DefaultedList;
import dev.froyln.schematicpreview.materials.InventoryReplacer;

/**
 * Searchable item picker for inventory item replacement: lists every registered item and creative
 * sub-item variant, provides an optional custom name input (pre-filled from the source item so
 * renamed filter filler items can be kept, edited, or cleared), and offers a Remove button to
 * clear matching slots/frames.
 */
public class ItemSelectScreen extends BaseListScreen<DataListWidget<ItemSelectScreen.ItemOption>>
{
    private final BiConsumer<ItemStack, String> onSelect;
    private final Runnable onRemove;
    private final LabelWidget customNameLabel;
    private final BaseTextFieldWidget customNameField;
    private final GenericButton clearNameButton;
    private final GenericButton removeItemButton;

    public ItemSelectScreen(InventoryReplacer.InventoryItemEntry sourceEntry,
                            BiConsumer<ItemStack, String> onSelect,
                            Runnable onRemove)
    {
        super(10, 44, 20, 54);

        this.onSelect = onSelect;
        this.onRemove = onRemove;
        this.setTitle("schematicpreview.gui.replace_inventory_item.title", sourceEntry.getTitleDisplayName());

        String initialCustomName = sourceEntry.key.getCustomName();
        this.customNameLabel = new LabelWidget("schematicpreview.gui.replace_inventory_item.custom_name");
        this.customNameField = new BaseTextFieldWidget(160, 16, initialCustomName != null ? initialCustomName : "");
        this.customNameField.translateAndAddHoverString("schematicpreview.hover.replace_inventory_item.custom_name");

        this.clearNameButton = GenericButton.create(16, "schematicpreview.gui.replace_inventory_item.clear_name",
                () -> this.customNameField.setText(""));
        this.clearNameButton.translateAndAddHoverString("schematicpreview.hover.replace_inventory_item.clear_name");

        this.removeItemButton = GenericButton.create(18, "schematicpreview.gui.replace_inventory_item.remove",
                this::onRemoveClicked);
        this.removeItemButton.translateAndAddHoverString("schematicpreview.hover.replace_inventory_item.remove");
    }

    @Override
    protected void reAddActiveWidgets()
    {
        super.reAddActiveWidgets();

        this.addWidget(this.customNameLabel);
        this.addWidget(this.customNameField);
        this.addWidget(this.clearNameButton);
        this.addWidget(this.removeItemButton);
    }

    @Override
    protected void updateWidgetPositions()
    {
        super.updateWidgetPositions();

        int x = this.x + 10;
        int y = this.y + 22;
        int rightEdge = this.getRight() - 10;

        this.removeItemButton.setPosition(rightEdge - this.removeItemButton.getWidth(), y);

        this.customNameLabel.setPosition(x, y + 5);

        int fieldX = this.customNameLabel.getRight() + 4;
        int clearWidth = this.clearNameButton.getWidth();
        int availableForField = this.removeItemButton.getX() - fieldX - clearWidth - 10;
        int fieldWidth = Math.max(60, Math.min(220, availableForField));

        this.customNameField.setPositionAndSize(fieldX, y + 1, fieldWidth, 16);
        this.clearNameButton.setPosition(this.customNameField.getRight() + 2, y + 1);
    }

    @Override
    public boolean onKeyTyped(int keyCode, int scanCode, int modifiers)
    {
        if (keyCode == Keys.KEY_ENTER && this.customNameField.isFocused())
        {
            this.customNameField.setFocused(false);
            return true;
        }

        return super.onKeyTyped(keyCode, scanCode, modifiers);
    }

    @Override
    protected DataListWidget<ItemOption> createListWidget()
    {
        List<ItemOption> options = buildItemOptions();

        DataListWidget<ItemOption> listWidget = new DataListWidget<>(() -> options, false);
        listWidget.setListEntryWidgetFixedHeight(18);
        listWidget.addDefaultSearchBar();
        listWidget.setEntryFilterStringFunction(option -> option.searchTerms);
        listWidget.setDataListEntryWidgetFactory((data, constructData) ->
                new ItemOptionEntryWidget(data, constructData, this::onPick));

        return listWidget;
    }

    private void onPick(ItemOption option)
    {
        // Preserve the exact text (including single-space names commonly used for filter fillers).
        String customName = this.customNameField.getText();
        this.onSelect.accept(option.stack, customName);
        this.openParentScreen();
    }

    private void onRemoveClicked()
    {
        this.onRemove.run();
        this.openParentScreen();
    }

    private static List<ItemOption> buildItemOptions()
    {
        List<ItemOption> options = new ArrayList<>();
        DefaultedList<ItemStack> subItems = DefaultedList.ofNull();

        for (Item item : Item.REGISTRY)
        {
            if (item == Items.AIR)
            {
                continue;
            }

            subItems.clear();
            item.addToCreativeMenu(CreativeModeTab.SEARCH, subItems);

            if (subItems.isEmpty())
            {
                ItemStack fallback = new ItemStack(item);

                if (fallback.isEmpty() == false)
                {
                    options.add(ItemOption.fromStack(fallback));
                }
            }
            else
            {
                for (ItemStack stack : subItems)
                {
                    if (stack.isEmpty() == false)
                    {
                        options.add(ItemOption.fromStack(stack));
                    }
                }
            }
        }

        options.sort(Comparator.comparing((ItemOption o) -> o.sortKey, String.CASE_INSENSITIVE_ORDER)
                .thenComparingInt(o -> o.stack.getMetadata()));

        return options;
    }

    static List<String> safeGetTooltip(ItemStack stack)
    {
        try
        {
            return stack.getTooltip(Minecraft.getInstance().player, TooltipFlag.Default.NORMAL);
        }
        catch (RuntimeException e)
        {
            return Collections.singletonList(stack.getHoverName());
        }
    }

    static final class ItemOption
    {
        final ItemStack stack;
        final StyledTextLine displayLabel;
        final String sortKey;
        final String registryId;
        final List<String> searchTerms;

        private ItemOption(ItemStack stack, StyledTextLine displayLabel, String sortKey,
                           String registryId, List<String> searchTerms)
        {
            this.stack = stack;
            this.displayLabel = displayLabel;
            this.sortKey = sortKey;
            this.registryId = registryId;
            this.searchTerms = searchTerms;
        }

        static ItemOption fromStack(ItemStack stack)
        {
            String name = stack.getHoverName();
            Identifier idObj = Item.REGISTRY.getKey(stack.getItem());
            String id = idObj != null ? idObj.toString() : "";

            String detail = null;

            if (stack.hasNbt() || stack.getItem() instanceof MusicDiscItem)
            {
                detail = extractDetailLine(safeGetTooltip(stack));
            }

            StyledTextLine label = detail != null
                    ? StyledTextLine.unParsed(name)
                            .append(StyledTextLine.unParsedWithStyle(" (" + detail + ")", TextStyle.normal(0xFFAAAAAA)))
                    : StyledTextLine.unParsed(name);
            String sortKey = detail != null ? name + " " + detail : name;

            List<String> search = new ArrayList<>(3);
            search.add(name);

            if (detail != null)
            {
                search.add(detail);
            }

            if (id.isEmpty() == false)
            {
                search.add(id);
            }

            return new ItemOption(stack, label, sortKey, id, search);
        }

        @Nullable
        private static String extractDetailLine(List<String> tooltip)
        {
            if (tooltip.size() < 2)
            {
                return null;
            }

            String stripped = Formatting.strip(tooltip.get(1));

            if (stripped == null)
            {
                return null;
            }

            stripped = stripped.trim();
            return stripped.isEmpty() ? null : stripped;
        }
    }

    private static final class ItemOptionEntryWidget extends BaseDataListEntryWidget<ItemOption>
    {
        private final ItemStackWidget iconWidget;
        private final java.util.function.Consumer<ItemOption> onPick;

        ItemOptionEntryWidget(ItemOption data,
                              DataListEntryWidgetData constructData,
                              java.util.function.Consumer<ItemOption> onPick)
        {
            super(data, constructData);

            this.onPick = onPick;
            this.canReceiveMouseClicks = true;
            this.iconWidget = new ItemStackWidget(data.stack);
            this.setText(data.displayLabel);
            this.getTextOffset().setXOffset(22);
            this.setHoverStringProvider("item_info", () -> buildHoverLines(data));
        }

        @Override
        public void reAddSubWidgets()
        {
            super.reAddSubWidgets();

            this.addWidget(this.iconWidget);
        }

        @Override
        public void updateSubWidgetPositions()
        {
            super.updateSubWidgetPositions();

            this.iconWidget.setX(this.getX() + 2);
            this.iconWidget.centerVerticallyInside(this);

            int maxLabelWidth = Math.max(40, this.getWidth() - 26);
            this.setText(StyledTextUtils.clampStyledTextToMaxWidth(this.data.displayLabel, maxLabelWidth, LeftRight.RIGHT, "..."));
        }

        @Override
        protected boolean onMouseClicked(int mouseX, int mouseY, int mouseButton)
        {
            if (mouseButton == 0)
            {
                this.onPick.accept(this.data);
                return true;
            }

            return super.onMouseClicked(mouseX, mouseY, mouseButton);
        }

        private static List<String> buildHoverLines(ItemOption option)
        {
            List<String> lines = new ArrayList<>(safeGetTooltip(option.stack));

            if (option.registryId.isEmpty() == false)
            {
                String idLine = option.stack.getMetadata() != 0
                        ? option.registryId + ":" + option.stack.getMetadata()
                        : option.registryId;
                lines.add(Formatting.DARK_GRAY + idLine + Formatting.RESET);
            }

            lines.add(Formatting.GRAY +
                    StringUtils.translate("schematicpreview.hover.replace_inventory_item.click_to_replace") +
                    Formatting.RESET);
            return lines;
        }
    }
}
