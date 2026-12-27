package me.mythic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

// The four event rewards needed to craft the weapons
class BossItems implements Listener {

    static final List<String> IDS = List.of("sculk_heart", "infernal_core", "void_shard", "celestial_core");

    private final JavaPlugin plugin;

    BossItems(JavaPlugin plugin) { this.plugin = plugin; }

    private static NamespacedKey key(JavaPlugin plugin) { return new NamespacedKey(plugin, "boss_item"); }

    static ItemStack create(JavaPlugin plugin, String id) {
        ItemStack item = new ItemStack(Material.PAPER);
        ItemMeta meta = item.getItemMeta();
        String name = switch (id) {
            case "sculk_heart" -> "Sculk Heart";
            case "infernal_core" -> "Infernal Core";
            case "void_shard" -> "Void Shard";
            default -> "Celestial Core";
        };
        NamedTextColor colour = switch (id) {
            case "sculk_heart" -> NamedTextColor.AQUA;
            case "infernal_core" -> NamedTextColor.GOLD;
            case "void_shard" -> NamedTextColor.LIGHT_PURPLE;
            default -> NamedTextColor.YELLOW;
        };
        meta.itemName(Component.text(name, colour));
        meta.lore(List.of(Component.text("Weekly event reward", NamedTextColor.GRAY)));
        meta.setItemModel(new NamespacedKey("mythic", id));
        meta.getPersistentDataContainer().set(key(plugin), PersistentDataType.STRING, id);
        item.setItemMeta(meta);
        return item;
    }

    // Stop reward items being used up in normal paper recipes
    @EventHandler
    public void onCraft(PrepareItemCraftEvent e) {
        boolean ours = e.getRecipe() instanceof Keyed k
                && k.getKey().getNamespace().equals(plugin.getName().toLowerCase());
        if (ours) return;
        for (ItemStack item : e.getInventory().getMatrix()) {
            if (item != null && item.hasItemMeta()
                    && item.getItemMeta().getPersistentDataContainer().has(key(plugin))) {
                e.getInventory().setResult(null);
                return;
            }
        }
    }
}
