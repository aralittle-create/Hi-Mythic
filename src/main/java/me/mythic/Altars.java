package me.mythic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Function;

// One altar per weapon. Place it, add every ingredient, and the ritual starts
class Altars implements Listener {

    static final List<String> TYPES = List.of("axe", "spear", "fang", "cataclysm");

    private static class Altar {
        String type; UUID owner; boolean forging; List<ItemStack> added = new ArrayList<>();
    }

    private final JavaPlugin plugin;
    private final Ritual ritual;
    private final Function<String, ItemStack> weapons;
    private final NamespacedKey altarKey;
    private final File file;
    private final Map<Location, Altar> altars = new HashMap<>();

    Altars(JavaPlugin plugin, Ritual ritual, Function<String, ItemStack> weapons) {
        this.plugin = plugin;
        this.ritual = ritual;
        this.weapons = weapons;
        this.altarKey = new NamespacedKey(plugin, "altar");
        this.file = new File(plugin.getDataFolder(), "altars.yml");
        load();
    }

    private static Material block(String type) {
        return switch (type) {
            case "axe" -> Material.REINFORCED_DEEPSLATE;
            case "spear" -> Material.GILDED_BLACKSTONE;
            case "fang" -> Material.CRYING_OBSIDIAN;
            default -> Material.CHISELED_QUARTZ_BLOCK;
        };
    }

    private static String title(String type) {
        return switch (type) {
            case "axe" -> "Sculk Altar";
            case "spear" -> "Magma Altar";
            case "fang" -> "Void Altar";
            default -> "Celestial Altar";
        };
    }

    // Ingredient -> amount. Text entries are the event reward items
    private static Map<Object, Integer> needs(String type) {
        Map<Object, Integer> m = new LinkedHashMap<>();
        switch (type) {
            case "axe" -> {
                m.put("sculk_heart", 1);
                m.put(Material.NETHERITE_AXE, 1);
                m.put(Material.NETHERITE_INGOT, 5);
                m.put(Material.SCULK, 64);
                m.put(Material.SCULK_SHRIEKER, 32);
                m.put(Material.SCULK_CATALYST, 16);
                m.put(Material.CALIBRATED_SCULK_SENSOR, 32);
                m.put(Material.SOUL_LANTERN, 32);
            }
            case "spear" -> {
                m.put("infernal_core", 1);
                m.put(Material.NETHERITE_SPEAR, 1);
                m.put(Material.NETHERITE_INGOT, 10);
                m.put(Material.GOLD_BLOCK, 32);
                m.put(Material.MAGMA_BLOCK, 64);
                m.put(Material.NETHER_QUARTZ_ORE, 64);
                m.put(Material.BLAZE_ROD, 32);
                m.put(Material.WITHER_SKELETON_SKULL, 3);
            }
            case "fang" -> {
                m.put("void_shard", 1);
                m.put(Material.NETHERITE_SWORD, 1);
                m.put(Material.NETHERITE_INGOT, 5);
                m.put(Material.AMETHYST_SHARD, 48);
                m.put(Material.ENDER_PEARL, 32);
                m.put(Material.END_CRYSTAL, 16);
                m.put(Material.WITHER_SKELETON_SKULL, 3);
                m.put(Material.DRAGON_HEAD, 3);
            }
            default -> {
                m.put("celestial_core", 1);
                m.put(Material.MACE, 1);
                m.put(Material.NETHERITE_INGOT, 10);
                m.put(Material.GOLD_BLOCK, 32);
                m.put(Material.DIAMOND_BLOCK, 16);
                m.put(Material.CALCITE, 64);
                m.put(Material.BREEZE_ROD, 64);
                m.put(Material.NETHER_STAR, 2);
            }
        }
        return m;
    }

    ItemStack item(String type) {
        ItemStack item = new ItemStack(block(type));
        ItemMeta meta = item.getItemMeta();
        meta.itemName(Component.text(title(type), NamedTextColor.GOLD));
        meta.lore(List.of(
                Component.text("Place it, then right click with each ingredient", NamedTextColor.GRAY),
                Component.text("Right click with an empty hand to see what is left", NamedTextColor.GRAY)));
        meta.getPersistentDataContainer().set(altarKey, PersistentDataType.STRING, type);
        item.setItemMeta(meta);
        return item;
    }

    // What a held item counts as: a reward id, a material, or nothing
    private Object ingredient(ItemStack item) {
        if (item.getType().isAir()) return null;
        if (!item.hasItemMeta()) return item.getType();
        var data = item.getItemMeta().getPersistentDataContainer();
        String reward = data.get(new NamespacedKey(plugin, "boss_item"), PersistentDataType.STRING);
        if (reward != null) return reward;
        // never swallow another altar or a mythic weapon
        if (data.has(altarKey) || data.has(new NamespacedKey(plugin, "type"))
                || data.has(new NamespacedKey(plugin, "sculk_axe"))) return null;
        return item.getType();
    }

