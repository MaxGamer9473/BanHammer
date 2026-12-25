# BanHammer

Paper **26.3** port of the original **Ban Hammer** Skript: punishment ladders, warnings, mutes, kicks, alts, punishment history and optional Discord logging.

The in-game look and feel matches the Skript: gradient banner, `[ᴍᴏᴅᴇʀᴀᴛɪᴏɴ]` screens, `▊` list bars, sounds, footer, player heads and the TyprX icon head.

- **Jar:** `target/BanHammer-1.0.0.jar`
- **Server:** Paper 26.3 (`26.3.build.277-stable`)
- **Java:** 25

---

## Install

1. Drop `BanHammer-[version].jar` into the server's `plugins/` folder and restart.
2. On first start the plugin creates:
   - `plugins/BanHammer/config.yml`
   - `plugins/BanHammer/punishments.yml`
   - `plugins/BanHammer/data.json` (created once state changes)
3. Edit the files, then run `/banhammer reload` in game or from the console.

---

## Commands

All commands are registered in `plugin.yml`; permissions are checked inside the command executors so a denied sender gets BanHammer's own formatted message.

| Command | Permission | What it does |
|---|---|---|
| `/punish <player> <reason>` | `banhammer.use` | Applies the next rung of the matching punishment ladder to the player. `<reason>` is the ladder key or display name (case-insensitive; spaces, underscores and dashes are equivalent). Tab completes online players and ladder names. |
| `/unpunish [player]` | `banhammer.use` | Clears active ban and mute (UUID + IP), clears all warnings, and steps every ladder counter down by one. Only works when the player has an active ban/mute, a remaining ladder counter or an active warning. Defaults to yourself when run by a player. |
| `/warn <player> <reason>` | `banhammer.use` | Issues a standalone, non-expiring warning. Broadcasts it, sends the warning screen to the player if online, records history and posts to Discord when enabled. |
| `/warns [player]` | `banhammer.warns` | Lists the player's active warnings, numbered, with reason, punisher and expiry. Defaults to yourself. Alias: `/warnings`. |
| `/unwarn <player> <all|number>` | `banhammer.use` | Removes one active warning by its `/warns` number, or all active warnings with `all`. |
| `/alts [player]` | `banhammer.alts` | Lists the accounts known to have joined from the player's IP. Defaults to yourself. |
| `/history [player]` | `banhammer.history` | Shows the player's punishment history lines. Defaults to yourself. Aliases: `/banhistory`, `/baninfo`. |
| `/banhammer reload` | `banhammer.reload` | Reloads `config.yml` and `punishments.yml` together. |

### Permission nodes

Every node defaults to `op`.

| Node | Grants |
|---|---|
| `banhammer.admin` | Parent of all nodes below |
| `banhammer.use` | `/punish`, `/unpunish`, `/warn`, `/unwarn` |
| `banhammer.warns` | `/warns` |
| `banhammer.alts` | `/alts` |
| `banhammer.history` | `/history` |
| `banhammer.reload` | `/banhammer reload` |

---

## Punishment ladders — `punishments.yml`

Each key under `punishments:` is one ladder. The key is used for escalation counters; `name` is what staff type after `/punish` and what broadcasts show (it is generated in proper case from the key when omitted).

```yaml
punishments:
  unfair-advantages:
    name: "Unfair Advantages"
    actions:
      - type: ban
        duration: "3d"
      - type: ban
        duration: "7d"
      - type: ban
        duration: "14d"
      - type: ban
        duration: "30d"
      - type: ban
        duration: "permanent"

  toxicity:
    name: "Toxicity"
    actions:
      - type: warn
        duration: "permanent"
      - type: warn
        duration: "permanent"
      - type: mute
        duration: "1d"
      - type: kick
        duration: "0s"
      - type: ban
        duration: "30d"
```

### Ladder rules

- Escalation count `N` (1-based) uses action `N`.
- The **last action repeats forever** once the end of the list is reached.
- `/unpunish` decrements every ladder counter by one and clears active ban, mute and warnings.
- Changing a ladder's `name` keeps its counters because counters are keyed by the raw YAML key.

