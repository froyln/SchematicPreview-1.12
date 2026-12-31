package dev.froyln.schematicpreview.materials;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/**
 * Pure NBT scanner and replacer for Minecraft 1.12.2 inventory items stored in block entities,
 * inventory entities (minecart chests/hoppers), item frames, and nested container items
 * ({@code tag.BlockEntityTag.Items}, e.g. shulker boxes).
 * <p>
 * Items are keyed by canonical registry id, metadata ({@code Damage}), and normalized {@code tag}
 * NBT (ignoring {@code Count} and {@code Slot}), so plain items and renamed/NBT-bearing items
 * (such as item-sorter filler items) are grouped and replaced independently.
 */
public final class InventoryNbtReplacer
{
    private static final int TAG_STRING = 8;
    private static final int TAG_LIST = 9;
    private static final int TAG_COMPOUND = 10;
    private static final int MAX_NESTING_DEPTH = 16;

    private InventoryNbtReplacer()
    {
    }

    @FunctionalInterface
    public interface ItemIdResolver
    {
        @Nullable
        String resolveItemId(NBTTagCompound itemTag);
    }

    /**
     * Resolves standard string {@code id} tags, prefixing {@code minecraft:} when no namespace is
     * present.
     */
    public static final ItemIdResolver STRING_ID_RESOLVER = itemTag -> {
        if (itemTag.hasKey("id", TAG_STRING) == false)
        {
            return null;
        }

        return canonicalizeItemId(itemTag.getString("id"));
    };

    @Nullable
    public static String canonicalizeItemId(@Nullable String rawId)
    {
        if (rawId == null || rawId.isEmpty())
        {
            return null;
        }

        return rawId.indexOf(':') >= 0 ? rawId : "minecraft:" + rawId;
    }

    @Nullable
    public static NBTTagCompound normalizeTag(@Nullable NBTTagCompound tag)
    {
        if (tag == null || tag.isEmpty())
        {
            return null;
        }

        return tag.copy();
    }

    public static final class ItemKey
    {
        public final String itemId;
        public final short damage;
        @Nullable private final NBTTagCompound tag;
        private final int hashCode;

        public ItemKey(String itemId, short damage, @Nullable NBTTagCompound tag)
        {
            this.itemId = Objects.requireNonNull(itemId, "itemId");
            this.damage = (short) Math.max(0, damage);
            this.tag = normalizeTag(tag);
            this.hashCode = Objects.hash(this.itemId, Short.valueOf(this.damage), this.tag);
        }

        @Nullable
        public NBTTagCompound copyTag()
        {
            return this.tag != null ? this.tag.copy() : null;
        }

        public boolean hasTag()
        {
            return this.tag != null;
        }

        @Nullable
        public String getCustomName()
        {
            if (this.tag != null && this.tag.hasKey("display", TAG_COMPOUND))
            {
                NBTTagCompound display = this.tag.getCompoundTag("display");

                if (display.hasKey("Name", TAG_STRING))
                {
                    return display.getString("Name");
                }
            }

            return null;
        }

        /**
         * Returns {@code true} when this key carries any NBT beyond {@code display.Name} (such as
         * enchantments, potion data, lore, or shulker box contents).
         */
        public boolean hasExtraNbt()
        {
            if (this.tag == null)
            {
                return false;
            }

            if (this.tag.getSize() > 1)
            {
                return true;
            }

            if (this.tag.hasKey("display", TAG_COMPOUND) == false)
            {
                return true;
            }

            NBTTagCompound display = this.tag.getCompoundTag("display");

            if (display.getSize() > 1)
            {
                return true;
            }

            return display.hasKey("Name", TAG_STRING) == false;
        }

        @Override
        public boolean equals(Object obj)
        {
            if (this == obj)
            {
                return true;
            }

            if ((obj instanceof ItemKey) == false)
            {
                return false;
            }

            ItemKey other = (ItemKey) obj;
            return this.damage == other.damage &&
                   this.itemId.equals(other.itemId) &&
                   Objects.equals(this.tag, other.tag);
        }

