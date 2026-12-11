package dev.klash.voiceChatMedia;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import dev.klash.voiceChatMedia.audio.MusicManager;
import dev.klash.voiceChatMedia.commands.*;
import dev.klash.voiceChatMedia.util.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.StringUtil;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

public final class VoiceChatMedia extends JavaPlugin {

    public static Logger LOGGER;

    public static VoiceChatMedia get() {
        return getPlugin(VoiceChatMedia.class);
    }

    public static boolean vcRegistered = false;

    VoiceChatPlugin plugin;
    public volatile dev.klash.voiceChatMedia.video.Screens screens;

    @Override
    public void onEnable() {
        VoiceChatMedia.LOGGER = getLogger();
        migrateOldFolder();
        saveDefaultConfig();
        loadMessages();

        BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service != null) {
            LOGGER.info("VC Service was not null! Attempting register");
            service.registerPlugin(plugin = new VoiceChatPlugin());
        }

        // load sources now (not on first /music) so YouTube sign-in instructions show up in the startup log
        MusicManager.getInstance();
        screens = new dev.klash.voiceChatMedia.video.Screens(this);
        getServer().getPluginManager().registerEvents(SCREEN, this);

        LOGGER.info("Loaded VoiceChatMedia!");
    }

    /** Before 4.0 this plugin was SimpleVoiceChatMusic: take over its folder (config, messages, cache) on first start. */
    private void migrateOldFolder() {
        java.nio.file.Path folder = getDataFolder().toPath();
        java.nio.file.Path old = folder.resolveSibling("SimpleVoiceChatMusic");
        if (java.nio.file.Files.exists(folder) || !java.nio.file.Files.isDirectory(old)) return;
        try {
            java.nio.file.Files.move(old, folder);
            LOGGER.info("Moved plugins/SimpleVoiceChatMusic to " + folder + " (this plugin's new name). Delete the old SimpleVoiceChatMusic jar if it's still there.");
        } catch (java.io.IOException e) {
            LOGGER.log(java.util.logging.Level.WARNING, "Could not move plugins/SimpleVoiceChatMusic to " + folder
                    + ": copy config.yml, messages.yml and the cache folder over yourself", e);
        }
    }

    @Override
    public void onDisable() {
        LOGGER.info("Cleaning up due to shutdown.");
        if (screens != null) screens.stopAll(); // before the shared LavaPlayer manager shuts down
        MusicManager.getInstance().cleanup();
        if(plugin != null) {
            getServer().getServicesManager().unregister(plugin);
            LOGGER.info("Unregistered VoiceChat service.");
        }
    }

    private final Map<String, dev.klash.voiceChatMedia.commands.Command> subcommands = Map.ofEntries(
            Map.entry("play", new PlayCommand()),
            Map.entry("stop", new StopCommand()),
            Map.entry("pause", new PauseCommand()),
            Map.entry("bassboost", new BassboostCommand()),
            Map.entry("kill", new KillCommand()),
            Map.entry("playing", new NowPlayingCommand()),
            Map.entry("queue", new QueueCommand()),
            Map.entry("resume", new ResumeCommand()),
            Map.entry("search", new SearchCommand()),
            Map.entry("skip", new SkipCommand()),
            Map.entry("volume", new VolumeCommand()),
            Map.entry("broadcast", new BroadcastCommand())
    );

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        boolean screen = command.getName().equalsIgnoreCase("screen");
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        if (!screen && ADMIN_SUBCOMMANDS.contains(sub)) {
            // admin commands also work from the console
            if (!sender.hasPermission(ADMIN_PERMISSION)) Messages.send(sender, "no-permission");
            else if (sub.equals("reload")) reload(sender);
            else reconnect(sender);
            return true;
        }

        if (!(sender instanceof Player player)) {
            Messages.send(sender, "player-only");
            return true;
        }

        if (screen) {
            run(player, SCREEN, args, "/screen");
            return true;
        }

        if (args.length == 0) {
            dev.klash.voiceChatMedia.util.Dialogs.panel(player);
            return true;
        }

        dev.klash.voiceChatMedia.commands.Command subcommand = subcommands.get(args[0].toLowerCase());
        if (subcommand == null) {
            Messages.send(sender, "usage-commands");
            return true;
        }
        run(player, subcommand, Arrays.copyOfRange(args, 1, args.length), "/music " + args[0]);
        return true;
    }

    private static final ScreenCommand SCREEN = new ScreenCommand();

    /** Runs a command, turning its "Usage: ..." and number errors into messages. */
    private void run(Player sender, dev.klash.voiceChatMedia.commands.Command command, String[] args, String name) {
        try {
            command.execute(sender, args);
        } catch (NumberFormatException e) {
            Messages.send(sender, "invalid-number");
        } catch (IllegalArgumentException e) {
            String message = e.getMessage();
            if (message != null && message.startsWith("Usage: ")) {
                String usage = message.substring("Usage: ".length());
                // clicking it types the command, up to the first argument
                sender.sendMessage(Messages.get("usage", "command", usage).clickEvent(
                        net.kyori.adventure.text.event.ClickEvent.suggestCommand(usage.replaceFirst(" [<\\[].*$", " "))));
            } else {
                Messages.send(sender, "internal-error");
            }
        } catch (Exception e) {
            Messages.send(sender, "internal-error");
            LOGGER.log(java.util.logging.Level.SEVERE, "Error running " + name, e);
        }
    }

    private static final String ADMIN_PERMISSION = "voicechatmedia.admin";
    private static final List<String> ADMIN_SUBCOMMANDS = List.of("reload", "reconnect");

    private void loadMessages() {
        java.io.File file = new java.io.File(getDataFolder(), "messages.yml");
        if (!file.exists()) saveResource("messages.yml", false);
        Messages.load(org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file));
    }

    /** Re-reads config.yml and messages.yml. Most settings apply at once; music sources are built at startup. */
    private void reload(CommandSender sender) {
        reloadConfig();
        loadMessages();
        if (VoiceChatPlugin.voicechatServerApi != null) VoiceChatPlugin.createMusicGroup();
        LOGGER.info(sender.getName() + " reloaded config.yml and messages.yml");
        Messages.send(sender, "reloaded");
    }

    /** Hooks into Simple Voice Chat again, for when it loaded after this plugin. */
    private void reconnect(CommandSender sender) {
        if (vcRegistered) {
            Messages.send(sender, "service-already");
            return;
        }
        BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) {
            Messages.send(sender, "service-unavailable");
            return;
        }
        service.registerPlugin(plugin = new VoiceChatPlugin());
        Messages.send(sender, "service-attempted");
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (command.getName().equalsIgnoreCase("screen")) {
            if (args.length == 1) {
                List<String> actions = new java.util.ArrayList<>(ScreenCommand.PLAY_ACTIONS);
                if (sender.hasPermission(ScreenCommand.PERMISSION)) actions.addAll(ScreenCommand.ADMIN_ACTIONS);
                actions.sort(null);
                return StringUtil.copyPartialMatches(args[0], actions, new java.util.ArrayList<>());
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("seek")) return StringUtil.copyPartialMatches(args[1], List.of("+10", "-10", "0:00"), new java.util.ArrayList<>());
            if (args.length == 2 && List.of("remove", "test").contains(args[0].toLowerCase()) && screens != null
                    && sender.hasPermission(ScreenCommand.PERMISSION)) {
                List<String> names = screens.all().stream().map(dev.klash.voiceChatMedia.video.Screen::name).sorted().toList();
                return StringUtil.copyPartialMatches(args[1], names, new java.util.ArrayList<>());
            }
            return List.of();
        }
        if (args.length != 1) return List.of();
        List<String> options = new java.util.ArrayList<>(subcommands.keySet());
        if (!sender.hasPermission("voicechatmedia.broadcast")) options.remove("broadcast");
        if (sender.hasPermission(ADMIN_PERMISSION)) options.addAll(ADMIN_SUBCOMMANDS);
        options.sort(null);
        return StringUtil.copyPartialMatches(args[0], options, new java.util.ArrayList<>());
    }
}
