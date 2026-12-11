package dev.klash.simpleVoiceChatMusic;

import com.sedmelluq.discord.lavaplayer.format.AudioDataFormat;
import com.sedmelluq.discord.lavaplayer.format.AudioPlayerInputStream;
import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import dev.klash.simpleVoiceChatMusic.audio.MusicManager;
import dev.klash.simpleVoiceChatMusic.audio.YtDlp;
import dev.klash.simpleVoiceChatMusic.util.Messages;
import dev.klash.simpleVoiceChatMusic.util.ModUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

import javax.sound.sampled.AudioFileFormat;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/**
 * Tests the plugin's audio sources without Minecraft, using the same setup the plugin uses
 * (MusicManager.createPlayerManager + ModUtils.parseTrackId) and the same Opus frames GroupManager sends to voice chat.
 *
 *   mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=dev.klash.simpleVoiceChatMusic.SourceCheck
 *       checks every source below (or pass your own queries with -Dexec.args="query1|query2")
 *   ... -Dexec.args="--ytdlp query1|query2"
 *       routes like the plugin: YouTube/SoundCloud are downloaded with yt-dlp to a temp cache and played from the
 *       file, the rest goes to lavaplayer. Set YTDLP_PATH / FFMPEG_PATH if the programs are not on PATH.
 *   ... -Dexec.args="--listen never gonna give you up"
 *       (same routing) plays ~20 s through your speakers so you can hear it
 */
public class SourceCheck {
    private static final int FRAMES_NEEDED = 250; // 250 x 20 ms Opus frames = 5 s of audio

    private static final Map<String, String> SOURCES = new LinkedHashMap<>();
    static {
        SOURCES.put("YouTube search (plain text)", "rick astley never gonna give you up");
        SOURCES.put("YouTube video URL", "https://www.youtube.com/watch?v=dQw4w9WgXcQ");
        SOURCES.put("YouTube Music search", "ytmsearch:daft punk get lucky");
        SOURCES.put("SoundCloud search", "scsearch:lofi hip hop");
        SOURCES.put("SoundCloud track URL", "https://soundcloud.com/forss/flickermood");
        SOURCES.put("Bandcamp track URL", "https://c418.bandcamp.com/track/sweden");
        SOURCES.put("Vimeo video URL", "https://vimeo.com/76979871");
        SOURCES.put("Twitch live (24/7 channel, may be offline)", "https://www.twitch.tv/monstercat");
        SOURCES.put("NicoNico video URL", "https://www.nicovideo.jp/watch/sm9");
        SOURCES.put("Direct MP3 URL", "https://www.soundhelix.com/examples/mp3/SoundHelix-Song-1.mp3");
        SOURCES.put("Internet radio stream", "https://stream.radioparadise.com/mp3-128");
    }

    public static void main(String[] args) throws Exception {
        String joined = String.join(" ", args).trim();
        Path cache = Files.createTempDirectory("sourcecheck-cache");
        if (joined.equals("--messages")) {
            previewMessages();
            deleteTree(cache);
            System.exit(0);
        }
        if (joined.startsWith("--messages-config")) {
            Path file = Path.of(joined.substring("--messages-config".length()).trim());
            Messages.load(org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file.toFile()));
            previewMessages();
            deleteTree(cache);
            System.exit(0);
        }
        if (joined.startsWith("--listen")) {
            listen(joined.substring("--listen".length()).trim(), createYtDlp(cache));
            deleteTree(cache);
            System.exit(0);
        }

        YtDlp ytDlp = null;
        if (joined.startsWith("--ytdlp")) {
            joined = joined.substring("--ytdlp".length()).trim();
            ytDlp = createYtDlp(cache);
        }

        Map<String, String> sources = SOURCES;
        if (!joined.isEmpty()) {
            sources = new LinkedHashMap<>();
            for (String query : joined.split("\\|")) sources.put(query.trim(), query.trim());
        }

