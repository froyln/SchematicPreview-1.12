package dev.froyln.schematicpreview.materials;

import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

public class InventoryNbtReplacerCheck
{
    public static void main(String[] args)
    {
        testFilterHopperSeparatesPlainAndRenamed();
        testStackClampingAndCustomNameEditing();
        testMinecartAndItemFrameAndRemove();
        testNestedShulkerBox();
        testEmptyTagAndNamespaceNormalization();
        testNegativeDamageClampingAndItemFrameShulker();
        System.out.println("InventoryNbtReplacerCheck: all assertions passed");
    }

    private static void testFilterHopperSeparatesPlainAndRenamed()
    {
        NBTTagCompound hopper = new NBTTagCompound();
        hopper.setString("id", "minecraft:hopper");
        NBTTagList items = new NBTTagList();
        items.appendTag(makeSlotItem(0, "minecraft:cobblestone", 41, 0, null));
        items.appendTag(makeSlotItem(1, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        items.appendTag(makeSlotItem(2, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        items.appendTag(makeSlotItem(3, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        items.appendTag(makeSlotItem(4, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        hopper.setTag("Items", items);

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanBlockEntity(hopper, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        assert counts.size() == 2 : "Expected 2 distinct keys (plain vs renamed), got " + counts.size();

        InventoryNbtReplacer.ItemKey plainCobble = new InventoryNbtReplacer.ItemKey("minecraft:cobblestone", (short) 0, null);
        InventoryNbtReplacer.ItemKey namedCobble = new InventoryNbtReplacer.ItemKey("minecraft:cobblestone", (short) 0, makeNameTag("Filter"));

        assert counts.get(plainCobble).totalItems == 41;
        assert counts.get(plainCobble).slotCount == 1;
        assert counts.get(plainCobble).holderCount == 1;
        assert counts.get(namedCobble).totalItems == 4;
        assert counts.get(namedCobble).slotCount == 4;
        assert counts.get(namedCobble).holderCount == 1;
        assert plainCobble.hasExtraNbt() == false;
        assert namedCobble.hasExtraNbt() == false;
        assert "Filter".equals(namedCobble.getCustomName());

        // Replace only plain cobblestone with iron_ingot
        InventoryNbtReplacer.ReplacementSpec toIron = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:iron_ingot", (short) 0, 64, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, plainCobble, toIron, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert acc.replacedItems == 41;
        assert acc.replacedSlots == 1;
        assert acc.modifiedHolders == 1;

        NBTTagList updated = hopper.getTagList("Items", 10);
        assert updated.tagCount() == 5;
        NBTTagCompound slot0 = updated.getCompoundTagAt(0);
        assert "minecraft:iron_ingot".equals(slot0.getString("id"));
        assert slot0.getByte("Count") == 41;
        assert slot0.getByte("Slot") == 0;
        assert slot0.hasKey("tag") == false;

        for (int i = 1; i <= 4; ++i)
        {
            NBTTagCompound filler = updated.getCompoundTagAt(i);
            assert "minecraft:cobblestone".equals(filler.getString("id"));
            assert "Filter".equals(filler.getCompoundTag("tag").getCompoundTag("display").getString("Name"));
        }
    }

    private static void testStackClampingAndCustomNameEditing()
    {
        NBTTagCompound hopper = new NBTTagCompound();
        NBTTagList items = new NBTTagList();
        items.appendTag(makeSlotItem(0, "minecraft:stone", 41, 0, null));
        items.appendTag(makeSlotItem(1, "minecraft:stick", 1, 0, makeNameTag("Filter")));
        hopper.setTag("Items", items);

        // Clamp 41 stone -> 16 ender pearls
        InventoryNbtReplacer.ItemKey stone = new InventoryNbtReplacer.ItemKey("minecraft:stone", (short) 0, null);
        InventoryNbtReplacer.ReplacementSpec pearl = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:ender_pearl", (short) 0, 16, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, stone, pearl, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert hopper.getTagList("Items", 10).getCompoundTagAt(0).getByte("Count") == 16;

        // Replace renamed stick with space-named potion preserving base NBT
        InventoryNbtReplacer.ItemKey namedStick = new InventoryNbtReplacer.ItemKey("minecraft:stick", (short) 0, makeNameTag("Filter"));
        NBTTagCompound potionTag = new NBTTagCompound();
        potionTag.setString("Potion", "minecraft:swiftness");
        InventoryNbtReplacer.ReplacementSpec namedPotion = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:potion", (short) 0, 1, potionTag, " ");

        InventoryNbtReplacer.ReplaceAccumulator acc2 = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, namedStick, namedPotion, InventoryNbtReplacer.STRING_ID_RESOLVER, acc2);

        NBTTagCompound slot1 = hopper.getTagList("Items", 10).getCompoundTagAt(1);
        assert "minecraft:potion".equals(slot1.getString("id"));
        assert "minecraft:swiftness".equals(slot1.getCompoundTag("tag").getString("Potion"));
        assert " ".equals(slot1.getCompoundTag("tag").getCompoundTag("display").getString("Name"));

        // Clear custom name from the potion while keeping Potion NBT
        InventoryNbtReplacer.ItemKey namedPotionKey = namedPotion.toItemKey();
        assert namedPotionKey.hasExtraNbt() == true;
        InventoryNbtReplacer.ReplacementSpec plainPotion = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:potion", (short) 0, 1, slot1.getCompoundTag("tag"), "");
        InventoryNbtReplacer.ReplaceAccumulator acc3 = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, namedPotionKey, plainPotion, InventoryNbtReplacer.STRING_ID_RESOLVER, acc3);

        NBTTagCompound updatedSlot1 = hopper.getTagList("Items", 10).getCompoundTagAt(1);
        assert "minecraft:swiftness".equals(updatedSlot1.getCompoundTag("tag").getString("Potion"));
        assert updatedSlot1.getCompoundTag("tag").hasKey("display") == false;
    }

    private static void testMinecartAndItemFrameAndRemove()
    {
        NBTTagCompound cart = new NBTTagCompound();
        cart.setString("id", "minecraft:hopper_minecart");
        NBTTagList cartItems = new NBTTagList();
        cartItems.appendTag(makeSlotItem(0, "minecraft:diamond", 10, 0, null));
        cartItems.appendTag(makeSlotItem(1, "minecraft:emerald", 5, 0, null));
        cart.setTag("Items", cartItems);

        NBTTagCompound frame = new NBTTagCompound();
        frame.setString("id", "minecraft:item_frame");
        frame.setByte("ItemRotation", (byte) 2);
        frame.setTag("Item", makePlainItem("minecraft:diamond", 1, 0, null));

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanEntity(cart, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);
        InventoryNbtReplacer.scanEntity(frame, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        InventoryNbtReplacer.ItemKey diamond = new InventoryNbtReplacer.ItemKey("minecraft:diamond", (short) 0, null);
        assert counts.get(diamond).totalItems == 11;
        assert counts.get(diamond).slotCount == 2;
        assert counts.get(diamond).holderCount == 2;

        // Replace diamond with gold_ingot across both entities
        InventoryNbtReplacer.ReplacementSpec toGold = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:gold_ingot", (short) 0, 64, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInEntity(cart, diamond, toGold, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);
        InventoryNbtReplacer.replaceInEntity(frame, diamond, toGold, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert acc.replacedItems == 11;
        assert acc.replacedSlots == 2;
        assert acc.modifiedHolders == 2;
        assert frame.getCompoundTag("Item").hasKey("Slot") == false;
        assert "minecraft:gold_ingot".equals(frame.getCompoundTag("Item").getString("id"));
        assert frame.getByte("ItemRotation") == 2;

        // Remove gold_ingot
        InventoryNbtReplacer.ItemKey gold = new InventoryNbtReplacer.ItemKey("minecraft:gold_ingot", (short) 0, null);
        InventoryNbtReplacer.ReplaceAccumulator removeAcc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInEntity(cart, gold, InventoryNbtReplacer.ReplacementSpec.remove(),
                InventoryNbtReplacer.STRING_ID_RESOLVER, removeAcc);
        InventoryNbtReplacer.replaceInEntity(frame, gold, InventoryNbtReplacer.ReplacementSpec.remove(),
                InventoryNbtReplacer.STRING_ID_RESOLVER, removeAcc);

        assert removeAcc.replacedSlots == 2;
        assert cart.getTagList("Items", 10).tagCount() == 1;
        assert "minecraft:emerald".equals(cart.getTagList("Items", 10).getCompoundTagAt(0).getString("id"));
        assert frame.hasKey("Item") == false;
    }

    private static void testNestedShulkerBox()
    {
        NBTTagCompound shulkerTag = new NBTTagCompound();
        NBTTagCompound beTag = new NBTTagCompound();
        NBTTagList shulkerItems = new NBTTagList();
        shulkerItems.appendTag(makeSlotItem(0, "minecraft:redstone", 64, 0, null));
        beTag.setTag("Items", shulkerItems);
        shulkerTag.setTag("BlockEntityTag", beTag);

        NBTTagCompound chest = new NBTTagCompound();
        chest.setString("id", "minecraft:chest");
        NBTTagList chestItems = new NBTTagList();
        chestItems.appendTag(makeSlotItem(0, "minecraft:white_shulker_box", 1, 0, shulkerTag));
        chest.setTag("Items", chestItems);

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanBlockEntity(chest, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        InventoryNbtReplacer.ItemKey redstone = new InventoryNbtReplacer.ItemKey("minecraft:redstone", (short) 0, null);
        assert counts.size() == 2;
        assert counts.get(redstone).totalItems == 64;

        InventoryNbtReplacer.ReplacementSpec toGlowstone = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:glowstone_dust", (short) 0, 64, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(chest, redstone, toGlowstone,
                InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert acc.replacedItems == 64;
        assert acc.replacedSlots == 1;
        assert acc.modifiedHolders == 1;

        NBTTagCompound updatedShulker = chest.getTagList("Items", 10).getCompoundTagAt(0);
        NBTTagCompound inner = updatedShulker.getCompoundTag("tag")
                .getCompoundTag("BlockEntityTag")
                .getTagList("Items", 10)
                .getCompoundTagAt(0);
        assert "minecraft:glowstone_dust".equals(inner.getString("id"));
        assert inner.getByte("Count") == 64;
    }

    private static void testEmptyTagAndNamespaceNormalization()
    {
        NBTTagCompound chest = new NBTTagCompound();
        NBTTagList items = new NBTTagList();
        items.appendTag(makeSlotItem(0, "stone", 10, 0, new NBTTagCompound()));
        items.appendTag(makeSlotItem(1, "minecraft:stone", 20, 0, null));
        chest.setTag("Items", items);

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanBlockEntity(chest, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        assert counts.size() == 1 : "Expected normalized single key, got " + counts.size();
        InventoryNbtReplacer.ItemKey stone = new InventoryNbtReplacer.ItemKey("minecraft:stone", (short) 0, null);
        assert counts.get(stone).totalItems == 30;
        assert counts.get(stone).slotCount == 2;
    }

    private static void testNegativeDamageClampingAndItemFrameShulker()
    {
        NBTTagCompound chest = new NBTTagCompound();
        NBTTagList items = new NBTTagList();
        items.appendTag(makeSlotItem(0, "minecraft:stone", 5, -3, null));
        items.appendTag(makeSlotItem(1, "minecraft:stone", 7, 0, null));
        chest.setTag("Items", items);

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanBlockEntity(chest, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        assert counts.size() == 1 : "Negative damage should clamp to 0";
        InventoryNbtReplacer.ItemKey stone = new InventoryNbtReplacer.ItemKey("minecraft:stone", (short) 0, null);
        assert counts.get(stone).totalItems == 12;

        // Item frame holding a shulker box with coal inside
        NBTTagCompound shulkerTag = new NBTTagCompound();
        NBTTagCompound beTag = new NBTTagCompound();
        NBTTagList innerItems = new NBTTagList();
        innerItems.appendTag(makeSlotItem(0, "minecraft:coal", 16, 0, null));
        beTag.setTag("Items", innerItems);
        shulkerTag.setTag("BlockEntityTag", beTag);

        NBTTagCompound frame = new NBTTagCompound();
        frame.setString("id", "minecraft:item_frame");
        frame.setTag("Item", makePlainItem("minecraft:blue_shulker_box", 1, 0, shulkerTag));

        InventoryNbtReplacer.ItemKey coal = new InventoryNbtReplacer.ItemKey("minecraft:coal", (short) 0, null);
        InventoryNbtReplacer.ReplacementSpec charcoal = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:coal", (short) 1, 64, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInEntity(frame, coal, charcoal, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert acc.replacedItems == 16;
        assert acc.replacedSlots == 1;
        assert acc.modifiedHolders == 1;
        NBTTagCompound updatedInner = frame.getCompoundTag("Item")
                .getCompoundTag("tag")
                .getCompoundTag("BlockEntityTag")
                .getTagList("Items", 10)
                .getCompoundTagAt(0);
        assert updatedInner.getShort("Damage") == 1;
    }

    private static NBTTagCompound makeNameTag(String name)
    {
        NBTTagCompound tag = new NBTTagCompound();
        NBTTagCompound display = new NBTTagCompound();
        display.setString("Name", name);
        tag.setTag("display", display);
        return tag;
    }

    private static NBTTagCompound makeSlotItem(int slot, String id, int count, int damage, NBTTagCompound tag)
    {
        NBTTagCompound item = makePlainItem(id, count, damage, tag);
        item.setByte("Slot", (byte) slot);
        return item;
    }

    private static NBTTagCompound makePlainItem(String id, int count, int damage, NBTTagCompound tag)
    {
        NBTTagCompound item = new NBTTagCompound();
        item.setString("id", id);
        item.setByte("Count", (byte) count);
        item.setShort("Damage", (short) damage);

        if (tag != null)
        {
            item.setTag("tag", tag);
        }

        return item;
    }
}