### Action types

| Type | Behaviour |
|---|---|
| `ban` | Bans UUID and last known IP, kicks the player if online with the branded screen, enforces the ban at pre-login. Requires a non-zero duration or `permanent`. |
| `warn` | Adds a warning (broadcast, screen if online, history, Discord log). `duration` is optional: omit, use `0`, or `permanent` for a warning that never expires. Timed warnings such as `"7d"` expire and stop showing in `/warns`. |
| `mute` | Mutes UUID and IP for the duration. Muted players cannot chat or use `/msg`, `/me`, `/whisper`, `/w`, `/tell`; every attempt shows the mute notice. Requires a non-zero duration or `permanent`. |
| `kick` | Kicks the online player with the branded screen and records history. Ignores `duration`. |

### Duration format

- Compact units: `ms`, `s`, `m`, `h`, `d`, `w`, `mo`, `y`.
- Long names (`seconds`, `minutes`, `hours`, `days`, `weeks`, `months`, `years`) and combinations such as `1d12h`, `1h 30m` also parse.
- `1 month` = 30 days, `1 year` = 365 days.
- `permanent`, `perm`, `forever`, `eternal`, `eternity`, `never`, `-1` = never expires.
- A bare number is treated as seconds.
- Zero or unparseable durations are rejected for `ban` and `mute`.
- Durations over 100 years display as `Eternity`.

### Invalid entries

- Unknown action types, missing/zero durations and empty action lists are skipped with a warning in the server log.
- Duplicate ladder keys or display names are skipped.
- A file that is invalid YAML, missing the `punishments:` section, empty, or yields zero valid ladders fails to load.

---

## Configuration — `config.yml`

| Key | Default | Meaning |
|---|---|---|
| `header` | `"BAN HAMMER"` | Banner text on broadcasts, screens and Discord posts. |
| `fallback-punisher` | `"Watchdog"` | Credited punisher when the console or Discord bot runs a command. |
| `fallback-punisher-head-name` | `"MHF_Question"` | Head shown for the fallback punisher. |
| `discord-link` | `"discord.gg/discordlink"` | Footer link shown on punishment screens and mute notices. |
| `broadcast-punishments` | `true` | Broadcast ban/warn/mute/kick messages to all online players. |
| `broadcast-reloads` | `true` | Broadcast the reload banner when `/banhammer reload` succeeds. |
| `play-sounds` | `true` | Play the original Ban Hammer sounds. |
| `use-shadow` | `true` | Adds the Skript's `<shadow:#000000:1>` drop shadow. Set `false` for plain text. |
| `expiry-check-seconds` | `30` | Interval for deleting expired bans, mutes and warnings. Clamped to `5`–`3600`; `0` disables the periodic sweep (expiry is still checked lazily whenever data is read). |
| `history-limit` | `200` | Maximum history lines kept per player/IP, clamped to `10`–`5000`. Oldest lines drop first. |

Online staff are credited by name and shown with their own head; console and Discord actions use the fallback punisher and head.

Player names are resolved in this order: online players, names already in `data.json`, Bukkit's cached profile, then the Mojang API. Unknown names report the missing-player screen.

---

## Discord logging (optional)

Discord is **disabled by default**. Two transports are supported, selected by `discord.mode`.

```yaml
discord:
  enabled: false
  mode: "bot"           # "bot" or "webhook"

  # ---- mode: bot ----
  bot-token: "YourDiscordBotToken!"
  punish-channel: "IDofthepunishmentchannel!"
  proof-threads: true
  bot-activity: "BAN HAMMER"

  # ---- mode: webhook ----
  webhook-url: "https://discord.com/api/webhooks/YOUR_WEBHOOK_ID/YOUR_WEBHOOK_TOKEN"
  webhook-username: "Ban Hammer"
  webhook-avatar-url: ""
```

### `mode: webhook` — log-only

