package com.mystipixel.royalgarden.hooks;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

/**
 * RoyalItems shows names, lore and rarity on vanilla items without storing them, and leaves out an item that
 * has lore. A menu that adds its own lines to an item has to ask for that text first. Reached by reflection.
 */
public final class RoyalItemsHook {

    private static final String SERVICE = "com.mystipixel.royalitems.FormattedItemService";

    private RoyalItemsHook() {
    }

    /** A copy of {@code stack} as players see it, or a plain copy without RoyalItems. For menus only. */
    public static ItemStack icon(ItemStack stack) {
        Plugin plugin = Bukkit.getPluginManager().getPlugin("RoyalItems");
        if (plugin != null && plugin.isEnabled()) {
            for (RegisteredServiceProvider<?> service : Bukkit.getServicesManager().getRegistrations(plugin)) {
                if (!service.getService().getName().equals(SERVICE)) {
                    continue;
                }
                try {
                    Object shown = service.getService().getMethod("shown", ItemStack.class)
                            .invoke(service.getProvider(), stack);
                    if (shown instanceof ItemStack copy && copy != stack) {
                        return copy;
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                    // an older RoyalItems: the item as it is
                }
            }
        }
        return stack.clone();
    }
}
