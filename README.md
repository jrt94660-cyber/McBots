# McBots 2.2.0

McBots is a Paper/Purpur plugin that connects separate Minecraft Java protocol clients to the same server using offline-mode profiles. These connections are real server-side `Player` objects: they join the player list, have player UUIDs, own Bukkit inventories, and participate in normal player join/chat/damage events. This replaces the original Zombie-entity prototype.

## Requirements

- Paper or Purpur **1.21.0 through 1.21.x, and 26.1 through 26.3** (compiled against the 1.21.0 Paper API)
- Java 21 or newer for 1.21 servers; Minecraft 26.3 itself requires Java 25
- For server versions earlier than 26.3, install **ViaVersion** with a release compatible with that server. McBots' bundled client protocol is 26.3, and ViaVersion translates it to older server protocols.
- For 26.3 servers, ViaVersion is not required.
- `online-mode=false`
- The server must accept loopback connections on its configured listening port.
- The plugin uses MCProtocolLib 26.3-3, bundled into the plugin JAR. The plugin classes target Java 21 bytecode and the minimum Paper API; newer servers use their own newer runtime.

Set `connection.host` to `127.0.0.1` unless your host isolates loopback traffic. Set `connection.port: 0` to use the server's configured port. Some managed hosts isolate local connections; in that case set the host to the server's internal address supplied by the host.

## Build

```bash
mvn --batch-mode clean package
```

Output: `target/McBots-2.2.0.jar`.

## Commands

| Command | Description |
|---|---|
| `/bot spawn <amount>` | Connect bot clients near your location |
| `/bot spawnrank <rank> <amount>` | Spawn bots assigned to one LuckPerms group |
| `/bot spawnconfigured` | Spawn the configured number of bots for every rank in `rank-bots` |
| `/bot ranks` | Show configured rank quotas |
| `/bot remove <amount>` | Disconnect bots |
| `/bot removeall` | Disconnect every managed bot |
| `/bot count` | Show connected bots |
| `/bot list` | List managed usernames |
| `/bot info <name>` | Show connection and player state |
| `/bot say <name> <message>` | Make a connected bot send chat |
| `/bot reload` | Reload configuration |

Permission: `mcbots.admin` (OP by default).

## Implemented in this stage

- Actual protocol-level offline client sessions; bots appear as player connections rather than Zombies.
- Unique configurable usernames and connection lifecycle cleanup.
- Per-rank bot quotas in `rank-bots`, supporting the server's `founder`, `owner`, `dev`, `manager`, `admin`, `mod`, `helper`, `patron++`, `patron+`, `patron`, `famous`, `media+`, `media`, `booster`, and `default` groups.
- Assigns each bot one LuckPerms primary group using `lp user <name> parent set <group>` after login; the group must already exist in LuckPerms.
- `/bot spawnconfigured` applies all configured quotas; `/bot spawnrank <rank> <amount>` spawns a chosen rank.
- `/bot spawn <amount>` uses `bots.default-rank`.
- Spawn near the administrator who runs the command.
- Real Bukkit player inventory/equipment and player join/quit/chat events.
- Basic wandering, short-range player targeting, and attributed melee damage.
- Rule-based casual chat, with a hard limit of two replies per detected player question.
- Manual bot chat through `/bot say`.

## Minecraft version compatibility

The plugin is compiled against Paper API 1.21.0 and declares `api-version: '1.21'`, avoiding direct compile-time calls to newer Paper APIs. This is the Bukkit/Paper API compatibility floor. Bot network sessions use the 26.3 protocol; on 1.21.x, 26.1, and 26.2 servers, ViaVersion must be installed and must itself support that server version. The plugin checks for ViaVersion and refuses to start bot tasks when it is missing on a non-26.3 server. This is one universal JAR, not separate per-version builds.

## Plugin isolation and compatibility

- Each bot AI update is isolated so one bot throwing an exception does not stop updates for the other bots.
- Scheduled AI and ambient-chat tasks catch recoverable exceptions and linkage errors, log the failure, and continue on later runs.
- Bot disconnect and shutdown cleanup tolerate scheduler shutdown races and continue cleaning up other sessions.
- LuckPerms is an optional soft dependency; McBots continues to load without it and leaves bots in the default group when it is absent.
- These safeguards reduce the risk of McBots task failures affecting the server, but cannot guarantee compatibility with every third-party plugin or prevent server-wide failures caused by another plugin.

## Important limits

- Offline-mode usernames are not authenticated. Anyone who can connect may claim an unused username; protect the server with a whitelist, firewall, and strict access controls. Do not expose an offline-mode server publicly without appropriate protection.
- Per-bot skin injection is supported through `skins.<BotName>.texture` and optional `skins.<BotName>.signature` in `config.yml`. Paste the Base64 `textures` property value and signature from a trusted skin profile source. The bot keeps its offline UUID/name; only its displayed skin texture is replaced. Without a configured texture property, the client uses the default offline profile appearance.
- Basic movement and damage are functional foundations, not advanced human-level pathfinding or competitive PvP. Crystal PvP, respawn-anchor PvP, mace smash/wind-charge combos, spear combos, shield tactics, W-tapping, looting, economy/shop/auction workflows, team/claim decisions, and crate interaction are not implemented yet.
- Plugins that listen to normal Bukkit player events can see these clients as players. That does not guarantee every plugin feature works: some plugins explicitly reject offline profiles, bot-like connection patterns, or untrusted UUIDs.
- This build must be tested on the exact host/server build. A local CI compile cannot prove that a managed host permits loopback bot connections.

## Security

Only grant `mcbots.admin` to trusted staff. Use a whitelist and network firewall. Offline-mode is not an identity or anti-impersonation system.


Build verification: GitHub Actions compiles the shaded release artifact on every push and pull request.


CI check: rank quota release build validation.
