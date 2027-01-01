package dev.froyln.schematicpreview.materials;

import malilib.util.data.EnabledCondition;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.annotation.Nullable;
import litematica.data.DataManager;
import litematica.materials.MaterialListBase;
import litematica.materials.MaterialListPlacement;
import litematica.materials.MaterialListSchematic;
import litematica.schematic.EntityInfo;
import litematica.schematic.ISchematic;
import litematica.schematic.ISchematicRegion;
import litematica.schematic.SchematicMetadata;
import litematica.schematic.placement.SchematicPlacement;
import litematica.schematic.placement.SubRegionPlacement;
import litematica.schematic.util.SchematicUtils;
import litematica.util.value.BlockInfoListType;
import malilib.util.position.LayerRange;
import org.apache.commons.lang3.tuple.Pair;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.resource.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.util.math.Vec3i;

/**
 * Scans and mass-replaces items inside schematic inventories (block entities, minecart
 * containers, nested shulker boxes) and item frames across a schematic's regions.
 */
public final class InventoryReplacer
{
    private static final InventoryNbtReplacer.ItemIdResolver MC_ID_RESOLVER = itemTag -> {
        String byString = InventoryNbtReplacer.STRING_ID_RESOLVER.resolveItemId(itemTag);

        if (byString != null)
        {
            return byString;
        }

        // Legacy pre-1.11 schematics may store numeric item IDs.
        if (itemTag.contains("id", 99))
        {
            Item item = Item.byId(itemTag.getShort("id"));

            if (item != null && item != Items.AIR)
            {
                Identifier id = Item.REGISTRY.getKey(item);
                return id != null ? id.toString() : null;
            }
        }

        return null;
    };

    private InventoryReplacer()
    {
    }

    public static final class SchematicContext
    {
        public final ISchematic schematic;
        public final Collection<String> regionNames;
        @Nullable public final SchematicPlacement placement;

        public SchematicContext(ISchematic schematic, Collection<String> regionNames,
                                @Nullable SchematicPlacement placement)
        {
            this.schematic = schematic;
            this.regionNames = regionNames;
            this.placement = placement;
        }
    }

    public static final class InventoryItemEntry
    {
        public final InventoryNbtReplacer.ItemKey key;
        public final ItemStack displayStack;
        public final String baseItemName;
        public final long totalItems;
        public final int slotCount;
        public final int holderCount;

        public InventoryItemEntry(InventoryNbtReplacer.ItemKey key,
                                  ItemStack displayStack,
                                  String baseItemName,
                                  long totalItems,
                                  int slotCount,
                                  int holderCount)
        {
            this.key = key;
            this.displayStack = displayStack;
            this.baseItemName = baseItemName;
            this.totalItems = totalItems;
            this.slotCount = slotCount;
            this.holderCount = holderCount;
        }

        public String getTitleDisplayName()
        {
            String customName = this.key.getCustomName();

            if (customName != null)
            {
                return customName + " (" + this.baseItemName + ")";
            }

            return this.displayStack.getHoverName();
        }
    }

    @Nullable
    public static SchematicContext resolveContext(MaterialListBase materialList)
    {
        if (materialList instanceof MaterialListSchematic)
        {
            MaterialListSchematic list = (MaterialListSchematic) materialList;
            ISchematic schematic = MaterialListAccessors.getSchematic(list);

            if (schematic == null)
            {
                return null;
            }

            return new SchematicContext(schematic, MaterialListAccessors.getRegions(list), null);
        }

        if (materialList instanceof MaterialListPlacement)
        {
            SchematicPlacement placement = MaterialListAccessors.getPlacement((MaterialListPlacement) materialList);

            if (placement == null || placement.getSchematic() == null)
            {
                return null;
            }

            // Respect the Material List's "Range: All" vs "Range: Render Layers" toggle.
            SchematicPlacement clampedPlacement = materialList.getMaterialListType() == BlockInfoListType.RENDER_LAYERS
                    ? placement : null;

            return new SchematicContext(placement.getSchematic(),
                    placement.getSubRegionBoxes(EnabledCondition.ENABLED).keySet(),
                    clampedPlacement);
        }

        return null;
    }

