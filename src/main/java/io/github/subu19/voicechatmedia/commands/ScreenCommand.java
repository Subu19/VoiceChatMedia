package io.github.subu19.voicechatmedia.commands;

import com.sedmelluq.discord.lavaplayer.player.FunctionalResultHandler;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.audio.YtDlp;
import io.github.subu19.voicechatmedia.audio.YtDlpSourceManager;
import io.github.subu19.voicechatmedia.util.Dialogs;
import io.github.subu19.voicechatmedia.util.Messages;
import io.github.subu19.voicechatmedia.util.ModUtils;
import io.github.subu19.voicechatmedia.video.Screen;
import io.github.subu19.voicechatmedia.video.ScreenPlayer;
import io.github.subu19.voicechatmedia.video.Screens;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.awt.Color;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * The cinema, separate from /music. Players: /video (also /cinema, /movie, /screen) opens the nearest screen's
 * controls, or play, pause, resume, seek, stop on it; or right-click a screen. Admins: /vcm screen select, create,
 * remove, list, test (routed here by VoiceChatMedia; /video still accepts them, the pre-/vcm habit). Select a wall like with a WorldEdit wand: left-click one corner block,
 * right-click the opposite one.
 */
public class ScreenCommand implements Command, Listener {
    public static final String PERMISSION = "voicechatmedia.screen";
    public static final String PLAY_PERMISSION = "voicechatmedia.screen.play";
    public static final List<String> ADMIN_ACTIONS = List.of("create", "list", "remove", "select", "test");
    public static final List<String> PLAY_ACTIONS = List.of("pause", "play", "resume", "seek", "stop");
    private static final String USAGE = "Usage: /video <play <link or search> | pause | resume | seek <1:23 | +10 | -10> | stop>";

    private record Corner(Block block, BlockFace face) {
    }

