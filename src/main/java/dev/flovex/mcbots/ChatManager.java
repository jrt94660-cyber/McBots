package dev.flovex.mcbots;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

public final class ChatManager implements Listener {
    private final RealPlayersAI plugin;
    private final BotManager bots;
    private BukkitTask ambientTask;
    private final List<String> ambientLines = List.of(
            "anyone wanna pvp?", "im just chilling", "who's online rn", "gg",
            "where u guys at", "anyone got a spare set?", "that was close lol", "1v1?"
    );

    public ChatManager(RealPlayersAI plugin, BotManager bots) {
        this.plugin = plugin;
        this.bots = bots;
    }

    public void start() {
        if (ambientTask != null) ambientTask.cancel();
        long interval = Math.max(30, plugin.getConfig().getLong("chat.ambient-interval-seconds", 180)) * 20L;
        ambientTask = Bukkit.getScheduler().runTaskTimer(plugin, this::ambientChatSafely, interval, interval);
    }

    public void stop() { if (ambientTask != null) ambientTask.cancel(); }
    public void reload() { start(); }

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        if (bots.isBot(event.getPlayer())) return;
        String message = PlainTextComponentSerializer.plainText().serialize(event.message()).toLowerCase(Locale.ROOT);
        if (!(message.contains("?") || message.contains("anyone") || message.contains("who ") || message.contains("how ") || message.contains("what "))) return;
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, () -> {
            try {
            if (!plugin.isEnabled() || !plugin.getConfig().getBoolean("chat.enabled", true) || bots.count() == 0) return;
            if (ThreadLocalRandom.current().nextDouble() > plugin.getConfig().getDouble("chat.question-response-chance", 0.65)) return;
            int maxReplies = Math.max(1, Math.min(2, plugin.getConfig().getInt("chat.max-bot-replies-per-question", 2)));
            int replies = ThreadLocalRandom.current().nextInt(1, maxReplies + 1);
            for (int i = 0; i < replies; i++) {
                String name = bots.randomBotName().orElse(null);
                if (name == null) break;
                String answer = answerFor(message);
                long delay = 30L + i * ThreadLocalRandom.current().nextInt(35, 70);
                Bukkit.getScheduler().runTaskLater(plugin, () -> {
                    try { if (plugin.isEnabled()) bots.sendChat(name, answer); }
                    catch (Exception | LinkageError failure) {
                        plugin.getLogger().log(java.util.logging.Level.WARNING, "Scheduled reply failed for bot " + name, failure);
                    }
                }, delay);
            }
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING, "Chat response handling failed; chat listener remains active.", failure);
            }
            });
        } catch (IllegalPluginAccessException ignored) {
            // Plugin shutdown raced an asynchronous chat event.
        }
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
        return pick("not sure tbh", "maybe ask an admin", "idk bro", "good question lol");
    }

    private String pick(String... options) { return options[ThreadLocalRandom.current().nextInt(options.length)]; }

    private void ambientChatSafely() {
        try { ambientChat(); }
        catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING, "Ambient bot chat failed; chat task will continue.", failure);
        }
    }

    private void ambientChat() {
        if (!plugin.getConfig().getBoolean("chat.enabled", true) || bots.count() == 0 || Bukkit.getOnlinePlayers().isEmpty()) return;
        String name = bots.randomBotName().orElse(null);
        if (name == null) return;
        bots.sendChat(name, ambientLines.get(ThreadLocalRandom.current().nextInt(ambientLines.size())));
    }
}
