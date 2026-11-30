package dev.flovex.mcbots;

import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

public final class ChatManager implements Listener {
    private final RealPlayersAI plugin;
    private final BotManager bots;
    private BukkitTask ambientTask;

    public ChatManager(RealPlayersAI plugin, BotManager bots) {
        this.plugin = plugin;
        this.bots = bots;
    }

    public void start() {
        if (ambientTask != null) ambientTask.cancel();
        long interval = Math.max(30, plugin.getConfig().getLong("chat.ambient-interval-seconds", 180)) * 20L;
        ambientTask = Bukkit.getScheduler().runTaskTimer(plugin, this::ambientChatSafely, interval, interval);
    }

    public void stop() {
        if (ambientTask != null) ambientTask.cancel();
    }

    public void reload() {
        start();
    }

    @EventHandler
    public void onChat(AsyncChatEvent event) {
        if (bots.isBot(event.getPlayer()) || !plugin.getConfig().getBoolean("chat.enabled", true)) return;
        String message = PlainTextComponentSerializer.plainText().serialize(event.message()).trim();
        if (message.isEmpty()) return;
        String playerName = event.getPlayer().getName();
        if (!plugin.isEnabled()) return;
        try {
            Bukkit.getScheduler().runTask(plugin, () -> scheduleReplies(playerName, message));
        } catch (IllegalPluginAccessException ignored) {
            // Plugin shutdown raced an asynchronous chat event.
        }
    }

    private void scheduleReplies(String playerName, String originalMessage) {
        if (!plugin.isEnabled() || !plugin.getConfig().getBoolean("chat.enabled", true)) return;

        List<String> candidates = new ArrayList<>(bots.names());
        if (candidates.isEmpty()) return;
        Collections.shuffle(candidates);
        int configured = plugin.getConfig().getInt("chat.max-bot-replies-per-message", 2);
        int replyCount = Math.min(Math.min(2, Math.max(1, configured)), candidates.size());

        String normalized = originalMessage.toLowerCase(Locale.ROOT);
        for (int i = 0; i < replyCount; i++) {
            String botName = candidates.get(i);
            String response = responseFor(normalized, originalMessage, i);
            long delay = ThreadLocalRandom.current().nextLong(20L, 81L) + i * 15L;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                try {
                    if (plugin.isEnabled() && bots.isConnected(botName)) {
                        bots.sendChat(botName, response);
                    }
                } catch (Exception | LinkageError failure) {
                    plugin.getLogger().log(java.util.logging.Level.WARNING,
                            "Scheduled reply failed for bot " + botName, failure);
                }
            }, delay);
        }
    }

    private String responseFor(String message, String original, int replyIndex) {
        if (message.contains("pvp") || message.contains("fight") || message.contains("1v1") || message.contains("duel"))
            return pick("im down", "who's fighting?", "that sounds fun", "invite me");
        if (message.contains("where") || message.contains("coords"))
            return pick("im around spawn", "just roaming rn", "not far from spawn", "check near spawn");
        if (message.contains("sell") || message.contains("buy") || message.contains("shop") || message.contains("price"))
            return pick("check the shop", "how much is it?", "prices here are wild lol", "im saving up");
        if (message.contains("help") || message.contains("how do") || message.contains("how to"))
            return pick("what do you need help with?", "maybe an admin can help", "not sure but im listening", "try asking in chat");
        if (message.contains("hello") || message.contains("hi ") || message.equals("hi") || message.startsWith("hey"))
            return pick("yo", "hey", "wassup", "hello");
        if (message.contains("gg") || message.contains("good game"))
            return pick("gg", "wp", "ggs");
        if (message.contains("anyone") || message.contains("who") || message.contains("what") || message.contains("?"))
            return pick("maybe", "im not sure tbh", "good question", "what do you think?", "lol idk");
        if (replyIndex == 0)
            return pick("fr", "lmao", "true", "yeah", "no way", "same", "thats crazy");
        return pick("😭", "real", "what happened?", "lol", "im just chilling", "facts");
    }

    private String pick(String... options) {
        return options[ThreadLocalRandom.current().nextInt(options.length)];
    }

    private void ambientChatSafely() {
        try {
            ambientChat();
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "Ambient bot chat failed; chat task will continue.", failure);
        }
    }

    private void ambientChat() {
        if (!plugin.getConfig().getBoolean("chat.enabled", true)
                || bots.count() == 0 || Bukkit.getOnlinePlayers().isEmpty()) return;
        String name = bots.randomBotName().orElse(null);
        if (name == null) return;
        bots.sendChat(name, pick("anyone wanna pvp?", "im just chilling", "who's online rn",
                "gg", "where u guys at", "anyone got a spare set?", "that was close lol", "1v1?"));
    }
}
