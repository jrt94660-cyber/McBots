package dev.flovex.mcbots;

import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.command.CommandExecutor;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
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
        getServer().getPluginManager().registerEvents(chatManager, this);
        getCommand("bot").setExecutor(this);
        getCommand("bot").setTabCompleter(this);
        botManager.start();
        chatManager.start();
        getLogger().info("RealPlayersAI enabled. NPC-style bots are ready.");
    }

    @Override
    public void onDisable() {
        if (chatManager != null) chatManager.stop();
        if (botManager != null) botManager.removeAll();
    }

    private void saveResourceIfMissing(String name) {
        if (!new java.io.File(getDataFolder(), name).exists()) saveResource(name, false);
    }

    public void reloadPlugin() {
        reloadConfig();
        botManager.reload();
        chatManager.reload();
    }

    public BotManager bots() { return botManager; }

    private boolean allowed(CommandSender sender) {
        if (sender.hasPermission("realplayersai.admin")) return true;
        sender.sendMessage(ChatColor.RED + "You don't have permission.");
        return false;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!allowed(sender)) return true;
        if (args.length == 0) {
            sender.sendMessage(ChatColor.AQUA + "RealPlayersAI " + ChatColor.GRAY + "commands:");
            sender.sendMessage(ChatColor.YELLOW + "/bot spawn <amount>");
            sender.sendMessage(ChatColor.YELLOW + "/bot remove <amount>");
            sender.sendMessage(ChatColor.YELLOW + "/bot removeall | count | list | reload");
            return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "spawn" -> {
                if (!(sender instanceof org.bukkit.entity.Player player)) {
                    sender.sendMessage(ChatColor.RED + "Only players can choose a spawn location.");
                    return true;
                }
                int amount = parseAmount(args, 1, 1);
                int spawned = botManager.spawn(player, amount);
                sender.sendMessage(ChatColor.GREEN + "Spawned " + spawned + " bot(s).");
            }
            case "remove" -> {
                int amount = parseAmount(args, 1, 1);
                int removed = botManager.remove(amount);
                sender.sendMessage(ChatColor.GREEN + "Removed " + removed + " bot(s).");
            }
            case "removeall" -> {
                int removed = botManager.removeAll();
                sender.sendMessage(ChatColor.GREEN + "Removed " + removed + " bot(s).");
            }
            case "count" -> sender.sendMessage(ChatColor.AQUA + "Active bots: " + botManager.count());
            case "list" -> sender.sendMessage(ChatColor.AQUA + "Active bots: " + String.join(", ", botManager.names()));
            case "reload" -> {
                reloadPlugin();
                sender.sendMessage(ChatColor.GREEN + "RealPlayersAI configuration reloaded.");
            }
            case "info" -> {
                if (args.length < 2) sender.sendMessage(ChatColor.RED + "Usage: /bot info <name>");
                else sender.sendMessage(botManager.describe(args[1]));
            }
            default -> sender.sendMessage(ChatColor.RED + "Unknown subcommand. Use /bot.");
        }
        return true;
    }

    private int parseAmount(String[] args, int index, int fallback) {
        if (args.length <= index) return fallback;
        try { return Math.max(1, Math.min(100, Integer.parseInt(args[index]))); }
        catch (NumberFormatException ignored) { return fallback; }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) return List.of("spawn", "remove", "removeall", "count", "list", "info", "reload");
        if (args.length == 2 && List.of("spawn", "remove").contains(args[0].toLowerCase(Locale.ROOT)))
            return List.of("1", "3", "5", "10");
        return new ArrayList<>();
    }
}
