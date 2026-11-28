package dev.flovex.mcbots;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;
import org.geysermc.mcprotocollib.network.ClientSession;
import org.geysermc.mcprotocollib.network.Session;
import org.geysermc.mcprotocollib.network.event.session.SessionAdapter;
import org.geysermc.mcprotocollib.network.event.session.DisconnectedEvent;
import org.geysermc.mcprotocollib.network.factory.ClientNetworkSessionFactory;
import org.geysermc.mcprotocollib.protocol.MinecraftConstants;
import org.geysermc.mcprotocollib.protocol.MinecraftProtocol;
import org.geysermc.mcprotocollib.auth.SessionService;
import org.geysermc.mcprotocollib.protocol.packet.ingame.clientbound.ClientboundLoginPacket;
import org.geysermc.mcprotocollib.protocol.packet.ingame.serverbound.ServerboundChatPacket;

import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ConcurrentHashMap;

public final class BotManager implements Listener {
    private final RealPlayersAI plugin;
    private final Map<String, BotConnection> connections = new ConcurrentHashMap<>();
    private final Map<String, Location> pendingSpawns = new HashMap<>();
    private final Map<String, String> pendingRanks = new HashMap<>();
    private final Map<String, Location> roamTargets = new ConcurrentHashMap<>();
    private final Set<String> usedNames = new HashSet<>();
    private List<String> configuredNames;
    private BukkitTask brainTask;
    private long tick;

    public BotManager(RealPlayersAI plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        configuredNames = plugin.getConfig().getStringList("names");
        if (configuredNames.isEmpty()) configuredNames = List.of("Kairoz", "xNexify", "Vyntr", "ItsRenz", "KyroFN", "Jaxen", "Noxify", "Zyro");
    }

    public void start() {
        if (brainTask != null) brainTask.cancel();
        brainTask = Bukkit.getScheduler().runTaskTimer(plugin, this::tickBotsSafely, 40L, 2L);
    }

    public int spawn(Player owner, int requested) {
        return owner == null ? 0 : spawn(owner.getWorld(), requested);
    }

    public int spawn(World world, int requested) {
        return spawnWithRank(world, requested, plugin.getConfig().getString("bots.default-rank", "default"));
    }

    public int spawnRank(Player owner, String rank, int requested) {
        if (owner == null || rank == null || !rank.matches("[A-Za-z0-9_+-]{1,32}")) return 0;
        return spawnWithRank(owner.getWorld(), requested, rank);
    }

    private int spawnWithRank(World world, int requested, String rank) {
        if (Bukkit.getOnlineMode() || world == null) return 0;
        String bridge = plugin.requiredProtocolBridge();
        if (bridge != null && Bukkit.getPluginManager().getPlugin(bridge) == null) {
            plugin.getLogger().severe("Bot connections require " + bridge + " for server version "
                    + Bukkit.getMinecraftVersion() + " because McBots uses the 1.21.11 client protocol.");
            return 0;
        }
        int max = Math.max(1, plugin.getConfig().getInt("bots.max-count", 40));
        int amount = Math.min(requested, Math.max(0, max - connections.size()));
        int started = 0;
        for (int i = 0; i < amount; i++) {
            String name = nextName();
            if (name == null) break;
            Location spawn = findSpawn(world);
            if (spawn == null) break;
            connect(name, spawn, rank);
            started++;
        }
        return started;
    }

