package io.github.subu19.voicechatmedia.video;

import com.sedmelluq.discord.lavaplayer.natives.opus.OpusEncoder;
import io.github.subu19.voicechatmedia.audio.YtDlp;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A Twitch stream (live, past broadcast or clip) on a screen. Sound and picture come out of one ffmpeg reading one
 * stream (through {@link LocalStream}, which also rewrites the HLS playlists), so they share a clock and stay in lip sync, which two separate connections to a live stream can't.
 * The picture comes on ffmpeg's standard output; the sound as raw PCM over a localhost socket, encoded to Opus here
 * for voice chat. The sound waits for the first frame, then the picture follows the sound. No seeking.
 */
public final class TwitchSession {
    private static final Logger LOG = Logger.getLogger("VoiceChatMedia");
    private static final int RATE = 48_000, CHANNELS = 2, SAMPLES = RATE / 50; // 20 ms Opus frames
    private static final int PCM_BYTES = SAMPLES * CHANNELS * 2;
    private static final long HOLD_LIMIT_MS = 30_000;

    private final YtDlp ytDlp;
    private final String url;
    private final Screen screen;
    private final Dither dither;
    private final byte black;
    private final VideoSession.Settings settings;
    private final BlockingQueue<short[]> sound = new ArrayBlockingQueue<>(250); // 5 s
    private final BlockingQueue<byte[]> frames; // dithered, in order; frame n is due at n / fps
    private final long startedAt = System.currentTimeMillis();
    private volatile Process ffmpeg;
    private volatile Thread decoder, presenter, soundReader;
    private volatile boolean closed, decoded, paused;
    private volatile boolean holding = true; // until the first frame is up
    private volatile long clock; // ms of sound sent
    private OpusEncoder encoder; // guarded by this
    private ShortBuffer pcmIn;
    private ByteBuffer opusOut;

    public TwitchSession(YtDlp ytDlp, String url, Screen screen, Dither dither, byte black, VideoSession.Settings settings) {
        this.ytDlp = ytDlp;
        this.url = url;
        this.screen = screen;
        this.dither = dither;
        this.black = black;
        this.settings = settings;
        this.frames = new ArrayBlockingQueue<>(Math.max(10, settings.fps() * 2)); // 2 s
    }

    public void start() {
        decoder = Thread.ofPlatform().daemon().name("VCMTwitch-" + screen.name).start(this::decode);
        presenter = Thread.ofPlatform().daemon().name("VCMTwitchVideo-" + screen.name).start(this::present);
    }

    public long position() {
        return clock;
    }

    public boolean loading() {
        return holding && !closed;
    }

    public boolean paused() {
        return paused;
    }

    // shortcut: pausing a live stream stalls the pipe; after a long pause Twitch may have dropped those segments and
    // the stream ends. Reconnect at the live edge on resume if players pause live streams for long
    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    /** True once everything decoded has been played, or it failed: the screen player closes then. */
    public boolean finished() {
        return closed || decoded && sound.isEmpty();
    }

    /** The next 20 ms of sound as Opus, or null (held, paused, buffering or done). Called every 20 ms. */
    public synchronized byte[] nextOpus() {
        if (holding && System.currentTimeMillis() - startedAt > HOLD_LIMIT_MS) holding = false; // no picture: sound alone
        if (closed || paused || holding) return null;
        short[] pcm = sound.poll();
        if (pcm == null) return null; // buffering: the clock stops, and the picture waits with it
        clock += 20;
        if (encoder == null) {
            encoder = new OpusEncoder(RATE, CHANNELS, 10);
            pcmIn = ByteBuffer.allocateDirect(PCM_BYTES).order(ByteOrder.nativeOrder()).asShortBuffer();
            opusOut = ByteBuffer.allocateDirect(4096);
        }
        pcmIn.clear();
        pcmIn.put(pcm).flip();
        opusOut.clear();
        int length = encoder.encode(pcmIn, SAMPLES, opusOut);
        byte[] opus = new byte[length];
        opusOut.get(opus, 0, length);
        return opus;
    }

    public void close() {
        if (closed) return;
        closed = true;
        Process process = ffmpeg;
        if (process != null) process.destroyForcibly();
        // they may be blocked on a full queue
        for (Thread thread : new Thread[]{decoder, presenter, soundReader}) {
            if (thread != null) thread.interrupt();
        }
        synchronized (this) {
            if (encoder != null) encoder.close();
            encoder = null;
        }
        screen.publish(screen.blank(black));
    }