        @Override
        public int hashCode()
        {
            return this.hashCode;
        }
    }

    public static final class ReplacementSpec
    {
        public final boolean remove;
        @Nullable public final String itemId;
        public final short damage;
        public final int maxStackSize;
        @Nullable private final NBTTagCompound tag;

        private ReplacementSpec(boolean remove, @Nullable String itemId, short damage,
                                int maxStackSize, @Nullable NBTTagCompound tag)
        {
            this.remove = remove;
            this.itemId = itemId;
            this.damage = (short) Math.max(0, damage);
            this.maxStackSize = Math.max(1, maxStackSize);
            this.tag = normalizeTag(tag);
        }

        public static ReplacementSpec remove()
        {
            return new ReplacementSpec(true, null, (short) 0, 1, null);
        }

        public static ReplacementSpec of(String itemId, short damage, int maxStackSize,
                                         @Nullable NBTTagCompound baseTag, @Nullable String customName)
        {
            String canonicalId = canonicalizeItemId(itemId);

            if (canonicalId == null)
            {
                throw new IllegalArgumentException("Replacement item id must be non-empty");
            }

            NBTTagCompound tag = baseTag != null ? baseTag.copy() : null;

            if (customName != null && customName.isEmpty() == false)
            {
                if (tag == null)
                {
                    tag = new NBTTagCompound();
                }

                NBTTagCompound display = tag.hasKey("display", TAG_COMPOUND)
                        ? tag.getCompoundTag("display") : new NBTTagCompound();
                display.setString("Name", customName);
                tag.setTag("display", display);
            }
            else if (tag != null && tag.hasKey("display", TAG_COMPOUND))
            {
                NBTTagCompound display = tag.getCompoundTag("display");
                display.removeTag("Name");

                if (display.isEmpty())
                {
                    tag.removeTag("display");
                }

                if (tag.isEmpty())
                {
                    tag = null;
                }
            }

            return new ReplacementSpec(false, canonicalId, damage, maxStackSize, tag);
        }

        @Nullable
        public ItemKey toItemKey()
        {
            if (this.remove || this.itemId == null)
            {
                return null;
            }

            return new ItemKey(this.itemId, this.damage, this.tag);
        }

        @Nullable
        public NBTTagCompound copyTag()
        {
            return this.tag != null ? this.tag.copy() : null;
        }
    }

    public static final class ScanCounts
    {
        public long totalItems;
        public int slotCount;
        public int holderCount;
    }

    public static final class ReplaceResult
    {
        public static final ReplaceResult EMPTY = new ReplaceResult(0L, 0, 0);

        public final long replacedItems;
        public final int replacedSlots;
        public final int modifiedHolders;

        public ReplaceResult(long replacedItems, int replacedSlots, int modifiedHolders)
        {
            this.replacedItems = replacedItems;
            this.replacedSlots = replacedSlots;
            this.modifiedHolders = modifiedHolders;
        }
    }

    public static final class ReplaceAccumulator
    {
        public long replacedItems;
        public int replacedSlots;
        public int modifiedHolders;

        public ReplaceResult toResult()
        {
            return new ReplaceResult(this.replacedItems, this.replacedSlots, this.modifiedHolders);
        }
    }

    public static void scanBlockEntity(@Nullable NBTTagCompound blockEntityNbt,
                                       Map<ItemKey, ScanCounts> counts,
                                       ItemIdResolver idResolver)
    {
        if (blockEntityNbt == null || blockEntityNbt.hasKey("Items", TAG_LIST) == false)
        {
            return;
        }

        Set<ItemKey> seenInHolder = new HashSet<>();
        scanItemList(blockEntityNbt.getTagList("Items", TAG_COMPOUND), counts, seenInHolder, idResolver, 0);
    }