        AudioPlayerManager manager = createManager(cache);
        if (ytDlp != null) selfCheck(manager, ytDlp);
        int failed = 0;
        for (Map.Entry<String, String> source : sources.entrySet()) {
            String result;
            try {
                result = "PASS  " + check(manager, resolve(ytDlp, ModUtils.parseTrackId(source.getValue())));
            } catch (Exception e) {
                failed++;
                result = "FAIL  " + describe(e);
            }
            System.out.printf("%-44s %s%n", source.getKey(), result);
        }

        System.out.println(failed == 0 ? "\nAll sources played." : "\n" + failed + " of " + sources.size() + " sources failed.");
        manager.shutdown();
        deleteTree(cache);
        System.exit(failed == 0 ? 0 : 1);
    }

    /** Prints every default message, so the wording and MiniMessage tags can be checked without a server. */
    private static void previewMessages() {
        Object[] sample = {"song", Component.text("Song Title"), "title", "Song Title", "artist", "Artist",
                "duration", "3:45", "player", "Steve", "query", "daft punk", "count", 3, "total", 5,
                "playlist", "Discovery", "reason", "sign in required", "index", 1, "position", "1:23",
                "volume", 100, "bass", 20, "percent", 80, "command", "/music play <song>"};
        System.out.println("prefixed: " + PlainTextComponentSerializer.plainText().serialize(Messages.get("now-playing", sample)));
        for (String key : Messages.defaults().keySet()) {
            String text = PlainTextComponentSerializer.plainText().serialize(Messages.raw(key, sample));
            System.out.printf("%-22s %s%n", key, text.replace("\n", " ⏎ "));
        }
    }

    /** What PlayCommand does: yt-dlp queries become a downloaded file, everything else goes to lavaplayer as is. */
    private static String resolve(YtDlp ytDlp, String query) throws IOException {
        if (ytDlp == null || !ytDlp.isEnabled() || !ytDlp.shouldHandle(query)) return query;
        return ytDlp.download(query, 3).getFirst().getAbsolutePath();
    }

    private static YtDlp createYtDlp(Path cache) {
        YtDlp ytDlp = new YtDlp(new YtDlp.Options(true, env("YTDLP_PATH", "yt-dlp"), cache, 2048, "", 600, false,
                env("FFMPEG_PATH", "ffmpeg"), "", ""));
        System.out.println(ytDlp.status());
        return ytDlp;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    /** Offline checks of the routing and of the rule that players can't open server files. */
    private static void selfCheck(AudioPlayerManager manager, YtDlp ytDlp) throws Exception {
        for (String yes : new String[]{"ytsearch:a", "scsearch:a", "https://youtu.be/x", "https://music.youtube.com/watch?v=x"}) {
            if (!ytDlp.shouldHandle(yes)) throw new AssertionError("should use yt-dlp: " + yes);
        }
        for (String no : new String[]{"https://notyoutube.com/x", "http://127.0.0.1/?u=youtube.com",
                "https://youtube.com.evil.test/x", "file:///etc/passwd", "/etc/passwd", "--exec"}) {
            if (ytDlp.shouldHandle(no)) throw new AssertionError("should not use yt-dlp: " + no);
        }
        // a real, playable audio file outside the cache must not load
        Path outside = Files.createTempFile("outside", ".wav");
        try (AudioInputStream silence = new AudioInputStream(new ByteArrayInputStream(new byte[4000]),
                new AudioFormat(8000, 16, 1, true, false), 2000)) {
            AudioSystem.write(silence, AudioFileFormat.Type.WAVE, outside.toFile());
            try {
                load(manager, outside.toString());
                throw new AssertionError("loaded a file outside the cache");
            } catch (ExecutionException expected) {
                // no source accepted it
            }
        } finally {
            Files.delete(outside);
        }
        System.out.println("Self-check passed: routing, and files outside the cache are refused.");
        if (Files.isExecutable(Path.of("/bin/sh"))) fakeDownloadCheck(manager, ytDlp.cacheRoot().resolve("selfcheck"));
    }

    /** Runs YtDlp against a stand-in script, so caching, errors, eviction and cached playback are checked offline. */
    private static void fakeDownloadCheck(AudioPlayerManager manager, Path root) throws Exception {
        Path bin = Files.createTempDirectory("fake-ytdlp");
        Path script = Files.writeString(bin.resolve("yt-dlp"), """
                #!/bin/sh
                [ "$1" = --version ] && { echo fake; exit 0; }
                while [ $# -gt 1 ]; do [ "$1" = --paths ] && dir=$2; before=$1; shift; done
                [ "$before" = -- ] || { echo "ERROR: query not behind --"; exit 2; }
                echo run >> "$0.runs"
                case $1 in *fail*) printf '\\033[31mERROR:\\033[0m nope\\n'; exit 1;; esac
                cp "$0.wav" "$dir/abc.wav"
                echo '{"title":"T","uploader":"U","duration":6,"webpage_url":"https://youtu.be/abc"}' > "$dir/abc.info.json"
                """);
        script.toFile().setExecutable(true);
        try (AudioInputStream silence = new AudioInputStream(new ByteArrayInputStream(new byte[96_000]),
                new AudioFormat(8000, 16, 1, true, false), 48_000)) {
            AudioSystem.write(silence, AudioFileFormat.Type.WAVE, bin.resolve("yt-dlp.wav").toFile());
        }
        Path keep = Files.createDirectories(root.resolve("not-ours"));
        // max-cache-mb 0: everything but the directory being returned must be evicted
        YtDlp fake = new YtDlp(new YtDlp.Options(true, script.toString(), root, 0, "", 30, false, "no-ffmpeg", "", ""));
        try {
            Path first = fake.download("ytsearch:one", 3).getFirst().toPath();
            fake.download("ytsearch:one", 3);
            expect(Files.readAllLines(bin.resolve("yt-dlp.runs")).size() == 1, "second request should come from the cache");
            AudioTrack track = load(manager, first.toString());
            expect(track.getInfo().title.equals("T") && track.getInfo().author.equals("U") && track.getDuration() == 6000
                    && track.getInfo().uri.equals("https://youtu.be/abc"), "metadata should come from the info json");
            check(manager, first.toString());

            fake.download("ytsearch:two", 3);
            expect(!Files.exists(first) && Files.exists(keep), "only the cache's own old directories should be evicted");
            try {
                fake.download("ytsearch:fail", 3);
                throw new AssertionError("a failing yt-dlp must throw");
            } catch (IOException e) {
                expect(e.getMessage().contains("\nERROR: nope"), "error output, without colour codes: " + e.getMessage());
            }
        } finally {
            deleteTree(bin);
            deleteTree(root);
        }
        System.out.println("Self-check passed: download cache, metadata, playback, errors and eviction (stand-in yt-dlp).");
    }

    private static void expect(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void deleteTree(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    /** Loads the query, plays it and pulls 5 s of Opus frames, like GroupManager's frame task does. */
    private static String check(AudioPlayerManager manager, String query) throws Exception {
        AudioTrack track = load(manager, query);
        AudioPlayer player = manager.createPlayer();
        AtomicReference<FriendlyException> error = new AtomicReference<>();
        AtomicReference<AudioTrackEndReason> endReason = new AtomicReference<>();
        player.addListener(new AudioEventAdapter() {
            @Override
            public void onTrackException(AudioPlayer p, AudioTrack t, FriendlyException e) {
                error.set(e);
            }

            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack t, AudioTrackEndReason reason) {
                endReason.set(reason);
            }
        });
        player.playTrack(track);

        int frames = 0;
        long bytes = 0;
        long deadline = System.currentTimeMillis() + 30_000;
        try {
            while (frames < FRAMES_NEEDED && System.currentTimeMillis() < deadline) {
                AudioFrame frame;
                try {
                    frame = player.provide(500, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    frame = null;
                }
                if (error.get() != null) throw error.get();
                if (frame != null && frame.getDataLength() > 0) {
                    frames++;
                    bytes += frame.getDataLength();
                } else if (player.getPlayingTrack() == null) {
                    break; // track ended or failed
                }
            }
        } finally {
            player.destroy();
        }

        if (frames < FRAMES_NEEDED) {
            throw new IllegalStateException("only got " + frames + " audio frames (" + bytes + " bytes, track end reason: " + endReason.get() + ") for " + title(track));
        }
        return title(track) + "  [" + frames + " Opus frames, " + bytes / 1024 + " KB]";
    }

    private static AudioTrack load(AudioPlayerManager manager, String query) throws Exception {
        CompletableFuture<AudioTrack> result = new CompletableFuture<>();
        manager.loadItem(query, new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack track) {
                result.complete(track);
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                if (playlist.getSelectedTrack() != null) result.complete(playlist.getSelectedTrack());
                else if (!playlist.getTracks().isEmpty()) result.complete(playlist.getTracks().get(0));
                else result.completeExceptionally(new IllegalStateException("empty playlist"));
            }

            @Override
            public void noMatches() {
                result.completeExceptionally(new IllegalStateException("no matches (no source recognised it, or nothing found)"));
            }

            @Override
            public void loadFailed(FriendlyException e) {
                result.completeExceptionally(e);
            }
        });
        return result.get(30, TimeUnit.SECONDS);
    }

    /** Plays through the speakers. Uses PCM output instead of Opus since speakers can't play Opus directly. */
    private static void listen(String input, YtDlp ytDlp) throws Exception {
        if (input.isEmpty()) input = SOURCES.get("YouTube search (plain text)");
        AudioPlayerManager manager = createManager(ytDlp.cacheRoot());
        manager.getConfiguration().setOutputFormat(StandardAudioDataFormats.COMMON_PCM_S16_BE);
        AudioDataFormat format = manager.getConfiguration().getOutputFormat();

        AudioTrack track = load(manager, resolve(ytDlp, ModUtils.parseTrackId(input)));
        AudioPlayer player = manager.createPlayer();
        AudioInputStream stream = AudioPlayerInputStream.createStream(player, format, 10_000L, false);
        SourceDataLine line = AudioSystem.getSourceDataLine(stream.getFormat());
        line.open(stream.getFormat());
        line.start();
        player.playTrack(track);
        System.out.println("Playing " + title(track) + " for 20 s...");

        byte[] buffer = new byte[format.maximumChunkSize()];
        long end = System.currentTimeMillis() + 20_000;
        int read;
        while (System.currentTimeMillis() < end && (read = stream.read(buffer)) >= 0) {
            line.write(buffer, 0, read);
        }
        line.drain();
        line.close();
        manager.shutdown();
    }

    /** Same setup as the plugin; set YT_OAUTH_REFRESH_TOKEN to test with youtube.oauth enabled. */
    private static AudioPlayerManager createManager(Path cache) {
        String token = System.getenv("YT_OAUTH_REFRESH_TOKEN");
        return MusicManager.createPlayerManager(true, token == null || token.isBlank() ? null : token, cache);
    }

    private static String title(AudioTrack track) {
        return "\"" + track.getInfo().title + "\" by " + track.getInfo().author + " [" + ModUtils.formatMMSS(track.getDuration()) + "] ("
                + track.getSourceManager().getSourceName() + ", " + track.getInfo().uri + ")";
    }

    private static String describe(Throwable e) {
        // walk the whole cause chain: lavaplayer's top-level messages are generic, the root cause is the useful part
        StringBuilder message = new StringBuilder(e.getClass().getSimpleName() + ": " + e.getMessage());
        for (Throwable cause = e.getCause(); cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            message.append("\n").append(" ".repeat(50)).append("<- ").append(cause.getClass().getSimpleName()).append(": ").append(cause.getMessage());
        }
        return message.toString();
    }
}
