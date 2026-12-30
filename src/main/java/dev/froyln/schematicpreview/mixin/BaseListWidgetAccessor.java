package dev.froyln.schematicpreview.mixin;

import javax.annotation.Nullable;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import fi.dy.masa.malilib.gui.widget.list.BaseListWidget;
import fi.dy.masa.malilib.gui.widget.list.header.DataListHeaderWidget;

/**
 * {@code getHoveredListWidget}'s fixed-height fast path assumes one column; forcing this false
 * makes it fall back to a per-widget {@code isMouseOver} scan. Also exposes {@code headerWidget}
 * so tile layouts can suppress the single-column list header bar.
 */
@Mixin(BaseListWidget.class)
public interface BaseListWidgetAccessor
{
    @Accessor(value = "areEntriesFixedHeight", remap = false)
    void schematicpreview$setAreEntriesFixedHeight(boolean value);

    @Accessor(value = "headerWidget", remap = false)
    @Nullable
    DataListHeaderWidget<?> schematicpreview$getHeaderWidget();

    @Accessor(value = "headerWidget", remap = false)
    void schematicpreview$setHeaderWidget(@Nullable DataListHeaderWidget<?> headerWidget);
}
