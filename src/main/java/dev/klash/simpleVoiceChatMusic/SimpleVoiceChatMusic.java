package dev.klash.simpleVoiceChatMusic;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import dev.klash.simpleVoiceChatMusic.audio.MusicManager;
import dev.klash.simpleVoiceChatMusic.commands.*;
import dev.klash.simpleVoiceChatMusic.util.Messages;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.StringUtil;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

public final class SimpleVoiceChatMusic extends JavaPlugin {

    public static Logger LOGGER;

    public static SimpleVoiceChatMusic get() {
        return getPlugin(SimpleVoiceChatMusic.class);
    }

    public static boolean vcRegistered = false;

    VoiceChatPlugin plugin;

    @Override
    public void onEnable() {
        SimpleVoiceChatMusic.LOGGER = getLogger();
        saveDefaultConfig();
        loadMessages();

        BukkitVoicechatService service = getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (service != null) {
            LOGGER.info("VC Service was not null! Attempting register");
            service.registerPlugin(plugin = new VoiceChatPlugin());
        }

        // load sources now (not on first /music) so YouTube sign-in instructions show up in the startup log
        MusicManager.getInstance();

        LOGGER.info("Loaded Simple Voice Chat Music!");
    }

    @Override
    public void onDisable() {
        LOGGER.info("Cleaning up due to shutdown.");
        MusicManager.getInstance().cleanup();
        if(plugin != null) {
            getServer().getServicesManager().unregister(plugin);
            LOGGER.info("Unregistered VoiceChat service.");
        }
    }

    private final Map<String, dev.klash.simpleVoiceChatMusic.commands.Command> subcommands = Map.ofEntries(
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
        String sub = args.length == 0 ? "" : args[0].toLowerCase();
        if (ADMIN_SUBCOMMANDS.contains(sub)) {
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

        if (args.length == 0) {
            dev.klash.simpleVoiceChatMusic.util.Dialogs.panel(player);
            return true;
        }

        dev.klash.simpleVoiceChatMusic.commands.Command subcommand = subcommands.get(args[0].toLowerCase());
        if (subcommand == null) {
            Messages.send(sender, "usage-commands");
            return true;
        }

        try {
            subcommand.execute(player, Arrays.copyOfRange(args, 1, args.length));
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
            LOGGER.log(java.util.logging.Level.SEVERE, "Error running /music " + args[0], e);
        }
        return true;
    }

    private static final String ADMIN_PERMISSION = "simplevoicechatmusic.admin";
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
        if (args.length != 1) return List.of();
        List<String> options = new java.util.ArrayList<>(subcommands.keySet());
        if (!sender.hasPermission("simplevoicechatmusic.broadcast")) options.remove("broadcast");
        if (sender.hasPermission(ADMIN_PERMISSION)) options.addAll(ADMIN_SUBCOMMANDS);
        options.sort(null);
        return StringUtil.copyPartialMatches(args[0], options, new java.util.ArrayList<>());
    }
}
