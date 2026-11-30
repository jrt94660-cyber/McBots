package dev.flovex.mcbots;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.WrappedGameProfile;
import com.comphenix.protocol.wrappers.WrappedServerPing;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Loaded reflectively only when ProtocolLib is installed (Spigot path). */
public final class ProtocolLibServerListHook {
    private static final int VANILLA_SAMPLE_LIMIT = 12;
    private final RealPlayersAI plugin;
    private final BotManager bots;
    private PacketAdapter listener;

    public ProtocolLibServerListHook(RealPlayersAI plugin, BotManager bots) {
        this.plugin = plugin;
        this.bots = bots;
    }

    public void start() {
        listener = new PacketAdapter(plugin, ListenerPriority.NORMAL,
                PacketType.Status.Server.SERVER_INFO) {
            @Override
            public void onPacketSending(PacketEvent event) {
                try {
                    WrappedServerPing ping = event.getPacket().getServerPings().read(0);
                    if (ping == null || !ping.arePlayersVisible()) return;
                    List<WrappedGameProfile> sample = new ArrayList<>(ping.getPlayers());
                    Set<String> existing = new HashSet<>();
                    for (WrappedGameProfile profile : sample) {
                        existing.add(profile.getName().toLowerCase(Locale.ROOT));
                    }
                    for (String name : bots.names()) {
                        if (sample.size() >= VANILLA_SAMPLE_LIMIT) break;
                        if (name == null || !existing.add(name.toLowerCase(Locale.ROOT))) continue;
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
        ProtocolLibrary.getProtocolManager().addPacketListener(listener);
    }

    public void stop() {
        if (listener == null) return;
        try {
            ProtocolLibrary.getProtocolManager().removePacketListener(listener);
        } catch (Exception | LinkageError ignored) { }
        listener = null;
    }

    private UUID botUuid(String name) {
        return UUID.nameUUIDFromBytes(("mcbots:server-list:" + name)
                .getBytes(StandardCharsets.UTF_8));
    }
}
