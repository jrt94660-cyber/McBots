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
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.util.Vector;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.group.Group;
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
import java.io.File;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.Deque;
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
    private final Map<String, Location> pendingSpawns = new ConcurrentHashMap<>();
    private final Map<String, String> pendingRanks = new ConcurrentHashMap<>();
    private final Map<String, Location> roamTargets = new ConcurrentHashMap<>();
    private final Map<String, Location> roamCenters = new ConcurrentHashMap<>();
    private final Deque<SpawnRequest> spawnQueue = new ConcurrentLinkedDeque<>();
    private final Deque<RankAssignment> rankQueue = new ConcurrentLinkedDeque<>();
    private final Set<String> usedNames = ConcurrentHashMap.newKeySet();
    private volatile List<String> configuredNames;
    private SchedulerAdapter.TaskHandle brainTask;
    private SchedulerAdapter.TaskHandle spawnTask;
    private SchedulerAdapter.TaskHandle rankTask;
    private final AtomicBoolean spawnChunkLoadInFlight = new AtomicBoolean(false);
    private long tick;

    public BotManager(RealPlayersAI plugin) {
        this.plugin = plugin;
        reload();
    }

    public void reload() {
        File namesFile = new File(plugin.getDataFolder(), "names.yml");
        YamlConfiguration namesConfig = YamlConfiguration.loadConfiguration(namesFile);
        configuredNames = new ArrayList<>(new java.util.LinkedHashSet<>(
                namesConfig.getStringList("names").stream()
                        .filter(n -> n != null && n.matches("[A-Za-z0-9_]{3,16}"))
                        .toList()));
        if (configuredNames.isEmpty()) {
            plugin.getLogger().warning("names.yml contains no valid usernames. No bots can be spawned.");
        } else {
            plugin.getLogger().info("Loaded " + configuredNames.size() + " bot usernames from names.yml.");
        }
    }

    public void start() {
        if (brainTask != null) brainTask.cancel();
        if (spawnTask != null) spawnTask.cancel();
        if (rankTask != null) rankTask.cancel();
        brainTask = SchedulerAdapter.repeatGlobal(plugin, this::tickBotsSafely, 40L, 2L);
        // Chunk access is handed to the scheduler for the region that owns it.
        spawnTask = SchedulerAdapter.repeatGlobal(plugin, this::processSpawnQueue, 1L, 2L);
        // LuckPerms command execution is serialized on the global scheduler.
        rankTask = SchedulerAdapter.repeatGlobal(plugin, this::processRankQueue, 10L, 10L);
    }

    public int spawn(Player owner, int requested) {
        return owner == null ? 0 : spawn(owner.getWorld(), requested);
    }

    public int spawn(World world, int requested) {
        return spawnWithRank(world, requested, defaultLuckPermsGroup());
    }

    public int spawnRank(Player owner, String rank, int requested) {
        return owner == null ? 0 : spawnRank(owner.getWorld(), rank, requested);
    }

    public int spawnRank(World world, String rank, int requested) {
        if (rank == null || !isValidGroupName(rank)) return 0;
        return spawnWithRank(world, requested, rank);
    }

    private int spawnWithRank(World world, int requested, String rank) {
        if (!plugin.areBotConnectionsEnabled() || Bukkit.getOnlineMode() || world == null || rank == null
                || !isValidGroupName(rank)) return 0;
        String bridge = plugin.requiredProtocolBridge();
        if (bridge != null && Bukkit.getPluginManager().getPlugin(bridge) == null) {
            plugin.getLogger().severe("Bot connections require " + bridge + " for server version "
                    + Bukkit.getBukkitVersion() + " because McBots uses the 1.21.11 client protocol.");
            return 0;
        }
        int max = Math.max(1, plugin.getConfig().getInt("bots.max-count", 40));
        int alreadyReserved = connections.size() + spawnQueue.size();
        int amount = Math.min(requested, Math.max(0, max - alreadyReserved));
        int queued = 0;
        for (int i = 0; i < amount; i++) {
            String name = nextName();
            if (name == null) break;
            spawnQueue.addLast(new SpawnRequest(name, world, rank));
            queued++;
        }
        return queued;
    }

    private void processSpawnQueue() {
        if (!plugin.isEnabled() || spawnChunkLoadInFlight.get() || spawnQueue.isEmpty()) return;
        SpawnRequest request = spawnQueue.peekFirst();
        if (request == null) return;
        if (Bukkit.getWorld(request.world().getUID()) == null) {
            dropSpawnRequest(request, "world is no longer loaded");
            return;
        }

        Location center = request.world().getSpawnLocation();
        int radius = Math.max(64, plugin.getConfig().getInt("spawn.random-radius", 1500));
        int x = center.getBlockX() + ThreadLocalRandom.current().nextInt(-radius, radius + 1);
        int z = center.getBlockZ() + ThreadLocalRandom.current().nextInt(-radius, radius + 1);
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        if (!spawnChunkLoadInFlight.compareAndSet(false, true)) return;

        try {
            SchedulerAdapter.runRegion(plugin, request.world(), chunkX, chunkZ, () -> {
                try {
                    if (!plugin.isEnabled() || spawnQueue.peekFirst() != request) return;
                    // This is deliberately synchronous inside the owning region. It is
                    // safe on Folia and falls back to the server thread on Spigot.
                    org.bukkit.Chunk chunk = request.world().getChunkAt(chunkX, chunkZ);
                    Location safe = findSafeLocation(request.world(), chunk, x, z);
                    if (safe != null) {
                        spawnQueue.remove(request);
                        connect(request.name(), safe, request.rank());
                        return;
                    }
                    request.incrementAttempts();
                    if (request.attempts() >= 48) {
                        dropSpawnRequest(request, "could not find a safe location at least "
                                + minimumSpawnDistance() + " blocks from every other bot");
                    }
                } catch (Exception | LinkageError failure) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "Could not validate spawn chunk for bot " + request.name(), failure);
                    request.incrementAttempts();
                    if (request.attempts() >= 48) {
                        dropSpawnRequest(request, "could not find a safe location at least "
                                + minimumSpawnDistance() + " blocks from every other bot");
                    }
                } finally {
                    spawnChunkLoadInFlight.set(false);
                }
            });
        } catch (Exception | LinkageError failure) {
            spawnChunkLoadInFlight.set(false);
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "Could not schedule spawn chunk for bot " + request.name(), failure);
            request.incrementAttempts();
            if (request.attempts() >= 48) {
                dropSpawnRequest(request, "could not find a safe location at least "
                        + minimumSpawnDistance() + " blocks from every other bot");
            }
        }
    }

    private Location findSafeLocation(World world, org.bukkit.Chunk chunk, int x, int z) {
        if (world == null || chunk == null || chunk.getWorld() != world) return null;
        int y = world.getHighestBlockYAt(x, z);
        if (y < world.getMinHeight() || y + 2 >= world.getMaxHeight()) return null;
        int localX = x & 15;
        int localZ = z & 15;
        org.bukkit.block.Block floor = chunk.getBlock(localX, y, localZ);
        org.bukkit.block.Block feet = chunk.getBlock(localX, y + 1, localZ);
        org.bukkit.block.Block head = chunk.getBlock(localX, y + 2, localZ);
        if (!floor.getType().isSolid() || !feet.isPassable() || !head.isPassable()) return null;
        Location candidate = new Location(world, x + 0.5, y + 1.0, z + 0.5);
        return isSpawnLocationSeparated(candidate) ? candidate : null;
    }

    private double minimumSpawnDistance() {
        return Math.max(0.0, plugin.getConfig().getDouble("spawn.minimum-distance", 200.0));
    }

    private boolean isSpawnLocationSeparated(Location candidate) {
        double minimum = minimumSpawnDistance();
        double minimumSquared = minimum * minimum;
        World world = candidate.getWorld();
        if (world == null) return false;

        // Include locations reserved for bots that have connected but have not
        // completed their initial teleport yet.
        for (Location reserved : pendingSpawns.values()) {
            if (reserved.getWorld() == world && horizontalDistanceSquared(candidate, reserved) < minimumSquared) {
                return false;
            }
        }

        // Remembered spawn centres avoid reading entities owned by other Folia regions.
        for (Location reserved : roamCenters.values()) {
            if (reserved.getWorld() == world && horizontalDistanceSquared(candidate, reserved) < minimumSquared) {
                return false;
            }
        }
        return true;
    }

    private double horizontalDistanceSquared(Location first, Location second) {
        double dx = first.getX() - second.getX();
        double dz = first.getZ() - second.getZ();
        return dx * dx + dz * dz;
    }

    private void dropSpawnRequest(SpawnRequest request, String reason) {
        if (spawnQueue.peekFirst() == request) spawnQueue.removeFirst();
        usedNames.remove(key(request.name()));
        plugin.getLogger().warning("Skipped bot " + request.name() + ": " + reason + ".");
    }

    private void processRankQueue() {
        if (!plugin.isEnabled() || rankQueue.isEmpty()) return;
        RankAssignment assignment = rankQueue.pollFirst();
        if (assignment == null) return;
        if (connections.containsKey(key(assignment.playerName()))) {
            assignLuckPermsGroup(assignment.playerName(), assignment.rank());
        }
    }

    public Map<String, Integer> configuredRankCounts() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        var section = plugin.getConfig().getConfigurationSection("rank-bots");
        if (section == null) return counts;
        for (String rank : section.getKeys(false)) {
            int count = Math.max(0, section.getInt(rank, 0));
            if (isValidGroupName(rank) && count > 0) counts.put(rank, count);
        }
        return counts;
    }

    /** Rebuild rank quotas from currently loaded LuckPerms groups. */
    public int syncLuckPermsGroups() {
        if (Bukkit.getPluginManager().getPlugin("LuckPerms") == null) {
            plugin.getLogger().warning("LuckPerms is not installed; rank auto-generation is unavailable.");
            return 0;
        }
        try {
            LuckPerms luckPerms = LuckPermsProvider.get();
            Map<String, Integer> previous = new LinkedHashMap<>();
            var oldSection = plugin.getConfig().getConfigurationSection("rank-bots");
            if (oldSection != null) {
                for (String name : oldSection.getKeys(false)) previous.put(name, Math.max(0, oldSection.getInt(name, 0)));
            }
            List<String> groupNames = luckPerms.getGroupManager().getLoadedGroups().stream()
                    .map(Group::getName).filter(BotManager::isValidGroupName)
                    .sorted(String.CASE_INSENSITIVE_ORDER).toList();
            plugin.getConfig().set("rank-bots", null);
            var generated = plugin.getConfig().createSection("rank-bots");
            for (String groupName : groupNames) generated.set(groupName, previous.getOrDefault(groupName, 0));
            plugin.saveConfig();
            plugin.getLogger().info("Generated " + groupNames.size() + " rank entries from LuckPerms groups.");
            return groupNames.size();
        } catch (IllegalStateException | LinkageError failure) {
            plugin.getLogger().warning("Could not read LuckPerms groups: " + failure.getMessage());
            return 0;
        }
    }

    private String defaultLuckPermsGroup() {
        if (Bukkit.getPluginManager().getPlugin("LuckPerms") != null) {
            try {
                LuckPerms luckPerms = LuckPermsProvider.get();
                Group defaultGroup = luckPerms.getGroupManager().getGroup("default");
                if (defaultGroup != null) return defaultGroup.getName();
                return luckPerms.getGroupManager().getLoadedGroups().stream()
                        .map(Group::getName).filter(BotManager::isValidGroupName)
                        .sorted(String.CASE_INSENSITIVE_ORDER).findFirst().orElse("default");
            } catch (IllegalStateException | LinkageError ignored) {
                // Use LuckPerms' conventional default group name.
            }
        }
        return "default";
    }

    private static boolean isValidGroupName(String name) {
        return name != null && name.matches("[A-Za-z0-9_.+-]{1,64}");
    }

    public int spawnConfigured(Player owner) {
        return owner == null ? 0 : spawnConfigured(owner.getWorld());
    }

    public int spawnConfigured(World world) {
        if (world == null) return 0;
        int total = 0;
        for (Map.Entry<String, Integer> entry : configuredRankCounts().entrySet()) {
            int remaining = Math.max(0, plugin.getConfig().getInt("bots.max-count", 40)
                    - connections.size() - spawnQueue.size());
            if (remaining == 0) break;
            total += spawnRank(world, entry.getKey(), Math.min(entry.getValue(), remaining));
        }
        return total;
    }

    public List<String> configuredRanks() {
        var section = plugin.getConfig().getConfigurationSection("rank-bots");
        return section == null ? List.of() : new ArrayList<>(section.getKeys(false));
    }

    public String rankSummary() {
        var section = plugin.getConfig().getConfigurationSection("rank-bots");
        if (section == null || section.getKeys(false).isEmpty()) return "No LuckPerms groups were generated. Check that LuckPerms is installed, then run /bot syncranks.";
        List<String> lines = new ArrayList<>();
        section.getKeys(false).stream().filter(BotManager::isValidGroupName)
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .forEach(rank -> lines.add(rank + "=" + Math.max(0, section.getInt(rank, 0))));
        return "LuckPerms groups (" + lines.size() + "): " + String.join(", ", lines);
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
            java.util.concurrent.atomic.AtomicBoolean loggedIn = new java.util.concurrent.atomic.AtomicBoolean(false);
            connections.put(key(name), connection);
            plugin.getLogger().info("Connecting bot " + name + " to " + host + ":" + port
                    + " using the 1.21.11 client protocol.");
            session.addListener(new SessionAdapter() {
                @Override
                public void packetReceived(Session ignored, org.geysermc.mcprotocollib.network.packet.Packet packet) {
                    if (packet instanceof ClientboundLoginPacket && loggedIn.compareAndSet(false, true)) {
                        plugin.getLogger().info("Bot client logged in: " + name);
                    }
                }

                @Override
                public void disconnected(DisconnectedEvent event) {
                    if (!plugin.isEnabled()) return;
                    try {
                        SchedulerAdapter.runGlobal(plugin, () -> {
                            if (!plugin.isEnabled()) return;
                            connections.remove(key(name));
                            pendingSpawns.remove(key(name));
                            pendingRanks.remove(key(name));
                            usedNames.remove(key(name));
                            if (!loggedIn.get()) {
                                plugin.getLogger().warning("Bot " + name
                                        + " disconnected before login completed. Protocol/server response: " + event);
                            } else {
                                plugin.getLogger().info("Bot client disconnected: " + name);
                            }
                        });
                    } catch (IllegalPluginAccessException ignored) {
                        // Server shutdown raced the network disconnect; shutdown cleanup owns the state.
                    }
                }
            });
            session.connect();
        } catch (Exception | LinkageError exception) {
            connections.remove(key(name));
            pendingSpawns.remove(key(name));
            pendingRanks.remove(key(name));
            usedNames.remove(key(name));
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Could not connect bot " + name
                    + " to " + host + ":" + port + ". Check the protocol bridge and server connection.", exception);
        }
    }

    @EventHandler
    public void onBotPreLogin(AsyncPlayerPreLoginEvent event) {
        if (!configuredNames.stream().anyMatch(name -> name.equalsIgnoreCase(event.getName()))) return;
        String path = "skins." + event.getName();
        String texture = plugin.getConfig().getString(path + ".texture", "");
        if (texture == null || texture.isBlank()) return;
        String signature = plugin.getConfig().getString(path + ".signature", "");
        // Skin profile APIs differ between server implementations. Resolve them
        // reflectively so the Spigot build has no Paper-only class references.
        try {
            Object profile = event.getClass().getMethod("getPlayerProfile").invoke(event);
            if (profile == null) return;
            Class<?> propertyType;
            try {
                propertyType = Class.forName("com.destroystokyo.paper.profile.ProfileProperty");
            } catch (ClassNotFoundException ignored) {
                propertyType = Class.forName("org.bukkit.profile.ProfileProperty");
            }
            Object property;
            if (signature == null || signature.isBlank()) {
                property = propertyType.getConstructor(String.class, String.class).newInstance("textures", texture);
            } else {
                property = propertyType.getConstructor(String.class, String.class, String.class)
                        .newInstance("textures", texture, signature);
            }
            for (java.lang.reflect.Method method : profile.getClass().getMethods()) {
                if (method.getName().equals("setProperty") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isAssignableFrom(propertyType)) {
                    method.invoke(profile, property);
                    break;
                }
            }
            for (java.lang.reflect.Method method : event.getClass().getMethods()) {
                if (method.getName().equals("setPlayerProfile") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0].isInstance(profile)) {
                    method.invoke(event, profile);
                    break;
                }
            }
        } catch (ReflectiveOperationException | LinkageError failure) {
            plugin.getLogger().fine("Skin profile injection is unavailable on this server implementation: "
                    + failure.getMessage());
        }
    }

    @EventHandler
    public void onBotJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        String key = key(player.getName());
        if (!connections.containsKey(key)) return;
        Location spawn = pendingSpawns.get(key);
        String rank = pendingRanks.get(key);
        if (rank != null) rankQueue.addLast(new RankAssignment(player.getName(), rank));
        if (spawn == null) return;

        roamCenters.put(key, spawn.clone());
        SchedulerAdapter.laterEntity(plugin, player, () -> {
            if (!plugin.isEnabled() || !player.isOnline()) return;
            SchedulerAdapter.teleport(player, spawn.clone()).whenComplete((success, failure) -> {
                if (failure != null || !Boolean.TRUE.equals(success) || !plugin.isEnabled()) {
                    if (failure != null) plugin.getLogger().fine("Initial bot teleport failed for "
                            + player.getName() + ": " + failure.getMessage());
                    return;
                }
                SchedulerAdapter.runEntity(plugin, player, () -> {
                    if (!plugin.isEnabled() || !player.isOnline()) return;
                    pendingSpawns.remove(key);
                    try {
                        player.setGameMode(GameMode.SURVIVAL);
                        equip(player);
                    } catch (Exception | LinkageError taskFailure) {
                        plugin.getLogger().log(java.util.logging.Level.WARNING,
                                "Could not finish bot setup for " + player.getName(), taskFailure);
                    }
                });
            });
        }, 2L);
    }

    @EventHandler
    public void onBotQuit(PlayerQuitEvent event) {
        String key = key(event.getPlayer().getName());
        if (!connections.containsKey(key)) return;
        pendingSpawns.remove(key);
        pendingRanks.remove(key);
        roamTargets.remove(key);
        roamCenters.remove(key);
    }

    private void assignLuckPermsGroup(String playerName, String rank) {
        if (!plugin.isEnabled() || !isValidGroupName(rank)) return;
        if (Bukkit.getPluginManager().getPlugin("LuckPerms") == null) {
            plugin.getLogger().warning("LuckPerms is not installed; bot " + playerName + " will remain in the default group.");
            return;
        }
        boolean success = Bukkit.dispatchCommand(Bukkit.getConsoleSender(),
                "lp user " + playerName + " parent set \"" + rank + "\"");
        if (!success) plugin.getLogger().warning("LuckPerms did not accept group assignment for "
                + playerName + " -> " + rank);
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
        tick += 2L;
        long currentTick = tick;
        double range = Math.max(1.0, plugin.getConfig().getDouble("combat.target-range", 6.0));
        for (String name : new ArrayList<>(connections.keySet())) {
            BotConnection connection = connections.get(name);
            if (connection == null) continue;
            Player bot = Bukkit.getPlayerExact(connection.name());
            if (bot == null) continue;
            try {
                SchedulerAdapter.runEntity(plugin, bot, () -> tickBot(name, bot, currentTick, range));
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Could not schedule AI update for bot " + name, failure);
            }
        }
    }

    /** Runs only on the region currently owning this bot entity. */
    private void tickBot(String name, Player bot, long currentTick, double range) {
        try {
            if (!plugin.isEnabled() || !bot.isOnline() || bot.isDead()
                    || bot.getGameMode() == GameMode.SPECTATOR) return;

            Player target = null;
            if (plugin.getConfig().getBoolean("combat.enabled", true)) {
                target = bot.getNearbyEntities(range, range, range).stream()
                        .filter(Player.class::isInstance)
                        .map(Player.class::cast)
                        .filter(player -> SchedulerAdapter.isOwnedByCurrentRegion(player))
                        .filter(player -> !isBot(player) && player.isOnline() && !player.isDead()
                                && player.getGameMode() != GameMode.SPECTATOR)
                        .filter(player -> player.getWorld() == bot.getWorld())
                        .filter(player -> player.getLocation().distanceSquared(bot.getLocation()) <= range * range)
                        .filter(bot::hasLineOfSight)
                        .min(Comparator.comparingDouble(player ->
                                player.getLocation().distanceSquared(bot.getLocation())))
                        .orElse(null);
            }

            if (target != null) {
                roamTargets.remove(name);
                faceTarget(bot, target);
                double distanceSquared = bot.getLocation().distanceSquared(target.getLocation());
                if (distanceSquared > 3.0 * 3.0) {
                    moveToward(bot, target.getLocation(), 0.36);
                    faceTarget(bot, target);
                } else {
                    bot.setSprinting(false);
                    if (currentTick % 10 == 0) {
                        bot.getInventory().setItemInMainHand(new ItemStack(Material.NETHERITE_SWORD));
                        faceTarget(bot, target);
                        bot.swingMainHand();
                        bot.attack(target);
                    }
                }
                return;
            }

            if (!plugin.getConfig().getBoolean("behavior.roam", true)) {
                bot.setSprinting(false);
                return;
            }

            Location center = roamCenters.computeIfAbsent(name, ignored -> bot.getLocation().clone());
            Location destination = roamTargets.get(name);
            if (destination == null || destination.getWorld() != bot.getWorld()
                    || destination.distanceSquared(bot.getLocation()) < 1.0 || currentTick % 240 == 0) {
                destination = chooseRoamDestination(bot.getLocation(), center);
                if (destination == null) {
                    roamTargets.remove(name);
                    return;
                }
                roamTargets.put(name, destination);
            }
            moveToward(bot, destination, 0.32);
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "Skipping failed AI update for bot " + name + "; other bots will continue.", failure);
        }
    }

    private void faceTarget(Player bot, Player target) {
        if (bot.getWorld() != target.getWorld()) return;
        Location eye = bot.getEyeLocation();
        Location targetEye = target.getEyeLocation();
        Vector direction = targetEye.toVector().subtract(eye.toVector());
        if (direction.lengthSquared() < 1.0E-6) return;
        direction.normalize();
        float yaw = (float) Math.toDegrees(Math.atan2(-direction.getX(), direction.getZ()));
        float pitch = (float) Math.toDegrees(-Math.asin(direction.getY()));
        bot.setRotation(yaw, pitch);
    }
    /**
     * Picks a safe destination inside a circle with a configurable radius.
     * A 25-block radius produces a 50x50-block bounding area.
     */
    private Location chooseRoamDestination(Location current, Location center) {
        World world = center.getWorld();
        if (world == null) return null;
        double radius = Math.max(1.0, Math.min(25.0,
                plugin.getConfig().getDouble("behavior.roam-radius", 25.0)));
        for (int attempt = 0; attempt < 32; attempt++) {
            double angle = ThreadLocalRandom.current().nextDouble(0.0, Math.PI * 2.0);
            double distance = Math.sqrt(ThreadLocalRandom.current().nextDouble()) * radius;
            int x = (int) Math.floor(center.getX() + Math.cos(angle) * distance);
            int z = (int) Math.floor(center.getZ() + Math.sin(angle) * distance);
            Location candidateLocation = new Location(world, x + 0.5, current.getY(), z + 0.5);
            // Do not read blocks or chunks owned by another Folia region.
            if (!SchedulerAdapter.isOwnedByCurrentRegion(candidateLocation)) continue;
            // Never force an unloaded chunk to load during an AI tick.
            if (!world.isChunkLoaded(x >> 4, z >> 4)) continue;
            int y = world.getHighestBlockYAt(x, z);
            if (y < world.getMinHeight() || y + 2 >= world.getMaxHeight()) continue;
            Location destination = new Location(world, x + 0.5, y + 1.0, z + 0.5);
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
        if (distance < 0.20) return;

        // The AI runs every two ticks. A 0.32-block step is visibly faster than
        // the previous 0.12-block step while keeping movement smooth.
        double step = Math.min(speed, distance);
        double nextX = current.getX() + (dx / distance) * step;
        double nextZ = current.getZ() + (dz / distance) * step;
        World world = bot.getWorld();
        int blockX = (int) Math.floor(nextX);
        int blockZ = (int) Math.floor(nextZ);
        Location ownershipProbe = new Location(world, blockX + 0.5, current.getY(), blockZ + 0.5);
        if (!SchedulerAdapter.isOwnedByCurrentRegion(ownershipProbe)) {
            roamTargets.remove(key(bot.getName()));
            return;
        }
        if (!world.isChunkLoaded(blockX >> 4, blockZ >> 4)) {
            roamTargets.remove(key(bot.getName()));
            return;
        }
        int groundY = world.getHighestBlockYAt(blockX, blockZ);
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
        bot.setSprinting(speed >= 0.30);
        // These protocol clients do not provide movement input; server-side velocity
        // is overwritten by client updates, so move them with short server teleports.
        SchedulerAdapter.teleport(bot, next).whenComplete((success, failure) -> {
            if (failure != null || !Boolean.TRUE.equals(success)) {
                roamTargets.remove(key(bot.getName()));
            }
        });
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
        return connection != null && connection.session().isConnected()
                && Bukkit.getPlayerExact(name) != null;
    }

    public boolean sendChat(String name, String message) {
        if (message == null || message.isBlank() || !isConnected(name)) return false;
        Player player = Bukkit.getPlayerExact(name);
        if (player == null) return false;
        String safe = message.length() > 256 ? message.substring(0, 256) : message;
        try {
            SchedulerAdapter.runEntity(plugin, player, () -> {
                if (!plugin.isEnabled() || !player.isOnline()) return;
                try {
                    player.chat(safe);
                } catch (Exception | LinkageError failure) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "Could not send chat as bot " + name, failure);
                }
            });
            return true;
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "Could not schedule chat for bot " + name, failure);
            return false;
        }
    }


    public int moveHere(Player owner) {
        if (owner == null || !owner.isOnline()) return 0;
        Location destination = owner.getLocation().clone();
        int scheduled = 0;
        for (BotConnection connection : new ArrayList<>(connections.values())) {
            Player bot = Bukkit.getPlayerExact(connection.name());
            if (bot == null) continue;
            try {
                SchedulerAdapter.runEntity(plugin, bot, () -> {
                    if (!plugin.isEnabled() || !bot.isOnline()) return;
                    SchedulerAdapter.teleport(bot, destination.clone());
                });
                scheduled++;
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Could not schedule teleport for bot " + connection.name(), failure);
            }
        }
        return scheduled;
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
        roamTargets.remove(key);
        roamCenters.remove(key);
        if (connection != null) {
            Player player = Bukkit.getPlayerExact(connection.name());
            try {
                if (player != null) SchedulerAdapter.runEntity(plugin, player,
                        () -> player.kickPlayer("Bot removed by server administrator."));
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
        if (spawnTask != null) spawnTask.cancel();
        if (rankTask != null) rankTask.cancel();
        for (SpawnRequest request : spawnQueue) usedNames.remove(key(request.name()));
        spawnQueue.clear();
        rankQueue.clear();
        spawnChunkLoadInFlight.set(false);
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

    private static final class SpawnRequest {
        private final String name;
        private final World world;
        private final String rank;
        private int attempts;
        private SpawnRequest(String name, World world, String rank) {
            this.name = name;
            this.world = world;
            this.rank = rank;
        }
        private String name() { return name; }
        private World world() { return world; }
        private String rank() { return rank; }
        private int attempts() { return attempts; }
        private void incrementAttempts() { attempts++; }
    }

    private record RankAssignment(String playerName, String rank) {}
    private record BotConnection(String name, ClientSession session, String rank) {}
}