    public static void scanEntity(@Nullable NBTTagCompound entityNbt,
                                  Map<ItemKey, ScanCounts> counts,
                                  ItemIdResolver idResolver)
    {
        if (entityNbt == null)
        {
            return;
        }

        Set<ItemKey> seenInHolder = new HashSet<>();

        if (entityNbt.hasKey("Items", TAG_LIST))
        {
            scanItemList(entityNbt.getTagList("Items", TAG_COMPOUND), counts, seenInHolder, idResolver, 0);
        }

        if (isItemFrame(entityNbt) && entityNbt.hasKey("Item", TAG_COMPOUND))
        {
            scanItemCompound(entityNbt.getCompoundTag("Item"), counts, seenInHolder, idResolver, 0);
        }
    }

    public static void replaceInBlockEntity(@Nullable NBTTagCompound blockEntityNbt,
                                            ItemKey target,
                                            ReplacementSpec replacement,
                                            ItemIdResolver idResolver,
                                            ReplaceAccumulator acc)
    {
        if (blockEntityNbt == null || blockEntityNbt.hasKey("Items", TAG_LIST) == false)
        {
            return;
        }

        int beforeSlots = acc.replacedSlots;
        replaceInItemList(blockEntityNbt.getTagList("Items", TAG_COMPOUND), target, replacement, idResolver, acc, 0);

        if (acc.replacedSlots > beforeSlots)
        {
            acc.modifiedHolders++;
        }
    }

    public static void replaceInEntity(@Nullable NBTTagCompound entityNbt,
                                       ItemKey target,
                                       ReplacementSpec replacement,
                                       ItemIdResolver idResolver,
                                       ReplaceAccumulator acc)
    {
        if (entityNbt == null)
        {
            return;
        }

        int beforeSlots = acc.replacedSlots;

        if (entityNbt.hasKey("Items", TAG_LIST))
        {
            replaceInItemList(entityNbt.getTagList("Items", TAG_COMPOUND), target, replacement, idResolver, acc, 0);
        }

        if (isItemFrame(entityNbt) && entityNbt.hasKey("Item", TAG_COMPOUND))
        {
            NBTTagCompound itemNbt = entityNbt.getCompoundTag("Item");
            ItemKey key = readItemKey(itemNbt, idResolver);

            if (key != null)
            {
                if (key.equals(target))
                {
                    int oldCount = readCount(itemNbt);

                    if (replacement.remove)
                    {
                        entityNbt.removeTag("Item");
                    }
                    else
                    {
                        entityNbt.setTag("Item", buildReplacementCompound(itemNbt, replacement, oldCount, false));
                    }

                    acc.replacedItems += oldCount;
                    acc.replacedSlots++;
                }
                else
                {
                    replaceInNestedContainer(itemNbt, target, replacement, idResolver, acc, 0);
                }
            }
        }

        if (acc.replacedSlots > beforeSlots)
        {
            acc.modifiedHolders++;
        }
    }

    public static boolean isItemFrame(NBTTagCompound entityNbt)
    {
        if (entityNbt.hasKey("id", TAG_STRING) == false)
        {
            return false;
        }

        String id = entityNbt.getString("id");
        return "minecraft:item_frame".equals(id) || "ItemFrame".equals(id) || "item_frame".equals(id);
    }

    private static void scanItemList(NBTTagList items,
                                     Map<ItemKey, ScanCounts> counts,
                                     Set<ItemKey> seenInHolder,
                                     ItemIdResolver idResolver,
                                     int depth)
    {
        for (int i = 0; i < items.tagCount(); ++i)
        {
            scanItemCompound(items.getCompoundTagAt(i), counts, seenInHolder, idResolver, depth);
        }
    }

    private static void scanItemCompound(NBTTagCompound itemNbt,
                                         Map<ItemKey, ScanCounts> counts,
                                         Set<ItemKey> seenInHolder,
                                         ItemIdResolver idResolver,
                                         int depth)
    {
        ItemKey key = readItemKey(itemNbt, idResolver);

        if (key == null)
        {
            return;
        }

        int count = readCount(itemNbt);
        ScanCounts entry = counts.computeIfAbsent(key, k -> new ScanCounts());
        entry.totalItems += count;
        entry.slotCount++;

        if (seenInHolder.add(key))
        {
            entry.holderCount++;
        }

        if (depth < MAX_NESTING_DEPTH)
        {
            NBTTagList nested = getNestedItems(itemNbt);

            if (nested != null)
            {
                scanItemList(nested, counts, seenInHolder, idResolver, depth + 1);
            }
        }
    }