    public Map<String, Integer> configuredRankCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        var section = plugin.getConfig().getConfigurationSection("rank-bots");
        if (section == null) return counts;
        for (String rank : section.getKeys(false)) {
            int count = Math.max(0, section.getInt(rank, 0));
            if (rank.matches("[A-Za-z0-9_+-]{1,32}") && count > 0) counts.put(rank, count);
        }
        return counts;
    }

    public int spawnConfigured(Player owner) {
        int total = 0;
        for (Map.Entry<String, Integer> entry : configuredRankCounts().entrySet()) {
            int remaining = Math.max(0, plugin.getConfig().getInt("bots.max-count", 40) - connections.size());
            if (remaining == 0) break;
            total += spawnRank(owner, entry.getKey(), Math.min(entry.getValue(), remaining));
        }
        return total;
    }

    public List<String> configuredRanks() {
        var section = plugin.getConfig().getConfigurationSection("rank-bots");
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    public String rankSummary() {
        Map<String, Integer> configured = configuredRankCounts();
        if (configured.isEmpty()) return "No positive rank-bots quotas configured.";
        List<String> lines = new ArrayList<>();
        configured.forEach((rank, amount) -> lines.add(rank + "=" + amount));
        return "Configured bot rank quotas: " + String.join(", ", lines);
    }

    private void connect(String name, Location spawn, String rank) {
        String host = plugin.getConfig().getString("connection.host", "127.0.0.1");
        int configuredPort = plugin.getConfig().getInt("connection.port", 0);
        int port = configuredPort > 0 ? configuredPort : Bukkit.getPort();
        if (host == null || host.isBlank() || port < 1 || port > 65535) {
            plugin.getLogger().severe("Invalid connection.host/connection.port configuration.");
            usedNames.remove(name.toLowerCase(Locale.ROOT));
            return;
        }

        pendingSpawns.put(key(name), spawn.clone());
        pendingRanks.put(key(name), rank);
        try {
            MinecraftProtocol protocol = new MinecraftProtocol(name);
            ClientSession session = ClientNetworkSessionFactory.factory()
                    .setRemoteSocketAddress(new InetSocketAddress(host, port))
                    .setProtocol(protocol)
                    .create();
            session.setFlag(MinecraftConstants.SESSION_SERVICE_KEY, new SessionService());
            BotConnection connection = new BotConnection(name, session, rank);
            connections.put(key(name), connection);
            session.addListener(new SessionAdapter() {
                @Override
                public void packetReceived(Session ignored, org.geysermc.mcprotocollib.network.packet.Packet packet) {
                    if (packet instanceof ClientboundLoginPacket) {
                        plugin.getLogger().info("Bot client logged in: " + name);
                    }
                }

                @Override
                public void disconnected(DisconnectedEvent event) {
                    if (!plugin.isEnabled()) return;
                    try {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!plugin.isEnabled()) return;
                            connections.remove(key(name));
                            pendingSpawns.remove(key(name));
                            pendingRanks.remove(key(name));
                            usedNames.remove(key(name));
                            plugin.getLogger().info("Bot client disconnected: " + name);
                        });
                    } catch (IllegalPluginAccessException ignored) {
                        // Server shutdown raced the network disconnect; shutdown cleanup owns the state.
                    }
                }
            });
            session.connect();
        } catch (Exception exception) {
            connections.remove(key(name));
            pendingSpawns.remove(key(name));
            pendingRanks.remove(key(name));
            usedNames.remove(key(name));
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not connect bot " + name, exception);
        }
    }

    @EventHandler
    public void onBotPreLogin(AsyncPlayerPreLoginEvent event) {
        if (!configuredNames.stream().anyMatch(name -> name.equalsIgnoreCase(event.getName()))) return;
        String path = "skins." + event.getName();
        String texture = plugin.getConfig().getString(path + ".texture", "");
        if (texture == null || texture.isBlank()) return;
        String signature = plugin.getConfig().getString(path + ".signature", "");
        PlayerProfile profile = event.getPlayerProfile();
        if (signature == null || signature.isBlank()) {
            profile.setProperty(new ProfileProperty("textures", texture));
        } else {
            profile.setProperty(new ProfileProperty("textures", texture, signature));
        }
        event.setPlayerProfile(profile);
    }

    @EventHandler
    public void onBotJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        String key = key(player.getName());
        if (!connections.containsKey(key)) return;
        Location spawn = pendingSpawns.remove(key);
        String rank = pendingRanks.get(key);
        if (rank != null) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> assignLuckPermsGroup(player, rank), 2L);
        }
        if (spawn != null) {
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (!plugin.isEnabled() || !player.isOnline()) return;
                player.teleportAsync(spawn).whenComplete((success, failure) -> {
                    if (failure != null) {
                        plugin.getLogger().fine("Initial bot teleport failed for " + player.getName() + ": " + failure.getMessage());
                        return;
                    }
                    if (!Boolean.TRUE.equals(success) || !plugin.isEnabled()) return;
                    try {
                        Bukkit.getScheduler().runTask(plugin, () -> {
                            if (!plugin.isEnabled() || !player.isOnline()) return;
                            try {
                                player.setGameMode(GameMode.SURVIVAL);
                                equip(player);
                            } catch (Exception | LinkageError taskFailure) {
                                plugin.getLogger().log(java.util.logging.Level.WARNING,
                                        "Could not finish bot setup for " + player.getName(), taskFailure);
                            }
                        });
                    } catch (IllegalPluginAccessException ignored) {
                        // Plugin shutdown raced teleport completion.
                    }
                });
            }, 2L);
        }
    }

    @EventHandler
    public void onBotQuit(PlayerQuitEvent event) {
        String key = key(event.getPlayer().getName());
        if (!connections.containsKey(key)) return;
        pendingSpawns.remove(key);
        pendingRanks.remove(key);
    }

    private void assignLuckPermsGroup(Player player, String rank) {
        if (!player.isOnline()) return;
        if (!rank.matches("[A-Za-z0-9_+-]{1,32}")) return;
        if (Bukkit.getPluginManager().getPlugin("LuckPerms") == null) {
            plugin.getLogger().warning("LuckPerms is not installed; bot " + player.getName() + " will remain in the default group.");
            return;
        }
        boolean success = Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "lp user " + player.getName() + " parent set " + rank);
        if (!success) plugin.getLogger().warning("LuckPerms did not accept group assignment for " + player.getName() + " -> " + rank);
    }

    private void equip(Player player) {
        if (!plugin.getConfig().getBoolean("bots.equip-default-gear", true)) return;
        player.getInventory().clear();
        player.getInventory().setHelmet(new ItemStack(Material.NETHERITE_HELMET));
        player.getInventory().setChestplate(new ItemStack(Material.NETHERITE_CHESTPLATE));
        player.getInventory().setLeggings(new ItemStack(Material.NETHERITE_LEGGINGS));
        player.getInventory().setBoots(new ItemStack(Material.NETHERITE_BOOTS));
        player.getInventory().setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
    }

    private void tickBotsSafely() {
        try {
            tickBots();
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "McBots brain tick failed; the next tick will retry.", failure);
        }
    }

    private void tickBots() {
        tick += 2;
        double range = Math.max(4.0, plugin.getConfig().getDouble("combat.target-range", 20.0));
        for (String name : new ArrayList<>(connections.keySet())) {
            try {
                BotConnection connection = connections.get(name);
                if (connection == null) continue;
                Player bot = Bukkit.getPlayerExact(connection.name());
                if (bot == null || !bot.isOnline() || bot.isDead() || bot.getGameMode() == GameMode.SPECTATOR) continue;

                Player target = null;
                if (plugin.getConfig().getBoolean("combat.enabled", true)) {
                    target = bot.getWorld().getPlayers().stream()
                            .filter(player -> !isBot(player) && player.isOnline() && !player.isDead()
                                    && player.getGameMode() != GameMode.SPECTATOR)
                            .filter(player -> player.getLocation().distanceSquared(bot.getLocation()) <= range * range)
                            .min(Comparator.comparingDouble(player -> player.getLocation().distanceSquared(bot.getLocation())))
                            .orElse(null);
                }

                if (target != null) {
                    roamTargets.remove(name);
                    double distanceSquared = bot.getLocation().distanceSquared(target.getLocation());
                    if (distanceSquared > 3.2 * 3.2) {
                        moveToward(bot, target.getLocation(), distanceSquared > 7.0 * 7.0 ? 0.20 : 0.14);
                    } else {
                        bot.setSprinting(false);
                        if (tick % 20 == 0) {
                            bot.getInventory().setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
                            bot.swingMainHand();
                            bot.attack(target);
                        }
                    }
                    continue;
                }

                if (!plugin.getConfig().getBoolean("behavior.roam", true)) {
                    bot.setSprinting(false);
                    continue;
                }

                Location destination = roamTargets.get(name);
                if (destination == null || destination.getWorld() != bot.getWorld()
                        || destination.distanceSquared(bot.getLocation()) < 2.25 || tick % 240 == 0) {
                    destination = chooseRoamDestination(bot.getLocation());
                    if (destination == null) {
                        roamTargets.remove(name);
                        continue;
                    }
                    roamTargets.put(name, destination);
                }
                moveToward(bot, destination, 0.12);
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Skipping failed AI update for bot " + name + "; other bots will continue.", failure);
            }
        }
    }

    private Location chooseRoamDestination(Location current) {
        World world = current.getWorld();
        if (world == null) return null;
        for (int attempt = 0; attempt < 12; attempt++) {
            int dx = ThreadLocalRandom.current().nextInt(-12, 13);
            int dz = ThreadLocalRandom.current().nextInt(-12, 13);
            if (dx == 0 && dz == 0) continue;
            Location destination = current.clone().add(dx, 0, dz);
            destination.setY(world.getHighestBlockYAt(destination) + 1);
            if (destination.getBlock().isPassable()
                    && destination.clone().add(0, 1, 0).getBlock().isPassable()
                    && destination.clone().subtract(0, 1, 0).getBlock().getType().isSolid()) {
                return destination;
            }
        }
        return null;
    }

    private void moveToward(Player bot, Location destination, double speed) {
        if (destination.getWorld() != bot.getWorld()) return;
        Location current = bot.getLocation();
        double dx = destination.getX() - current.getX();
        double dz = destination.getZ() - current.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < 0.35) return;

        double step = Math.min(speed, distance);
        double nextX = current.getX() + (dx / distance) * step;
        double nextZ = current.getZ() + (dz / distance) * step;
        World world = bot.getWorld();
        int groundY = world.getHighestBlockYAt((int) Math.floor(nextX), (int) Math.floor(nextZ));
        double nextY = groundY + 1.0;
        if (Math.abs(nextY - current.getY()) > 1.25) {
            roamTargets.remove(key(bot.getName()));
            return;
        }

        Location next = new Location(world, nextX, nextY, nextZ);
        if (!next.getBlock().isPassable() || !next.clone().add(0, 1, 0).getBlock().isPassable()
                || !next.clone().subtract(0, 1, 0).getBlock().getType().isSolid()) {
            roamTargets.remove(key(bot.getName()));
            return;
        }

        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        next.setYaw(yaw);
        next.setPitch(0.0F);
        bot.setSprinting(speed >= 0.18);
        // These clients do not send movement-input packets. Server-side velocity is
        // therefore overwritten by client position updates; teleport small steps instead.
        bot.teleport(next);
    }

    private Location findSpawn(World world) {
        if (world == null) return null;
        Location center = world.getSpawnLocation();
        int radius = Math.max(64, plugin.getConfig().getInt("spawn.random-radius", 1500));
        for (int attempt = 0; attempt < 48; attempt++) {
            int x = center.getBlockX() + ThreadLocalRandom.current().nextInt(-radius, radius + 1);
            int z = center.getBlockZ() + ThreadLocalRandom.current().nextInt(-radius, radius + 1);
            int y = world.getHighestBlockYAt(x, z);
            Location candidate = new Location(world, x + 0.5, y + 1.0, z + 0.5);
            if (candidate.getBlock().isPassable()
                    && candidate.clone().add(0, 1, 0).getBlock().isPassable()
                    && candidate.clone().subtract(0, 1, 0).getBlock().getType().isSolid()) {
                return candidate;
            }
        }
        plugin.getLogger().warning("Could not find a safe random spawn location in world " + world.getName()
                + "; using the world's spawn point.");
        return center.add(0.5, 1.0, 0.5);
    }

    private String nextName() {
        return configuredNames.stream()
                .filter(n -> n != null && n.matches("[A-Za-z0-9_]{3,16}") && !usedNames.contains(key(n)))
                .findFirst().map(n -> {
                    usedNames.add(key(n));
                    return n;
                }).orElse(null);
    }

    public boolean isConnected(String name) {
        BotConnection connection = connections.get(key(name));
        Player player = Bukkit.getPlayerExact(name);
        return connection != null && connection.session().isConnected() && player != null && player.isOnline();
    }

    public boolean sendChat(String name, String message) {
        if (message == null || message.isBlank() || !isConnected(name)) return false;
        Player player = Bukkit.getPlayerExact(name);
        if (player == null) return false;
        String safe = message.length() > 256 ? message.substring(0, 256) : message;
        try {
            // Use Bukkit's player chat pipeline so Paper dispatches the message as this
            // logged-in player, rather than relying on an unsigned protocol chat packet.
            player.chat(safe);
            return true;
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "Could not send chat as bot " + name, failure);
            return false;
        }
    }


    public int moveHere(Player owner) {
        if (owner == null || !owner.isOnline()) return 0;
        Location destination = owner.getLocation().clone();
        int moved = 0;
        for (BotConnection connection : new ArrayList<>(connections.values())) {
            Player bot = Bukkit.getPlayerExact(connection.name());
            if (bot == null || !bot.isOnline()) continue;
            try {
                if (bot.teleport(destination.clone())) moved++;
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Could not teleport bot " + bot.getName() + " to the administrator.", failure);
            }
        }
        return moved;
    }

    public int remove(int amount) {
        int removed = 0;
        for (String name : new ArrayList<>(connections.keySet())) {
            if (removed >= amount) break;
            disconnect(name);
            removed++;
        }
        return removed;
    }

    private void disconnect(String key) {
        BotConnection connection = connections.remove(key);
        pendingSpawns.remove(key);
        pendingRanks.remove(key);
        if (connection != null) {
            Player player = Bukkit.getPlayerExact(connection.name());
            try {
                if (player != null && player.isOnline()) player.kick(Component.text("Bot removed by server administrator."));
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not remove Bukkit player for bot " + connection.name(), failure);
            }
            try {
                connection.session().disconnect(Component.text("Bot removed by server administrator."));
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not close protocol session for bot " + connection.name(), failure);
            }
        }
        usedNames.remove(key);
    }

    public int removeAll() {
        int count = connections.size();
        for (String key : new ArrayList<>(connections.keySet())) {
            try { disconnect(key); }
            catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Failed to clean up bot " + key, failure);
            }
        }
        return count;
    }

    public void shutdown() {
        if (brainTask != null) brainTask.cancel();
        removeAll();
    }

    public boolean isBot(Player player) { return player != null && connections.containsKey(key(player.getName())); }
    public int count() { return (int) connections.values().stream().filter(c -> c.session().isConnected()).count(); }
    public List<String> names() { return connections.values().stream().map(BotConnection::name).toList(); }
    public String rankOf(String name) { BotConnection c = connections.get(key(name)); return c == null ? "unknown" : c.rank(); }

    public Optional<String> randomBotName() {
        List<String> names = new ArrayList<>(connections.values().stream().map(BotConnection::name).toList());
        return names.isEmpty() ? Optional.empty() : Optional.of(names.get(ThreadLocalRandom.current().nextInt(names.size())));
    }

    public String describe(String name) {
        BotConnection connection = connections.get(key(name));
        if (connection == null) return "Bot not found.";
        Player player = Bukkit.getPlayerExact(connection.name());
        return "Bot " + connection.name() + " | rank: " + connection.rank() + " | connection: " + (connection.session().isConnected() ? "connected" : "connecting")
                + " | player entity: " + (player == null ? "not joined" : "online");
    }

    private String key(String name) { return name.toLowerCase(Locale.ROOT); }

    private record BotConnection(String name, ClientSession session, String rank) {}
}
