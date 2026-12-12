package com.cuffcl.blackmarket.shop;

import org.bukkit.inventory.ItemStack;

/** Turns items into bytes and back without losing any data. */
public interface ItemCodec {

    byte[] encode(ItemStack item);

    ItemStack decode(byte[] data);

    /**
     * Paper's own item serialization: the complete item with every data component (custom names, lore,
     * enchantments, custom model data, attribute modifiers, persistent plugin data such as ItemEdit's),
     * upgraded automatically when the server version changes.
     */
    ItemCodec PAPER = new ItemCodec() {
        @Override
        public byte[] encode(ItemStack item) {
            return item.serializeAsBytes();
        }

        @Override
        public ItemStack decode(byte[] data) {
            return ItemStack.deserializeBytes(data);
        }
    };
}