    /** Runs ffmpeg on the stream: frames into {@link #frames}, sound into {@link #sound}. */
    private void decode() {
        int width = screen.pixelWidth(), height = screen.pixelHeight(), fps = settings.fps();
        int scale = settings.pixelSize();
        try {
            String stream = ytDlp.twitchStreamUrl(url, Math.min(settings.maxHeight(), Math.max(360, height)));
            try (LocalStream local = new LocalStream(stream);
                 ServerSocket audioPort = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
                audioPort.setSoTimeout(60_000);
                // both outputs start at the stream's time 0: frames repeated / silence added where one starts later
                String video = settings.filter(screen) + ":start_time=0";
                Process process = new ProcessBuilder(ytDlp.ffmpegPath(), "-v", "warning", "-nostats", "-nostdin", "-i", local.url(),
                        "-map", "0:v:0", "-vf", video, "-f", "rawvideo", "-pix_fmt", "rgb24", "pipe:1",
                        "-map", "0:a:0", "-af", "aresample=async=1:first_pts=0", "-ac", String.valueOf(CHANNELS), "-ar", String.valueOf(RATE),
                        "-f", "s16le", "tcp://127.0.0.1:" + audioPort.getLocalPort())
                        .start();
                ffmpeg = process;
                Deque<String> errors = new ArrayDeque<>(); // ffmpeg's last warnings, for the log when it stops
                Thread.ofVirtual().start(() -> keepTail(process, errors)); // an unread stderr pipe blocks ffmpeg
                if (closed) {
                    process.destroyForcibly();
                    return;
                }
                soundReader = Thread.ofVirtual().start(() -> readSound(audioPort));
                byte[] rgb = new byte[width / scale * (height / scale) * 3];
                int count = 0;
                try (InputStream in = process.getInputStream()) {
                    while (!closed && in.readNBytes(rgb, 0, rgb.length) == rgb.length) {
                        byte[] out = new byte[width * height];
                        dither.apply(rgb, width / scale, height / scale, scale, out);
                        frames.put(out);
                        count++;
                    }
                }
                if (!closed) {
                    process.waitFor(5, TimeUnit.SECONDS);
                    String exit = process.isAlive() ? "none" : String.valueOf(process.exitValue());
                    String tail;
                    synchronized (errors) {
                        tail = String.join(" | ", errors);
                    }
                    if (count == 0) LOG.warning("No picture from Twitch for " + url + " (ffmpeg exit " + exit + "): " + tail);
                    else LOG.info("Twitch stream " + url + " ended by itself after " + count + " frames, " + clock / 1000
                            + " s of sound (ffmpeg exit " + exit + "): " + tail);
                }
                // let the sound reader finish what ffmpeg sent before the stream ends
                Thread reader = soundReader;
                if (reader != null) reader.join(5000);
            }
        } catch (InterruptedException ignored) {
            // closed
        } catch (IOException e) {
            if (!closed) LOG.info("Twitch stream " + url + " failed: " + YtDlp.reason(e));
        } catch (RuntimeException e) {
            if (!closed) LOG.log(Level.WARNING, "Twitch stream " + url + " failed", e);
        } finally {
            decoded = true;
            holding = false;
        }
    }

    private static void keepTail(Process process, Deque<String> errors) {
        try (BufferedReader in = new BufferedReader(new InputStreamReader(process.getErrorStream()))) {
            for (String line; (line = in.readLine()) != null; ) {
                synchronized (errors) {
                    if (errors.size() == 15) errors.removeFirst();
                    errors.addLast(line);
                }
            }
        } catch (IOException ignored) {
            // ffmpeg was killed
        }
    }

    private void readSound(ServerSocket audioPort) {
        try (Socket socket = audioPort.accept(); DataInputStream in = new DataInputStream(socket.getInputStream())) {
            byte[] bytes = new byte[PCM_BYTES];
            while (!closed) {
                in.readFully(bytes);
                short[] pcm = new short[SAMPLES * CHANNELS];
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm);
                sound.put(pcm);
            }
        } catch (IOException | InterruptedException ignored) {
            // the stream ended or was closed
        }
    }

    /** Shows each frame when the sound reaches its time; the first one at once, which starts the sound. */
    private void present() {
        int fps = settings.fps();
        int dropped = 0; // late frames in a row
        try {
            for (long n = 0; !closed; n++) {
                byte[] frame = null;
                long waitingSince = System.currentTimeMillis();
                boolean told = false;
                while (!closed && frame == null) {
                    frame = frames.poll(100, TimeUnit.MILLISECONDS);
                    if (frame == null && decoded) return;
                    if (frame == null && !told && !paused && System.currentTimeMillis() - waitingSince > 10_000) {
                        told = true;
                        LOG.info("Twitch stream " + url + ": no picture from ffmpeg for 10 s (" + clock / 1000
                                + " s in, " + sound.size() * 20 + " ms of sound buffered)");
                    }
                }
                if (closed) return;
                long due = n * 1000 / fps;
                if (!holding) {
                    while (!closed && due > clock + settings.avOffsetMs()) {
                        // ffmpeg writes both outputs in time order, so the picture can only be a little ahead. If it's
                        // far ahead with no sound buffered, ffmpeg is stuck on a full picture queue: skip ahead
                        if (frames.remainingCapacity() == 0 && sound.isEmpty() && !paused) break;
                        Thread.sleep(Math.min(due - clock - settings.avOffsetMs(), 20));
                    }
                    if (clock + settings.avOffsetMs() - due > 1000 / fps) { // late: drop it
                        if (++dropped == fps * 5) LOG.info("Twitch stream " + url + ": picture is "
                                + (clock - due) + " ms behind the sound, dropping every frame (" + clock / 1000 + " s in)");
                        continue;
                    }
                    dropped = 0;
                }
                if (!holding && n % screen.frameStep() != 0) continue; // the screen's slowed down for its viewers
                screen.publish(frame);
                holding = false; // the picture is up: the sound goes
            }
        } catch (InterruptedException ignored) {
            // closed
        }
    }
}
