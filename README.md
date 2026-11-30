# McBots 2.2.14

McBots is a Paper/Purpur plugin that connects separate Minecraft Java protocol clients to the same server using offline-mode profiles. These connections are real server-side `Player` objects: they join the player list, have player UUIDs, own Bukkit inventories, and participate in normal player join/chat/damage events. This replaces the original Zombie-entity prototype.

## Requirements

- Spigot, Paper, Purpur or Folia **1.21.11 through 26.3** (compiled against the Spigot 1.21.11 API)
- Java 21 or newer for 1.21 servers; Minecraft 26.3 itself requires Java 25
- McBots bundles the **1.21.11 client protocol** so the plugin can use Java 21 across the full range. Install the protocol translator that matches the server side:
  - **1.21.11:** no translator required.
  - **1.21.12–26.3:** ViaBackwards (older bot client to newer server).
  - Use a translator release that explicitly supports the exact Paper/Purpur version and Java runtime.
- **Required plugins:** LuckPerms and ProtocolLib 5.4.0 or newer on every supported platform (Spigot, Paper, Purpur and Folia). Both are hard dependencies; McBots will not enable if either is missing.
- `online-mode=false`
- The server must accept loopback connections on its configured listening port.
- The plugin uses MCProtocolLib 1.21.11-1, bundled into the plugin JAR. The plugin classes and protocol library target Java 21, with the minimum Spigot API.

Set `connection.host` to `127.0.0.1` unless your host isolates loopback traffic. Set `connection.port: 0` to use the server's configured port. Some managed hosts isolate local connections; in that case set the host to the server's internal address supplied by the host.

## Build

```bash
mvn --batch-mode clean package
```

Output: `target/McBots-2.2.14.jar`.

## Bot usernames

Bot usernames are stored separately in `plugins/McBots/names.yml`. The default file contains 100 unique usernames. Add or remove entries under `names:` (3–16 letters, numbers, or underscores), then run `/bot reload`. The default maximum is 100 bots.

## Commands

| Command | Description |
|---|---|
| `/bot spawn <amount>` | Connect bot clients near your location (up to 100 per command) |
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
- Continuous velocity-based walking and sprinting toward roaming destinations instead of random teleport movement.\n- Basic obstacle jumping, pursuit of nearby non-bot players, and attributed melee damage.
- Replies to every non-bot player chat message when bots are online, with exactly two distinct random bots (or fewer if fewer are connected).\n- Replies use randomized delays and varied casual responses; bot messages do not recursively trigger replies.
- Manual bot chat through `/bot say`, using Bukkit's player chat pipeline.

## Minecraft version compatibility

The plugin is compiled against Spigot API 1.21.11 and declares `api-version: '1.21'`. It bundles the 1.21.11 bot client protocol and requires ViaBackwards on server versions newer than 1.21.11. This is one universal JAR for the supported range.

## Server-list hover names

- McBots adds connected bot usernames to the multiplayer server-list hover sample without changing the displayed player count.
- Paper, Purpur and Folia use the Paper server-list ping API.
- Spigot uses ProtocolLib's server status packet hook. ProtocolLib 5.4.0 or newer is required on all platforms; it is not bundled in McBots.

## Platform and Folia compatibility

- One JAR targets Spigot, Paper, Purpur and Folia from Minecraft 1.21.11 through 26.3.
- Folia support uses the global scheduler for global queues, the region scheduler for chunk/block access, and each bot's entity scheduler for player actions and AI ticks.
- Scheduler APIs are discovered at runtime. Spigot uses the classic Bukkit scheduler fallback; no Folia classes are linked at compile time.
- Spawn chunk loading is performed synchronously only inside the owning region task; it does not use Paper-only asynchronous chunk APIs.
- Chat handling uses the Bukkit asynchronous player-chat event for Spigot compatibility.
- On Folia, bot AI only reads and attacks players owned by the bot's current region, and roaming stays within that region's loaded chunks. Cross-region pursuit/combat is intentionally skipped rather than accessing another region unsafely.

## Plugin isolation and compatibility

- Each bot AI update is isolated so one bot throwing an exception does not stop updates for the other bots.
- Scheduled AI and ambient-chat tasks catch recoverable exceptions and linkage errors, log the failure, and continue on later runs.
- Bot disconnect and shutdown cleanup tolerate scheduler shutdown races and continue cleaning up other sessions.
- LuckPerms is a required dependency for rank discovery and rank assignment.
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
