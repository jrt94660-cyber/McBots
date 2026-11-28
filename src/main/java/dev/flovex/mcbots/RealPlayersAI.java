package dev.flovex.mcbots;

import org.bukkit.ChatColor;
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

    @Override
    public void onEnable() {
        saveDefaultConfig();
        saveResourceIfMissing("bots.yml");
        saveResourceIfMissing("chat.yml");
        botManager = new BotManager(this);
        chatManager = new ChatManager(this, botManager);
        getServer().getPluginManager().registerEvents(botManager, this);
        getServer().getPluginManager().registerEvents(chatManager, this);
        if (getCommand("bot") != null) {
            getCommand("bot").setExecutor(this);
            getCommand("bot").setTabCompleter(this);
        }
        if (getServer().getOnlineMode()) {
            getLogger().severe("McBots requires online-mode=false for offline bot profiles. Bot connections are disabled.");
        } else {
            String serverVersion = org.bukkit.Bukkit.getMinecraftVersion();
            if (!serverVersion.startsWith("26.3")
                    && getServer().getPluginManager().getPlugin("ViaVersion") == null) {
                getLogger().severe("This McBots build uses the 26.3 client protocol. Install ViaVersion (with a build compatible with this server) to translate bot connections on " + serverVersion + ".");
            } else {
                botManager.start();
                chatManager.start();
                getLogger().info("McBots 2.2.0 enabled for Minecraft " + serverVersion + ".");
            }
        }
    }

    @Override
    public void onDisable() {
        if (chatManager != null) chatManager.stop();
        if (botManager != null) botManager.shutdown();
    }

    private void saveResourceIfMissing(String name) {
        if (!new java.io.File(getDataFolder(), name).exists()) saveResource(name, false);
    }

    public void reloadPlugin() {
        reloadConfig();
        botManager.reload();
        chatManager.reload();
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
            sender.sendMessage(ChatColor.AQUA + "McBots 2.2.0");
            sender.sendMessage(ChatColor.YELLOW + "/bot spawn <amount> | spawnrank <rank> <amount> | spawnconfigured");
            sender.sendMessage(ChatColor.YELLOW + "/bot remove <amount> | removeall | ranks");
            sender.sendMessage(ChatColor.YELLOW + "/bot count | list | info <name> | say <name> <message> | reload");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "spawn" -> {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage(ChatColor.RED + "Run this command in-game so the bots have a spawn location.");
                    return true;
                }
                int amount = parseAmount(args, 1, 1);
                int started = botManager.spawn(player, amount);
                sender.sendMessage(ChatColor.GREEN + "Started " + started + " bot connection(s). They will appear after login.");
            }
            case "spawnrank" -> {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage(ChatColor.RED + "Run this command in-game.");
                    return true;
                }
                if (args.length < 3) {
                    sender.sendMessage(ChatColor.RED + "Usage: /bot spawnrank <rank> <amount>");
                    return true;
                }
                int started = botManager.spawnRank(player, args[1], parseAmount(args, 2, 1));
                sender.sendMessage(ChatColor.GREEN + "Started " + started + " bot(s) assigned to LuckPerms group " + args[1] + ".");
            }
            case "spawnconfigured" -> {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage(ChatColor.RED + "Run this command in-game.");
                    return true;
                }
                int started = botManager.spawnConfigured(player);
                sender.sendMessage(ChatColor.GREEN + "Started " + started + " bot(s) using configured rank quotas.");
            }
            case "ranks" -> sender.sendMessage(ChatColor.AQUA + botManager.rankSummary());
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

    private int parseAmount(String[] args, int index, int fallback) {
        if (args.length <= index) return fallback;
        try { return Math.max(1, Math.min(50, Integer.parseInt(args[index]))); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("spawn", "spawnrank", "spawnconfigured", "ranks", "remove", "removeall", "count", "list", "info", "say", "reload");
        if (args.length == 2 && List.of("spawn", "remove").contains(args[0].toLowerCase(Locale.ROOT))) return List.of("1", "3", "5", "10");
        if (args.length == 2 && args[0].equalsIgnoreCase("spawnrank")) return botManager.configuredRanks();
        if (args.length == 2 && List.of("info", "say").contains(args[0].toLowerCase(Locale.ROOT))) return botManager.names();
        if (args.length == 3 && args[0].equalsIgnoreCase("spawnrank")) return List.of("1", "2", "5", "10");
        return List.of();
    }
}
