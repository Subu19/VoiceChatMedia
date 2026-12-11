package dev.klash.simpleVoiceChatMusic.commands;

import dev.klash.simpleVoiceChatMusic.audio.GroupManager;
import dev.klash.simpleVoiceChatMusic.audio.MusicManager;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import dev.klash.simpleVoiceChatMusic.audio.PlayLoadHandler;
import dev.klash.simpleVoiceChatMusic.util.Messages;
import dev.klash.simpleVoiceChatMusic.util.ModUtils;
import dev.klash.simpleVoiceChatMusic.audio.SpotifyHandler;
import dev.klash.simpleVoiceChatMusic.audio.YtDlp;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.FunctionalResultHandler;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.BasicAudioPlaylist;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileSystemException;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import static dev.klash.simpleVoiceChatMusic.util.ModUtils.checkPlayerGroup;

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
        Bukkit.getScheduler().runTaskAsynchronously(SimpleVoiceChatMusic.get(), () -> {
            try {
                runPlayTask(context, "ytsearch:" + SpotifyHandler.fetchSearchQuery(spotifyId));
            } catch (Exception e) {
                SimpleVoiceChatMusic.LOGGER.log(Level.WARNING, "Failed to look up Spotify track " + spotifyId, e);
                String reason = reason(e);
                if (SimpleVoiceChatMusic.get().isEnabled()) {
                    Bukkit.getScheduler().runTask(SimpleVoiceChatMusic.get(),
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
        Bukkit.getScheduler().runTask(SimpleVoiceChatMusic.get(), () -> {
            GroupManager gm = target(context);
            if (gm == null)
                return;
            Messages.actionBar(context, "loading", "query", display(query));
            YtDlp ytDlp = MusicManager.getInstance().ytDlp;
            if (ytDlp.isEnabled() && ytDlp.shouldHandle(query)) {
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
        SimpleVoiceChatMusic plugin = SimpleVoiceChatMusic.get();
        int maxTracks = Math.min(plugin.getConfig().getInt("max-playlist-tracks", 50), plugin.getConfig().getInt("max-queue-size", 100));
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                List<File> files = MusicManager.getInstance().ytDlp.download(query, maxTracks);
                // scheduling on a disabled plugin throws
                if (plugin.isEnabled()) {
                    Bukkit.getScheduler().runTask(plugin, () -> load(context, gm, files, display(query)));
                }
            } catch (Exception e) {
                SimpleVoiceChatMusic.LOGGER.log(Level.WARNING, "Failed to download " + query, e);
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

    /** yt-dlp's last ERROR line, or the first line of our own message. */
    private static String reason(Exception e) {
        // these messages are server paths or internal details
        if (e instanceof FileSystemException || !(e instanceof IOException)) return "internal error, check server logs";
        String message = String.valueOf(e.getMessage());
        String line = message.lines().filter(l -> l.startsWith("ERROR:")).reduce((a, b) -> b)
                .orElseGet(() -> message.lines().findFirst().orElse("unknown error"));
        return line.length() > 200 ? line.substring(0, 197) + "..." : line;
    }
}
