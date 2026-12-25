package me.kixa.banhammer.command;

import me.kixa.banhammer.BanHammerPlugin;
import me.kixa.banhammer.Duration;
import me.kixa.banhammer.Messages;
import me.kixa.banhammer.Util;
import me.kixa.banhammer.Updater;
import me.kixa.banhammer.PunishmentRegistry;
import me.kixa.banhammer.PunishService;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Every BanHammer command. Permission checks live in the executors (not plugin.yml)
 * so a denied sender gets the branded message instead of the vanilla one.
 */
public final class Commands {

    private Commands() {}

    public static void registerAll(BanHammerPlugin plugin) {
        bind(plugin, "punish", new PunishCommand(plugin));
        bind(plugin, "unpunish", new UnpunishCommand(plugin));
        bind(plugin, "warn", new WarnCommand(plugin));
        bind(plugin, "warns", new WarnsCommand(plugin));
        bind(plugin, "unwarn", new UnwarnCommand(plugin));
        bind(plugin, "alts", new AltsCommand(plugin));
        bind(plugin, "history", new HistoryCommand(plugin));
        bind(plugin, "staffhistory", new StaffHistoryCommand(plugin));
        bind(plugin, "tempban", new TempBanCommand(plugin));
        bind(plugin, "ban", new BanCommand(plugin));
        bind(plugin, "banip", new BanIpCommand(plugin));
        bind(plugin, "tempmute", new TempMuteCommand(plugin));
        bind(plugin, "mute", new MuteCommand(plugin));
        bind(plugin, "tempmuteip", new TempMuteIpCommand(plugin));
        bind(plugin, "kick", new KickCommand(plugin));
        bind(plugin, "smite", new SmiteCommand(plugin));
        bind(plugin, "report", new ReportCommand(plugin));
        bind(plugin, "freeze", new FreezeCommand(plugin));
        bind(plugin, "commandspy", new CommandSpyCommand(plugin));
        bind(plugin, "cmdspy", new CommandSpyCommand(plugin));
        bind(plugin, "punishments", new PunishmentsCommand(plugin));
        bind(plugin, "banhammer", new BanHammerCommand(plugin));
    }

    /** 30-minute cooldown per reporter for /report, keyed by reporter name. */
    private static final ConcurrentHashMap<String, Long> REPORT_COOLDOWN = new ConcurrentHashMap<>();

    /** Clears all /report cooldowns — called on /banhammer reload so stale timestamps don't persist. */
    public static void clearReportCooldowns() {
        REPORT_COOLDOWN.clear();
    }

    private static void bind(BanHammerPlugin plugin, String name, Base handler) {
        PluginCommand command = plugin.getCommand(name);
        if (command == null) {
            plugin.getLogger().severe("Command /" + name + " is missing from plugin.yml — skipped");
            return;
        }
        command.setExecutor(handler);
        command.setTabCompleter(handler);
    }

    // ------------------------------------------------------------------ shared plumbing

    private abstract static class Base implements CommandExecutor, TabCompleter {
        final BanHammerPlugin plugin;

        Base(BanHammerPlugin plugin) {
            this.plugin = plugin;
        }

        /** Player name, or null for console (resolved to fallback-punisher downstream). */
        String punisher(CommandSender source) {
            return source instanceof Player p ? p.getName() : null;
        }

        void reply(CommandSender to, String mini) {
            try {
                to.sendMessage(plugin.messages().toComponent(mini));
            } catch (RuntimeException ignored) {
                // sender logged out mid-resolution
            }
        }

        void reply(CommandSender to, net.kyori.adventure.text.Component component) {
            try {
                to.sendMessage(component);
            } catch (RuntimeException ignored) {
                // sender logged out mid-resolution
            }
        }

        void sound(CommandSender to, String which) {
            try {
                plugin.messages().sound(to, which);
            } catch (RuntimeException ignored) {
            }
        }

        void deny(CommandSender source) {
            reply(source, plugin.messages().permissionDenied());
            sound(source, "donkey");
        }

