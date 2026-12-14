package io.github.subu19.voicechatmedia;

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
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.audio.ToolInstaller;
import io.github.subu19.voicechatmedia.video.Dither;
import io.github.subu19.voicechatmedia.video.VideoCheck;
import io.github.subu19.voicechatmedia.commands.ScreenCommand;
import io.github.subu19.voicechatmedia.audio.YtDlp;
import io.github.subu19.voicechatmedia.audio.YtDlpSourceManager;
import io.github.subu19.voicechatmedia.util.Messages;
import io.github.subu19.voicechatmedia.util.ModUtils;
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
 *   mvn -q test-compile exec:java -Dexec.classpathScope=test -Dexec.mainClass=io.github.subu19.voicechatmedia.SourceCheck
 *       checks every source below (or pass your own queries with -Dexec.args="query1|query2")
 *   ... -Dexec.args="--ytdlp query1|query2"
 *       routes like the plugin: YouTube/SoundCloud are downloaded with yt-dlp to a temp cache and played from the
 *       file, the rest goes to lavaplayer. Set YTDLP_PATH / FFMPEG_PATH if the programs are not on PATH.
 *   ... -Dexec.args="--listen never gonna give you up"
 *       (same routing) plays ~20 s through your speakers so you can hear it
 *   ... -Dexec.args="--stream never gonna give you up"
 *       the cinema path end to end, without Minecraft: installs the tools (TOOLS_DIR, default a temp dir), streams
 *       the song through YtDlpSourceManager pulling Opus frames like GroupManager, runs the real VideoSession on a
 *       virtual 4x3 map screen, and saves frames as PNG (in PNG_DIR) to check the map colours
 *   ... -Dexec.args="--install"
 *       downloads yt-dlp, ffmpeg and deno like auto-install does, into a temp dir, and checks that each one runs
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
        if (joined.startsWith("--stream")) {
            boolean ok = stream(joined.substring("--stream".length()).trim(), cache);
            deleteTree(cache);
            System.exit(ok ? 0 : 1);
        }
        if (joined.startsWith("--twitch")) {
            boolean ok = twitch(joined.substring("--twitch".length()).trim(), cache);
            deleteTree(cache);
            System.exit(ok ? 0 : 1);
        }
        if (joined.equals("--install")) {
            installerSelfCheck();
            installCheck(cache);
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

        AudioPlayerManager manager = createManager(cache, ytDlp);
        if (ytDlp != null) {
            installerSelfCheck();
            ditherSelfCheck();
            io.github.subu19.voicechatmedia.video.VideoCheck.cornerSelfCheck();
            timeSelfCheck();
            io.github.subu19.voicechatmedia.video.VideoCheck.budgetSelfCheck();
            selfCheck(manager, ytDlp);
        }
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

    /**
     * What PlayCommand does: YouTube is streamed (yt-dlp finds the links), other yt-dlp queries become a downloaded
     * file, everything else goes to lavaplayer as is.
     */
    private static String resolve(YtDlp ytDlp, String query) throws IOException {
        if (ytDlp == null || !ytDlp.isEnabled() || !ytDlp.shouldHandle(query)) return query;
        if (ytDlp.canStream(query)) return YtDlpSourceManager.PREFIX + query;
        return ytDlp.download(query, 3).getFirst().getAbsolutePath();
    }

    private static YtDlp createYtDlp(Path cache) {
        YtDlp ytDlp = new YtDlp(new YtDlp.Options(true, env("YTDLP_PATH", "yt-dlp"), cache, 2048, "", 600, false,
                env("FFMPEG_PATH", "ffmpeg"), "", "", ""));
        System.out.println(ytDlp.status());
        return ytDlp;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    /** Offline: the platform -> asset table, checksum list parsing, and that a changed byte is refused. */
    private static void installerSelfCheck() throws Exception {
        ToolInstaller.Platform linux = new ToolInstaller.Platform("linux", "x86_64", false);
        ToolInstaller.Platform alpine = new ToolInstaller.Platform("linux", "aarch64", true);
        ToolInstaller.Platform mac = new ToolInstaller.Platform("mac", "aarch64", false);
        ToolInstaller.Platform windows = new ToolInstaller.Platform("windows", "x86_64", false);
        expect("yt-dlp_linux".equals(ToolInstaller.asset(ToolInstaller.Tool.YTDLP, linux)), "linux yt-dlp");
        expect("yt-dlp_musllinux_aarch64".equals(ToolInstaller.asset(ToolInstaller.Tool.YTDLP, alpine)), "musl yt-dlp");
        expect("yt-dlp_macos".equals(ToolInstaller.asset(ToolInstaller.Tool.YTDLP, mac)), "mac yt-dlp");
        expect("yt-dlp.exe".equals(ToolInstaller.asset(ToolInstaller.Tool.YTDLP, windows)), "windows yt-dlp");
        expect("deno-aarch64-apple-darwin.zip".equals(ToolInstaller.asset(ToolInstaller.Tool.DENO, mac)), "mac deno");
        expect(ToolInstaller.asset(ToolInstaller.Tool.DENO, alpine) == null, "no musl deno");
        expect("ffmpeg-linux-arm64.gz".equals(ToolInstaller.asset(ToolInstaller.Tool.FFMPEG, alpine)), "static ffmpeg runs on musl");
        expect("ffmpeg-linux-x64.gz".equals(ToolInstaller.asset(ToolInstaller.Tool.FFMPEG, linux)), "linux ffmpeg");
        expect("ffmpeg-darwin-arm64.gz".equals(ToolInstaller.asset(ToolInstaller.Tool.FFMPEG, mac)), "mac ffmpeg");
        expect("ffmpeg-win32-x64.gz".equals(ToolInstaller.asset(ToolInstaller.Tool.FFMPEG, windows)), "windows ffmpeg");
        expect(ToolInstaller.asset(ToolInstaller.Tool.YTDLP, new ToolInstaller.Platform("linux", "riscv64", false)) == null, "unknown arch");
        expect(ToolInstaller.sha256Line("AB12  yt-dlp\ncd34  yt-dlp_linux\n", "yt-dlp_linux").equals("cd34"), "checksum line");

        Path file = Files.createTempFile("verify", ".bin");
        Files.write(file, new byte[]{1, 2, 3});
        String good = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(new byte[]{1, 2, 3}));
        ToolInstaller.verify(file, good);
        Files.write(file, new byte[]{1, 2, 4});
        try {
            ToolInstaller.verify(file, good);
            throw new AssertionError("a changed byte must fail the checksum");
        } catch (IOException expected) {
            expect(!Files.exists(file), "a file that fails the checksum must be deleted");
        }
        System.out.println("Self-check passed: tool asset names and checksum verification.");
    }

    /** Offline: nearest-colour lookup, and dithering never picks a transparent index. */
    /** The control panel's time box: absolute times, and +/- from where the video is. */
    private static void timeSelfCheck() {
        long at = 100_000;
        expect(ScreenCommand.parseTime("1:23", at) == 83_000, "1:23");
        expect(ScreenCommand.parseTime("1:02:30", at) == 3_750_000, "1:02:30");
        expect(ScreenCommand.parseTime("45", at) == 45_000, "45");
        expect(ScreenCommand.parseTime("+10", at) == 110_000, "+10");
        expect(ScreenCommand.parseTime(" -1:00 ", at) == 40_000, "-1:00");
        for (String bad : new String[]{"", "abc", "1:2:3:4", "1:-2", "+", "1.5"}) {
            try {
                ScreenCommand.parseTime(bad, at);
                throw new AssertionError("accepted bad time: \"" + bad + "\"");
            } catch (NumberFormatException expected) {
                // fine
            }
        }
        System.out.println("PASS  self-check: time parsing");
    }

    private static void ditherSelfCheck() {
        int[] palette = {-1, 0xFF0000, 0x00FF00, 0x0000FF, 0x000000, 0xFFFFFF};
        Dither plain = new Dither(palette, false), bayer = new Dither(palette, true);
        expect(plain.nearest(250, 10, 10) == 1 && plain.nearest(5, 5, 5) == 4 && plain.nearest(250, 250, 250) == 5, "nearest colour");
        byte[] rgb = new byte[8 * 8 * 3], out = new byte[64];
        for (int i = 0; i < rgb.length; i += 3) rgb[i] = (byte) 255; // pure red
        plain.apply(rgb, 8, 8, out);
        for (byte b : out) expect(b == 1, "pure red must map to red");
        for (int i = 0; i < rgb.length; i++) rgb[i] = (byte) (i * 37);
        bayer.apply(rgb, 8, 8, out);
        for (byte b : out) expect(b > 0 && b < palette.length, "dither picked index " + b);
        System.out.println("Self-check passed: map colour lookup and dithering.");
    }

    /** Online: streams a YouTube song with its video like a cinema screen would, and reports both. */
    private static boolean stream(String input, Path cache) throws Exception {
        if (input.isEmpty()) input = "never gonna give you up";
        Path tools = Path.of(env("TOOLS_DIR", cache.resolve("bin").toString()));
        ToolInstaller installer = new ToolInstaller(tools, ToolInstaller.Platform.current());
        Path ytdlp = installer.ensure(ToolInstaller.Tool.YTDLP), ffmpeg = installer.ensure(ToolInstaller.Tool.FFMPEG), deno = installer.ensure(ToolInstaller.Tool.DENO);
        System.out.println("tools: " + ytdlp + ", " + ffmpeg + ", " + deno);
        YtDlp ytDlp = new YtDlp(new YtDlp.Options(true, ytdlp == null ? "yt-dlp" : ytdlp.toString(), cache, 2048, "", 600, false,
                ffmpeg == null ? "ffmpeg" : ffmpeg.toString(), "", "", deno == null ? "" : deno.toString()));
        System.out.println(ytDlp.status());
        AudioPlayerManager manager = createManager(cache, ytDlp);

        String query = ModUtils.parseTrackId(input);
        expect(ytDlp.canStream(query), "should be streamed: " + query);
        long start = System.currentTimeMillis();
        AudioTrack track = load(manager, YtDlpSourceManager.PREFIX + query);
        System.out.println("resolved in " + (System.currentTimeMillis() - start) + " ms: " + title(track));

        int seconds = 60;
        Path pngs = Files.createDirectories(Path.of(env("PNG_DIR", cache.resolve("frames").toString())));
        long seekTo = 90_000;
        VideoCheck.Result result = VideoCheck.run(manager, ytDlp, track, 4, 3, seconds, seekTo, pngs);
        System.out.printf("audio: %d Opus frames in %d s (%.1f s of sound), first after %d ms, track position %s%n",
                result.audioFrames(), seconds, result.audioFrames() * 0.02, result.firstAudioMs(), ModUtils.formatMMSS(result.audioMs()));
        System.out.printf("video: %d frames (%.1f fps once started), first after %d ms, %d invalid map bytes%n",
                result.videoFrames(), result.firstVideoMs() < 0 ? 0 : result.videoFrames() * 1000.0 / (seconds * 1000 - result.firstVideoMs()),
                result.firstVideoMs(), result.invalidBytes());
        System.out.printf("seek to %d s at %d ms: first new frame %d ms later, %d frames after, position %s once playing, %s at the end%n",
                seekTo / 1000, result.seekAtMs(), result.firstFrameAfterSeekMs(), result.videoFramesAfterSeek(),
                ModUtils.formatMMSS(result.positionAfterSeekMs()), ModUtils.formatMMSS(result.audioMs()));
        result.pngs().forEach(p -> System.out.println("saved " + p));
        manager.shutdown();
        ytDlp.shutdown();

        boolean seeked = result.positionAfterSeekMs() >= seekTo && result.positionAfterSeekMs() < seekTo + 4000
                && result.videoFramesAfterSeek() >= 20;
        boolean ok = result.audioFrames() >= 500 && result.videoFrames() >= 100 && result.invalidBytes() == 0 && seeked;
        System.out.println(ok ? "PASS  stream: audio and video both play, and seeking works"
                : "FAIL  stream: expected >= 500 audio frames, >= 100 video frames, 0 invalid bytes, position 1:30-1:35 after the seek and >= 20 frames after it");
        return ok;
    }

    /** A Twitch link on a virtual screen: sound and picture from one pipe, the sound waiting for the first frame. */
    private static boolean twitch(String url, Path cache) throws Exception {
        Path tools = Path.of(env("TOOLS_DIR", cache.resolve("bin").toString()));
        ToolInstaller installer = new ToolInstaller(tools, ToolInstaller.Platform.current());
        Path ytdlp = installer.ensure(ToolInstaller.Tool.YTDLP), ffmpeg = installer.ensure(ToolInstaller.Tool.FFMPEG), deno = installer.ensure(ToolInstaller.Tool.DENO);
        YtDlp ytDlp = new YtDlp(new YtDlp.Options(true, ytdlp == null ? "yt-dlp" : ytdlp.toString(), cache, 2048, "", 600, false,
                ffmpeg == null ? "ffmpeg" : ffmpeg.toString(), "", "", deno == null ? "" : deno.toString()));
        expect(YtDlp.isTwitch(url), "not a Twitch link: " + url);
        AudioPlayerManager manager = createManager(cache, ytDlp);
        int seconds = 45;
        Path pngs = Files.createDirectories(Path.of(env("PNG_DIR", cache.resolve("frames").toString())));
        VideoCheck.TwitchResult r = VideoCheck.twitch(manager, ytDlp, url, seconds, pngs);
        System.out.printf("twitch: \"%s\" (%s)%n", r.title(), r.live() ? "live" : "not live");
        System.out.printf("sound: %d Opus frames (%.1f s), first after %d ms; clock %d ms%n", r.opusFrames(), r.opusFrames() * 0.02, r.firstAudioMs(), r.positionMs());
        System.out.printf("video: %d frames (%.1f fps once started), first after %d ms, %d invalid map bytes%n", r.videoFrames(),
                r.firstVideoMs() < 0 ? 0 : r.videoFrames() * 1000.0 / (seconds * 1000 - r.firstVideoMs()), r.firstVideoMs(), r.invalidBytes());
        manager.shutdown();
        ytDlp.shutdown();
        boolean ok = r.opusFrames() >= 500 && r.videoFrames() >= 100 && r.invalidBytes() == 0
                && r.firstVideoMs() >= 0 && r.firstAudioMs() >= r.firstVideoMs() - 50;
        System.out.println(ok ? "PASS  twitch: sound and picture play, and the sound started with the picture"
                : "FAIL  twitch: expected >= 500 Opus frames, >= 100 video frames, 0 invalid bytes, sound not before the picture");
        return ok;
    }

    /** Online: the real auto-install into a temp dir, then each tool must run. */
    private static void installCheck(Path dir) throws Exception {
        ToolInstaller installer = new ToolInstaller(dir.resolve("bin"), ToolInstaller.Platform.current());
        for (ToolInstaller.Tool tool : ToolInstaller.Tool.values()) {
            Path exe = installer.ensure(tool);
            expect(exe != null, tool + " did not install (see the log above)");
            Process process = new ProcessBuilder(exe.toString(), tool == ToolInstaller.Tool.FFMPEG ? "-version" : "--version")
                    .redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes()).lines().findFirst().orElse("");
            expect(process.waitFor() == 0, tool + " exited with " + process.exitValue());
            System.out.println("PASS  " + tool + ": " + output);
        }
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
        for (String stream : new String[]{"ytsearch:a", "ytmsearch:a", "https://youtu.be/x", "https://music.youtube.com/watch?v=x"}) {
            expect(ytDlp.canStream(stream), "should stream: " + stream);
        }
        for (String download : new String[]{"scsearch:a", "https://soundcloud.com/a/b", "https://youtube.com.evil.test/x", "/etc/passwd"}) {
            expect(!ytDlp.canStream(download), "should not stream: " + download);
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
        YtDlp fake = new YtDlp(new YtDlp.Options(true, script.toString(), root, 0, "", 30, false, "no-ffmpeg", "", "", ""));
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
        AudioPlayerManager manager = createManager(ytDlp.cacheRoot(), ytDlp);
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
    private static AudioPlayerManager createManager(Path cache, YtDlp ytDlp) {
        String token = System.getenv("YT_OAUTH_REFRESH_TOKEN");
        return MusicManager.createPlayerManager(true, token == null || token.isBlank() ? null : token, cache, ytDlp);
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
