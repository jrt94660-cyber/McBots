# RealPlayersAI

A standalone Paper/Purpur plugin prototype that creates configurable, server-side player-like combat entities with casual chat.

## Build

Requires JDK 21 and Maven.

```bash
mvn clean package
```

The JAR is generated at `target/RealPlayersAI-1.0.0.jar`. Install it in the server's `plugins` directory and restart.

## Commands

| Command | Description |
|---|---|
| `/bot spawn <amount>` | Spawn bots near your current location |
| `/bot remove <amount>` | Remove bots |
| `/bot removeall` | Remove every managed bot |
| `/bot count` | Show active bot count |
| `/bot list` | List bot names |
| `/bot info <name>` | Show bot information |
| `/bot reload` | Reload configuration |

Permission: `realplayersai.admin` (OP by default).

## Current implementation boundary

This first implementation uses server-side Bukkit Zombie entities with custom names and equipment. They are **not** genuine network-connected Minecraft clients and do not appear as real entries in the player list. Their movement and melee targeting are provided by vanilla mob AI.

The chat system is a local rule-based response system, not an LLM. It answers common PvP and general questions with short English phrases. It intentionally limits each detected question to at most two bot replies.

The configured mace style currently equips a mace but does not implement player-only mace smash timing or wind-charge combos. Crystal PvP, respawn-anchor PvP, spear-mace combo execution, true player inventory handling, player skins, real client movement, W-tapping, and packet-level player emulation are **not implemented** in this initial build. These require a separate bot-client/protocol architecture or version-specific server internals; they must not be represented as working features until implemented and tested.

## Compatibility

The project currently compiles against Paper API 1.21.4 and Java 21. This is a conservative baseline, not a guarantee for later Minecraft protocol versions. Test against the exact Paper/Purpur build before production use.

## Configuration

Edit `plugins/RealPlayersAI/config.yml`. Set `bots.max-count`, names, target range, combat equipment style, and chat behavior. Reload with `/bot reload`.