- Set `discord.enabled: true`, `discord.mode: "webhook"`, and a valid `http://` or `https://` `webhook-url`.
- Optional `webhook-username` and `webhook-avatar-url` override how the webhook appears in Discord.
- Every in-game ban, warn, mute, kick, unpunish and unwarn is posted as a Discord message with the configured header and a `BanHammer` footer.
- Webhook mode has no gateway connection, so it does **not** answer `*commands` and does not create proof threads.

### `mode: bot` — JDA bot

- Requires a bot token and the numeric ID of the punishment channel (`punish-channel`).
- The bot needs the **Message Content** intent enabled in the Discord Developer Portal; it requests `GUILD_MESSAGES`, `MESSAGE_CONTENT` and `GUILD_MESSAGE_REACTIONS`.
- Punishment posts go to the punishment channel. With `proof-threads: true`, each punishment post gets ✅ / ❌ reactions and a `Proof of Punishment` thread is opened on it with a prompt to post proof.
- Messages posted before the bot finishes connecting are queued (bounded to 256) and flushed once ready.
- Commands are accepted **only** in the configured punishment channel, from non-bot, non-webhook messages, and start with `*`:

| Command | What it does |
|---|---|
| `*help` | Lists the Discord commands. |
| `*punishtypes` | Lists every loaded ladder display name. |
| `*punish <player> <reason>` | Applies the next rung of a ladder in-game. |
| `*warn <player> <reason>` | Issues a standalone non-expiring warning. |
| `*warns <player>` | Lists the player's active warnings. |
| `*unpunish <player>` | Runs the same clear/step-down as `/unpunish`. |
| `*alts <player>` | Lists known accounts on the player's IP. |
| `*history <player>` | Shows the player's punishment history. |

- Discord-triggered actions credit `fallback-punisher` (for example `Watchdog`) and mention the requesting staff member in replies.
- If the token or channel is invalid, the bot logs a startup error and stays inactive; the Minecraft server continues normally. Placeholder token/channel values and obviously malformed values are rejected before connecting.

### Reloading Discord settings

Discord settings live in `config.yml`; `/banhammer reload` shuts down the old transport and builds the new one from the reloaded config.

---

## Data storage

State lives in `plugins/BanHammer/data.json`:

- `players` — keyed by lowercase UUID: last known name, last IP, per-ladder escalation `counts`, active `ban`, active `mute`, `warnings`, and `history`.
- `ips` — keyed by IP: linked UUIDs (`uuids`, used for `/alts`), IP-wide `ban`, `mute` and `history`.

Expiries are epoch milliseconds; `0` means never expire. Writes are debounced off-thread, force-saved periodically and on plugin shutdown. If `data.json` is corrupt, it is renamed to `data.json.corrupt-<millis>` and the plugin starts with empty punishment data, logging the failure.

Stop the server before editing `data.json` by hand.

---

## Reload semantics

`/banhammer reload` re-reads **both** `config.yml` and `punishments.yml`.

- If either file is broken (invalid YAML, missing/invalid sections, zero valid ladders), the reload fails, nothing is swapped, and the currently loaded config, ladders, formatting and Discord transport keep working. The sender sees `Reload failed: <reason>` and the log records a warning.
- On success the plugin swaps in the new config and ladder registry, rebuilds message formatting, applies `history-limit`, rebuilds the Discord transport, restarts the expiry sweep, and broadcasts the reload banner when `broadcast-reloads` is enabled.
- Reload does not re-read `data.json` and does not reset ladder counters, active punishments, warnings or history.

---

## Build from source

Requirements: JDK 25 and Maven.

```bash
cd banhammer
mvn -B clean package
```

- Compiles against `io.papermc.paper:paper-api:26.3.build.277-stable` with `-Xlint:deprecation -Xlint:unchecked`.
- Runs the unit tests (`ConfigTest`, `DurationTest`, `MessagesTest`, `PunishmentRegistryTest`, `StoreTest`).
- Produces the shaded plugin jar at `target/BanHammer-1.0.0.jar` with JDA, Gson and SnakeYAML bundled; `slf4j-api` and `module-info.class` are excluded because the server supplies logging.

Run only the tests with:

```bash
mvn -B test
```