    public static List<InventoryItemEntry> scan(ISchematic schematic,
                                                Collection<String> regionNames,
                                                @Nullable SchematicPlacement placement)
    {
        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        LayerRange layerRange = placement != null ? DataManager.getRenderLayerRange().copy() : null;

        for (String regionName : regionNames)
        {
            ISchematicRegion region = schematic.getSchematicRegion(regionName);

            if (region == null)
            {
                continue;
            }

            RegionBounds bounds = computeBounds(region, regionName, placement, layerRange);

            if (bounds == null)
            {
                continue;
            }

            Map<BlockPos, NbtCompound> blockEntities = region.getBlockEntityMap();

            if (blockEntities != null)
            {
                for (Map.Entry<BlockPos, NbtCompound> entry : blockEntities.entrySet())
                {
                    if (bounds.containsBlock(entry.getKey()))
                    {
                        InventoryNbtReplacer.scanBlockEntity(entry.getValue(), counts, MC_ID_RESOLVER);
                    }
                }
            }

            List<EntityInfo> entities = region.getEntityList();

            if (entities != null)
            {
                for (EntityInfo entity : entities)
                {
                    if (entity != null && bounds.containsEntity(entity.pos))
                    {
                        InventoryNbtReplacer.scanEntity(entity.nbt, counts, MC_ID_RESOLVER);
                    }
                }
            }
        }

        List<InventoryItemEntry> entries = new ArrayList<>(counts.size());

        for (Map.Entry<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> entry : counts.entrySet())
        {
            InventoryNbtReplacer.ItemKey key = entry.getKey();
            Item item = Item.byKey(key.itemId);

            if (item == null || item == Items.AIR)
            {
                continue;
            }

            ItemStack baseStack = new ItemStack(item, 1, key.damage);
            String baseName = baseStack.getHoverName();

            ItemStack displayStack = new ItemStack(item, 1, key.damage);
            NbtCompound tag = key.copyTag();

            if (tag != null)
            {
                displayStack.setNbt(tag);
            }

            InventoryNbtReplacer.ScanCounts c = entry.getValue();
            entries.add(new InventoryItemEntry(key, displayStack, baseName, c.totalItems, c.slotCount, c.holderCount));
        }

        entries.sort(Comparator.comparingLong((InventoryItemEntry e) -> e.totalItems).reversed()
                .thenComparing(e -> e.getTitleDisplayName(), String.CASE_INSENSITIVE_ORDER));

        return entries;
    }

    public static InventoryNbtReplacer.ReplaceResult replace(InventoryNbtReplacer.ItemKey target,
                                                             InventoryNbtReplacer.ReplacementSpec replacement,
                                                             ISchematic schematic,
                                                             Collection<String> regionNames,
                                                             @Nullable SchematicPlacement placement)
    {
        if (replacement.remove == false && target.equals(replacement.toItemKey()))
        {
            return InventoryNbtReplacer.ReplaceResult.EMPTY;
        }

        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        LayerRange layerRange = placement != null ? DataManager.getRenderLayerRange().copy() : null;

        for (String regionName : regionNames)
        {
            ISchematicRegion region = schematic.getSchematicRegion(regionName);

            if (region == null)
            {
                continue;
            }

            RegionBounds bounds = computeBounds(region, regionName, placement, layerRange);

            if (bounds == null)
            {
                continue;
            }

            Map<BlockPos, NbtCompound> blockEntities = region.getBlockEntityMap();

            if (blockEntities != null)
            {
                for (Map.Entry<BlockPos, NbtCompound> entry : blockEntities.entrySet())
                {
                    if (bounds.containsBlock(entry.getKey()))
                    {
                        InventoryNbtReplacer.replaceInBlockEntity(entry.getValue(), target, replacement, MC_ID_RESOLVER, acc);
                    }
                }
            }

            List<EntityInfo> entities = region.getEntityList();

            if (entities != null)
            {
                for (EntityInfo entity : entities)
                {
                    if (entity != null && bounds.containsEntity(entity.pos))
                    {
                        InventoryNbtReplacer.replaceInEntity(entity.nbt, target, replacement, MC_ID_RESOLVER, acc);
                    }
                }
            }
        }

        if (acc.replacedSlots > 0)
        {
            SchematicMetadata meta = schematic.getMetadata();
            meta.setTimeModifiedToNow();
            meta.setModifiedSinceSaved();
            DataManager.getSchematicPlacementManager().markAllPlacementsOfSchematicForRebuild(schematic);
        }

        return acc.toResult();
    }

