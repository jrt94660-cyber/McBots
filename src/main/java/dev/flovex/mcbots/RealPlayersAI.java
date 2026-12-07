package dev.flovex.mcbots;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;
import java.util.Locale;

public final class RealPlayersAI extends JavaPlugin implements CommandExecutor, TabCompleter {
    private BotManager botManager;
    private ChatManager chatManager;
    private ServerListNames serverListNames;
    private volatile boolean botConnectionsEnabled;
    private volatile String botConnectionsDisabledReason = "Bot connections have not been initialized.";

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResourceIfMissing("bots.yml");
        saveResourceIfMissing("names.yml");
        saveResourceIfMissing("chat.yml");
        botManager = new BotManager(this);
        chatManager = new ChatManager(this, botManager);
        serverListNames = new ServerListNames(this, botManager);
        getServer().getPluginManager().registerEvents(botManager, this);
        getServer().getPluginManager().registerEvents(chatManager, this);
        if (getCommand("bot") != null) {
            getCommand("bot").setExecutor(this);
            getCommand("bot").setTabCompleter(this);
        }
        initializeBotConnections();
    }

    private void initializeBotConnections() {
        botConnectionsEnabled = false;
        String serverVersion = Bukkit.getBukkitVersion();
        if (getServer().getOnlineMode()) {
            botConnectionsDisabledReason = "McBots requires online-mode=false for offline bot profiles.";
            getLogger().severe(botConnectionsDisabledReason + " Bot connections are disabled.");
            return;
        }
        if (!isSupportedMinecraftVersion(serverVersion)) {
            botConnectionsDisabledReason = "Unsupported Minecraft version: " + serverVersion
                    + " (supported: 1.21.11 through 26.3).";
            getLogger().severe("McBots " + botConnectionsDisabledReason + " Bot connections are disabled.");
            return;
        }
        String bridge = requiredProtocolBridge();
        if (bridge != null && !getServer().getPluginManager().isPluginEnabled(bridge)) {
            botConnectionsDisabledReason = "The required protocol bridge " + bridge
                    + " is not enabled for Minecraft " + serverVersion + ".";
            getLogger().severe("McBots uses the 1.21.11 client protocol. " + botConnectionsDisabledReason);
            return;
        }

        botManager.start();
        chatManager.start();
        serverListNames.start();
        botConnectionsEnabled = true;
        botConnectionsDisabledReason = null;
        getLogger().info("McBots 2.2.15 enabled for Minecraft " + serverVersion
                + (SchedulerAdapter.isFolia() ? " (Folia scheduler mode)." : "."));
    }

    public boolean areBotConnectionsEnabled() {
        return botConnectionsEnabled;
    }

    public String getBotConnectionsDisabledReason() {
        return botConnectionsDisabledReason == null ? "Unknown startup failure." : botConnectionsDisabledReason;
    }

    public boolean isSupportedMinecraftVersion(String serverVersion) {
        return compareVersions(serverVersion, "1.21.11") >= 0
                && compareVersions(serverVersion, "26.3") <= 0;
    }

    public String requiredProtocolBridge() {
        int comparison = compareVersions(Bukkit.getBukkitVersion(), "1.21.11");
        if (comparison < 0) return null;
        if (comparison > 0) return "ViaBackwards";
        return null;
    }

    private int compareVersions(String left, String right) {
        int[] a = parseVersion(left);
        int[] b = parseVersion(right);
        if (a == null || b == null) return -1;
        for (int i = 0; i < 3; i++) {
            if (a[i] != b[i]) return Integer.compare(a[i], b[i]);
        }
        return 0;
    }

    /**
     * Read only the Minecraft major.minor.patch tuple. Paper build metadata such as
     * "26.3.build.265-stable" is not part of the Minecraft version and must be ignored.
     */
    private int[] parseVersion(String value) {
        if (value == null) return null;
        java.util.regex.Matcher matcher = java.util.regex.Pattern
                .compile("(?<![0-9])(\\d+)\\.(\\d+)(?:\\.(\\d+))?")
                .matcher(value);
        if (!matcher.find()) return null;
        try {
            return new int[] {
                    Integer.parseInt(matcher.group(1)),
                    Integer.parseInt(matcher.group(2)),
                    matcher.group(3) == null ? 0 : Integer.parseInt(matcher.group(3))
            };
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private boolean requireBotConnections(CommandSender sender) {
        if (botConnectionsEnabled) return true;
        sender.sendMessage(ChatColor.RED + "Bot connections are disabled: " + getBotConnectionsDisabledReason());
        return false;
    }

    @Override
    public void onDisable() {
        if (serverListNames != null) serverListNames.stop();
        if (chatManager != null) chatManager.stop();
        if (botManager != null) botManager.shutdown();
    }

    private void saveResourceIfMissing(String name) {
        if (!new java.io.File(getDataFolder(), name).exists()) saveResource(name, false);
    }

    public void reloadPlugin() {
        reloadConfig();
        botManager.reload();
        if (botConnectionsEnabled) chatManager.reload();
        else chatManager.stop();
    }

    private boolean allowed(CommandSender sender) {
        if (sender.hasPermission("mcbots.admin")) return true;
        sender.sendMessage(ChatColor.RED + "You don't have permission.");
        return false;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!allowed(sender)) return true;
        if (args.length == 0) {
            sender.sendMessage(ChatColor.AQUA + "McBots 2.2.15");
            sender.sendMessage(ChatColor.YELLOW + "/bot spawn <amount> | spawnrank <rank> <amount> | spawnconfigured");
            sender.sendMessage(ChatColor.YELLOW + "/bot movehere | ranks | syncranks | remove <amount> | removeall | ranks");
            sender.sendMessage(ChatColor.YELLOW + "/bot count | list | info <name> | say <name> <message> | reload");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "spawn" -> {
                if (!requireBotConnections(sender)) return true;
                int amount = parseAmount(args, 1, 1);
                World world;
                if (sender instanceof org.bukkit.entity.Player player) {
                    world = player.getWorld();
                } else {
                    String configuredWorld = getConfig().getString("spawn.default-world", "world");
                    world = Bukkit.getWorld(configuredWorld);
                    if (world == null && !Bukkit.getWorlds().isEmpty()) world = Bukkit.getWorlds().get(0);
                }
                if (world == null) {
                    sender.sendMessage(ChatColor.RED + "No loaded world is available for bot spawning.");
                    return true;
                }
                int started = botManager.spawn(world, amount);
                sendSpawnResult(sender, started, "bot connection(s) in world " + world.getName());
            }
            case "spawnrank" -> {
                if (!requireBotConnections(sender)) return true;
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /bot spawnrank <rank> <amount>");
                    return true;
                }
                World world = resolveSpawnWorld(sender);
                if (world == null) {
                    sender.sendMessage(ChatColor.RED + "No loaded world is available. Set spawn.default-world in config.yml.");
                    return true;
                }
                int started = botManager.spawnRank(world, args[1], parseAmount(args, 2, 1));
                sendSpawnResult(sender, started, "bot(s) assigned to LuckPerms group " + args[1] + " in " + world.getName());
            }
            case "spawnconfigured" -> {
                if (!requireBotConnections(sender)) return true;
                World world = resolveSpawnWorld(sender);
                if (world == null) {
                    sender.sendMessage(ChatColor.RED + "No loaded world is available. Set spawn.default-world in config.yml.");
                    return true;
                }
                int started = botManager.spawnConfigured(world);
                sendSpawnResult(sender, started, "bot(s) using configured rank quotas in " + world.getName());
            }
            case "movehere" -> {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage(ChatColor.RED + "Run this command in-game.");
                    return true;
                }
                int moved = botManager.moveHere(player);
                sender.sendMessage(ChatColor.GREEN + "Teleported " + moved + " bot(s) to your location.");
            }
            case "ranks" -> sender.sendMessage(ChatColor.AQUA + botManager.rankSummary());
            case "syncranks" -> sender.sendMessage(ChatColor.GREEN + "Generated " + botManager.syncLuckPermsGroups() + " rank entries from LuckPerms.");
            case "remove" -> sender.sendMessage(ChatColor.GREEN + "Disconnected " + botManager.remove(parseAmount(args, 1, 1)) + " bot(s).");
            case "removeall" -> sender.sendMessage(ChatColor.GREEN + "Disconnected " + botManager.removeAll() + " bot(s).");
            case "count" -> sender.sendMessage(ChatColor.AQUA + "Connected bots: " + botManager.count());
            case "list" -> sender.sendMessage(ChatColor.AQUA + "Bots: " + String.join(", ", botManager.names()));
            case "info" -> sender.sendMessage(args.length < 2 ? ChatColor.RED + "Usage: /bot info <name>" : botManager.describe(args[1]));
            case "say" -> {
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /bot say <name> <message>");
                    return true;
                }
                String message = String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length));
                sender.sendMessage(botManager.sendChat(args[1], message) ? ChatColor.GREEN + "Chat packet sent." : ChatColor.RED + "That bot is not connected.");
            }
            case "reload" -> {
                reloadPlugin();
                sender.sendMessage(ChatColor.GREEN + "McBots configuration reloaded.");
            }
            default -> sender.sendMessage(ChatColor.RED + "Unknown subcommand. Use /bot.");
        }
        return true;
    }

    private void sendSpawnResult(CommandSender sender, int queued, String description) {
        if (queued <= 0) {
            sender.sendMessage(ChatColor.RED + "No bots were queued. Check bots.max-count, names.yml, rank-bots, and the server console.");
            return;
        }
        sender.sendMessage(ChatColor.GREEN + "Queued " + queued + " " + description
                + ". They will appear after their client login completes.");
    }

    private World resolveSpawnWorld(CommandSender sender) {
        if (sender instanceof org.bukkit.entity.Player player) return player.getWorld();
        String configuredWorld = getConfig().getString("spawn.default-world", "world");
        World world = Bukkit.getWorld(configuredWorld);
        if (world == null && !Bukkit.getWorlds().isEmpty()) world = Bukkit.getWorlds().get(0);
        return world;
    }

    private int parseAmount(String[] args, int index, int fallback) {
        if (args.length <= index) return fallback;
        try { return Math.max(1, Math.min(100, Integer.parseInt(args[index]))); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("spawn", "spawnrank", "spawnconfigured", "movehere", "ranks", "syncranks", "remove", "removeall", "count", "list", "info", "say", "reload");
        if (args.length == 2 && List.of("spawn", "remove").contains(args[0].toLowerCase(Locale.ROOT))) return List.of("1", "3", "5", "10");
        if (args.length == 2 && args[0].equalsIgnoreCase("spawnrank")) return botManager.configuredRanks();
        if (args.length == 2 && List.of("info", "say").contains(args[0].toLowerCase(Locale.ROOT))) return botManager.names();
        if (args.length == 3 && args[0].equalsIgnoreCase("spawnrank")) return List.of("1", "2", "5", "10");
        return List.of();
    }
}
