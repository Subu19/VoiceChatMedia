package io.github.subu19.voicechatmedia.video;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import io.github.subu19.voicechatmedia.audio.YtDlp;

import java.io.IOException;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Plays a track's video on a screen, following the sound's clock. One per track, on its own thread; the stream link
 * is looked up once and a seek only restarts ffmpeg. At the start and after a seek the sound is held (paused) until
 * the first frame is on screen, so both go together; in between the video follows the sound. If the video fails the
 * sound simply plays on.
 */
public final class VideoSession implements Runnable {
    /** @param pixelSize each video pixel is drawn as pixelSize x pixelSize map pixels (1 = full detail) */
    public record Settings(int fps, int maxHeight, long avOffsetMs, int pixelSize) {
        /** ffmpeg's picture: fitted into the screen's 16:9 area and centred, black all around, at 1/pixelSize. */
        String filter(Screen screen) {
            int[] box = screen.videoBox();
            return String.format(Locale.ROOT, "scale=%d:%d:force_original_aspect_ratio=decrease,pad=%d:%d:(ow-iw)/2:(oh-ih)/2,fps=%d",
                    box[2] / pixelSize, box[3] / pixelSize, screen.pixelWidth() / pixelSize, screen.pixelHeight() / pixelSize, fps);
        }
    }

    private static final Logger LOG = Logger.getLogger("VoiceChatMedia");
    // after a drift restart, how far ahead to start ffmpeg: opening a network stream takes it a second or two
    private static final long STARTUP_LEAD_MS = 1000;
    // longest the sound waits for the picture before playing without it
    private static final long HOLD_LIMIT_SECONDS = 30;
    // further ahead than this means the sound jumped back; further behind, ffmpeg can't catch up by dropping frames
    private static final long MAX_AHEAD_MS = 3000, MAX_BEHIND_MS = 10_000;

    private final YtDlp ytDlp;
    private final AudioPlayer player;
    private final AudioTrack track;
    private final LongSupplier clock; // ms into the track of the sound being heard
    private final Screen screen;
    private final Dither dither;
    private final byte black;
    private final Settings settings;
    private final Thread thread;
    private volatile boolean closed;
    private volatile Process ffmpeg;
    private volatile boolean seekRequested;
    private final AtomicBoolean holding = new AtomicBoolean(); // the sound is paused by us, waiting for a frame
    private volatile boolean awaitingFrame; // show the next frame even while paused: it ends a hold
    private final AtomicInteger holds = new AtomicInteger(); // so an old hold's time limit can't end a newer hold
    private boolean held; // started with a hold: frame 0 is at the start, no lead needed

    public VideoSession(YtDlp ytDlp, AudioPlayer player, AudioTrack track, LongSupplier clock, Screen screen, Dither dither,
                        byte black, Settings settings) {
        this.ytDlp = ytDlp;
        this.player = player;
        this.track = track;
        this.clock = clock;
        this.screen = screen;
        this.dither = dither;
        this.black = black;
        this.settings = settings;
        this.thread = new Thread(this, "VCMVideo-" + screen.name);
        this.thread.setDaemon(true);
    }

    /** Starts the video. With hold, the sound waits for the first frame; without, the video joins where the sound is. */
    public void start(boolean hold) {
        held = hold;
        if (hold) hold();
        thread.start();
    }

    /** The sound jumped (the caller already set the track's position): hold it and restart ffmpeg at the clock. */
    public void seek() {
        seekRequested = true;
        hold();
        Process process = ffmpeg;
        if (process != null) kill(process); // wakes the thread if it's waiting on ffmpeg's output
    }

    /** A player paused or resumed by hand: their choice stays when the frame comes. */
    public void cancelHold() {
        holding.set(false);
    }

    /** False once the video ended, failed or was closed. */
    public boolean running() {
        return !closed && thread.isAlive();
    }

    /** True while the sound waits for the picture. */
    public boolean holding() {
        return holding.get();
    }

    private void hold() {
        awaitingFrame = true;
        holding.set(true);
        player.setPaused(true);
        int id = holds.incrementAndGet();
        CompletableFuture.delayedExecutor(HOLD_LIMIT_SECONDS, TimeUnit.SECONDS).execute(() -> {
            if (holds.get() == id) release();
        });
    }

    private void release() {
        // only our own hold: a pause a player asked for stays
        if (holding.compareAndSet(true, false)) player.setPaused(false);
    }

    /** Stops the video and blanks the screen. Safe from any thread, more than once. */
    public void close() {
        release();
        if (closed) return;
        closed = true;
        Process process = ffmpeg;
        if (process != null) kill(process);
        thread.interrupt();
    }