    public static InventoryNbtReplacer.ReplacementSpec specForStack(ItemStack newStack, @Nullable String customName)
    {
        if (newStack.isEmpty() || newStack.getItem() == Items.AIR)
        {
            return InventoryNbtReplacer.ReplacementSpec.remove();
        }

        Identifier id = Item.REGISTRY.getKey(newStack.getItem());

        if (id == null)
        {
            return InventoryNbtReplacer.ReplacementSpec.remove();
        }

        return InventoryNbtReplacer.ReplacementSpec.of(
                id.toString(),
                (short) newStack.getMetadata(),
                newStack.getMaxSize(),
                newStack.getNbt(),
                customName);
    }

    @Nullable
    private static RegionBounds computeBounds(ISchematicRegion region,
                                              String regionName,
                                              @Nullable SchematicPlacement placement,
                                              @Nullable LayerRange layerRange)
    {
        if (placement == null || layerRange == null)
        {
            return RegionBounds.UNBOUNDED;
        }

        Vec3i size = region.getSize();
        Pair<Vec3i, Vec3i> clamped = SchematicUtils.getLayerRangeClampedSubRegion(
                layerRange, placement, placement.getSubRegion(regionName), size);

        if (clamped == null)
        {
            return null;
        }

        Vec3i min = clamped.getLeft();
        Vec3i max = clamped.getRight();
        Vec3i absSize = new Vec3i(Math.abs(size.getX()), Math.abs(size.getY()), Math.abs(size.getZ()));

        if (min.getX() <= 0 && min.getY() <= 0 && min.getZ() <= 0 &&
            max.getX() >= absSize.getX() - 1 && max.getY() >= absSize.getY() - 1 && max.getZ() >= absSize.getZ() - 1)
        {
            return RegionBounds.UNBOUNDED;
        }

        return new RegionBounds(min, max);
    }

    private static final class RegionBounds
    {
        static final RegionBounds UNBOUNDED = new RegionBounds(null, null);

        @Nullable private final Vec3i min;
        @Nullable private final Vec3i max;

        RegionBounds(@Nullable Vec3i min, @Nullable Vec3i max)
        {
            this.min = min;
            this.max = max;
        }

        boolean containsBlock(BlockPos pos)
        {
            if (this.min == null || this.max == null)
            {
                return true;
            }

            return pos.getX() >= this.min.getX() && pos.getX() <= this.max.getX() &&
                   pos.getY() >= this.min.getY() && pos.getY() <= this.max.getY() &&
                   pos.getZ() >= this.min.getZ() && pos.getZ() <= this.max.getZ();
        }

        boolean containsEntity(@Nullable Vec3d pos)
        {
            if (this.min == null || this.max == null || pos == null)
            {
                return true;
            }

            int x = MathHelper.floor(pos.x);
            int y = MathHelper.floor(pos.y);
            int z = MathHelper.floor(pos.z);

            return x >= this.min.getX() && x <= this.max.getX() &&
                   y >= this.min.getY() && y <= this.max.getY() &&
                   z >= this.min.getZ() && z <= this.max.getZ();
        }
    }
}
