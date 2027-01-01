package dev.froyln.schematicpreview.materials;

import java.util.LinkedHashMap;
import java.util.Map;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtList;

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
        NbtCompound hopper = new NbtCompound();
        hopper.putString("id", "minecraft:hopper");
        NbtList items = new NbtList();
        items.addElement(makeSlotItem(0, "minecraft:cobblestone", 41, 0, null));
        items.addElement(makeSlotItem(1, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        items.addElement(makeSlotItem(2, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        items.addElement(makeSlotItem(3, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        items.addElement(makeSlotItem(4, "minecraft:cobblestone", 1, 0, makeNameTag("Filter")));
        hopper.put("Items", items);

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

        NbtList updated = hopper.getList("Items", 10);
        assert updated.size() == 5;
        NbtCompound slot0 = updated.getCompound(0);
        assert "minecraft:iron_ingot".equals(slot0.getString("id"));
        assert slot0.getByte("Count") == 41;
        assert slot0.getByte("Slot") == 0;
        assert slot0.contains("tag") == false;

        for (int i = 1; i <= 4; ++i)
        {
            NbtCompound filler = updated.getCompound(i);
            assert "minecraft:cobblestone".equals(filler.getString("id"));
            assert "Filter".equals(filler.getCompound("tag").getCompound("display").getString("Name"));
        }
    }

    private static void testStackClampingAndCustomNameEditing()
    {
        NbtCompound hopper = new NbtCompound();
        NbtList items = new NbtList();
        items.addElement(makeSlotItem(0, "minecraft:stone", 41, 0, null));
        items.addElement(makeSlotItem(1, "minecraft:stick", 1, 0, makeNameTag("Filter")));
        hopper.put("Items", items);

        // Clamp 41 stone -> 16 ender pearls
        InventoryNbtReplacer.ItemKey stone = new InventoryNbtReplacer.ItemKey("minecraft:stone", (short) 0, null);
        InventoryNbtReplacer.ReplacementSpec pearl = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:ender_pearl", (short) 0, 16, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, stone, pearl, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert hopper.getList("Items", 10).getCompound(0).getByte("Count") == 16;

        // Replace renamed stick with space-named potion preserving base NBT
        InventoryNbtReplacer.ItemKey namedStick = new InventoryNbtReplacer.ItemKey("minecraft:stick", (short) 0, makeNameTag("Filter"));
        NbtCompound potionTag = new NbtCompound();
        potionTag.putString("Potion", "minecraft:swiftness");
        InventoryNbtReplacer.ReplacementSpec namedPotion = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:potion", (short) 0, 1, potionTag, " ");

        InventoryNbtReplacer.ReplaceAccumulator acc2 = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, namedStick, namedPotion, InventoryNbtReplacer.STRING_ID_RESOLVER, acc2);

        NbtCompound slot1 = hopper.getList("Items", 10).getCompound(1);
        assert "minecraft:potion".equals(slot1.getString("id"));
        assert "minecraft:swiftness".equals(slot1.getCompound("tag").getString("Potion"));
        assert " ".equals(slot1.getCompound("tag").getCompound("display").getString("Name"));

        // Clear custom name from the potion while keeping Potion NBT
        InventoryNbtReplacer.ItemKey namedPotionKey = namedPotion.toItemKey();
        assert namedPotionKey.hasExtraNbt() == true;
        InventoryNbtReplacer.ReplacementSpec plainPotion = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:potion", (short) 0, 1, slot1.getCompound("tag"), "");
        InventoryNbtReplacer.ReplaceAccumulator acc3 = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInBlockEntity(hopper, namedPotionKey, plainPotion, InventoryNbtReplacer.STRING_ID_RESOLVER, acc3);

        NbtCompound updatedSlot1 = hopper.getList("Items", 10).getCompound(1);
        assert "minecraft:swiftness".equals(updatedSlot1.getCompound("tag").getString("Potion"));
        assert updatedSlot1.getCompound("tag").contains("display") == false;
    }

    private static void testMinecartAndItemFrameAndRemove()
    {
        NbtCompound cart = new NbtCompound();
        cart.putString("id", "minecraft:hopper_minecart");
        NbtList cartItems = new NbtList();
        cartItems.addElement(makeSlotItem(0, "minecraft:diamond", 10, 0, null));
        cartItems.addElement(makeSlotItem(1, "minecraft:emerald", 5, 0, null));
        cart.put("Items", cartItems);

        NbtCompound frame = new NbtCompound();
        frame.putString("id", "minecraft:item_frame");
        frame.putByte("ItemRotation", (byte) 2);
        frame.put("Item", makePlainItem("minecraft:diamond", 1, 0, null));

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
        assert frame.getCompound("Item").contains("Slot") == false;
        assert "minecraft:gold_ingot".equals(frame.getCompound("Item").getString("id"));
        assert frame.getByte("ItemRotation") == 2;

        // Remove gold_ingot
        InventoryNbtReplacer.ItemKey gold = new InventoryNbtReplacer.ItemKey("minecraft:gold_ingot", (short) 0, null);
        InventoryNbtReplacer.ReplaceAccumulator removeAcc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInEntity(cart, gold, InventoryNbtReplacer.ReplacementSpec.remove(),
                InventoryNbtReplacer.STRING_ID_RESOLVER, removeAcc);
        InventoryNbtReplacer.replaceInEntity(frame, gold, InventoryNbtReplacer.ReplacementSpec.remove(),
                InventoryNbtReplacer.STRING_ID_RESOLVER, removeAcc);

        assert removeAcc.replacedSlots == 2;
        assert cart.getList("Items", 10).size() == 1;
        assert "minecraft:emerald".equals(cart.getList("Items", 10).getCompound(0).getString("id"));
        assert frame.contains("Item") == false;
    }

    private static void testNestedShulkerBox()
    {
        NbtCompound shulkerTag = new NbtCompound();
        NbtCompound beTag = new NbtCompound();
        NbtList shulkerItems = new NbtList();
        shulkerItems.addElement(makeSlotItem(0, "minecraft:redstone", 64, 0, null));
        beTag.put("Items", shulkerItems);
        shulkerTag.put("BlockEntityTag", beTag);

        NbtCompound chest = new NbtCompound();
        chest.putString("id", "minecraft:chest");
        NbtList chestItems = new NbtList();
        chestItems.addElement(makeSlotItem(0, "minecraft:white_shulker_box", 1, 0, shulkerTag));
        chest.put("Items", chestItems);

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

        NbtCompound updatedShulker = chest.getList("Items", 10).getCompound(0);
        NbtCompound inner = updatedShulker.getCompound("tag")
                .getCompound("BlockEntityTag")
                .getList("Items", 10)
                .getCompound(0);
        assert "minecraft:glowstone_dust".equals(inner.getString("id"));
        assert inner.getByte("Count") == 64;
    }

    private static void testEmptyTagAndNamespaceNormalization()
    {
        NbtCompound chest = new NbtCompound();
        NbtList items = new NbtList();
        items.addElement(makeSlotItem(0, "stone", 10, 0, new NbtCompound()));
        items.addElement(makeSlotItem(1, "minecraft:stone", 20, 0, null));
        chest.put("Items", items);

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanBlockEntity(chest, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        assert counts.size() == 1 : "Expected normalized single key, got " + counts.size();
        InventoryNbtReplacer.ItemKey stone = new InventoryNbtReplacer.ItemKey("minecraft:stone", (short) 0, null);
        assert counts.get(stone).totalItems == 30;
        assert counts.get(stone).slotCount == 2;
    }

    private static void testNegativeDamageClampingAndItemFrameShulker()
    {
        NbtCompound chest = new NbtCompound();
        NbtList items = new NbtList();
        items.addElement(makeSlotItem(0, "minecraft:stone", 5, -3, null));
        items.addElement(makeSlotItem(1, "minecraft:stone", 7, 0, null));
        chest.put("Items", items);

        Map<InventoryNbtReplacer.ItemKey, InventoryNbtReplacer.ScanCounts> counts = new LinkedHashMap<>();
        InventoryNbtReplacer.scanBlockEntity(chest, counts, InventoryNbtReplacer.STRING_ID_RESOLVER);

        assert counts.size() == 1 : "Negative damage should clamp to 0";
        InventoryNbtReplacer.ItemKey stone = new InventoryNbtReplacer.ItemKey("minecraft:stone", (short) 0, null);
        assert counts.get(stone).totalItems == 12;

        // Item frame holding a shulker box with coal inside
        NbtCompound shulkerTag = new NbtCompound();
        NbtCompound beTag = new NbtCompound();
        NbtList innerItems = new NbtList();
        innerItems.addElement(makeSlotItem(0, "minecraft:coal", 16, 0, null));
        beTag.put("Items", innerItems);
        shulkerTag.put("BlockEntityTag", beTag);

        NbtCompound frame = new NbtCompound();
        frame.putString("id", "minecraft:item_frame");
        frame.put("Item", makePlainItem("minecraft:blue_shulker_box", 1, 0, shulkerTag));

        InventoryNbtReplacer.ItemKey coal = new InventoryNbtReplacer.ItemKey("minecraft:coal", (short) 0, null);
        InventoryNbtReplacer.ReplacementSpec charcoal = InventoryNbtReplacer.ReplacementSpec.of(
                "minecraft:coal", (short) 1, 64, null, null);
        InventoryNbtReplacer.ReplaceAccumulator acc = new InventoryNbtReplacer.ReplaceAccumulator();
        InventoryNbtReplacer.replaceInEntity(frame, coal, charcoal, InventoryNbtReplacer.STRING_ID_RESOLVER, acc);

        assert acc.replacedItems == 16;
        assert acc.replacedSlots == 1;
        assert acc.modifiedHolders == 1;
        NbtCompound updatedInner = frame.getCompound("Item")
                .getCompound("tag")
                .getCompound("BlockEntityTag")
                .getList("Items", 10)
                .getCompound(0);
        assert updatedInner.getShort("Damage") == 1;
    }

    private static NbtCompound makeNameTag(String name)
    {
        NbtCompound tag = new NbtCompound();
        NbtCompound display = new NbtCompound();
        display.putString("Name", name);
        tag.put("display", display);
        return tag;
    }

    private static NbtCompound makeSlotItem(int slot, String id, int count, int damage, NbtCompound tag)
    {
        NbtCompound item = makePlainItem(id, count, damage, tag);
        item.putByte("Slot", (byte) slot);
        return item;
    }

    private static NbtCompound makePlainItem(String id, int count, int damage, NbtCompound tag)
    {
        NbtCompound item = new NbtCompound();
        item.putString("id", id);
        item.putByte("Count", (byte) count);
        item.putShort("Damage", (short) damage);

        if (tag != null)
        {
            item.put("tag", tag);
        }

        return item;
    }
}
