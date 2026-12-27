package me.mythic;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.Vector;

import java.util.*;

public class MythicWeapons extends JavaPlugin implements Listener {
public static Component fancy(String type) {
    String name = switch (type.toLowerCase()) {
        case "axe" -> "Sculk Axe";
        case "spear" -> "Magma Spear";
        case "fang" -> "Shadow Fang";
        default -> type.substring(0, 1).toUpperCase() + type.substring(1);
    };

    return Component.text(name, NamedTextColor.DARK_AQUA);
}
    private static class Freeze {
        Location spot; long until; boolean stun; boolean ring; boolean gravity; boolean flight;
    }

    private static class Arena {
        UUID owner, enemy; Location corner, ownerBack, enemyBack; boolean over;

        boolean inside(Location l) { // the 5x5x5 space
            if (!l.getWorld().equals(corner.getWorld())) return false;
            int x = l.getBlockX() - corner.getBlockX(), y = l.getBlockY() - corner.getBlockY(),
                    z = l.getBlockZ() - corner.getBlockZ();
            return x >= 1 && x <= 5 && y >= 1 && y <= 5 && z >= 1 && z <= 5;
        }
    }

    private Altars altars;
    private NamespacedKey typeKey, killsKey, windKey, embraceKey, holyKey, speedKey;

    private final Map<String, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Long> volcanoArmed = new HashMap<>();
    private final Map<UUID, Long> slamArmed = new HashMap<>();
    private final Map<UUID, Long> embraceUntil = new HashMap<>();
    private final Map<UUID, Long> holyUntil = new HashMap<>();
    private final Map<UUID, Long> smashUntil = new HashMap<>();
    private final Map<UUID, Long> sneakSince = new HashMap<>();
    private final Map<UUID, Long> burning = new HashMap<>();
    private final Map<UUID, Freeze> frozen = new HashMap<>();
    private final Map<UUID, Arena> arenas = new HashMap<>();
    private final Map<UUID, UUID> comboTarget = new HashMap<>();
    private final Map<UUID, Integer> comboCount = new HashMap<>();
    private final Map<UUID, Long> comboTime = new HashMap<>();
    private final Map<Block, BlockData> craterBlocks = new HashMap<>();
    private final Set<Block> craterPits = new HashSet<>();