        static String join(String[] args, int from) {
            StringBuilder sb = new StringBuilder();
            for (int i = from; i < args.length; i++) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(args[i]);
            }
            return sb.toString();
        }

        List<String> onlineNames() {
            List<String> out = new ArrayList<>();
            for (Player p : plugin.getServer().getOnlinePlayers()) out.add(p.getName());
            return out;
        }

        static List<String> filter(List<String> options, String prefix) {
            String p = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String o : options) {
                if (o.toLowerCase(Locale.ROOT).startsWith(p)) out.add(o);
            }
            return out;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /punish

    static final class PunishCommand extends Base {
        PunishCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.use")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            if (args.length == 0) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            if (args.length == 1) {
                reply(source, msg.missingArg("reason"));
                sound(source, "donkey");
                return true;
            }
            String playerArg = args[0];
            String reasonText = join(args, 1);
            PunishmentRegistry.Entry entry = plugin.registry().get(reasonText);
            if (entry == null) {
                reply(source, msg.invalidReason(reasonText));
                sound(source, "donkey");
                return true;
            }
            String punisher = punisher(source);
            plugin.service().resolveAsync(playerArg, target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().punishTarget(target, entry, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.use")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            if (args.length == 2) return filter(plugin.registry().displayNames(), args[1]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /unpunish

    static final class UnpunishCommand extends Base {
        UnpunishCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.use")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            String name = args.length >= 1 ? args[0] : (source instanceof Player p ? p.getName() : null);
            if (name == null) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String punisher = punisher(source);
            plugin.service().resolveAsync(name, target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                boolean cleared = plugin.service().unpunish(target, punisher);
                if (cleared) reply(source, plugin.messages().cleared(target.name()));
                else reply(source, plugin.messages().noOngoing(target.name()));
                sound(source, "amethyst");
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.use")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /warn

    static final class WarnCommand extends Base {
        WarnCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.use")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            if (args.length == 0) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            if (args.length == 1) {
                reply(source, msg.missingArg("reason"));
                sound(source, "donkey");
                return true;
            }
            String reason = join(args, 1);
            if (reason.isBlank()) {
                reply(source, msg.missingArg("reason"));
                sound(source, "donkey");
                return true;
            }
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().warnManual(target, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.use")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /warns

    static final class WarnsCommand extends Base {
        WarnsCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.warns")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            String name = args.length >= 1 ? args[0] : (source instanceof Player p ? p.getName() : null);
            if (name == null) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            plugin.service().resolveAsync(name, target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                reply(source, plugin.service().warnsComponent(target));
                sound(source, "amethyst");
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.warns")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /unwarn

    static final class UnwarnCommand extends Base {
        UnwarnCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.use")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            if (args.length == 0) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            if (args.length == 1) {
                reply(source, msg.missingArg("warning number or 'all'"));
                sound(source, "donkey");
                return true;
            }
            String selector = args[1];
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                PunishService.UnwarnResult result = plugin.service().unwarn(target, selector, punisher);
                switch (result.status()) {
                    case REMOVED -> {
                        reply(source, plugin.messages().warningsRemoved(target.name(), result.removed()));
                        sound(source, "amethyst");
                    }
                    case NO_WARNINGS -> {
                        reply(source, plugin.messages().noWarnings(target.name()));
                        sound(source, "donkey");
                    }
                    case INVALID_SELECTOR -> {
                        reply(source, plugin.messages().invalidWarningSelector(selector, result.available()));
                        sound(source, "donkey");
                    }
                }
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.use")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            if (args.length == 2) {
                List<String> options = new ArrayList<>();
                options.add("all");
                for (int i = 1; i <= 10; i++) options.add(String.valueOf(i));
                return filter(options, args[1]);
            }
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /alts

    static final class AltsCommand extends Base {
        AltsCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.alts")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            String name = args.length >= 1 ? args[0] : (source instanceof Player p ? p.getName() : null);
            if (name == null) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            plugin.service().resolveAsync(name, target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                reply(source, plugin.service().altsComponent(target));
                sound(source, "amethyst");
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.alts")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /history

    static final class HistoryCommand extends Base {
        HistoryCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.history")) {
                deny(source);
                return true;
            }
            Messages msg = plugin.messages();
            String name = args.length >= 1 ? args[0] : (source instanceof Player p ? p.getName() : null);
            if (name == null) {
                reply(source, msg.missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            plugin.service().resolveAsync(name, target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                reply(source, plugin.service().historyComponent(target));
                sound(source, "amethyst");
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.history")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /banhammer

    static final class BanHammerCommand extends Base {
        BanHammerCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            Messages msg = plugin.messages();
            if (args.length == 0) {
                reply(source, msg.adminUsage());
                return true;
            }
            if (args[0].equalsIgnoreCase("reload")) {
                if (!source.hasPermission("banhammer.reload")) {
                    deny(source);
                    return true;
                }
                BanHammerPlugin.ReloadOutcome outcome = plugin.reloadAll();
                if (outcome.ok()) {
                    reply(source, plugin.messages().reloaded(outcome.types()));
                    sound(source, "select");
                } else {
                    reply(source, plugin.messages().reloadFailed(outcome.error()));
                    sound(source, "donkey");
                }
                return true;
            }
            if (args[0].equalsIgnoreCase("majorreload")) {
                if (!source.hasPermission("banhammer.reload")) {
                    deny(source);
                    return true;
                }
                reply(source, "<aqua>Major reload in progress — BanHammer is restarting…");
                sound(source, "select");
                Bukkit.getScheduler().runTask(plugin, () -> {
                    org.bukkit.plugin.PluginManager pm = Bukkit.getPluginManager();
                    pm.disablePlugin(plugin);
                    pm.enablePlugin(plugin);
                });
                return true;
            }
            if (args[0].equalsIgnoreCase("support")) {
                reply(source, "<aqua>Support: <hover:show_text:'Click to copy'><click:suggest_command:'https://discord.gg/3JwZMm5nvU'>https://discord.gg/3JwZMm5nvU</click></hover>");
                sound(source, "select");
                return true;
            }
            if (args[0].equalsIgnoreCase("update")) {
                if (!source.hasPermission("banhammer.reload")) {
                    deny(source);
                    return true;
                }
                new Updater(plugin).check();
                reply(source, plugin.messages().reloaded(plugin.registry().size()));
                sound(source, "select");
                return true;
            }
            reply(source, msg.adminUsage());
            sound(source, "donkey");
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (args.length == 1) {
                List<String> subs = new ArrayList<>(List.of("reload", "majorreload", "update", "support"));
                if (!sender.hasPermission("banhammer.reload")) subs.removeIf(s -> s.equals("reload") || s.equals("majorreload") || s.equals("update"));
                return filter(subs, args[0]);
            }
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /staffhistory

    static final class StaffHistoryCommand extends Base {
        StaffHistoryCommand(BanHammerPlugin plugin) {
            super(plugin);
        }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.staffhistory")) {
                deny(source);
                return true;
            }
            String name = args.length >= 1 ? args[0] : (source instanceof Player p ? p.getName() : null);
            if (name == null) {
                reply(source, plugin.messages().missingArg("staff member"));
                sound(source, "donkey");
                return true;
            }
            reply(source, plugin.service().staffHistoryComponent(name));
            sound(source, "amethyst");
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.staffhistory")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /tempban

    static final class TempBanCommand extends Base {
        TempBanCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.ban")) { deny(source); return true; }
            if (args.length < 2) {
                reply(source, plugin.messages().missingArg(args.length == 0 ? "player" : "duration"));
                sound(source, "donkey");
                return true;
            }
            Duration duration = Duration.parse(args[1]);
            if (duration == null || duration.seconds() <= 0 && !duration.permanent()) {
                reply(source, plugin.messages().invalidDuration(args[1]));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 3 ? join(args, 2) : "";
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().ban(target, duration, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.ban")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /ban (permanent)

    static final class BanCommand extends Base {
        BanCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.ban")) { deny(source); return true; }
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 2 ? join(args, 1) : "";
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().ban(target, Duration.PERMANENT, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.ban")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /banip

    static final class BanIpCommand extends Base {
        BanIpCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.ban")) { deny(source); return true; }
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("ip"));
                sound(source, "donkey");
                return true;
            }
            String ip = args[0];
            if (Util.normalizeIp(ip) == null) {
                reply(source, plugin.messages().invalidIp(ip));
                sound(source, "donkey");
                return true;
            }
            Duration duration;
            int reasonFrom;
            if (args.length >= 2) {
                Duration parsed = Duration.parse(args[1]);
                if (parsed != null && (parsed.permanent() || parsed.seconds() > 0)) {
                    duration = parsed;
                    reasonFrom = 2;
                } else {
                    duration = Duration.PERMANENT;
                    reasonFrom = 1;
                }
            } else {
                duration = Duration.PERMANENT;
                reasonFrom = 1;
            }
            String reason = reasonFrom < args.length ? join(args, reasonFrom) : "";
            String punisher = punisher(source);
            plugin.service().banIp(ip, duration, reason, punisher);
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.ban")) return List.of();
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /tempmute

    static final class TempMuteCommand extends Base {
        TempMuteCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.mute")) { deny(source); return true; }
            if (args.length < 2) {
                reply(source, plugin.messages().missingArg(args.length == 0 ? "player" : "duration"));
                sound(source, "donkey");
                return true;
            }
            Duration duration = Duration.parse(args[1]);
            if (duration == null || (duration.seconds() <= 0 && !duration.permanent())) {
                reply(source, plugin.messages().invalidDuration(args[1]));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 3 ? join(args, 2) : "";
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().mute(target, duration, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.mute")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /mute (permanent)

    static final class MuteCommand extends Base {
        MuteCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.mute")) { deny(source); return true; }
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 2 ? join(args, 1) : "";
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().mute(target, Duration.PERMANENT, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.mute")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /tempmuteip

    static final class TempMuteIpCommand extends Base {
        TempMuteIpCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.mute")) { deny(source); return true; }
            if (args.length < 2) {
                reply(source, plugin.messages().missingArg(args.length == 0 ? "ip" : "duration"));
                sound(source, "donkey");
                return true;
            }
            String ip = args[0];
            if (Util.normalizeIp(ip) == null) {
                reply(source, plugin.messages().invalidIp(ip));
                sound(source, "donkey");
                return true;
            }
            Duration duration = Duration.parse(args[1]);
            if (duration == null || (duration.seconds() <= 0 && !duration.permanent())) {
                reply(source, plugin.messages().invalidDuration(args[1]));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 3 ? join(args, 2) : "";
            String punisher = punisher(source);
            plugin.service().muteIp(ip, duration, reason, punisher);
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.mute")) return List.of();
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /kick

    static final class KickCommand extends Base {
        KickCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.ban")) { deny(source); return true; }
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 2 ? join(args, 1) : "";
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().kick(target, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.ban")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /smite

    static final class SmiteCommand extends Base {
        SmiteCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.ban")) { deny(source); return true; }
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String reason = args.length >= 2 ? join(args, 1) : "";
            String punisher = punisher(source);
            plugin.service().resolveAsync(args[0], target -> {
                if (target == null) {
                    reply(source, plugin.messages().missingArg("player"));
                    sound(source, "donkey");
                    return;
                }
                plugin.service().smite(target, reason, punisher);
            });
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.ban")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /report

    static final class ReportCommand extends Base {
        ReportCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String reporter = source instanceof Player p ? p.getName() : "console";
            Long last = REPORT_COOLDOWN.get(reporter);
            long now = System.currentTimeMillis();
            if (last != null && now - last < 30L * 60 * 1000) {
                long remaining = (30L * 60 * 1000 - (now - last)) / 1000;
                reply(source, plugin.messages().reportCooldown((int) remaining));
                sound(source, "donkey");
                return true;
            }
            REPORT_COOLDOWN.put(reporter, now);

            String targetName = args[0];
            String reason = plugin.messages().reportReason(args.length >= 2 ? join(args, 1) : "");

            // Broadcast to everyone with banhammer.reports
            boolean any = false;
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.hasPermission("banhammer.reports")) {
                    online.sendMessage(plugin.messages().toComponent(
                            plugin.messages().reportBroadcast(targetName, reporter, reason)));
                    any = true;
                }
            }

            // Log to Discord channel if configured
            String channel = plugin.config().reportChannel;
            if (channel != null && !channel.isBlank()) {
                plugin.discord().postTo(channel,
                        ":bust_in_silhouette: **Report** `" + targetName + "` reported by `" + reporter
                                + "`" + (reason.isEmpty() ? "" : " for: `" + reason + "`"));
            }

            if (!any) {
                reply(source, plugin.messages().reportNoStaff());
            }
            sound(source, "amethyst");
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /freeze

    static final class FreezeCommand extends Base {
        FreezeCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.freeze")) { deny(source); return true; }
            if (args.length < 1) {
                reply(source, plugin.messages().missingArg("player"));
                sound(source, "donkey");
                return true;
            }
            String targetName = args[0];
            boolean nowFrozen = !plugin.isFrozen(targetName);
            plugin.setFrozen(targetName, nowFrozen);

            String verb = nowFrozen ? "frozen" : "unfrozen";
            Messages msg = plugin.messages();
            reply(source, "<aqua>\n" + msg.icon() + ' ' + msg.banner() + "  <white>"
                    + targetName + " has been " + verb + "." + msg.end());
            sound(source, nowFrozen ? "anvil" : "select");

            // Alert staff with banhammer.freeze
            String notifier = source instanceof Player p ? p.getName() : "Console";
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (online.hasPermission("banhammer.freeze") && !online.equals(source)) {
                    online.sendMessage(plugin.messages().toComponent(
                            "<aqua>\n" + msg.icon() + ' ' + msg.banner() + "  <white>"
                                    + notifier + " has " + verb + " " + targetName + "." + msg.end()));
                }
            }
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.freeze")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /commandspy /cmdspy

    static final class CommandSpyCommand extends Base {
        CommandSpyCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            Messages msg = plugin.messages();
            if (!(source instanceof Player p)) {
                reply(source, msg.toComponent("<aqua>\n" + msg.icon() + ' ' + msg.banner() + "  <white>"
                        + msg.sh("Command spy is player-only.") + msg.end()));
                return true;
            }
            if (!source.hasPermission("banhammer.commandspy")) { deny(source); return true; }
            boolean nowSpy = !plugin.isCommandSpy(p.getName());
            plugin.setCommandSpy(p.getName(), nowSpy);
            reply(source, "<aqua>\n" + msg.icon() + ' ' + msg.banner() + "  <white>"
                    + msg.sh("Command spy is now ") + msg.blockName(nowSpy ? "on" : "off")
                    + msg.sh(".") + msg.end());
            sound(source, nowSpy ? "amethyst" : "donkey");
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            return List.of();
        }
    }

    // ------------------------------------------------------------------ /punishments (GUI)

    static final class PunishmentsCommand extends Base {
        PunishmentsCommand(BanHammerPlugin plugin) { super(plugin); }

        @Override
        public boolean onCommand(CommandSender source, Command command, String label, String[] args) {
            if (!source.hasPermission("banhammer.use")) { deny(source); return true; }
            if (!(source instanceof Player p)) {
                reply(source, plugin.messages().toComponent(
                        "<aqua>\n" + plugin.messages().icon() + ' ' + plugin.messages().banner()
                                + "  <white>" + plugin.messages().lang().get("gui-player-only") + plugin.messages().end()));
                return true;
            }
            String target = args.length >= 1 ? args[0] : p.getName();
            plugin.punishmentGui().open(p, target);
            return true;
        }

        @Override
        public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
            if (!sender.hasPermission("banhammer.use")) return List.of();
            if (args.length == 1) return filter(onlineNames(), args[0]);
            return List.of();
        }
    }
}