    private int count(Altar a, Object wanted) {
        int n = 0;
        for (ItemStack i : a.added) if (wanted.equals(ingredient(i))) n += i.getAmount();
        return n;
    }

    private String missing(Altar a) {
        List<String> parts = new ArrayList<>();
        needs(a.type).forEach((what, amount) -> {
            int left = amount - count(a, what);
            if (left > 0) parts.add(left + " " + what.toString().toLowerCase().replace('_', ' '));
        });
        return String.join(", ", parts);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        ItemStack item = e.getItemInHand();
        if (!item.hasItemMeta()) return;
        String type = item.getItemMeta().getPersistentDataContainer().get(altarKey, PersistentDataType.STRING);
        if (type == null) return;
        Altar a = new Altar();
        a.type = type;
        a.owner = e.getPlayer().getUniqueId();
        altars.put(e.getBlock().getLocation(), a);
        save();
        e.getPlayer().sendMessage(title(type) + " placed. Needs: " + missing(a));
    }

    @EventHandler
    public void onUse(PlayerInteractEvent e) {
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Altar a = altars.get(e.getClickedBlock().getLocation());
        if (a == null) return;
        e.setCancelled(true);
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (a.forging) { p.sendMessage("This altar is already forging."); return; }

        ItemStack held = p.getInventory().getItemInMainHand();
        Object what = ingredient(held);
        Integer amount = what == null ? null : needs(a.type).get(what);
        int left = amount == null ? 0 : amount - count(a, what);
        if (left <= 0) { p.sendMessage("Still needed: " + missing(a)); return; }

        int take = Math.min(left, held.getAmount());
        ItemStack stored = held.clone();
        stored.setAmount(take);
        a.added.add(stored);
        held.setAmount(held.getAmount() - take);
        p.playSound(p, Sound.BLOCK_END_PORTAL_FRAME_FILL, 1f, 1f);

        if (missing(a).isEmpty()) {
            a.forging = true;
            ritual.start(e.getClickedBlock().getLocation(), weapons.apply(a.type));
        } else {
            p.sendMessage("Added. Still needed: " + missing(a));
        }
        save();
    }

    // Called when the weapon is ready: the altar is used up
    void finished(Location at) {
        if (altars.remove(at) != null) {
            at.getBlock().setType(Material.AIR);
            save();
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        Location at = e.getBlock().getLocation();
        Altar a = altars.get(at);
        if (a == null) return;
        e.setCancelled(true);
        Player p = e.getPlayer();
        // Placed altars stay put. Only an op in creative, while sneaking, can
        // remove a misplaced one. Its ingredients drop, the altar does not
        if (a.forging || !p.isOp() || p.getGameMode() != GameMode.CREATIVE || !p.isSneaking()) {
            p.sendMessage("This altar cannot be picked up.");
            return;
        }
        altars.remove(at);
        e.getBlock().setType(Material.AIR);
        a.added.forEach(item -> at.getWorld().dropItemNaturally(at, item));
        save();
    }

    private boolean isAltar(Block b) { return altars.containsKey(b.getLocation()); }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) { e.blockList().removeIf(this::isAltar); }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) { e.blockList().removeIf(this::isAltar); }

    @EventHandler(ignoreCancelled = true)
    public void onPush(BlockPistonExtendEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isAltar)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onPull(BlockPistonRetractEvent e) {
        if (e.getBlocks().stream().anyMatch(this::isAltar)) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onChange(EntityChangeBlockEvent e) {
        if (isAltar(e.getBlock())) e.setCancelled(true);
    }

    private void load() {
        ConfigurationSection all = YamlConfiguration.loadConfiguration(file).getConfigurationSection("altars");
        if (all == null) return;
        for (String key : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(key);
            World w = plugin.getServer().getWorld(s.getString("world"));
            if (w == null) continue;
            Altar a = new Altar();
            a.type = s.getString("type");
            a.owner = UUID.fromString(s.getString("owner"));
            a.forging = s.getBoolean("forging");
            for (Object o : s.getList("added", List.of())) a.added.add((ItemStack) o);
            altars.put(new Location(w, s.getInt("x"), s.getInt("y"), s.getInt("z")), a);
        }
    }

    private void save() {
        YamlConfiguration yml = new YamlConfiguration();
        int n = 0;
        for (var entry : altars.entrySet()) {
            Location l = entry.getKey();
            Altar a = entry.getValue();
            String k = "altars." + n++ + ".";
            yml.set(k + "world", l.getWorld().getName());
            yml.set(k + "x", l.getBlockX());
            yml.set(k + "y", l.getBlockY());
            yml.set(k + "z", l.getBlockZ());
            yml.set(k + "type", a.type);
            yml.set(k + "owner", a.owner.toString());
            yml.set(k + "forging", a.forging);
            yml.set(k + "added", a.added);
        }
        try { yml.save(file); }
        catch (IOException e) { plugin.getLogger().severe("Could not save altars.yml: " + e.getMessage()); }
    }
}
