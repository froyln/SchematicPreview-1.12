package dev.froyln.schematicpreview.materials;

import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;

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
        String resolveItemId(NbtCompound itemTag);
    }

    /**
     * Resolves standard string {@code id} tags, prefixing {@code minecraft:} when no namespace is
     * present.
     */
    public static final ItemIdResolver STRING_ID_RESOLVER = itemTag -> {
        if (itemTag.contains("id", TAG_STRING) == false)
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
    public static NbtCompound normalizeTag(@Nullable NbtCompound tag)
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
        @Nullable private final NbtCompound tag;
        private final int hashCode;

        public ItemKey(String itemId, short damage, @Nullable NbtCompound tag)
        {
            this.itemId = Objects.requireNonNull(itemId, "itemId");
            this.damage = (short) Math.max(0, damage);
            this.tag = normalizeTag(tag);
            this.hashCode = Objects.hash(this.itemId, Short.valueOf(this.damage), this.tag);
        }

        @Nullable
        public NbtCompound copyTag()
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
            if (this.tag != null && this.tag.contains("display", TAG_COMPOUND))
            {
                NbtCompound display = this.tag.getCompound("display");

                if (display.contains("Name", TAG_STRING))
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

            if (this.tag.contains("display", TAG_COMPOUND) == false)
            {
                return true;
            }

            NbtCompound display = this.tag.getCompound("display");

            if (display.getSize() > 1)
            {
                return true;
            }

            return display.contains("Name", TAG_STRING) == false;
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
        @Nullable private final NbtCompound tag;

        private ReplacementSpec(boolean remove, @Nullable String itemId, short damage,
                                int maxStackSize, @Nullable NbtCompound tag)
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
                                         @Nullable NbtCompound baseTag, @Nullable String customName)
        {
            String canonicalId = canonicalizeItemId(itemId);

            if (canonicalId == null)
            {
                throw new IllegalArgumentException("Replacement item id must be non-empty");
            }

            NbtCompound tag = baseTag != null ? baseTag.copy() : null;

            if (customName != null && customName.isEmpty() == false)
            {
                if (tag == null)
                {
                    tag = new NbtCompound();
                }

                NbtCompound display = tag.contains("display", TAG_COMPOUND)
                        ? tag.getCompound("display") : new NbtCompound();
                display.putString("Name", customName);
                tag.put("display", display);
            }
            else if (tag != null && tag.contains("display", TAG_COMPOUND))
            {
                NbtCompound display = tag.getCompound("display");
                display.remove("Name");

                if (display.isEmpty())
                {
                    tag.remove("display");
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
        public NbtCompound copyTag()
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

    public static void scanBlockEntity(@Nullable NbtCompound blockEntityNbt,
                                       Map<ItemKey, ScanCounts> counts,
                                       ItemIdResolver idResolver)
    {
        if (blockEntityNbt == null || blockEntityNbt.contains("Items", TAG_LIST) == false)
        {
            return;
        }

        Set<ItemKey> seenInHolder = new HashSet<>();
        scanItemList(blockEntityNbt.getList("Items", TAG_COMPOUND), counts, seenInHolder, idResolver, 0);
    }

    public static void scanEntity(@Nullable NbtCompound entityNbt,
                                  Map<ItemKey, ScanCounts> counts,
                                  ItemIdResolver idResolver)
    {
        if (entityNbt == null)
        {
            return;
        }

        Set<ItemKey> seenInHolder = new HashSet<>();

        if (entityNbt.contains("Items", TAG_LIST))
        {
            scanItemList(entityNbt.getList("Items", TAG_COMPOUND), counts, seenInHolder, idResolver, 0);
        }

        if (isItemFrame(entityNbt) && entityNbt.contains("Item", TAG_COMPOUND))
        {
            scanItemCompound(entityNbt.getCompound("Item"), counts, seenInHolder, idResolver, 0);
        }
    }

    public static void replaceInBlockEntity(@Nullable NbtCompound blockEntityNbt,
                                            ItemKey target,
                                            ReplacementSpec replacement,
                                            ItemIdResolver idResolver,
                                            ReplaceAccumulator acc)
    {
        if (blockEntityNbt == null || blockEntityNbt.contains("Items", TAG_LIST) == false)
        {
            return;
        }

        int beforeSlots = acc.replacedSlots;
        replaceInItemList(blockEntityNbt.getList("Items", TAG_COMPOUND), target, replacement, idResolver, acc, 0);

        if (acc.replacedSlots > beforeSlots)
        {
            acc.modifiedHolders++;
        }
    }

    public static void replaceInEntity(@Nullable NbtCompound entityNbt,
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

        if (entityNbt.contains("Items", TAG_LIST))
        {
            replaceInItemList(entityNbt.getList("Items", TAG_COMPOUND), target, replacement, idResolver, acc, 0);
        }

        if (isItemFrame(entityNbt) && entityNbt.contains("Item", TAG_COMPOUND))
        {
            NbtCompound itemNbt = entityNbt.getCompound("Item");
            ItemKey key = readItemKey(itemNbt, idResolver);

            if (key != null)
            {
                if (key.equals(target))
                {
                    int oldCount = readCount(itemNbt);

                    if (replacement.remove)
                    {
                        entityNbt.remove("Item");
                    }
                    else
                    {
                        entityNbt.put("Item", buildReplacementCompound(itemNbt, replacement, oldCount, false));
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

    public static boolean isItemFrame(NbtCompound entityNbt)
    {
        if (entityNbt.contains("id", TAG_STRING) == false)
        {
            return false;
        }

        String id = entityNbt.getString("id");
        return "minecraft:item_frame".equals(id) || "ItemFrame".equals(id) || "item_frame".equals(id);
    }

    private static void scanItemList(NbtList items,
                                     Map<ItemKey, ScanCounts> counts,
                                     Set<ItemKey> seenInHolder,
                                     ItemIdResolver idResolver,
                                     int depth)
    {
        for (int i = 0; i < items.size(); ++i)
        {
            scanItemCompound(items.getCompound(i), counts, seenInHolder, idResolver, depth);
        }
    }

    private static void scanItemCompound(NbtCompound itemNbt,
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
            NbtList nested = getNestedItems(itemNbt);

            if (nested != null)
            {
                scanItemList(nested, counts, seenInHolder, idResolver, depth + 1);
            }
        }
    }

    private static void replaceInItemList(NbtList items,
                                          ItemKey target,
                                          ReplacementSpec replacement,
                                          ItemIdResolver idResolver,
                                          ReplaceAccumulator acc,
                                          int depth)
    {
        for (int i = items.size() - 1; i >= 0; --i)
        {
            NbtCompound itemNbt = items.getCompound(i);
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
                    items.removeElement(i);
                }
                else
                {
                    items.setElement(i, buildReplacementCompound(itemNbt, replacement, oldCount, true));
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

    private static void replaceInNestedContainer(NbtCompound itemNbt,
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

        NbtList nested = getNestedItems(itemNbt);

        if (nested != null)
        {
            replaceInItemList(nested, target, replacement, idResolver, acc, depth + 1);
        }
    }

    @Nullable
    private static NbtList getNestedItems(NbtCompound itemNbt)
    {
        if (itemNbt.contains("tag", TAG_COMPOUND) == false)
        {
            return null;
        }

        NbtCompound tag = itemNbt.getCompound("tag");

        if (tag.contains("BlockEntityTag", TAG_COMPOUND) == false)
        {
            return null;
        }

        NbtCompound blockEntityTag = tag.getCompound("BlockEntityTag");

        if (blockEntityTag.contains("Items", TAG_LIST) == false)
        {
            return null;
        }

        return blockEntityTag.getList("Items", TAG_COMPOUND);
    }

    @Nullable
    private static ItemKey readItemKey(NbtCompound itemNbt, ItemIdResolver idResolver)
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
        NbtCompound tag = itemNbt.contains("tag", TAG_COMPOUND) ? itemNbt.getCompound("tag") : null;
        return new ItemKey(itemId, damage, tag);
    }

    private static int readCount(NbtCompound itemNbt)
    {
        return itemNbt.getByte("Count");
    }

    private static NbtCompound buildReplacementCompound(NbtCompound oldItem,
                                                           ReplacementSpec replacement,
                                                           int oldCount,
                                                           boolean preserveSlot)
    {
        NbtCompound result = new NbtCompound();

        if (preserveSlot && oldItem.contains("Slot"))
        {
            result.putByte("Slot", oldItem.getByte("Slot"));
        }

        int newCount = Math.max(1, Math.min(oldCount, replacement.maxStackSize));
        result.putString("id", replacement.itemId);
        result.putByte("Count", (byte) newCount);
        result.putShort("Damage", replacement.damage);

        NbtCompound tag = replacement.copyTag();

        if (tag != null)
        {
            result.put("tag", tag);
        }

        return result;
    }
}
