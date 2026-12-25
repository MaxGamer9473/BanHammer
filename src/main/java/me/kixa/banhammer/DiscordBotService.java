package me.kixa.banhammer;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Activity;
import net.dv8tion.jda.api.entities.Member;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.Role;
import net.dv8tion.jda.api.entities.channel.ChannelType;
import net.dv8tion.jda.api.entities.channel.concrete.TextChannel;
import net.dv8tion.jda.api.entities.channel.concrete.ThreadChannel;
import net.dv8tion.jda.api.entities.channel.middleman.MessageChannel;
import net.dv8tion.jda.api.components.container.Container;
import net.dv8tion.jda.api.components.separator.Separator;
import net.dv8tion.jda.api.components.textdisplay.TextDisplay;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.utils.messages.MessageCreateBuilder;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.messages.MessageCreateData;

import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;

/**
 * Discord bot transport (skript's Disky bot rebuilt on JDA):
 * <ul>
 *   <li>posts punishment logs to the punish channel</li>
 *   <li>adds ✅ / ❌ reactions and opens a "Proof of Punishment" thread (proof-threads: true)</li>
 *   <li>answers *help, *punishtypes, *punish, *warn, *warns, *unpunish, *alts, *history,
 *       *staffhistory from any text channel or thread, replying in the channel they came from</li>
 *   <li>gates *commands on discord.rolerequired when set (role name or ID)</li>
 * </ul>
 * Log posts made before the bot finishes connecting are queued (bounded) and flushed once ready.
 */
final class DiscordBotService implements DiscordService {

    private static final int MAX_PENDING = 256;

    private static final String HELP = "**ALL** `Ban Hammer` commands useable in the Discord:\n" +
            "> - *help -> Shows you this message\n" +
            "> - *punish [Player] [Reason] -> Punishes a player ingame\n" +
            "> - *warn [Player] [Reason] -> Issues a warning to a player\n" +
            "> - *warns [Player] -> Shows a player's active warnings\n" +
            "> - *punishtypes -> Shows a list of all punishment types to use!\n" +
            "> - *unpunish [Player] -> Revokes punishments from a player\n" +
            "> - *alts [Player] -> Shows the alts of a player\n" +
            "> - *history [Player] -> Shows a player's punishment history\n" +
            "> - *staffhistory [Staff] -> Shows the punishments a staff member has issued";

    private record Pending(String message, boolean threaded, String verb) {}

    private final BanHammerPlugin plugin;
    private final Logger log;
    private final String header;
    private final String punishChannelId;
    private final boolean proofThreads;
    private final String roleRequired;

    private final ConcurrentLinkedQueue<Pending> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger pendingCount = new AtomicInteger();

    private volatile JDA jda;
    private volatile TextChannel punishChannel;
    private volatile boolean jdaReady;
    private volatile boolean stopped;

    DiscordBotService(BanHammerPlugin plugin, Config cfg, Logger log) {
        this.plugin = plugin;
        this.log = log;
        this.header = cfg.header;
        this.punishChannelId = cfg.punishChannel.trim();
        this.proofThreads = cfg.proofThreads;
        this.roleRequired = cfg.discordRoleRequired == null ? "" : cfg.discordRoleRequired.trim();
        String activity = cfg.botActivity == null || cfg.botActivity.isBlank() ? "BAN HAMMER" : cfg.botActivity.trim();

        Thread connector = new Thread(() -> connect(cfg.botToken.trim(), activity), "BanHammer-Discord");
        connector.setDaemon(true);
        connector.start();
    }

