package me.mythic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

// Completing an altar starts a public 40 minute ritual at the altar:
// 10 minutes of warning, then 30 minutes of forging
class Ritual {

    java.util.function.Consumer<Location> onFinish = at -> {};
    private static final int TOTAL = 40 * 60; // seconds

    private static class Forge {
        String world; int x, y, z, seconds; ItemStack weapon; ItemDisplay display;
    }

    private final JavaPlugin plugin;
    private final File file;
    private final List<Forge> forges = new ArrayList<>();

    Ritual(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "rituals.yml");
        load();
        plugin.getServer().getScheduler().runTaskTimer(plugin, this::tick, 20L, 20L);
    }

    void start(Location at, ItemStack weapon) {
        Forge f = new Forge();
        f.world = at.getWorld().getName();
        f.x = at.getBlockX();
        f.y = at.getBlockY();
        f.z = at.getBlockZ();
        f.weapon = weapon;
        forges.add(f);
        save();
        announce(f, "is being crafted! Forging starts in 10 minutes.");
    }

    private void announce(Forge f, String text) {
        Component name = f.weapon.getItemMeta().itemName();
        plugin.getServer().broadcast(Component.text("A mythic item, ", NamedTextColor.GOLD)
                .append(name)
                .append(Component.text(", " + text, NamedTextColor.GOLD)));
        for (var p : plugin.getServer().getOnlinePlayers()) {
            p.playSound(p, Sound.ENTITY_WITHER_SPAWN, 0.4f, 1.2f);
        }
    }

    private void tick() {
        for (Forge f : new ArrayList<>(forges)) {
            World w = plugin.getServer().getWorld(f.world);
            if (w == null) continue;
            f.seconds++;
            String where = " (" + w.getName() + ")";

            if (f.seconds == 300) announce(f, "is being crafted! Forging starts in 5 minutes.");
            if (f.seconds == 600) announce(f, "has started forging. X = " + f.x + where);
            if (f.seconds == 1200) announce(f, "is still forging. X = " + f.x + ", Z = " + f.z + where);
            if (f.seconds == 1800) announce(f, "is nearly ready. X = " + f.x + ", Y = " + f.y
                    + ", Z = " + f.z + where);
            if (f.seconds >= TOTAL) {
                finish(w, f);
                continue;
            }
            // floating weapon above the table while its area is loaded
            if (w.isChunkLoaded(f.x >> 4, f.z >> 4)) {
                if (f.display == null || !f.display.isValid()) {
                    f.display = w.spawn(new Location(w, f.x + 0.5, f.y + 1.6, f.z + 0.5), ItemDisplay.class, d -> {
                        d.setItemStack(f.weapon);
                        d.setPersistent(false);
                        d.setGlowing(true);
                    });
                }
                w.spawnParticle(Particle.SCULK_SOUL, f.x + 0.5, f.y + 1.5, f.z + 0.5, 8, 0.5, 0.5, 0.5, 0.02);
            }
            if (f.seconds % 10 == 0) save();
        }
    }

    private void finish(World w, Forge f) {
        if (f.display != null) f.display.remove();
        Location at = new Location(w, f.x + 0.5, f.y + 1.2, f.z + 0.5);
        w.getChunkAt(at); // load it so the drop is not lost
        Item item = w.dropItem(at, f.weapon);
        item.setInvulnerable(true);
        item.setUnlimitedLifetime(true);
        item.setGlowing(true);
        forges.remove(f);
        onFinish.accept(new Location(w, f.x, f.y, f.z));
        save();
        announce(f, "has been forged at " + f.x + ", " + f.y + ", " + f.z + "!");
    }

    private void load() {
        ConfigurationSection all = YamlConfiguration.loadConfiguration(file).getConfigurationSection("forges");
        if (all == null) return;
        for (String key : all.getKeys(false)) {
            ConfigurationSection s = all.getConfigurationSection(key);
            Forge f = new Forge();
            f.world = s.getString("world");
            f.x = s.getInt("x");
            f.y = s.getInt("y");
            f.z = s.getInt("z");
            f.seconds = s.getInt("seconds");
            f.weapon = s.getItemStack("weapon");
            if (f.weapon != null) forges.add(f);
        }
    }

    void save() {
        YamlConfiguration yml = new YamlConfiguration();
        for (int i = 0; i < forges.size(); i++) {
            Forge f = forges.get(i);
            String k = "forges." + i + ".";
            yml.set(k + "world", f.world);
            yml.set(k + "x", f.x);
            yml.set(k + "y", f.y);
            yml.set(k + "z", f.z);
            yml.set(k + "seconds", f.seconds);
            yml.set(k + "weapon", f.weapon);
        }
        try { yml.save(file); }
        catch (IOException e) { plugin.getLogger().severe("Could not save rituals.yml: " + e.getMessage()); }
    }
}
