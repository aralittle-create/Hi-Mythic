package me.mythic;

import io.papermc.paper.potion.PotionMix;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public class SculkAxe implements Listener, org.bukkit.command.CommandExecutor {

    private final JavaPlugin plugin;

    SculkAxe(JavaPlugin plugin) { this.plugin = plugin; }


    private NamespacedKey axeKey, killsKey, heartsKey;

    private final Map<UUID, Long> sonicCd = new HashMap<>();
    private final Map<UUID, Long> wraithCd = new HashMap<>();
    private final Map<UUID, Long> gambleCd = new HashMap<>();
    private final Map<UUID, Long> wraithUntil = new HashMap<>();
    private final Map<UUID, Integer> shieldHits = new HashMap<>();
    private final Set<UUID> spinning = new HashSet<>();

    // Wraith durability tracking
    private final Map<UUID, UUID> critVictims = new HashMap<>(); // victim -> attacker, for one tick
    private final Map<UUID, Double> extraDura = new HashMap<>();
    private final Map<UUID, Double> repairPool = new HashMap<>();

    void enable() {
        axeKey = new NamespacedKey(plugin, "sculk_axe");
        killsKey = new NamespacedKey(plugin, "kills");
        heartsKey = new NamespacedKey(plugin, "hearts");
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        // Each part loads on its own, so one failure cannot stop the whole plugin
        safely("8 minute potion", () -> registerPotion("long_strong_strength", Material.POTION));
        safely("8 minute splash potion",
                () -> registerPotion("long_strong_strength_splash", Material.SPLASH_POTION));
        plugin.getLogger().info("Sculk Axe loaded.");

        // Passive: +2 hearts and Strength I while in main hand
        plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            for (Player p : plugin.getServer().getOnlinePlayers()) passive(p);
        }, 1L, 5L);
    }

    private void safely(String part, Runnable action) {
        try {
            action.run();
        } catch (Exception | LinkageError e) {
            plugin.getLogger().log(java.util.logging.Level.SEVERE, "Could not load the " + part, e);
        }
    }

    // ---------- items and recipes ----------

    ItemStack createAxe(int kills) {
        ItemStack axe = new ItemStack(Material.NETHERITE_AXE);
        ItemMeta meta = axe.getItemMeta();
        meta.setItemModel(new NamespacedKey("mythic", "sculk_axe"));
        meta.itemName(MythicWeapons.fancy("axe"));
        meta.getPersistentDataContainer().set(axeKey, PersistentDataType.BYTE, (byte) 1);
        axe.setItemMeta(meta);
        setKills(axe, kills);
        return axe;
    }

    private boolean isAxe(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(axeKey);
    }

    private int getKills(ItemStack axe) {
        return axe.getItemMeta().getPersistentDataContainer()
                .getOrDefault(killsKey, PersistentDataType.INTEGER, 0);
    }

    private void setKills(ItemStack axe, int kills) {
        ItemMeta meta = axe.getItemMeta();
        meta.getPersistentDataContainer().set(killsKey, PersistentDataType.INTEGER, kills);
        meta.lore(List.of(
                text("Kills: " + kills, NamedTextColor.GRAY),
                text("Passive (hold): +2 hearts and Strength I", NamedTextColor.GREEN),
                line(kills, 3, "Sonic Annihilation [F]"),
                text(" Sonic boom: 3 hearts through armour,", NamedTextColor.GRAY),
                text(" disables shields. Cooldown 60s", NamedTextColor.GRAY),
                line(kills, 5, "Warden Wraith [Sneak + F]"),
                text(" 20s: crits do +10% damage and armour wear,", NamedTextColor.GRAY),
                text(" repairs 25% of wear dealt. Cooldown 180s", NamedTextColor.GRAY),
                line(kills, 8, "Souls Gamble [Sneak + Right Click]"),
                text(" Spin 1-10: block that many hits.", NamedTextColor.GRAY),
                text(" Cooldown 120s", NamedTextColor.GRAY)));
        axe.setItemMeta(meta);
    }

    private Component text(String s, NamedTextColor color) {
        return Component.text(s, color);
    }

    private Component line(int kills, int needed, String name) {
        return kills >= needed
                ? Component.text(name, NamedTextColor.AQUA)
                : Component.text(name + " (locked: " + needed + " kills)", NamedTextColor.DARK_GRAY);
    }

    // Strength II potion + redstone dust = 8:00 Strength II
    private void registerPotion(String name, Material type) {
        ItemStack result = new ItemStack(type);
        PotionMeta meta = (PotionMeta) result.getItemMeta();
        meta.addCustomEffect(new PotionEffect(PotionEffectType.STRENGTH, 8 * 60 * 20, 1), true);
        meta.setColor(Color.fromRGB(0x932423));
        meta.itemName(Component.text(type == Material.POTION
                ? "Potion of Strength II (8:00)" : "Splash Potion of Strength II (8:00)"));
        result.setItemMeta(meta);

        plugin.getServer().getPotionBrewer().addPotionMix(new PotionMix(
                new NamespacedKey(plugin, name), result,
                PotionMix.createPredicateChoice(i -> i.getType() == type
                        && i.getItemMeta() instanceof PotionMeta m
                        && m.getBasePotionType() == PotionType.STRONG_STRENGTH),
                new RecipeChoice.MaterialChoice(Material.REDSTONE)));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        int kills = 0;
        if (args.length > 0) {
            try { kills = Math.max(0, Integer.parseInt(args[0])); }
            catch (NumberFormatException e) { return false; }
        }
        p.getInventory().addItem(createAxe(kills));
        return true;
    }

    // ---------- passive and kills ----------

    private void passive(Player p) {
        AttributeInstance hp = p.getAttribute(Attribute.MAX_HEALTH);
        if (hp == null) return;
        boolean holding = isAxe(p.getInventory().getItemInMainHand());
        boolean has = hp.getModifier(heartsKey) != null;
        if (holding && !has) {
            hp.addTransientModifier(new AttributeModifier(heartsKey, 4.0,
                    AttributeModifier.Operation.ADD_NUMBER));
        } else if (!holding && has) {
            hp.removeModifier(heartsKey);
            if (p.getHealth() > hp.getValue()) p.setHealth(hp.getValue());
        }
        // Short and refreshed, so it never deletes a Strength potion you drank
        if (holding && !p.isDead()) {
            p.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 30, 0, true, false, true));
        }
    }

    @EventHandler
    public void onDeath(EntityDeathEvent e) {
        LivingEntity dead = e.getEntity();
        if (dead instanceof Player victim) {
            shieldHits.remove(victim.getUniqueId());
            wraithUntil.remove(victim.getUniqueId());
        }
        Player killer = dead.getKiller();
        if (killer == null || killer.equals(dead)) return;
        if (!(dead instanceof Player) && !plugin.getConfig().getBoolean("count-mob-kills")) return;
        ItemStack axe = killer.getInventory().getItemInMainHand();
        if (!isAxe(axe)) return;
        int kills = getKills(axe) + 1;
        setKills(axe, kills);
        if (kills == 3) unlocked(killer, "Sonic Annihilation");
        if (kills == 5) unlocked(killer, "Warden Wraith");
        if (kills == 8) unlocked(killer, "Souls Gamble");
    }

    private void unlocked(Player p, String ability) {
        p.sendMessage(Component.text("Unlocked: " + ability, NamedTextColor.AQUA));
        p.playSound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1f, 1f);
    }

    // ---------- activation ----------

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        ItemStack axe = p.getInventory().getItemInMainHand();
        if (!isAxe(axe)) return;
        e.setCancelled(true);
        if (p.isSneaking()) wraith(p, getKills(axe));
        else sonic(p, getKills(axe));
    }

    // Not ignoreCancelled: right-clicking air counts as "cancelled"
    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !e.getPlayer().isSneaking()) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (!isAxe(e.getItem())) return;
        e.setCancelled(true);
        gamble(e.getPlayer(), getKills(e.getItem()));
    }

    private boolean ready(Player p, int kills, int needed, Map<UUID, Long> cds, int seconds, String name) {
        if (kills < needed) {
            p.sendActionBar(Component.text(name + " needs " + needed + " kills", NamedTextColor.RED));
            return false;
        }
        long now = System.currentTimeMillis();
        long end = cds.getOrDefault(p.getUniqueId(), 0L);
        if (now < end) {
            p.sendActionBar(Component.text(name + " cooldown: " + ((end - now) / 1000 + 1) + "s",
                    NamedTextColor.RED));
            return false;
        }
        cds.put(p.getUniqueId(), now + seconds * 1000L);
        return true;
    }

    // ---------- Sonic Annihilation ----------

    private void sonic(Player p, int kills) {
        if (!ready(p, kills, 3, sonicCd, 60, "Sonic Annihilation")) return;
        World w = p.getWorld();
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        double range = plugin.getConfig().getDouble("sonic-range");
        var wall = w.rayTraceBlocks(eye, dir, range, FluidCollisionMode.NEVER, true);
        if (wall != null) range = wall.getHitPosition().distance(eye.toVector());

        for (double d = 1; d < range; d++) {
            w.spawnParticle(Particle.SONIC_BOOM, eye.clone().add(dir.clone().multiply(d)), 1);
        }
        w.playSound(eye, Sound.ENTITY_WARDEN_SONIC_BOOM, 2f, 1f);

        // SONIC_BOOM damage ignores armour, protection enchants and shields
        DamageSource source = DamageSource.builder(DamageType.SONIC_BOOM)
                .withCausingEntity(p).withDirectEntity(p).build();
        int stunTicks = plugin.getConfig().getInt("shield-stun-seconds") * 20;

        for (LivingEntity t : w.getNearbyLivingEntities(eye, range + 2)) {
            if (t.equals(p)) continue;
            Vector to = t.getBoundingBox().getCenter().subtract(eye.toVector());
            double along = to.dot(dir);
            if (along < 0 || along > range) continue;
            if (to.subtract(dir.clone().multiply(along)).length() > 1.5) continue;
            if (t instanceof Player tp) {
                if (tp.getGameMode() == GameMode.CREATIVE || tp.getGameMode() == GameMode.SPECTATOR) continue;
                tp.clearActiveItem();
                tp.setCooldown(Material.SHIELD, stunTicks);
                tp.playSound(tp, Sound.ITEM_SHIELD_BREAK, 1f, 1f);
            }
            t.setNoDamageTicks(0);
            t.damage(6.0, source); // 3 hearts
        }
    }

    // ---------- Warden Wraith ----------

    private void wraith(Player p, int kills) {
        if (!ready(p, kills, 5, wraithCd, 180, "Warden Wraith")) return;
        wraithUntil.put(p.getUniqueId(), System.currentTimeMillis() + 20_000);
        p.playSound(p, Sound.ENTITY_WARDEN_ROAR, 1f, 1f);
        p.sendActionBar(Component.text("Warden Wraith active for 20s", NamedTextColor.DARK_AQUA));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onCrit(EntityDamageByEntityEvent e) {
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK || !e.isCritical()) return;
        if (!(e.getDamager() instanceof Player p) || !(e.getEntity() instanceof LivingEntity victim)) return;
        if (System.currentTimeMillis() > wraithUntil.getOrDefault(p.getUniqueId(), 0L)) return;
        if (!isAxe(p.getInventory().getItemInMainHand()) || e.getFinalDamage() <= 0) return;

        e.setDamage(e.getDamage() * 1.10);
        critVictims.put(victim.getUniqueId(), p.getUniqueId());
        plugin.getServer().getScheduler().runTask(plugin, () -> critVictims.remove(victim.getUniqueId()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemDamage(PlayerItemDamageEvent e) {
        UUID victim = e.getPlayer().getUniqueId();
        UUID attackerId = critVictims.get(victim);
        if (attackerId == null) return;

        // +10% durability damage, carrying fractions over to later crits
        double extra = extraDura.getOrDefault(victim, 0.0) + e.getDamage() * 0.10;
        int whole = (int) extra;
        extraDura.put(victim, extra - whole);
        e.setDamage(e.getDamage() + whole);

        Player attacker = plugin.getServer().getPlayer(attackerId);
        if (attacker == null) return;
        double pool = repairPool.getOrDefault(attackerId, 0.0) + e.getDamage() * 0.25;
        int points = (int) pool;
        repairPool.put(attackerId, pool - points);
        repair(attacker, points);
    }

    // Spread repair points over your armour and axe, most damaged first
    private void repair(Player p, int points) {
        EquipmentSlot[] slots = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
                EquipmentSlot.FEET, EquipmentSlot.HAND};
        while (points-- > 0) {
            EquipmentSlot best = null;
            int most = 0;
            for (EquipmentSlot s : slots) {
                ItemStack i = p.getInventory().getItem(s);
                if (i != null && i.getItemMeta() instanceof Damageable m && m.getDamage() > most) {
                    most = m.getDamage();
                    best = s;
                }
            }
            if (best == null) return;
            ItemStack item = p.getInventory().getItem(best);
            Damageable meta = (Damageable) item.getItemMeta();
            meta.setDamage(meta.getDamage() - 1);
            item.setItemMeta(meta);
            p.getInventory().setItem(best, item);
        }
    }

    // ---------- Souls Gamble ----------

    private void gamble(Player p, int kills) {
        UUID id = p.getUniqueId();
        if (spinning.contains(id)) return;
        if (shieldHits.containsKey(id)) {
            p.sendActionBar(Component.text("Protected hits left: " + shieldHits.get(id), NamedTextColor.AQUA));
            return;
        }
        if (!ready(p, kills, 8, gambleCd, 120, "Souls Gamble")) return;
        spinning.add(id);
        int result = ThreadLocalRandom.current().nextInt(1, 11);

        new BukkitRunnable() {
            int step = 0, wait = 0;
            final int steps = 20;

            @Override
            public void run() {
                if (!p.isOnline() || p.isDead()) {
                    spinning.remove(id);
                    cancel();
                    return;
                }
                if (wait-- > 0) return;
                wait = step / 5; // slows down
                // counts up and finishes exactly on the result
                int shown = Math.floorMod(result - 1 - (steps - step), 10) + 1;
                p.showTitle(Title.title(
                        Component.text("\u00bb " + shown + " \u00ab", NamedTextColor.AQUA),
                        Component.text(step == steps ? "protected hits" : "Souls Gamble"),
                        Title.Times.times(Duration.ZERO, Duration.ofMillis(1200), Duration.ofMillis(300))));
                p.playSound(p, Sound.BLOCK_NOTE_BLOCK_HAT, 1f, 1.5f);
                if (step++ == steps) {
                    shieldHits.put(id, result);
                    spinning.remove(id);
                    p.playSound(p, Sound.ENTITY_PLAYER_LEVELUP, 1f, 1f);
                    cancel();
                }
            }
        }.runTaskTimer(plugin, 0L, 1L);
    }

    // Blocks the whole hit, so axes can't stun it
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onProtectedHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Integer left = shieldHits.get(p.getUniqueId());
        if (left == null) return;
        e.setCancelled(true);
        p.setNoDamageTicks(10);
        p.getWorld().playSound(p.getLocation(), Sound.ITEM_SHIELD_BLOCK, 1f, 0.8f);
        if (left <= 1) shieldHits.remove(p.getUniqueId());
        else shieldHits.put(p.getUniqueId(), left - 1);
        p.sendActionBar(Component.text("Protected hits left: " + (left - 1), NamedTextColor.AQUA));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        shieldHits.remove(e.getPlayer().getUniqueId());
        wraithUntil.remove(e.getPlayer().getUniqueId());
    }
}
