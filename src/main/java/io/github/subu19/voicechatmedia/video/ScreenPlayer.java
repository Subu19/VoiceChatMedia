package io.github.subu19.voicechatmedia.video;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;
import io.github.subu19.voicechatmedia.audio.YtDlp;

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
    private volatile TwitchSession twitch; // set while a Twitch stream plays instead of a LavaPlayer track
    private volatile AudioTrackInfo twitchInfo;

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
            public void onTrackException(AudioPlayer p, AudioTrack track, com.sedmelluq.discord.lavaplayer.tools.FriendlyException e) {
                LOG.warning("Screen " + screen.name + " couldn't play " + track.getInfo().title + ": " + e.getMessage()
                        + (e.getCause() == null ? "" : " (" + e.getCause().getMessage() + ")"));
            }

            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack track, AudioTrackEndReason reason) {
                // replaced by another video, or stopped to make way for a Twitch stream: not the end
                if (reason != AudioTrackEndReason.REPLACED && twitch == null) close();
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
                TwitchSession stream = twitch;
                if (stream != null) {
                    if (stream.finished()) {
                        close();
                        return;
                    }
                    byte[] opus = stream.nextOpus();
                    if (opus != null) sound.accept(opus);
                    return;
                }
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
    public synchronized void play(AudioTrack track) {
        if (closed) return;
        stopTwitch();
        clock = 0;
        player.startTrack(track, false);
    }

    /** Plays a Twitch stream instead of whatever is on (see {@link TwitchSession}). */
    public synchronized void play(YtDlp.TwitchInfo stream) {
        if (closed) return;
        stopTwitch();
        twitchInfo = new AudioTrackInfo(stream.title(), stream.author(), stream.durationMs(), stream.url(), stream.live(), stream.url());
        TwitchSession session = new TwitchSession(ytDlp, stream.url(), screen, dither, black, settings);
        twitch = session;
        stopVideo();
        player.stopTrack(); // after twitch is set, so this isn't taken for the end
        session.start();
    }

    /** What's on (title, author, length, link), or null. */
    public AudioTrackInfo info() {
        if (twitch != null) return twitchInfo;
        AudioTrack track = player.getPlayingTrack();
        return track == null ? null : track.getInfo();
    }

    /** Where it is, in ms. */
    public long position() {
        TwitchSession stream = twitch;
        if (stream != null) return stream.position();
        AudioTrack track = player.getPlayingTrack();
        return track == null ? 0 : track.getPosition();
    }

    /** Whether {@link #seek} works: not for live streams or Twitch. */
    public boolean seekable() {
        AudioTrack track = player.getPlayingTrack();
        return twitch == null && track != null && track.isSeekable();
    }

    public boolean paused() {
        TwitchSession stream = twitch;
        return stream != null ? stream.paused() : player.isPaused();
    }

    /** True while the sound waits for the first video frame. */
    public boolean loading() {
        TwitchSession stream = twitch;
        if (stream != null) return stream.loading();
        VideoSession session = video;
        return session != null && session.holding();
    }

    public void setPaused(boolean paused) {
        TwitchSession stream = twitch;
        if (stream != null) {
            stream.setPaused(paused);
            return;
        }
        VideoSession session = video;
        if (session != null) session.cancelHold(); // the player's choice wins over the wait for the video
        player.setPaused(paused);
    }

    /**
     * Jumps to a time (clamped to the video). Sound waits for the picture at the new time, like at the start; if it
     * was paused it stays paused, showing the new frame. Returns false if this can't seek (live streams).
     */
    public boolean seek(long ms) {
        if (!seekable()) return false;
        AudioTrack track = player.getPlayingTrack();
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
        stopTwitch();
        stopVideo();
        player.destroy();
        sender.shutdownNow();
        screen.publish(screen.idle(black));
        onEnd.run();
    }

    private void startVideo(AudioTrack track, boolean hold) {
        stopVideo();
        if (closed || !ytDlp.isEnabled()) return;
        VideoSession session = new VideoSession(ytDlp, player, track, () -> clock, screen, dither, black, settings);
        video = session;
        session.start(hold);
    }

    private void stopTwitch() {
        TwitchSession stream = twitch;
        twitch = null;
        if (stream != null) stream.close();
    }

    private void stopVideo() {
        VideoSession session = video;
        video = null;
        if (session != null) session.close();
    }
}