    @Override
    public void run() {
        try {
            // shortcut: the URL is fetched once and expires after a few hours; re-fetch it in play() if long pauses break films
            String stream = ytDlp.videoUrl(track.getInfo().uri, Math.min(settings.maxHeight(), screen.pixelHeight()));
            try (LocalStream local = new LocalStream(stream)) {
                for (boolean first = held; !closed && play(local.url(), first); first = false) {
                    // play() returned true: seeked or drifted, start again at the clock
                }
            }
        } catch (IOException e) {
            if (!closed) LOG.info("No video for " + track.getInfo().title + ", playing sound only: " + e.getMessage().lines().findFirst().orElse(""));
        } catch (InterruptedException ignored) {
            // closed
        } catch (RuntimeException e) {
            LOG.log(Level.WARNING, "Video for " + track.getInfo().title + " failed", e);
        } finally {
            awaitingFrame = false;
            release(); // no video after all: let the sound play
            Process process = ffmpeg;
            if (process != null) kill(process);
            if (!closed) screen.publish(screen.blank(black)); // closed: the screen player shows what's next
        }
    }

    private int driftRestarts;

    /**
     * Decodes from the clock. Returns true to restart (seeked or out of sync), false when done.
     * @param first the sound is held at its start, so no lead is needed: frame 0 is shown at once
     */
    private boolean play(String stream, boolean first) throws IOException, InterruptedException {
        boolean fromSeek = seekRequested;
        seekRequested = false;
        int width = screen.pixelWidth(), height = screen.pixelHeight(), fps = settings.fps();
        // after a seek the sound is held at the new time, so like at the start no lead is needed
        long startMs = Math.max(0, clock.getAsLong() + settings.avOffsetMs() + (first || fromSeek ? 0 : STARTUP_LEAD_MS));
        String filter = settings.filter(screen);
        Process process = new ProcessBuilder(ytDlp.ffmpegPath(), "-v", "error", "-nostdin",
                // the connection idles while paused or while we wait on the pipe, and YouTube may drop it
                "-reconnect", "1", "-reconnect_streamed", "1", "-reconnect_on_network_error", "1", "-reconnect_delay_max", "5",
                // input seeking: ffmpeg jumps there with a range request instead of reading everything before it
                "-ss", String.format(Locale.ROOT, "%.3f", startMs / 1000.0), "-i", stream,
                "-vf", filter, "-an", "-f", "rawvideo", "-pix_fmt", "rgb24", "-")
                // a stderr pipe nobody reads fills up and blocks ffmpeg
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        ffmpeg = process;
        if (closed || seekRequested) {
            kill(process);
            return !closed;
        }
        int scale = settings.pixelSize();
        byte[] rgb = new byte[width / scale * (height / scale) * 3];
        try (InputStream in = process.getInputStream()) {
            for (long n = 0; !closed; n++) {
                if (in.readNBytes(rgb, 0, rgb.length) < rgb.length) {
                    if (seekRequested) return true; // killed for a seek
                    // end of video (the last frame stays), unless it never started: then say why, ffmpeg's output is discarded
                    if (n == 0 && !closed) {
                        process.waitFor(5, TimeUnit.SECONDS);
                        LOG.warning("ffmpeg showed no video for " + track.getInfo().title + " (exit code "
                                + (process.isAlive() ? "none, still running" : process.exitValue()) + "). Run it by hand"
                                + " to see why: " + ytDlp.ffmpegPath() + " -version");
                    }
                    return false;
                }
                long due = startMs + n * 1000 / fps;
                long now;
                while (true) {
                    if (closed || player.getPlayingTrack() != track) return false;
                    if (seekRequested) return true;
                    // paused: hold this frame; ffmpeg waits on the full pipe meanwhile. A frame that ends a hold
                    // still shows, even if a player paused meanwhile
                    if (awaitingFrame) break;
                    if (player.isPaused()) {
                        Thread.sleep(50);
                        continue;
                    }
                    now = clock.getAsLong() + settings.avOffsetMs();
                    if (due - now > MAX_AHEAD_MS || now - due > MAX_BEHIND_MS) {
                        if (++driftRestarts == 10) {
                            LOG.warning("Video for " + track.getInfo().title + " keeps falling out of sync with the sound"
                                    + " (slow CPU or network? lower video.fps or the screen size)");
                        }
                        return true;
                    }
                    if (due <= now) break;
                    Thread.sleep(Math.min(due - now, 50));
                }
                if (!awaitingFrame && clock.getAsLong() + settings.avOffsetMs() - due > 1000 / fps) {
                    continue; // late: drop it, ffmpeg decodes faster than real time and catches up
                }
                if (!awaitingFrame && n % screen.frameStep() != 0) continue; // the screen's slowed down for its viewers
                byte[] out = new byte[width * height];
                dither.apply(rgb, width / scale, height / scale, scale, out);
                screen.publish(out);
                if (awaitingFrame) {
                    awaitingFrame = false;
                    release(); // the picture is up: the sound goes (Screens sends the frame on the next tick)
                }
            }
            return false;
        } finally {
            kill(process);
            ffmpeg = null;
        }
    }

    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }
}
