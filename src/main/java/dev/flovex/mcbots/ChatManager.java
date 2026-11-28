package dev.flovex.mcbots;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

@SuppressWarnings("deprecation")
public final class ChatManager implements Listener {
    private final RealPlayersAI plugin;
    private final BotManager bots;
    private BukkitTask ambientTask;
    private final List<String> ambientLines = List.of(
            "anyone wanna pvp?", "im just chilling", "who's online rn", "gg", "where u guys at",
            "anyone got a spare set?", "that was close lol", "im bored, 1v1?"
    );

    public ChatManager(RealPlayersAI plugin, BotManager bots) {
        this.plugin = plugin;
        this.bots = bots;
    }

    public void start() {
        if (ambientTask != null) ambientTask.cancel();
        long interval = Math.max(20, plugin.getConfig().getLong("chat.ambient-interval-seconds", 180)) * 20L;
        ambientTask = Bukkit.getScheduler().runTaskTimer(plugin, this::ambientChat, interval, interval);
    }

    public void stop() { if (ambientTask != null) ambientTask.cancel(); }
    public void reload() { start(); }

    @EventHandler
    public void onChat(AsyncPlayerChatEvent event) {
        String message = event.getMessage().toLowerCase(Locale.ROOT);
        if (!(message.contains("?") || message.contains("anyone") || message.contains("who ") || message.contains("how ") || message.contains("what "))) return;
        // Bukkit entity state and the bot registry are accessed only on the server thread.
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!plugin.getConfig().getBoolean("chat.enabled", true) || bots.count() == 0) return;
            if (ThreadLocalRandom.current().nextDouble() > plugin.getConfig().getDouble("chat.question-response-chance", 0.65)) return;
            int maxReplies = Math.max(1, Math.min(2, plugin.getConfig().getInt("chat.max-bot-replies-per-question", 2)));
            int replies = ThreadLocalRandom.current().nextInt(1, maxReplies + 1);
            for (int i = 0; i < replies; i++) {
                var profile = bots.randomBot();
                if (profile.isEmpty()) break;
                String answer = answerFor(message);
                long delay = 20L * (2 + i * ThreadLocalRandom.current().nextInt(2, 5));
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    Entity entity = Bukkit.getEntity(profile.get().entityId());
                    if (entity instanceof Zombie zombie && zombie.isValid()) {
                        zombie.getWorld().getPlayers().forEach(p -> p.sendMessage(ChatColor.WHITE + profile.get().name() + ChatColor.GRAY + ": " + answer));
                    }
                }, delay);
            }
        });
    }

    private String answerFor(String message) {
        if (message.contains("pvp") || message.contains("fight") || message.contains("1v1") || message.contains("duel"))
            return pick("im down", "sure bro", "1v1?", "lets go");
        if (message.contains("where") || message.contains("coords"))
            return pick("im around spawn", "not sure lol", "just roaming");
        if (message.contains("who") && (message.contains("online") || message.contains("here")))
            return pick("idk bro", "check tab", "looks like a few people");
        if (message.contains("how are") || message.contains("wyd"))
            return pick("im good lol", "just chilling", "nothing much hbu");
        if (message.contains("what") || message.contains("how") || message.contains("?"))
            return pick("not sure tbh", "maybe ask an admin", "idk bro", "good question lol");
        return pick("yo", "fr", "lol");
    }

    private String pick(String... options) { return options[ThreadLocalRandom.current().nextInt(options.length)]; }

    private void ambientChat() {
        if (!plugin.getConfig().getBoolean("chat.enabled", true) || bots.count() == 0 || Bukkit.getOnlinePlayers().isEmpty()) return;
        var profile = bots.randomBot();
        if (profile.isEmpty()) return;
        Entity entity = Bukkit.getEntity(profile.get().entityId());
        if (!(entity instanceof Zombie zombie) || !zombie.isValid()) return;
        String line = ambientLines.get(ThreadLocalRandom.current().nextInt(ambientLines.size()));
        zombie.getWorld().getPlayers().forEach(p -> {
            if (p.getLocation().distanceSquared(zombie.getLocation()) <= 36 * 36)
                p.sendMessage(ChatColor.WHITE + profile.get().name() + ChatColor.GRAY + ": " + line);
        });
    }
}
