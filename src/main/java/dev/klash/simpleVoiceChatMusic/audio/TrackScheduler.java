package dev.klash.simpleVoiceChatMusic.audio;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import dev.klash.simpleVoiceChatMusic.util.Messages;

import java.util.logging.Level;

public class TrackScheduler extends AudioEventAdapter {
    private final GroupManager group;

    TrackScheduler(GroupManager groupManager) {
        super();
        this.group = groupManager;
    }

    @Override
    public void onTrackStart(AudioPlayer player, AudioTrack track) {
        this.group.broadcast(Messages.get("now-playing", Messages.track(track.getInfo())));
    }

    @Override
    public void onTrackEnd(AudioPlayer player, AudioTrack track, AudioTrackEndReason endReason) {
        // only start next if applicable
        if (endReason.mayStartNext) {
            this.group.nextTrack();
        }
    }

    @Override
    public void onTrackException(AudioPlayer player, AudioTrack track, FriendlyException exception) {
        SimpleVoiceChatMusic.LOGGER.log(Level.SEVERE, "Failed to play " + track.getInfo().title + " due to error: " + exception.getMessage());
        if (exception.severity == FriendlyException.Severity.COMMON) {
            this.group.broadcast(Messages.get("play-failed", "reason", reason(exception)));
        } else {
            this.group.broadcast(Messages.get("play-failed-internal"));
        }
        // no nextTrack() here: lavaplayer follows this with onTrackEnd(LOAD_FAILED), which advances the queue
    }

    @Override
    public void onTrackStuck(AudioPlayer player, AudioTrack track, long thresholdMs) {
        this.group.broadcast(Messages.get("track-stuck"));
        this.group.nextTrack();
    }

    /** One short line: lavaplayer messages can be multi-line and carry internals. */
    private static String reason(FriendlyException exception) {
        String message = String.valueOf(exception.getMessage());
        String line = message.lines().filter(l -> !l.isBlank()).findFirst().orElse("unknown error");
        return line.length() > 200 ? line.substring(0, 197) + "..." : line;
    }
}
