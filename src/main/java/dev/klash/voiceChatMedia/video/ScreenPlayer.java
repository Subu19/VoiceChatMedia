package dev.klash.voiceChatMedia.video;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;
import dev.klash.voiceChatMedia.audio.YtDlp;

import java.nio.ByteBuffer;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * What one screen plays: its own LavaPlayer player (separate from /music), the sound handed to {@code sound} every
 * 20 ms (in game: a voice chat channel at the screen), and the video drawn on the screen. One video at a time, no
 * queue. Created when something is played, closed when it ends or is stopped. Thread-safe.
 */
public final class ScreenPlayer {
    private static final Logger LOG = Logger.getLogger("VoiceChatMedia");

    private final YtDlp ytDlp;
    private final Screen screen;
    private final Dither dither;
    private final byte black;
    private final VideoSession.Settings settings;
    private final AudioPlayer player;
    private final ScheduledExecutorService sender;
    private final Runnable onEnd;
    private volatile VideoSession video;
    private volatile boolean closed;
    // ms into the track of the sound last sent. LavaPlayer's own position reads the old time for a moment after a
    // seek (until a new frame plays), which would throw the video off, so the video follows this instead
    private volatile long clock;

    /**
     * @param sound gets each 20 ms Opus frame
     * @param onEnd runs once when the video ends, fails or is stopped (not when it's replaced by another)
     */
    public ScreenPlayer(AudioPlayerManager manager, YtDlp ytDlp, Screen screen, Dither dither, byte black,
                        VideoSession.Settings settings, Consumer<byte[]> sound, Runnable onEnd) {
        this.ytDlp = ytDlp;
        this.screen = screen;
        this.dither = dither;
        this.black = black;
        this.settings = settings;
        this.onEnd = onEnd;
        this.player = manager.createPlayer();
        player.setFrameBufferDuration(500);
        player.addListener(new AudioEventAdapter() {
            @Override
            public void onTrackStart(AudioPlayer p, AudioTrack track) {
                startVideo(track, true);
            }

            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack track, AudioTrackEndReason reason) {
                if (reason != AudioTrackEndReason.REPLACED) close();
            }
        });

        MutableAudioFrame frame = new MutableAudioFrame();
        frame.setBuffer(ByteBuffer.allocate(1024));
        sender = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "VCMScreenSound-" + screen.name);
            thread.setDaemon(true);
            return thread;
        });
        // same pacing as GroupManager: one Opus frame per 20 ms. Always pulled, even with nowhere to send it,
        // because the track's position (which the video follows) only moves as frames are taken
        sender.scheduleAtFixedRate(() -> {
            try {
                if (!player.isPaused() && player.getPlayingTrack() != null && player.provide(frame)) {
                    clock = frame.getTimecode();
                    sound.accept(frame.getData());
                }
            } catch (RuntimeException e) {
                // an uncaught exception would cancel the fixed-rate task forever
                LOG.log(Level.WARNING, "Failed to send screen audio", e);
            }
        }, 0, 20, TimeUnit.MILLISECONDS);
    }

    /** Plays this instead of whatever is on. Sound waits for the first frame, so both start together. */
    public void play(AudioTrack track) {
        if (closed) return;
        clock = 0;
        player.startTrack(track, false);
    }

    public AudioTrack track() {
        return player.getPlayingTrack();
    }

    public boolean paused() {
        return player.isPaused();
    }

    /** True while the sound waits for the first video frame. */
    public boolean loading() {
        VideoSession session = video;
        return session != null && session.holding();
    }

    public void setPaused(boolean paused) {
        VideoSession session = video;
        if (session != null) session.cancelHold(); // the player's choice wins over the wait for the video
        player.setPaused(paused);
    }

    /**
     * Jumps to a time (clamped to the video). Sound waits for the picture at the new time, like at the start; if it
     * was paused it stays paused, showing the new frame. Returns false if this can't seek (live streams).
     */
    public boolean seek(long ms) {
        AudioTrack track = player.getPlayingTrack();
        if (track == null || !track.isSeekable()) return false;
        long target = Math.clamp(ms, 0, Math.max(0, track.getDuration() - 1000));
        boolean wasPaused = player.isPaused() && !loading();
        clock = target;
        track.setPosition(target);
        VideoSession session = video;
        if (session != null && session.running()) session.seek(); // same stream link, only ffmpeg restarts
        else startVideo(track, true);
        if (wasPaused) setPaused(true);
        return true;
    }

    /** Stops and blanks the screen. Safe more than once, from any thread. */
    public void close() {
        if (closed) return;
        closed = true;
        stopVideo();
        player.destroy();
        sender.shutdownNow();
        screen.publish(screen.blank(black));
        onEnd.run();
    }

    private void startVideo(AudioTrack track, boolean hold) {
        stopVideo();
        if (closed || !ytDlp.isEnabled()) return;
        VideoSession session = new VideoSession(ytDlp, player, track, () -> clock, screen, dither, black, settings);
        video = session;
        session.start(hold);
    }

    private void stopVideo() {
        VideoSession session = video;
        video = null;
        if (session != null) session.close();
    }
}
