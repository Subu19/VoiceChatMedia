package dev.klash.simpleVoiceChatMusic.audio;

import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import dev.klash.simpleVoiceChatMusic.util.Dialogs;
import dev.klash.simpleVoiceChatMusic.util.Messages;
import dev.klash.simpleVoiceChatMusic.util.ModUtils;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.logging.Level;

public class SearchLoadHandler implements AudioLoadResultHandler {

    protected final Player source;
    protected final GroupManager group;
    protected final String query;

    public SearchLoadHandler(Player source, GroupManager group) {
        this(source, group, "");
    }

    public SearchLoadHandler(Player source, GroupManager group, String query) {
        this.source = source;
        this.group = group;
        this.query = query == null ? "" : query;
    }

    @Override
    public void trackLoaded(AudioTrack track) {
        GroupManager.EnqueueResult result = group.enqueueSong(track);
        if (result == GroupManager.EnqueueResult.FULL) {
            Messages.send(source, "queue-full");
            return;
        }
        // if it started right away, TrackScheduler's "Now playing" says it all
        if (result == GroupManager.EnqueueResult.STARTED) return;

        if (source != null) {
            this.group.broadcast(Messages.get("queued",
                    "player", source.getName(),
                    "song", ModUtils.trackInfo(track.getInfo()),
                    "duration", ModUtils.formatMMSS(track.getDuration())));
        }
    }

    @Override
    public void playlistLoaded(AudioPlaylist playlist) {
        List<AudioTrack> loaded = playlist.getTracks().subList(0, Math.min(8, playlist.getTracks().size()));

        if (loaded.isEmpty()) {
            noMatches();
            return;
        }
        if (source != null) Dialogs.searchResults(source, query.isBlank() ? "your search" : query, loaded);
    }

    @Override
    public void noMatches() {
        Messages.send(source, "no-matches", "query", query.isBlank() ? "that" : query);
    }

    @Override
    public void loadFailed(FriendlyException exception) {
        if (!exception.severity.equals(FriendlyException.Severity.COMMON)) {
            SimpleVoiceChatMusic.LOGGER.log(Level.WARNING, "Failed to load track from query", exception);
            Messages.send(source, "play-failed-internal");
            return;
        }

        String message = String.valueOf(exception.getMessage());
        String line = message.lines().filter(l -> !l.isBlank()).findFirst().orElse("unknown error");
        Messages.send(source, "play-failed", "reason", line.length() > 200 ? line.substring(0, 197) + "..." : line);
    }
}