    private void connect(String token, String activity) {
        try {
            JDA built = JDABuilder.create(token,
                            GatewayIntent.GUILD_MESSAGES,
                            GatewayIntent.MESSAGE_CONTENT,
                            GatewayIntent.GUILD_MESSAGE_REACTIONS)
                    .addEventListeners(new MessageListener())
                    .setActivity(Activity.playing(activity))
                    .setEnableShutdownHook(false)
                    .build();
            jda = built;
            if (stopped) {
                built.shutdownNow();
                return;
            }
            built.awaitReady();
            if (stopped) {
                built.shutdownNow();
                return;
            }
            TextChannel channel = built.getTextChannelById(punishChannelId);
            if (channel == null) {
                log.warning("Discord punish channel '" + punishChannelId + "' not found — check discord.punish-channel");
            } else {
                punishChannel = channel;
                log.info("Discord bot ready as " + built.getSelfUser().getName() + " — punish channel #" + channel.getName());
            }
            jdaReady = true;
            flushPending();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!stopped) log.warning("Discord bot startup interrupted");
        } catch (Exception e) {
            if (!stopped) log.severe("Discord bot failed to start: " + oneLine(e));
        }
    }

    private static String oneLine(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isBlank() ? e.getClass().getSimpleName() : m.replaceAll("\\s+", " ").trim();
    }

    // ------------------------------------------------------------------ posting

    @Override
    public boolean active() {
        return !stopped && punishChannel != null;
    }

    @Override
    public void post(String message, boolean threaded, String verb) {
        if (stopped || message == null || message.isEmpty()) return;
        TextChannel channel = punishChannel;
        if (channel != null) {
            send(channel, message, threaded, verb);
            return;
        }
        if (jdaReady) return; // connected, but the configured punish channel is missing (logged at connect)
        if (pendingCount.incrementAndGet() <= MAX_PENDING) {
            pending.add(new Pending(message, threaded, verb));
        } else {
            pendingCount.decrementAndGet();
        }
    }

    @Override
    public void postTo(String channelId, String message) {
        if (stopped || channelId == null || channelId.isBlank() || message == null || message.isEmpty()) return;
        JDA current = jda;
        if (current == null) {
            post(message, false, "BANHAMMER");
            return;
        }
        try {
            MessageChannel channel = current.getChannelById(MessageChannel.class, channelId);
            if (channel == null) {
                post(message, false, "BANHAMMER");
                return;
            }
            send(channel, message, false, "BANHAMMER");
        } catch (Exception e) {
            log.warning("Discord reply failed: " + oneLine(e));
        }
    }

    private void flushPending() {
        TextChannel channel = punishChannel;
        Pending next;
        while ((next = pending.poll()) != null) {
            pendingCount.decrementAndGet();
            if (channel != null) send(channel, next.message(), next.threaded(), next.verb());
        }
        pendingCount.set(0);
    }

    private void send(MessageChannel channel, String message, boolean threaded, String verb) {
        try {
            String v = verb == null || verb.isBlank() ? "BAN HAMMER" : verb.trim().toUpperCase(Locale.ROOT);
            Container container = Container.of(
                    TextDisplay.of("## " + v + "\n\n" + (message == null ? "" : message)),
                    Separator.createDivider(Separator.Spacing.SMALL),
                    TextDisplay.of("-# \u0299\u1d00\u0274\u029c\u1d00\u1d0d\u1d0d\u1d07\u0280 | `@maxgamer9473`"));
            MessageCreateData data = new MessageCreateBuilder().useComponentsV2().addComponents(container).build();
            channel.sendMessage(data).queue(msg -> {
                if (!threaded || !proofThreads || stopped) return;
                if (!(channel instanceof TextChannel text)) return;
                attachProof(msg, text);
            }, err -> log.warning("Discord post failed: " + oneLine(err)));
        } catch (Exception e) {
            log.warning("Discord post failed: " + oneLine(e));
        }
    }

    private void attachProof(Message msg, TextChannel channel) {
        try {
            msg.addReaction(Emoji.fromUnicode("✅")).queue();
            msg.addReaction(Emoji.fromUnicode("❌")).queue();
            channel.createThreadChannel("Proof of Punishment", msg.getId())
                    .setAutoArchiveDuration(ThreadChannel.AutoArchiveDuration.TIME_1_HOUR)
                    .queue(thread -> thread.sendMessage("**`[" + header + "]`** Please post proof of this punishment below.").queue(),
                            err -> log.warning("Failed to open proof thread: " + oneLine(err)));
        } catch (Exception e) {
            log.warning("Failed to open proof thread: " + oneLine(e));
        }
    }

    @Override
    public void shutdown() {
        stopped = true;
        jdaReady = true;
        pending.clear();
        pendingCount.set(0);
        JDA current = jda;
        if (current != null) {
            try {
                current.shutdown();
            } catch (Exception ignored) {
            }
            try {
                current.shutdownNow();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------------ bot commands

    private static boolean matches(String lower, String command) {
        return lower.equals(command) || lower.startsWith(command + " ");
    }

    private static String argsAfter(String raw, String command) {
        String t = raw.trim();
        if (t.length() <= command.length()) return "";
        return t.substring(command.length()).trim();
    }

    /** True when no role is configured or the member holds the configured role by ID or name. */
    private boolean hasRequiredRole(MessageReceivedEvent event) {
        if (roleRequired.isEmpty()) return true;
        Member member = event.getMember();
        if (member == null) return false;
        for (Role role : member.getRoles()) {
            if (role.getId().equals(roleRequired) || role.getName().equalsIgnoreCase(roleRequired)) return true;
        }
        return member.getRoles().stream().anyMatch(r -> r.getId().equals(roleRequired));
    }

    private final class MessageListener extends ListenerAdapter {

        @Override
        public void onMessageReceived(MessageReceivedEvent event) {
            try {
                handle(event);
            } catch (Exception e) {
                log.warning("Discord command failed: " + oneLine(e));
            }
        }

        private void handle(MessageReceivedEvent event) {
            if (stopped) return;
            if (event.isWebhookMessage() || event.getAuthor().isBot() || event.getAuthor().isSystem()) return;
            ChannelType type = event.getChannelType();
            if (type != ChannelType.TEXT && type != ChannelType.GUILD_PUBLIC_THREAD
                    && type != ChannelType.GUILD_PRIVATE_THREAD) return;
            MessageChannel channel = event.getChannel();
            String channelId = channel.getId();

            String raw = event.getMessage().getContentRaw().trim();
            if (raw.isEmpty() || raw.charAt(0) != '*') return;
            String lower = raw.toLowerCase(Locale.ROOT);
            String mention = "<@" + event.getAuthor().getId() + ">";

            if (!hasRequiredRole(event)) {
                reply(channelId, mention + ", you need the `" + roleRequired + "` role to use Ban Hammer commands.");
                return;
            }

            if (matches(lower, "*help")) {
                reply(channelId, HELP);
                return;
            }
            if (matches(lower, "*punishtypes")) {
                StringBuilder list = new StringBuilder("***Punishtypes**: A list of all punishments ->");
                for (String name : plugin.registry().displayNames()) {
                    list.append("\n> - `").append(name).append('`');
                }
                list.append("\n~~       ~~");
                reply(channelId, list.toString());
                return;
            }
            if (matches(lower, "*punish")) {
                String rest = argsAfter(raw, "*punish");
                int sp = rest.indexOf(' ');
                if (rest.isEmpty() || sp < 0) {
                    reply(channelId, mention + ", Please specify a player and reason! `*punish [Player] [Reason]`");
                    return;
                }
                String player = rest.substring(0, sp).trim();
                String reason = rest.substring(sp + 1).trim();
                if (reason.isEmpty()) {
                    reply(channelId, mention + ", Please specify a reason! `*punish [Player] [Reason]`");
                    return;
                }
                PunishmentRegistry.Entry entry = plugin.registry().get(reason);
                if (entry == null) {
                    reply(channelId, mention + ", Please specify a **valid** reason! `*punish [Player] [Reason]` (Use `*punishtypes` to view all reasons!)");
                    return;
                }
                plugin.service().discordPunish(player, entry, mention, channelId);
                return;
            }
            if (matches(lower, "*warn")) {
                String rest = argsAfter(raw, "*warn");
                int sp = rest.indexOf(' ');
                if (rest.isEmpty() || sp < 0) {
                    reply(channelId, mention + ", Please specify a player and reason! `*warn [Player] [Reason]`");
                    return;
                }
                String player = rest.substring(0, sp).trim();
                String reason = rest.substring(sp + 1).trim();
                if (reason.isEmpty()) {
                    reply(channelId, mention + ", Please specify a reason! `*warn [Player] [Reason]`");
                    return;
                }
                plugin.service().discordWarn(player, reason, mention, channelId);
                return;
            }
            if (matches(lower, "*warns")) {
                String arg = argsAfter(raw, "*warns");
                if (arg.isEmpty()) {
                    reply(channelId, mention + ", Please specify a **player**! `*warns [Player]`");
                    return;
                }
                plugin.service().discordWarns(arg, mention, channelId);
                return;
            }
            if (matches(lower, "*unpunish")) {
                String arg = argsAfter(raw, "*unpunish");
                if (arg.isEmpty()) {
                    reply(channelId, mention + ", Please specify a **player**! `*unpunish [Player]`");
                    return;
                }
                plugin.service().discordUnpunish(arg, mention, channelId);
                return;
            }
            if (matches(lower, "*alts")) {
                String arg = argsAfter(raw, "*alts");
                if (arg.isEmpty()) {
                    reply(channelId, mention + ", Please specify a **player**! `*alts [Player]`");
                    return;
                }
                plugin.service().discordAlts(arg, mention, channelId);
                return;
            }
            if (matches(lower, "*history")) {
                String arg = argsAfter(raw, "*history");
                if (arg.isEmpty()) {
                    reply(channelId, mention + ", Please specify a **player**! `*history [Player]`");
                    return;
                }
                plugin.service().discordHistory(arg, mention, channelId);
                return;
            }
            if (matches(lower, "*staffhistory")) {
                String arg = argsAfter(raw, "*staffhistory");
                if (arg.isEmpty()) {
                    reply(channelId, mention + ", Please specify a **staff member**! `*staffhistory [Staff]`");
                    return;
                }
                reply(channelId, mention + plugin.service().staffHistoryMarkdown(arg));
            }
        }
    }

    /** Replies in the channel a command came from; logs remain in the punish channel. */
    private void reply(String channelId, String message) {
        postTo(channelId, message);
    }
}
