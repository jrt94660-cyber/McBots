package dev.flovex.mcbots;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.*;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.Material;
import org.bukkit.scheduler.BukkitTask;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class BotManager {
    private final RealPlayersAI plugin;
    private final Map<UUID, BotProfile> bots = new LinkedHashMap<>();
    private final Set<String> usedNames = new HashSet<>();
    private BukkitTask brainTask;
    private List<String> configuredNames;

    public BotManager(RealPlayersAI plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        plugin.reloadConfig();
        if (!new java.io.File(plugin.getDataFolder(), "bots.yml").exists()) plugin.saveResource("bots.yml", false);
        configuredNames = plugin.getConfig().getStringList("names");
        if (configuredNames.isEmpty()) configuredNames = List.of("Kairoz", "xNexify", "Vyntr", "ItsRenz", "KyroFN", "Jaxen", "Noxify", "Zyro", "Renzqt", "Klyro", "Vexon", "Drayx");
    }

    public void start() {
        if (brainTask != null) brainTask.cancel();
        brainTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 10L);
    }

    public int spawn(Player owner, int requested) {
        int max = plugin.getConfig().getInt("bots.max-count", 12);
        int amount = Math.min(requested, Math.max(0, max - bots.size()));
        int spawned = 0;
        for (int i = 0; i < amount; i++) {
            Location location = findSpawn(owner.getLocation());
            String name = nextName();
            if (location == null || name == null) break;
            Zombie entity = location.getWorld().spawn(location, Zombie.class, zombie -> {
                zombie.setAdult();
                zombie.setCustomName(ChatColor.WHITE + name);
                zombie.setCustomNameVisible(true);
                zombie.setPersistent(true);
                zombie.setCanPickupItems(false);
                zombie.setRemoveWhenFarAway(false);
                zombie.setSilent(false);
                zombie.setMaxHealth( plugin.getConfig().getDouble("bots.health", 30.0));
                zombie.setHealth(zombie.getMaxHealth());
                zombie.setTarget(null);
                equip(zombie);
            });
            bots.put(entity.getUniqueId(), new BotProfile(name, entity.getUniqueId(),
                    plugin.getConfig().getString("bots.default-skill", "casual")));
            spawned++;
        }
        return spawned;
    }

    private Location findSpawn(Location center) {
        World world = center.getWorld();
        if (world == null) return null;
        for (int attempt = 0; attempt < 20; attempt++) {
            int dx = ThreadLocalRandom.current().nextInt(-8, 9);
            int dz = ThreadLocalRandom.current().nextInt(-8, 9);
            Location candidate = center.clone().add(dx, 0, dz);
            candidate.setY(world.getHighestBlockYAt(candidate) + 1);
            if (candidate.getBlock().isPassable() && candidate.clone().add(0, 1, 0).getBlock().isPassable()
                    && candidate.getBlock().getLightLevel() >= 0) return candidate;
        }
        return center.clone().add(2, 0, 2);
    }

    private String nextName() {
        List<String> available = configuredNames.stream()
                .filter(n -> n != null && n.matches("[A-Za-z0-9_]{3,16}") && !usedNames.contains(n.toLowerCase(Locale.ROOT)))
                .toList();
        if (available.isEmpty()) return null;
        String name = available.get(ThreadLocalRandom.current().nextInt(available.size()));
        usedNames.add(name.toLowerCase(Locale.ROOT));
        return name;
    }

    private void equip(Zombie zombie) {
        EntityEquipment equipment = zombie.getEquipment();
        if (equipment == null) return;
        equipment.setHelmet(new ItemStack(Material.NETHERITE_HELMET));
        equipment.setChestplate(new ItemStack(Material.NETHERITE_CHESTPLATE));
        equipment.setLeggings(new ItemStack(Material.NETHERITE_LEGGINGS));
        equipment.setBoots(new ItemStack(Material.NETHERITE_BOOTS));
        equipment.setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
        equipment.setHelmetDropChance(0);
        equipment.setChestplateDropChance(0);
        equipment.setLeggingsDropChance(0);
        equipment.setBootsDropChance(0);
        equipment.setItemInMainHandDropChance(0);
    }

    private void tick() {
        double range = plugin.getConfig().getDouble("bots.target-range", 18.0);
        for (Iterator<Map.Entry<UUID, BotProfile>> it = bots.entrySet().iterator(); it.hasNext();) {
            Map.Entry<UUID, BotProfile> entry = it.next();
            Entity raw = Bukkit.getEntity(entry.getKey());
            if (!(raw instanceof Zombie bot) || !bot.isValid() || bot.isDead()) {
                usedNames.remove(entry.getValue().name().toLowerCase(Locale.ROOT));
                it.remove();
                continue;
            }
            if (bot.getWorld().getName().equalsIgnoreCase("world_nether") && !plugin.getConfig().getBoolean("bots.allow-nether", true)) continue;
            Player target = bot.getWorld().getPlayers().stream()
                    .filter(p -> !p.isDead() && !p.getGameMode().equals(GameMode.SPECTATOR))
                    .filter(p -> p.getLocation().distanceSquared(bot.getLocation()) <= range * range)
                    .min(Comparator.comparingDouble(p -> p.getLocation().distanceSquared(bot.getLocation())))
                    .orElse(null);
            if (target != null && plugin.getConfig().getBoolean("combat.attack-nearby-players", true)) {
                bot.setTarget(target);
                chooseWeapon(bot, target);
            } else {
                bot.setTarget(null);
            }
        }
    }

    private void chooseWeapon(Zombie bot, Player target) {
        EntityEquipment equipment = bot.getEquipment();
        if (equipment == null) return;
        String style = plugin.getConfig().getString("combat.default-style", "sword").toLowerCase(Locale.ROOT);
        Material weapon = switch (style) {
            case "axe" -> Material.NETHERITE_AXE;
            case "mace" -> Material.MACE;
            default -> Material.NETHERITE_SWORD;
        };
        if (equipment.getItemInMainHand().getType() != weapon)
            equipment.setItemInMainHand(new ItemStack(weapon));
    }

    public int remove(int amount) {
        int removed = 0;
        Iterator<Map.Entry<UUID, BotProfile>> it = bots.entrySet().iterator();
        while (it.hasNext() && removed < amount) {
            Map.Entry<UUID, BotProfile> entry = it.next();
            Entity entity = Bukkit.getEntity(entry.getKey());
            if (entity != null) entity.remove();
            usedNames.remove(entry.getValue().name().toLowerCase(Locale.ROOT));
            it.remove();
            removed++;
        }
        return removed;
    }

    public int removeAll() {
        int count = bots.size();
        for (UUID id : new ArrayList<>(bots.keySet())) {
            Entity entity = Bukkit.getEntity(id);
            if (entity != null) entity.remove();
        }
        bots.clear();
        usedNames.clear();
        return count;
    }

    public int count() { return bots.size(); }
    public List<String> names() { return bots.values().stream().map(BotProfile::name).toList(); }
    public boolean isBot(Entity entity) { return entity != null && bots.containsKey(entity.getUniqueId()); }

    public Optional<BotProfile> randomBot() {
        if (bots.isEmpty()) return Optional.empty();
        List<BotProfile> profiles = new ArrayList<>(bots.values());
        return Optional.of(profiles.get(ThreadLocalRandom.current().nextInt(profiles.size())));
    }

    public String describe(String name) {
        return bots.values().stream().filter(b -> b.name().equalsIgnoreCase(name)).findFirst()
                .map(b -> ChatColor.AQUA + b.name() + ChatColor.GRAY + " | skill: " + b.skill() + " | entity: server-side NPC")
                .orElse(ChatColor.RED + "Bot not found.");
    }

    public record BotProfile(String name, UUID entityId, String skill) {}
}
