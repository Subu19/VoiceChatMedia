package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.PlayLoadHandler;
import io.github.subu19.voicechatmedia.util.Messages;
import io.github.subu19.voicechatmedia.util.ModUtils;
import io.github.subu19.voicechatmedia.audio.SpotifyHandler;
import io.github.subu19.voicechatmedia.audio.YtDlp;
import io.github.subu19.voicechatmedia.audio.YtDlpSourceManager;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.FunctionalResultHandler;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.BasicAudioPlaylist;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import static io.github.subu19.voicechatmedia.util.ModUtils.checkPlayerGroup;

public class PlayCommand implements Command {
    @Override
    public int execute(Player context, String[] args) throws Exception {
        final String input = String.join(" ", args);
        if (input.isBlank()) throw new IllegalArgumentException("Usage: /music play <song or url>");

        String spotifyId = SpotifyHandler.extractTrackId(input);
        if (spotifyId == null) {
            runPlayTask(context, ModUtils.parseTrackId(input));
            return 0;
        }

        // Spotify has no audio source in lavaplayer: look up title/artists, then search YouTube (off the main thread)
        Bukkit.getScheduler().runTaskAsynchronously(VoiceChatMedia.get(), () -> {
            try {
                runPlayTask(context, "ytsearch:" + SpotifyHandler.fetchSearchQuery(spotifyId));
            } catch (Exception e) {
                VoiceChatMedia.LOGGER.log(Level.WARNING, "Failed to look up Spotify track " + spotifyId, e);
                String reason = reason(e);
                if (VoiceChatMedia.get().isEnabled()) {
                    Bukkit.getScheduler().runTask(VoiceChatMedia.get(),
                            () -> Messages.send(context, "spotify-failed", "reason", reason));
                }
            }
        });
        return 0;
    }

    /** Where the song plays: the player's voice chat group. Returns null (after telling the player) if none. */
    protected GroupManager target(Player context) {
        ModUtils.CheckPlayerGroup result = checkPlayerGroup(context);
        return result == null ? null : MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
    }

    // Schedules a task on the main thread to load the track using the provided query.
    private void runPlayTask(Player context, String query) {
        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = target(context);
            if (gm == null)
                return;
            Messages.actionBar(context, "loading", "query", display(query));
            YtDlp ytDlp = MusicManager.getInstance().ytDlp;
            if (ytDlp.isEnabled() && ytDlp.canStream(query)) {
                // YouTube streams: yt-dlp only finds the links, lavaplayer plays them
                MusicManager.getInstance().playerManager.loadItemOrdered(gm.getPlayer(), YtDlpSourceManager.PREFIX + query,
                        new PlayLoadHandler(context, gm));
            } else if (ytDlp.isEnabled() && ytDlp.shouldHandle(query)) {
                // SoundCloud and extra-domains: downloaded first (SoundCloud's AAC streams can't be streamed by lavaplayer)
                download(context, gm, query);
            } else {
                MusicManager.getInstance().playerManager.loadItemOrdered(
                        gm.getPlayer(),
                        query,
                        new PlayLoadHandler(context, gm)
                );
            }
        });
    }

    private void download(Player context, GroupManager gm, String query) {
        VoiceChatMedia plugin = VoiceChatMedia.get();
        int maxTracks = Math.min(plugin.getConfig().getInt("max-playlist-tracks", 50), plugin.getConfig().getInt("max-queue-size", 100));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                List<File> files = MusicManager.getInstance().ytDlp.download(query, maxTracks);
                // scheduling on a disabled plugin throws
                if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> load(context, gm, files, display(query)));
                }
            } catch (Exception e) {
                VoiceChatMedia.LOGGER.log(Level.WARNING, "Failed to download " + query, e);
                String reason = reason(e);
                // Bukkit messages are not thread-safe
                if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> Messages.send(context, "download-failed", "reason", reason));
                }
            }
        });
    }

    private void load(Player context, GroupManager gm, List<File> files, String playlistName) {
        AudioPlayerManager playerManager = MusicManager.getInstance().playerManager;
        PlayLoadHandler handler = new PlayLoadHandler(context, gm);
        if (files.size() == 1) {
            playerManager.loadItemOrdered(gm.getPlayer(), files.getFirst().getAbsolutePath(), handler);
            return;
        }

        // collect, then queue as one playlist for a single summary message; same ordering key = one at a time, in order
        List<AudioTrack> tracks = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            boolean last = i == files.size() - 1;
            Runnable done = () -> {
                if (last) handler.playlistLoaded(new BasicAudioPlaylist(playlistName, tracks, null, false));
            };
            playerManager.loadItemOrdered(gm.getPlayer(), files.get(i).getAbsolutePath(), new FunctionalResultHandler(
                    track -> {
                        tracks.add(track);
                        done.run();
                    },
                    playlist -> done.run(),
                    done,
                    error -> done.run()));
        }
    }

    /** What the player typed, without the internal search prefix. */
    private static String display(String query) {
        String shown = query;
        for (String prefix : new String[]{"ytsearch:", "ytmsearch:", "scsearch:"}) {
            if (shown.startsWith(prefix)) {
                shown = shown.substring(prefix.length());
                break;
            }
        }
        return shown.length() > 100 ? shown.substring(0, 97) + "..." : shown;
    }

    private static String reason(Exception e) {
        return YtDlp.reason(e);
    }
}