    @Override
    public void onEnable() {
        typeKey = new NamespacedKey(this, "type");
        killsKey = new NamespacedKey(this, "kills");
        windKey = new NamespacedKey(this, "old_wind");
        embraceKey = new NamespacedKey(this, "embrace_hearts");
        holyKey = new NamespacedKey(this, "holy_hearts");
        speedKey = new NamespacedKey(this, "no_cooldown");
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::tick, 1L, 2L);
        saveDefaultConfig();
        SculkAxe axe = new SculkAxe(this);
        axe.enable();
        getCommand("sculkaxe").setExecutor(axe);
        Ritual ritual = new Ritual(this);
        altars = new Altars(this, ritual, t -> t.equals("axe") ? axe.createAxe(0) : create(t, 0));
        ritual.onFinish = altars::finished;
        getServer().getPluginManager().registerEvents(altars, this);
        getServer().getPluginManager().registerEvents(new BossItems(this), this);
        getLogger().info("MythicWeapons loaded. Use /weapons in game.");
    }

    @Override
    public void onDisable() {
        new HashSet<>(arenas.values()).forEach(this::endArena);
        new ArrayList<>(frozen.keySet()).forEach(this::release);
        craterBlocks.forEach((b, d) -> b.setBlockData(d, false));
        for (Player p : getServer().getOnlinePlayers()) {
            smashUntil.remove(p.getUniqueId());
            stripWind(p);
        }
    }

    // ---------- items ----------

    ItemStack create(String type, int kills) {
        Material mat = switch (type) {
            case "spear" -> Material.NETHERITE_SPEAR;
            case "fang" -> Material.NETHERITE_SWORD;
            default -> Material.MACE;
        };
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.itemName(fancy(type));
        // texture from the MythicTextures resource pack
        String model = switch (type) {
            case "spear" -> "magma_spear";
            case "fang" -> "shadow_fang";
            default -> "cataclysm";
        };
        meta.setItemModel(new NamespacedKey("mythic", model));
        meta.getPersistentDataContainer().set(typeKey, PersistentDataType.STRING, type);
        meta.getPersistentDataContainer().set(killsKey, PersistentDataType.INTEGER, kills);
        meta.lore(lore(type, kills));
        item.setItemMeta(meta);
        return item;
    }

    // Hover text. "+" marks a title line
    private List<Component> lore(String type, int kills) {
        String[] lines = switch (type) {
            case "spear" -> new String[]{
                "+Passive: Infernal Resistance", "Fire resistance while holding",
                "+Flame Strike (2 kills)", "While on fire: Speed III, Strength I",
                "+Magma Surge [F] (3 kills)", "3 magma blocks make craters that", "set players on fire for 10s. Cooldown 60s",
                "+Inferno's Grasp [Sneak + Right Click] (5 kills)", "5x5 lava pool for 10s. Cooldown 90s",
                "+Volcanic Wrath [Sneak + F] (8 kills)", "Then hit a player: volcano room", "for 20s. Cooldown 120s"};
            case "fang" -> new String[]{
                "+Passive", "Night Vision and Speed I",
                "+Phantom Rush [F]", "Players within 10 blocks: Darkness,", "Slowness, Wither for 5s. Teleport behind", "the nearest and strike. Cooldown 30s",
                "+Death Embrace [Sneak + F]", "15s: Slowness III, Resistance IV,", "Strength III, +3 hearts. Players within", "25 blocks glow. Cooldown 60s",
                "+Void Grab (5 kills)", "Hit a player 5 times in a row", "to stun them for 1.5s. Cooldown 20s"};
            default -> new String[]{
                "+Passive", "Hold Sneak 3s to levitate",
                "+Catalyst Slam [F] (3 kills)", "Then hit: stuck 1 block up for 5s,", "damage capped at 6 hearts. Cooldown 60s",
                "+Holy Heal [Sneak + Right Click] (5 kills)", "20 hearts, Regen III, Resistance II", "for 10s. Cooldown 90s",
                "+Earth Smasher [Sneak + F] (8 kills)", "15s: Wind Burst II, no attack", "cooldown. Cooldown 120s"};
        };
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Kills: " + kills, NamedTextColor.GRAY));
        for (String line : lines) {
            lore.add(line.startsWith("+")
                    ? Component.text(line.substring(1), NamedTextColor.AQUA)
                    : Component.text(" " + line, NamedTextColor.GRAY));
        }
        return lore;
    }

    private String type(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return "";
        return item.getItemMeta().getPersistentDataContainer()
                .getOrDefault(typeKey, PersistentDataType.STRING, "");
    }

    private int kills(ItemStack item) {
        return item.getItemMeta().getPersistentDataContainer()
                .getOrDefault(killsKey, PersistentDataType.INTEGER, 0);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (!(sender instanceof Player p)) return true;
        // /weapons materials gives the four boss items for testing
        if (args.length == 1 && args[0].equals("materials")) {
            BossItems.IDS.forEach(i -> p.getInventory().addItem(BossItems.create(this, i)));
            return true;
        }
        // /weapons altar <axe|spear|fang|cataclysm> [player]
        if (args.length >= 2 && args[0].equals("altar")) {
            Player to = args.length > 2 ? getServer().getPlayerExact(args[2]) : p;
            if (!Altars.TYPES.contains(args[1]) || to == null) {
                p.sendMessage("Altars: " + String.join(", ", Altars.TYPES) + ". The player must be online.");
                return true;
            }
            to.getInventory().addItem(altars.item(args[1])).values()
                    .forEach(left -> to.getWorld().dropItem(to.getLocation(), left));
            p.sendMessage("Gave the altar to " + to.getName());
            return true;
        }
        // /weapons reward <item> <player> hands an event winner their item
        if (args.length == 3 && args[0].equals("reward")) {
            Player winner = getServer().getPlayerExact(args[2]);
            if (!BossItems.IDS.contains(args[1]) || winner == null) {
                p.sendMessage("Items: " + String.join(", ", BossItems.IDS) + ". The player must be online.");
                return true;
            }
            winner.getInventory().addItem(BossItems.create(this, args[1])).values()
                    .forEach(left -> winner.getWorld().dropItem(winner.getLocation(), left));
            p.sendMessage("Gave " + args[1] + " to " + winner.getName());
            return true;
        }
        if (args.length == 0 || !List.of("spear", "fang", "cataclysm").contains(args[0])) return false;
        int k = 0;
        if (args.length > 1) {
            try { k = Math.max(0, Integer.parseInt(args[1])); }
            catch (NumberFormatException e) { return false; }
        }
        p.getInventory().addItem(create(args[0], k));
        return true;
    }

    // ---------- helpers ----------

    private long now() { return System.currentTimeMillis(); }

    private boolean active(Map<UUID, Long> map, UUID id) { return map.getOrDefault(id, 0L) > now(); }

    private void msg(Player p, String text) { p.sendActionBar(Component.text(text, NamedTextColor.GOLD)); }

    private void effect(LivingEntity e, PotionEffectType t, int ticks, int level) {
        e.addPotionEffect(new PotionEffect(t, ticks, level - 1));
    }

    private boolean ready(Player p, int have, int need, String ability, int seconds) {
        if (have < need) { msg(p, ability + " needs " + need + " kills"); return false; }
        String key = p.getUniqueId() + ability;
        long left = cooldowns.getOrDefault(key, 0L) - now();
        if (left > 0) { msg(p, ability + " cooldown: " + (left / 1000 + 1) + "s"); return false; }
        cooldowns.put(key, now() + seconds * 1000L);
        msg(p, ability + "!");
        return true;
    }

    private List<Player> enemies(Player p, double radius) {
        List<Player> list = new ArrayList<>();
        for (Player o : p.getWorld().getPlayers()) {
            if (o.equals(p) || o.isDead() || o.getGameMode() == GameMode.CREATIVE
                    || o.getGameMode() == GameMode.SPECTATOR) continue;
            if (o.getLocation().distance(p.getLocation()) <= radius) list.add(o);
        }
        return list;
    }

    private void modifier(Player p, Attribute attribute, NamespacedKey key, double amount, boolean on) {
        AttributeInstance a = p.getAttribute(attribute);
        if (a == null) return;
        boolean has = a.getModifier(key) != null;
        if (on && !has) {
            a.addTransientModifier(new AttributeModifier(key, amount, AttributeModifier.Operation.ADD_NUMBER));
        } else if (!on && has) {
            a.removeModifier(key);
            if (attribute == Attribute.MAX_HEALTH && p.getHealth() > a.getValue()) p.setHealth(a.getValue());
        }
    }

    // ---------- repeating task (every 2 ticks) ----------

    private void tick() {
        for (Player p : getServer().getOnlinePlayers()) {
            if (p.isDead()) continue;
            UUID id = p.getUniqueId();
            ItemStack held = p.getInventory().getItemInMainHand();
            String t = type(held);

            if (t.equals("spear")) {
                effect(p, PotionEffectType.FIRE_RESISTANCE, 30, 1);
                if (kills(held) >= 2 && p.getFireTicks() > 0) {
                    effect(p, PotionEffectType.SPEED, 30, 3);
                    effect(p, PotionEffectType.STRENGTH, 30, 1);
                }
            }
            if (t.equals("fang")) {
                effect(p, PotionEffectType.NIGHT_VISION, 400, 1);
                effect(p, PotionEffectType.SPEED, 30, 1);
            }
            // Cataclysm: hold sneak 3s to levitate
            if (t.equals("cataclysm") && p.isSneaking()) {
                sneakSince.putIfAbsent(id, now());
                if (now() - sneakSince.get(id) >= 3000) effect(p, PotionEffectType.LEVITATION, 10, 5);
            } else {
                sneakSince.remove(id);
            }

            modifier(p, Attribute.MAX_HEALTH, embraceKey, 6, active(embraceUntil, id));
            modifier(p, Attribute.MAX_HEALTH, holyKey, 20, active(holyUntil, id));
            modifier(p, Attribute.ATTACK_SPEED, speedKey, 100, active(smashUntil, id) && t.equals("cataclysm"));
            if (!active(smashUntil, id)) stripWind(p);

            if (active(burning, id)) p.setFireTicks(40);
            if (craterPits.contains(p.getLocation().getBlock())) {
                if (!active(burning, id)) burning.put(id, now() + 10_000);
            }
        }

        for (UUID id : new ArrayList<>(frozen.keySet())) {
            Freeze f = frozen.get(id);
            Player p = getServer().getPlayer(id);
            if (p == null || now() >= f.until) { release(id); continue; }
            p.setVelocity(new Vector());
            if (f.ring) {
                for (int i = 0; i < 12; i++) {
                    double a = Math.PI * 2 * i / 12;
                    p.getWorld().spawnParticle(Particle.SCULK_SOUL,
                            f.spot.clone().add(Math.cos(a) * 1.3, 0.2, Math.sin(a) * 1.3), 1, 0, 0, 0, 0);
                }
            }
        }
    }

    // ---------- freeze (stun and slam) ----------

    private void freeze(Player p, double lift, int millis, boolean stun, boolean ring) {
        release(p.getUniqueId());
        Freeze f = new Freeze();
        f.spot = p.getLocation().add(0, lift, 0);
        if (!f.spot.getBlock().isPassable()) f.spot = p.getLocation();
        f.until = now() + millis;
        f.stun = stun;
        f.ring = ring;
        f.gravity = p.hasGravity();
        f.flight = p.getAllowFlight();
        p.setAllowFlight(true); // stops the server kicking them for floating
        p.setGravity(false);
        p.teleport(f.spot);
        frozen.put(p.getUniqueId(), f);
    }

    private void release(UUID id) {
        Freeze f = frozen.remove(id);
        Player p = getServer().getPlayer(id);
        if (f == null || p == null) return;
        p.setGravity(f.gravity);
        p.setAllowFlight(f.flight);
        p.setFallDistance(0);
    }

    @EventHandler(ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Freeze f = frozen.get(e.getPlayer().getUniqueId());
        if (f == null) return;
        Location to = f.spot.clone();
        to.setYaw(e.getTo().getYaw());
        to.setPitch(e.getTo().getPitch());
        e.setTo(to);
    }

    // ---------- F and Sneak + F ----------

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        ItemStack item = p.getInventory().getItemInMainHand();
        String t = type(item);
        if (t.isEmpty()) return;
        e.setCancelled(true);
        Freeze f = frozen.get(p.getUniqueId());
        if (f != null && f.stun) return;
        int k = kills(item);
        boolean shift = p.isSneaking();
        UUID id = p.getUniqueId();

        if (t.equals("spear") && !shift) {
            if (ready(p, k, 3, "Magma Surge", 60)) magmaSurge(p);
        } else if (t.equals("spear")) {
            if (ready(p, k, 8, "Volcanic Wrath", 120)) volcanoArmed.put(id, now() + 10_000);
        } else if (t.equals("fang") && !shift) {
            phantomRush(p);
        } else if (t.equals("fang")) {
            deathEmbrace(p);
        } else if (!shift) {
            if (ready(p, k, 3, "Catalyst Slam", 60)) slamArmed.put(id, now() + 15_000);
        } else if (ready(p, k, 8, "Earth Smasher", 120)) {
            smashUntil.put(id, now() + 15_000);
            addWind(p.getInventory().getItemInMainHand());
        }
    }

    // ---------- Shadow Fang ----------

    private void phantomRush(Player p) {
        List<Player> targets = enemies(p, 10);
        if (targets.isEmpty()) { msg(p, "No players within 10 blocks"); return; }
        if (!ready(p, 0, 0, "Phantom Rush", 30)) return;
        for (Player o : targets) {
            effect(o, PotionEffectType.DARKNESS, 100, 5);
            effect(o, PotionEffectType.SLOWNESS, 100, 5);
            effect(o, PotionEffectType.WITHER, 100, 2);
        }
        Player target = Collections.min(targets,
                Comparator.comparingDouble(o -> o.getLocation().distanceSquared(p.getLocation())));
        Location at = target.getLocation();
        Vector back = at.getDirection().setY(0);
        Location behind = at.clone();
        if (back.lengthSquared() > 0) behind.subtract(back.normalize().multiply(1.5));
        if (!behind.getBlock().isPassable() || !behind.clone().add(0, 1, 0).getBlock().isPassable()) {
            behind = at.clone();
        }
        p.teleport(behind);
        p.getWorld().playSound(behind, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.6f);
        target.damage(10.0, p); // netherite sword with Sharpness III
    }

    private void deathEmbrace(Player p) {
        if (!ready(p, 0, 0, "Death Embrace", 60)) return;
        embraceUntil.put(p.getUniqueId(), now() + 15_000);
        effect(p, PotionEffectType.SLOWNESS, 300, 3);
        effect(p, PotionEffectType.RESISTANCE, 300, 4);
        effect(p, PotionEffectType.STRENGTH, 300, 3);
        for (Player o : enemies(p, 25)) effect(o, PotionEffectType.GLOWING, 300, 1);
        modifier(p, Attribute.MAX_HEALTH, embraceKey, 6, true);
        p.setHealth(Math.min(p.getHealth() + 6, p.getAttribute(Attribute.MAX_HEALTH).getValue()));
    }

    // ---------- Cataclysm ----------

    @EventHandler // not ignoreCancelled: clicking air counts as cancelled
    public void onInteract(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        Freeze f = frozen.get(p.getUniqueId());
        if (f != null && f.stun) { e.setCancelled(true); return; }
        if (e.getHand() != EquipmentSlot.HAND || !p.isSneaking()) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (type(e.getItem()).equals("spear")) {
            e.setCancelled(true);
            infernoGrasp(p, kills(e.getItem()));
            return;
        }
        if (!type(e.getItem()).equals("cataclysm")) return;
        e.setCancelled(true);
        if (!ready(p, kills(e.getItem()), 5, "Holy Heal", 90)) return;
        holyUntil.put(p.getUniqueId(), now() + 10_000);
        modifier(p, Attribute.MAX_HEALTH, holyKey, 20, true);
        p.setHealth(Math.min(40, p.getAttribute(Attribute.MAX_HEALTH).getValue()));
        effect(p, PotionEffectType.REGENERATION, 200, 3);
        effect(p, PotionEffectType.RESISTANCE, 200, 2);
    }

    private void addWind(ItemStack mace) {
        ItemMeta meta = mace.getItemMeta();
        if (meta.getPersistentDataContainer().has(windKey)) return;
        meta.getPersistentDataContainer().set(windKey, PersistentDataType.INTEGER,
                meta.getEnchantLevel(Enchantment.WIND_BURST));
        meta.addEnchant(Enchantment.WIND_BURST, Math.max(2, meta.getEnchantLevel(Enchantment.WIND_BURST)), true);
        mace.setItemMeta(meta);
    }

    private void stripWind(Player p) {
        for (ItemStack item : p.getInventory().getContents()) stripWind(item);
        stripWind(p.getItemOnCursor());
    }

    private void stripWind(ItemStack item) {
        if (item == null || item.getType() != Material.MACE || !item.hasItemMeta()) return;
        ItemMeta meta = item.getItemMeta();
        Integer old = meta.getPersistentDataContainer().get(windKey, PersistentDataType.INTEGER);
        if (old == null) return;
        meta.removeEnchant(Enchantment.WIND_BURST);
        if (old > 0) meta.addEnchant(Enchantment.WIND_BURST, old, true);
        meta.getPersistentDataContainer().remove(windKey);
        item.setItemMeta(meta);
    }

    // ---------- melee hits ----------

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHit(EntityDamageByEntityEvent e) {
        if (!(e.getDamager() instanceof Player p)) return;
        Freeze mine = frozen.get(p.getUniqueId());
        if (mine != null && mine.stun) { e.setCancelled(true); return; }
        if (e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        if (!(e.getEntity() instanceof Player victim) || e.getFinalDamage() <= 0) return;
        ItemStack item = p.getInventory().getItemInMainHand();
        String t = type(item);
        UUID id = p.getUniqueId();

        if (t.equals("cataclysm")) {
            boolean slam = active(slamArmed, id);
            Freeze theirs = frozen.get(victim.getUniqueId());
            // 6 heart limit on the slam and on hits while they are stuck
            if ((slam || (theirs != null && theirs.ring)) && e.getFinalDamage() > 12) {
                e.setDamage(e.getDamage() * 12 / e.getFinalDamage());
            }
            if (slam) {
                slamArmed.remove(id);
                getServer().getScheduler().runTaskLater(this, () -> {
                    if (victim.isOnline() && !victim.isDead()) freeze(victim, 1, 5000, false, true);
                }, 1L);
            }
        }

        if (t.equals("spear")) {
            if (active(volcanoArmed, id) && !arenas.containsKey(id) && !arenas.containsKey(victim.getUniqueId())) {
                volcanoArmed.remove(id);
                getServer().getScheduler().runTask(this, () -> startArena(p, victim));
            }
        }

        if (t.equals("fang") && kills(item) >= 5) combo(p, victim, "Void Grab");
    }

    // Void Grab: 5 hits in a row, max 3 seconds apart
    private void combo(Player p, Player victim, String ability) {
        UUID id = p.getUniqueId();
        boolean same = victim.getUniqueId().equals(comboTarget.get(id))
                && now() - comboTime.getOrDefault(id, 0L) <= 3000;
        int hits = same ? comboCount.getOrDefault(id, 0) + 1 : 1;
        comboTarget.put(id, victim.getUniqueId());
        comboTime.put(id, now());
        if (hits >= 5) {
            hits = 0;
            // 1.5s stun, 20s cooldown
            String key = id + ability;
            long left = cooldowns.getOrDefault(key, 0L) - now();
            if (left > 0) {
                msg(p, ability + " cooldown: " + (left / 1000 + 1) + "s");
            } else {
                cooldowns.put(key, now() + 20_000);
                msg(p, ability + "!");
                freeze(victim, 0, 1500, true, false);
            }
        }
        comboCount.put(id, hits);
    }

    // ---------- Magma Surge ----------

    private void magmaSurge(Player p) {
        for (int angle : new int[]{-20, 0, 20}) {
            Vector velocity = p.getEyeLocation().getDirection().rotateAroundY(Math.toRadians(angle)).multiply(0.9);
            Location start = p.getEyeLocation().add(velocity);
            BlockDisplay shot = p.getWorld().spawn(start, BlockDisplay.class, d -> {
                d.setBlock(Material.MAGMA_BLOCK.createBlockData());
                d.setPersistent(false);
            });
            new BukkitRunnable() {
                final Location at = start.clone();
                int age = 0;

                @Override
                public void run() {
                    velocity.setY(velocity.getY() - 0.05);
                    at.add(velocity);
                    if (age++ > 60) { shot.remove(); cancel(); return; }
                    if (at.getBlock().getType().isSolid()) {
                        shot.remove();
                        crater(at.getBlock());
                        cancel();
                        return;
                    }
                    shot.teleport(at);
                    at.getWorld().spawnParticle(Particle.FLAME, at, 3);
                }
            }.runTaskTimer(this, 0L, 1L);
        }
    }

    private boolean changeable(Block b) {
        return !(b.getState() instanceof TileState) && b.getType().getHardness() >= 0
                && b.getType() != Material.OBSIDIAN;
    }

    // A 3x3 pit with a magma floor; the ground is restored after 30 seconds
    private void crater(Block hit) {
        List<Block> changed = new ArrayList<>();
        List<Block> pits = new ArrayList<>();
        for (int x = -1; x <= 1; x++) {
            for (int z = -1; z <= 1; z++) {
                Block top = hit.getRelative(x, 0, z);
                Block floor = top.getRelative(0, -1, 0);
                if (!changeable(top) || !changeable(floor) || craterBlocks.containsKey(top)
                        || craterBlocks.containsKey(floor)) continue;
                craterBlocks.put(top, top.getBlockData());
                craterBlocks.put(floor, floor.getBlockData());
                top.setType(Material.AIR, false);
                floor.setType(Material.MAGMA_BLOCK, false);
                changed.add(top);
                changed.add(floor);
                pits.add(top);
                craterPits.add(top);
            }
        }
        hit.getWorld().playSound(hit.getLocation(), Sound.ENTITY_GENERIC_EXPLODE, 1f, 1f);
        getServer().getScheduler().runTaskLater(this, () -> {
            for (Block b : changed) {
                BlockData old = craterBlocks.remove(b);
                if (old != null) b.setBlockData(old, false);
            }
            pits.forEach(craterPits::remove);
        }, 600L);
    }

    // ---------- Inferno's Grasp ----------

    // A 5x5 lava pool where you are looking. The ground comes back after 10s
    private void infernoGrasp(Player p, int k) {
        Block target = p.getTargetBlockExact(15);
        if (k >= 5 && (target == null || arenaBlock(target))) {
            msg(p, "Look at the ground within 15 blocks");
            return;
        }
        if (!ready(p, k, 5, "Inferno's Grasp", 90)) return;
        List<Block> changed = new ArrayList<>();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                Block b = target.getRelative(x, 0, z);
                if (!b.getType().isSolid() || !changeable(b) || craterBlocks.containsKey(b)) continue;
                craterBlocks.put(b, b.getBlockData());
                b.setType(Material.LAVA, false);
                changed.add(b);
            }
        }
        p.getWorld().playSound(target.getLocation(), Sound.ITEM_BUCKET_EMPTY_LAVA, 1f, 0.8f);
        getServer().getScheduler().runTaskLater(this, () -> {
            for (Block b : changed) {
                BlockData old = craterBlocks.remove(b);
                if (old != null) b.setBlockData(old, false);
            }
        }, 200L);
    }

    // the temporary lava must not spread or be scooped up
    @EventHandler(ignoreCancelled = true)
    public void onFlow(BlockFromToEvent e) {
        if (craterBlocks.containsKey(e.getBlock())) e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void onBucket(PlayerBucketFillEvent e) {
        if (craterBlocks.containsKey(e.getBlock())) e.setCancelled(true);
    }

    // ---------- Volcanic Wrath arena ----------

    private void startArena(Player owner, Player enemy) {
        if (!owner.isOnline() || !enemy.isOnline() || owner.isDead() || enemy.isDead()) return;
        World w = owner.getWorld();
        Location corner = null;
        for (int i = 0; i < 20 && corner == null; i++) {
            Location c = new Location(w, owner.getLocation().getBlockX() + i * 9,
                    w.getMaxHeight() - 12, owner.getLocation().getBlockZ());
            boolean empty = true;
            for (int x = 0; x < 7; x++)
                for (int y = 0; y < 7; y++)
                    for (int z = 0; z < 7; z++)
                        if (!c.clone().add(x, y, z).getBlock().isEmpty()) empty = false;
            if (empty) corner = c;
        }
        if (corner == null) { msg(owner, "No room for the volcano here"); return; }

        release(owner.getUniqueId());
        release(enemy.getUniqueId());
        for (int x = 0; x < 7; x++)
            for (int y = 0; y < 7; y++)
                for (int z = 0; z < 7; z++) {
                    if (x > 0 && x < 6 && y > 0 && y < 6 && z > 0 && z < 6) continue;
                    Material m = (x + y + z) % 5 == 0 ? Material.SHROOMLIGHT
                            : y == 0 ? Material.BLACKSTONE : Material.BASALT;
                    corner.clone().add(x, y, z).getBlock().setType(m, false);
                }

        Arena a = new Arena();
        a.owner = owner.getUniqueId();
        a.enemy = enemy.getUniqueId();
        a.corner = corner;
        a.ownerBack = owner.getLocation();
        a.enemyBack = enemy.getLocation();
        arenas.put(a.owner, a);
        arenas.put(a.enemy, a);
        owner.teleport(corner.clone().add(1.5, 1, 1.5));
        enemy.teleport(corner.clone().add(5.5, 1, 5.5));
        getServer().getScheduler().runTaskLater(this, () -> endArena(a), 400L);
    }

    private void endArena(Arena a) {
        if (a.over) return;
        a.over = true;
        arenas.remove(a.owner);
        arenas.remove(a.enemy);
        Player owner = getServer().getPlayer(a.owner);
        Player enemy = getServer().getPlayer(a.enemy);
        if (owner != null && !owner.isDead()) { owner.teleport(a.ownerBack); owner.setFallDistance(0); }
        if (enemy != null && !enemy.isDead()) { enemy.teleport(a.enemyBack); enemy.setFallDistance(0); }
        // move dropped items out, then remove the room
        Location middle = a.corner.clone().add(3.5, 3.5, 3.5);
        for (Entity item : a.corner.getWorld().getNearbyEntities(middle, 3.5, 3.5, 3.5)) {
            if (item instanceof Item) item.teleport(a.ownerBack);
        }
        for (int x = 0; x < 7; x++)
            for (int y = 0; y < 7; y++)
                for (int z = 0; z < 7; z++)
                    a.corner.clone().add(x, y, z).getBlock().setType(Material.AIR, false);
    }

    private boolean arenaBlock(Block b) {
        for (Arena a : arenas.values()) {
            Location c = a.corner;
            if (!b.getWorld().equals(c.getWorld())) continue;
            int x = b.getX() - c.getBlockX(), y = b.getY() - c.getBlockY(), z = b.getZ() - c.getBlockZ();
            if (x >= 0 && x <= 6 && y >= 0 && y <= 6 && z >= 0 && z <= 6) return true;
        }
        return false;
    }

    @EventHandler(ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (craterBlocks.containsKey(e.getBlock())) { e.setCancelled(true); return; }
        Arena a = arenas.get(e.getPlayer().getUniqueId());
        if (a == null) {
            if (arenaBlock(e.getBlock())) e.setCancelled(true);
            return;
        }
        // only the spear user may break, and never the walls
        if (!e.getPlayer().getUniqueId().equals(a.owner) || !a.inside(e.getBlock().getLocation())) {
            e.setCancelled(true);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        Arena a = arenas.get(e.getPlayer().getUniqueId());
        if (a != null && !a.inside(e.getBlock().getLocation())) e.setCancelled(true);
    }

    @EventHandler
    public void onExplode(EntityExplodeEvent e) {
        e.blockList().removeIf(b -> arenaBlock(b) || craterBlocks.containsKey(b));
    }

    @EventHandler
    public void onBlockExplode(BlockExplodeEvent e) {
        e.blockList().removeIf(b -> arenaBlock(b) || craterBlocks.containsKey(b));
    }

    @EventHandler(ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        // no pearling out of the volcano
        if (arenas.containsKey(e.getPlayer().getUniqueId())
                && e.getCause() != PlayerTeleportEvent.TeleportCause.PLUGIN
                && e.getCause() != PlayerTeleportEvent.TeleportCause.COMMAND) {
            e.setCancelled(true);
        }
    }

    // ---------- kills, death, quit ----------

    @EventHandler
    public void onPlayerDeath(PlayerDeathEvent e) {
        Player victim = e.getEntity();
        UUID id = victim.getUniqueId();
        release(id);
        burning.remove(id);
        embraceUntil.remove(id);
        holyUntil.remove(id);
        smashUntil.remove(id);
        e.getDrops().forEach(this::stripWind);

        Arena a = arenas.get(id);
        if (a != null) { // drop their items back in the real world
            Location drop = a.ownerBack;
            e.getDrops().forEach(i -> drop.getWorld().dropItemNaturally(drop, i));
            e.getDrops().clear();
            getServer().getScheduler().runTask(this, () -> endArena(a));
        }

        Player killer = victim.getKiller();
        if (killer == null || killer.equals(victim)) return;
        ItemStack item = killer.getInventory().getItemInMainHand();
        if (type(item).isEmpty()) return;
        int k = kills(item) + 1;
        ItemMeta meta = item.getItemMeta();
        meta.getPersistentDataContainer().set(killsKey, PersistentDataType.INTEGER, k);
        meta.lore(lore(type(item), k));
        item.setItemMeta(meta);
        msg(killer, "Weapon kills: " + k);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID id = e.getPlayer().getUniqueId();
        release(id);
        Arena a = arenas.get(id);
        if (a != null) endArena(a);
        smashUntil.remove(id);
        stripWind(e.getPlayer());
    }
}
