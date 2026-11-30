package dev.flovex.mcbots;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.WrappedGameProfile;
import com.comphenix.protocol.wrappers.WrappedServerPing;
import org.bukkit.Bukkit;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Adds connected McBots usernames to the multiplayer server-list hover sample.
 * Paper exposes a supported status-ping event; Spigot uses ProtocolLib's status packet.
 */
public final class ServerListNames {
    private static final int VANILLA_SAMPLE_LIMIT = 12;

    private final RealPlayersAI plugin;
    private final BotManager bots;
    private PacketAdapter packetListener;

    public ServerListNames(RealPlayersAI plugin, BotManager bots) {
        this.plugin = plugin;
        this.bots = bots;
    }

    public void start() {
        if (registerPaperPingEvent()) {
            plugin.getLogger().info("Server-list bot names enabled through the Paper ping API.");
            return;
        }

        if (Bukkit.getPluginManager().getPlugin("ProtocolLib") != null) {
            try {
                registerProtocolLib();
                plugin.getLogger().info("Server-list bot names enabled through ProtocolLib.");
            } catch (Exception | LinkageError failure) {
                plugin.getLogger().log(java.util.logging.Level.WARNING,
                        "Could not enable server-list bot names through ProtocolLib.", failure);
            }
        } else {
            plugin.getLogger().warning("Server-list bot names on Spigot require ProtocolLib 5.4.0 or newer. "
                    + "Install ProtocolLib and restart to show bot names in the multiplayer hover list.");
        }
    }

    private boolean registerPaperPingEvent() {
        try {
            Class<?> raw = Class.forName("com.destroystokyo.paper.event.server.PaperServerListPingEvent");
            if (!Event.class.isAssignableFrom(raw)) return false;
            @SuppressWarnings("unchecked")
            Class<? extends Event> eventClass = (Class<? extends Event>) raw;
            Bukkit.getPluginManager().registerEvent(eventClass, new Listener() { },
                    EventPriority.NORMAL, (listener, event) -> appendPaperNames(event), plugin, false);
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().log(java.util.logging.Level.WARNING,
                    "Paper server-list ping API was detected but could not be registered.", failure);
            return false;
        }
    }

    private void appendPaperNames(Event event) {
        try {
            Method getListedPlayers = event.getClass().getMethod("getListedPlayers");
            @SuppressWarnings("unchecked")
            List<Object> sample = (List<Object>) getListedPlayers.invoke(event);
            Class<?> listedType = Class.forName(
                    "com.destroystokyo.paper.event.server.PaperServerListPingEvent$ListedPlayerInfo");
            Constructor<?> constructor = listedType.getConstructor(String.class, UUID.class);

            Set<String> existing = new HashSet<>();
            for (Object entry : sample) {
                try {
                    existing.add(String.valueOf(entry.getClass().getMethod("name").invoke(entry))
                            .toLowerCase(java.util.Locale.ROOT));
                } catch (ReflectiveOperationException ignored) { }
            }

            for (String name : bots.names()) {
                if (sample.size() >= VANILLA_SAMPLE_LIMIT) break;
                if (name == null || !existing.add(name.toLowerCase(java.util.Locale.ROOT))) continue;
                sample.add(constructor.newInstance(name, botUuid(name)));
            }
        } catch (Exception | LinkageError failure) {
            plugin.getLogger().fine("Could not append bot names to Paper server-list ping: "
                    + failure.getMessage());
        }
    }

    private void registerProtocolLib() {
        packetListener = new PacketAdapter(plugin, ListenerPriority.NORMAL,
                PacketType.Status.Server.SERVER_INFO) {
            @Override
            public void onPacketSending(PacketEvent event) {
                try {
                    WrappedServerPing ping = event.getPacket().getServerPings().read(0);
                    if (ping == null || !ping.arePlayersVisible()) return;

                    List<WrappedGameProfile> sample = new ArrayList<>(ping.getPlayers());
                    Set<String> existing = new HashSet<>();
                    for (WrappedGameProfile profile : sample) {
                        existing.add(profile.getName().toLowerCase(java.util.Locale.ROOT));
                    }
                    for (String name : bots.names()) {
                        if (sample.size() >= VANILLA_SAMPLE_LIMIT) break;
                        if (name == null || !existing.add(name.toLowerCase(java.util.Locale.ROOT))) continue;
                        sample.add(new WrappedGameProfile(botUuid(name), name));
                    }
                    ping.setPlayers(sample);
                    event.getPacket().getServerPings().write(0, ping);
                } catch (Exception | LinkageError failure) {
                    plugin.getLogger().fine("Could not append bot names to Spigot status response: "
                            + failure.getMessage());
                }
            }
        };
        ProtocolLibrary.getProtocolManager().addPacketListener(packetListener);
    }

    public void stop() {
        if (packetListener == null) return;
        try {
            ProtocolLibrary.getProtocolManager().removePacketListener(packetListener);
        } catch (Exception | LinkageError ignored) { }
        packetListener = null;
    }

    private UUID botUuid(String name) {
        return UUID.nameUUIDFromBytes(("mcbots:server-list:" + name)
                .getBytes(StandardCharsets.UTF_8));
    }
}