    private static void replaceInItemList(NBTTagList items,
                                          ItemKey target,
                                          ReplacementSpec replacement,
                                          ItemIdResolver idResolver,
                                          ReplaceAccumulator acc,
                                          int depth)
    {
        for (int i = items.tagCount() - 1; i >= 0; --i)
        {
            NBTTagCompound itemNbt = items.getCompoundTagAt(i);
            ItemKey key = readItemKey(itemNbt, idResolver);

            if (key == null)
            {
                continue;
            }

            if (key.equals(target))
            {
                int oldCount = readCount(itemNbt);

                if (replacement.remove)
                {
                    items.removeTag(i);
                }
                else
                {
                    items.set(i, buildReplacementCompound(itemNbt, replacement, oldCount, true));
                }

                acc.replacedItems += oldCount;
                acc.replacedSlots++;
            }
            else
            {
                replaceInNestedContainer(itemNbt, target, replacement, idResolver, acc, depth);
            }
        }
    }

    private static void replaceInNestedContainer(NBTTagCompound itemNbt,
                                                 ItemKey target,
                                                 ReplacementSpec replacement,
                                                 ItemIdResolver idResolver,
                                                 ReplaceAccumulator acc,
                                                 int depth)
    {
        if (depth >= MAX_NESTING_DEPTH)
        {
            return;
        }

        NBTTagList nested = getNestedItems(itemNbt);

        if (nested != null)
        {
            replaceInItemList(nested, target, replacement, idResolver, acc, depth + 1);
        }
    }

    @Nullable
    private static NBTTagList getNestedItems(NBTTagCompound itemNbt)
    {
        if (itemNbt.hasKey("tag", TAG_COMPOUND) == false)
        {
            return null;
        }

        NBTTagCompound tag = itemNbt.getCompoundTag("tag");

        if (tag.hasKey("BlockEntityTag", TAG_COMPOUND) == false)
        {
            return null;
        }

        NBTTagCompound blockEntityTag = tag.getCompoundTag("BlockEntityTag");

        if (blockEntityTag.hasKey("Items", TAG_LIST) == false)
        {
            return null;
        }

        return blockEntityTag.getTagList("Items", TAG_COMPOUND);
    }

    @Nullable
    private static ItemKey readItemKey(NBTTagCompound itemNbt, ItemIdResolver idResolver)
    {
        if (readCount(itemNbt) <= 0)
        {
            return null;
        }

        String itemId = idResolver.resolveItemId(itemNbt);

        if (itemId == null || itemId.isEmpty() || "minecraft:air".equals(itemId))
        {
            return null;
        }

        short damage = (short) Math.max(0, itemNbt.getShort("Damage"));
        NBTTagCompound tag = itemNbt.hasKey("tag", TAG_COMPOUND) ? itemNbt.getCompoundTag("tag") : null;
        return new ItemKey(itemId, damage, tag);
    }

    private static int readCount(NBTTagCompound itemNbt)
    {
        return itemNbt.getByte("Count");
    }

    private static NBTTagCompound buildReplacementCompound(NBTTagCompound oldItem,
                                                           ReplacementSpec replacement,
                                                           int oldCount,
                                                           boolean preserveSlot)
    {
        NBTTagCompound result = new NBTTagCompound();

        if (preserveSlot && oldItem.hasKey("Slot"))
        {
            result.setByte("Slot", oldItem.getByte("Slot"));
        }

        int newCount = Math.max(1, Math.min(oldCount, replacement.maxStackSize));
        result.setString("id", replacement.itemId);
        result.setByte("Count", (byte) newCount);
        result.setShort("Damage", replacement.damage);

        NBTTagCompound tag = replacement.copyTag();

        if (tag != null)
        {
            result.setTag("tag", tag);
        }

        return result;
    }
}