    /** Players in selection mode, with the corners they clicked so far ([0] left click, [1] right click). Main thread. */
    private final Map<UUID, Corner[]> selecting = new HashMap<>();

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = false)
    public void onClick(PlayerInteractEvent event) {
        Corner[] corners = selecting.get(event.getPlayer().getUniqueId());
        if (corners == null || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null) return;
        int index = switch (event.getAction()) {
            case LEFT_CLICK_BLOCK -> 0;
            case RIGHT_CLICK_BLOCK -> 1;
            default -> -1;
        };
        if (index < 0) return;
        event.setCancelled(true); // don't break or use the block while selecting
        Block block = event.getClickedBlock();
        corners[index] = new Corner(block, event.getBlockFace());
        Messages.send(event.getPlayer(), "screen-corner", "corner", index + 1, "x", block.getX(), "y", block.getY(), "z", block.getZ());
    }

    /** Right-clicking a screen opens its controls (and never turns or takes the map). */
    @EventHandler(priority = EventPriority.LOW)
    public void onScreenClick(PlayerInteractEntityEvent event) {
        Screens screens = VoiceChatMedia.get().screens;
        Screen screen = screens == null ? null : screens.of(event.getRightClicked());
        if (screen == null) return;
        event.setCancelled(true);
        if (event.getHand() == EquipmentSlot.HAND && event.getPlayer().hasPermission(PLAY_PERMISSION)) {
            Dialogs.screen(event.getPlayer(), screen);
        }
    }

    /** Screens only go with /vcm screen remove: nothing breaks their frames, not players, explosions or the wall going. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFrameBreak(HangingBreakEvent event) { // also HangingBreakByEntityEvent
        Screens screens = VoiceChatMedia.get().screens;
        if (screens != null && screens.of(event.getEntity()) != null) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onFrameDamage(EntityDamageEvent event) { // a hit would pop the map out
        Screens screens = VoiceChatMedia.get().screens;
        if (screens != null && screens.of(event.getEntity()) != null) event.setCancelled(true);
    }

    /** Puts back missing frames before something plays; says so if some can't be. */
    private static void repair(Screens screens, Screen screen, org.bukkit.command.CommandSender sender) {
        int missing;
        try {
            missing = screens.repair(screen);
        } catch (RuntimeException e) { // never stop the video over it
            VoiceChatMedia.get().getLogger().log(java.util.logging.Level.WARNING, "Couldn't check the frames of screen " + screen.name(), e);
            return;
        }
        if (missing > 0) Messages.send(sender, "screen-frames-missing", "count", missing, "name", screen.name());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        selecting.remove(event.getPlayer().getUniqueId());
    }

    @Override
    public int execute(Player context, String[] args) {
        Screens screens = VoiceChatMedia.get().screens;
        String action = args.length == 0 ? "" : args[0].toLowerCase();
        boolean admin = context.hasPermission(PERMISSION);
        if (ADMIN_ACTIONS.contains(action) && !admin || !context.hasPermission(PLAY_PERMISSION) && !admin) {
            Messages.send(context, "no-permission");
            return 1;
        }
        if (action.isEmpty() || PLAY_ACTIONS.contains(action)) {
            Screen screen = screens.nearest(context);
            if (screen == null) {
                Messages.send(context, "screen-none-near");
                return 1;
            }
            if (action.isEmpty()) {
                Dialogs.screen(context, screen);
                return 0;
            }
            String rest = String.join(" ", Arrays.copyOfRange(args, 1, args.length)).strip();
            if (action.equals("play") && rest.isEmpty()) throw new IllegalArgumentException("Usage: /video play <YouTube or Twitch link, or search>");
            if (action.equals("seek") && rest.isEmpty()) throw new IllegalArgumentException("Usage: /video seek <1:23 | 1:02:30 | +10 | -10>");
            control(context, screen, action, rest);
            return 0;
        }
        switch (action) {
            case "select" -> {
                boolean on = selecting.remove(context.getUniqueId()) == null;
                if (on) selecting.put(context.getUniqueId(), new Corner[2]);
                Messages.send(context, on ? "screen-select-on" : "screen-select-off");
            }
            case "create" -> {
                if (args.length != 2) throw new IllegalArgumentException("Usage: /vcm screen create <name>");
                Corner[] corners = selecting.get(context.getUniqueId());
                if (corners == null || corners[0] == null || corners[1] == null) {
                    Messages.send(context, "screen-no-selection");
                    return 1;
                }
                String problem = screens.create(args[1], corners[0].block(), corners[0].face(), corners[1].block(), corners[1].face());
                if (problem != null) {
                    Messages.send(context, problem, "max", VoiceChatMedia.get().getConfig().getInt("video.max-maps", 48));
                    return 1;
                }
                selecting.remove(context.getUniqueId());
                Screen screen = screens.get(args[1]);
                Messages.send(context, "screen-created", "name", screen.name(), "width", screen.width(), "height", screen.height());
            }
            case "remove" -> {
                if (args.length != 2) throw new IllegalArgumentException("Usage: /vcm screen remove <name>");
                Messages.send(context, screens.remove(args[1]) ? "screen-removed" : "screen-not-found", "name", args[1]);
            }
            case "list" -> {
                if (screens.all().isEmpty()) Messages.send(context, "screen-list-empty");
                for (Screen screen : screens.all()) {
                    ScreenPlayer player = screens.player(screen);
                    com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo info = player == null ? null : player.info();
                    Messages.send(context, "screen-list-entry", "name", screen.name(), "width", screen.width(), "height", screen.height(),
                            "playing", info == null ? "-" : ModUtils.shorten(ModUtils.title(info), 40));
                }
            }
            case "test" -> {
                if (args.length != 2) throw new IllegalArgumentException("Usage: /vcm screen test <name>");
                Screen screen = screens.get(args[1]);
                if (screen == null) {
                    Messages.send(context, "screen-not-found", "name", args[1]);
                    return 1;
                }
                repair(screens, screen, context);
                screen.publish(testPattern(screen, screens));
                Messages.send(context, "screen-test", "name", screen.name());
            }
            default -> throw new IllegalArgumentException(USAGE);
        }
        return 0;
    }

    /**
     * Does a player action on a screen: play (arg: link or search), pause, resume, toggle, seek (arg: a time, or
     * +/- seconds), stop. Shared by the commands and the control panel. Main thread.
     */
    public static void control(Player player, Screen screen, String action, String arg) {
        if (!player.hasPermission(PLAY_PERMISSION) && !player.hasPermission(PERMISSION)) {
            Messages.send(player, "no-permission");
            return;
        }
        Screens screens = VoiceChatMedia.get().screens;
        if (action.equals("play")) {
            play(player, screen, arg);
            return;
        }
        ScreenPlayer playing = screens.player(screen);
        if (playing == null || playing.info() == null) {
            Messages.send(player, "screen-nothing-playing");
            return;
        }
        switch (action) {
            case "pause", "resume", "toggle" -> {
                boolean pause = action.equals("toggle") ? !playing.paused() : action.equals("pause");
                playing.setPaused(pause);
                tell(screen, player, pause ? "screen-paused" : "screen-resumed");
            }
            case "seek" -> {
                long to;
                try {
                    to = parseTime(arg, playing.position());
                } catch (NumberFormatException e) {
                    Messages.send(player, "screen-bad-time");
                    return;
                }
                if (!playing.seek(to)) {
                    Messages.send(player, "screen-cant-seek");
                    return;
                }
                tell(screen, player, "screen-seeked", "position", ModUtils.formatMMSS(Math.clamp(to, 0, playing.info().length)));
            }
            case "stop" -> {
                playing.close();
                tell(screen, player, "screen-stopped");
            }
            default -> throw new IllegalArgumentException(USAGE);
        }
    }

    /** Finds the video (YouTube link or search), then plays it on the screen instead of what's on. */
    private static void play(Player player, Screen screen, String input) {
        YtDlp ytDlp = MusicManager.getInstance().ytDlp;
        if (!ytDlp.isEnabled()) {
            Messages.send(player, "screen-no-ytdlp");
            return;
        }
        String query = ModUtils.parseTrackId(input.strip());
        if (YtDlp.isTwitch(query)) {
            playTwitch(player, screen, query);
            return;
        }
        if (!ytDlp.canStream(query)) {
            Messages.send(player, "screen-youtube-only");
            return;
        }
        Messages.actionBar(player, "loading", "query", ModUtils.shorten(input.strip(), 100));
        VoiceChatMedia plugin = VoiceChatMedia.get();
        // results come on a LavaPlayer thread; Bukkit and the screen's player are set up on the main thread
        java.util.function.Consumer<Runnable> main = task -> {
            if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, task);
        };
        java.util.function.Consumer<AudioTrack> start = track -> main.accept(() -> {
            Screens screens = plugin.screens;
            if (screens.get(screen.name()) != screen) return; // removed meanwhile
            repair(screens, screen, player);
            screens.playerFor(screen).play(track);
            tell(screen, player, "screen-started", "title", ModUtils.shorten(ModUtils.title(track.getInfo()), 60),
                    "duration", ModUtils.formatMMSS(track.getDuration()));
        });
        MusicManager.getInstance().playerManager.loadItemOrdered(screen, YtDlpSourceManager.PREFIX + query, new FunctionalResultHandler(
                start,
                (AudioPlaylist playlist) -> {
                    AudioTrack first = playlist.getSelectedTrack() != null ? playlist.getSelectedTrack()
                            : playlist.getTracks().isEmpty() ? null : playlist.getTracks().getFirst();
                    if (first != null) start.accept(first);
                    else main.accept(() -> Messages.send(player, "screen-no-matches"));
                },
                () -> main.accept(() -> Messages.send(player, "screen-no-matches")),
                error -> main.accept(() -> Messages.send(player, "screen-load-failed", "reason", YtDlp.reason(error)))));
    }

    /** Twitch: looked up with yt-dlp (off the main thread), then streamed by the screen's own TwitchSession. */
    private static void playTwitch(Player player, Screen screen, String url) {
        VoiceChatMedia plugin = VoiceChatMedia.get();
        Messages.actionBar(player, "loading", "query", ModUtils.shorten(url, 100));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            YtDlp.TwitchInfo info;
            try {
                info = MusicManager.getInstance().ytDlp.twitchInfo(url);
            } catch (Exception e) {
                if (plugin.isEnabled()) Bukkit.getScheduler().runTask(plugin, () -> Messages.send(player, "screen-load-failed", "reason", YtDlp.reason(e)));
                return;
            }
            if (!plugin.isEnabled()) return;
            Bukkit.getScheduler().runTask(plugin, () -> {
                Screens screens = plugin.screens;
                if (screens.get(screen.name()) != screen) return; // removed meanwhile
                repair(screens, screen, player);
                screens.playerFor(screen).play(info);
                tell(screen, player, "screen-started", "title", ModUtils.shorten(info.title(), 60),
                        "duration", ModUtils.formatMMSS(info.durationMs()));
            });
        });
    }

    /** Tells everyone near the screen (and whoever did it) what happened. */
    private static void tell(Screen screen, Player actor, String key, Object... pairs) {
        Object[] all = Arrays.copyOf(pairs, pairs.length + 4);
        all[pairs.length] = "player";
        all[pairs.length + 1] = actor.getName();
        all[pairs.length + 2] = "name";
        all[pairs.length + 3] = screen.name();
        List<Player> near = VoiceChatMedia.get().screens.near(screen);
        for (Player player : near) Messages.send(player, key, all);
        if (!near.contains(actor)) Messages.send(actor, key, all);
    }

    /**
     * A time to jump to, in ms: "1:23", "1:02:30" or "83" (seconds) from the start, or "+10" / "-1:00" from
     * {@code currentMs}. Throws NumberFormatException for anything else.
     */
    public static long parseTime(String text, long currentMs) {
        String t = text.strip();
        int sign = t.startsWith("+") ? 1 : t.startsWith("-") ? -1 : 0;
        if (sign != 0) t = t.substring(1).strip();
        String[] parts = t.split(":", -1);
        if (parts.length > 3) throw new NumberFormatException(text);
        long seconds = 0;
        for (String part : parts) {
            if (!part.matches("\\d{1,6}")) throw new NumberFormatException(text);
            seconds = seconds * 60 + Long.parseLong(part);
        }
        return sign == 0 ? seconds * 1000 : currentMs + sign * seconds * 1000;
    }

    /**
     * In the 16:9 area videos use, black around it. Top half: a hue sweep, darker towards the middle. Bottom half: a
     * grey ramp. For checking the palette, the dither and where the picture will be.
     */
    private static byte[] testPattern(Screen screen, Screens screens) {
        int width = screen.pixelWidth(), height = screen.pixelHeight();
        int[] box = screen.videoBox();
        byte[] rgb = new byte[width * height * 3];
        for (int y = box[1]; y < box[1] + box[3]; y++) {
            for (int x = box[0]; x < box[0] + box[2]; x++) {
                float u = (float) (x - box[0]) / box[2], v = (float) (y - box[1]) / box[3];
                int colour = v < 0.5f ? Color.HSBtoRGB(u, 1f, 1f - v) : Color.HSBtoRGB(0f, 0f, u);
                int i = (y * width + x) * 3;
                rgb[i] = (byte) (colour >> 16);
                rgb[i + 1] = (byte) (colour >> 8);
                rgb[i + 2] = (byte) colour;
            }
        }
        byte[] out = new byte[width * height];
        screens.dither().apply(rgb, width, height, out);
        return out;
    }
}
