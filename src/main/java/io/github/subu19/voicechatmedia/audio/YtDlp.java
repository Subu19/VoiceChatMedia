package io.github.subu19.voicechatmedia.audio;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Downloads YouTube/SoundCloud audio into a cache directory with the external yt-dlp executable. No Bukkit here. */
public class YtDlp {

    public record Options(boolean enabled, String path, Path cacheDir, long maxCacheMb, String cookiesFile,
                          long timeoutSeconds, boolean convertToMp3, String ffmpegPath, String extraDomains,
                          String extraArgs, String denoPath) {
        /** The same options with the executables the installer resolved. */
        public Options withTools(String path, String ffmpegPath, String denoPath) {
            return new Options(enabled, path, cacheDir, maxCacheMb, cookiesFile, timeoutSeconds, convertToMp3, ffmpegPath,
                    extraDomains, extraArgs, denoPath);
        }
    }

    private static final String FORMAT = "bestaudio[ext=webm]/bestaudio[ext=mp3]/bestaudio[ext=ogg]/bestaudio[ext=flac]/bestaudio";
    // only used for the version check: the standalone macOS build can take a minute to start, so a timeout means "slow", not "missing"
    private static final long PROBE_SECONDS = 20;
    private static final String NO_FFMPEG = "This song needs converting and ffmpeg was not found. Ask an admin to install ffmpeg (ytdlp.ffmpeg-path).";
    private static final Pattern SEARCH = Pattern.compile("(?s)(ytsearch|ytmsearch|scsearch)(\\d*):(.*)");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[A-Za-z]");
    private static final List<String> DOMAINS = List.of("youtube.com", "youtu.be", "youtube-nocookie.com", "soundcloud.com", "soundcloud.app.goo.gl");

    private volatile Options options;
    // tools still installing: isEnabled() says yes meanwhile and downloads wait for it
    private volatile CompletableFuture<?> pending = CompletableFuture.completedFuture(null);
    private final Path root;
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    private final Set<String> active = new HashSet<>(); // cache keys in use, never evicted; guarded by itself
    private final Set<Process> running = ConcurrentHashMap.newKeySet();
    // shortcut: at most 3 downloads at once so command spam can't fork-bomb the server, make configurable if too low
    private final Semaphore slots = new Semaphore(3, true);
    // link lookups (a few seconds each) get their own limit: behind 3 long downloads they'd wait until songs count as stuck
    private final Semaphore lookups = new Semaphore(4, true);
    private volatile boolean closed;
    private Boolean available;
    private Boolean ffmpeg;
    private String version;

    public YtDlp(Options options) {
        this.options = options;
        this.root = options.cacheDir().toAbsolutePath().normalize();
    }

    public Path cacheRoot() {
        return root;
    }

    /** Swaps in the installed tools once resolved finishes. It must not complete exceptionally. */
    public void useTools(CompletableFuture<Options> resolved) {
        pending = resolved.thenAccept(o -> {
            synchronized (this) {
                options = o;
                available = null;
                ffmpeg = null;
            }
        });
    }

    private void awaitTools() throws IOException {
        try {
            pending.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Download interrupted");
        } catch (java.util.concurrent.ExecutionException e) {
            throw new IOException("Installing yt-dlp failed", e.getCause());
        }
    }

    /** Enabled in config and the executable runs. Checked once, then cached. While tools install, just the config. */
    public synchronized boolean isEnabled() {
        if (!pending.isDone()) return options.enabled();
        if (available == null) {
            available = false;
            if (options.enabled()) {
                try {
                    Result result = exec(List.of(options.path(), "--version"), PROBE_SECONDS);
                    // a timeout still means the process started, so the program exists: just a very slow launcher
                    available = result.exit() == 0 || result.timedOut();
                    version = result.timedOut() ? "unknown (slow to start)" : result.output().strip();
                } catch (IOException ignored) {
                    // missing or not executable
                }
            }
        }
        return available;
    }

    /** One line for the startup log. */
    public String status() {
        if (isEnabled()) return "Found yt-dlp " + version + ": YouTube is streamed with it, SoundCloud downloaded.";
        return (options.enabled() ? "yt-dlp was not found or does not run ('" + options.path() + "')" : "yt-dlp is disabled in config.yml")
                + ": YouTube and SoundCloud fall back to LavaPlayer, which often fails.";
    }

    private synchronized boolean hasFfmpeg() {
        if (ffmpeg == null) {
            try {
                ffmpeg = exec(List.of(options.ffmpegPath(), "-version"), 30).exit() == 0;
            } catch (IOException e) {
                ffmpeg = false;
            }
        }
        return ffmpeg;
    }

    public boolean shouldHandle(String query) {
        if (SEARCH.matcher(query).matches()) return true;
        URI uri = parse(query);
        if (uri == null) return false;
        for (String domain : DOMAINS) {
            if (isHost(uri, domain)) return true;
        }
        for (String domain : options.extraDomains().split("[,\\s]+")) {
            if (!domain.isEmpty() && isHost(uri, domain.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    private static URI parse(String query) {
        try {
            URI uri = new URI(query);
            boolean web = "http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme());
            return web && uri.getHost() != null ? uri : null;
        } catch (URISyntaxException e) {
            return null;
        }
    }

    private static boolean isHost(URI uri, String domain) {
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        return host.equals(domain) || host.endsWith("." + domain);
    }

    private static String normalize(String query) {
        Matcher search = SEARCH.matcher(query);
        if (!search.matches()) return query;
        // yt-dlp has no YouTube Music search prefix
        String prefix = search.group(1).equals("scsearch") ? "scsearch" : "ytsearch";
        return prefix + (search.group(2).isEmpty() ? "1" : search.group(2)) + ":" + search.group(3);
    }

    private static boolean isPlaylist(String target) {
        Matcher search = SEARCH.matcher(target);
        if (search.matches()) return !search.group(2).equals("1");
        URI uri = parse(target);
        String path = uri == null || uri.getPath() == null ? "" : uri.getPath();
        if (isHost(uri, "youtube.com")) return path.equals("/playlist") || path.startsWith("/browse/MPREb");
        return isHost(uri, "soundcloud.com") && path.contains("/sets/");
    }

    /**
     * Returns the downloaded audio files in playlist order, from the cache when possible. Blocks: never call this on
     * the server thread. Each file has its metadata next to it in a .info.json file.
     */
    public List<File> download(String query, int maxTracks) throws IOException {
        if (!shouldHandle(query)) throw new IllegalArgumentException("Not a yt-dlp query: " + query);
        String target = normalize(query);
        boolean playlist = isPlaylist(target);
        int limit = playlist ? Math.max(1, maxTracks) : 1;
        String key = hash(limit + " " + options.convertToMp3() + " " + target);
        awaitTools();

        synchronized (locks.computeIfAbsent(key, k -> new Object())) {
            synchronized (active) {
                active.add(key);
            }
            try {
                Path dir = root.resolve(key);
                Path complete = dir.resolve(".complete");
                if (Files.exists(complete) && !audioFiles(dir).isEmpty()) {
                    Files.setLastModifiedTime(dir, FileTime.fromMillis(System.currentTimeMillis()));
                    return audioFiles(dir);
                }
                delete(dir);
                boolean done = false;
                slots.acquireUninterruptibly();
                try {
                    fetch(dir, target, playlist, limit);
                    Files.createFile(complete);
                    done = true;
                } finally {
                    slots.release();
                    if (!done) delete(dir);
                }
                try {
                    evict();
                } catch (IOException | UncheckedIOException e) {
                    // the download succeeded: a cleanup problem must not fail it
                    Logger.getLogger("VoiceChatMedia").log(Level.WARNING, "Could not clean the yt-dlp cache", e);
                }
                return audioFiles(dir);
            } finally {
                synchronized (active) {
                    active.remove(key);
                }
            }
        }
    }

    /**
     * The direct URL of the video-only stream of one yt-dlp link (YouTube), at most maxHeight tall, preferring h264
     * because it's the cheapest to decode. Nothing is downloaded: ffmpeg streams from the URL, which only works from
     * this server's IP and expires after a few hours. Blocks: never call this on the server thread.
     */
    public String videoUrl(String url, int maxHeight) throws IOException {
        String line = lookUp(url, "--format", "bv*", "--format-sort", "vcodec:h264,res:" + maxHeight + ",fps",
                "--print", "%(available_at)s %(url)s")
                .lines().map(String::strip).filter(l -> l.contains(" https://"))
                .reduce((first, last) -> last).orElseThrow(() -> new IOException("No video stream"));
        String[] parts = line.split(" ", 2);
        waitUntil(parts[0]);
        return parts[1];
    }

    /**
     * YouTube now hands out links that only work from a moment later (yt-dlp prints it as available_at, epoch
     * seconds); fetching earlier gets HTTP 403. Waits until then.
     */
    private static void waitUntil(String availableAt) throws IOException {
        if (!availableAt.matches("\\d+(\\.\\d+)?")) return; // "NA": no wait needed
        long wait = (long) (Double.parseDouble(availableAt) * 1000) - System.currentTimeMillis();
        if (wait <= 0) return;
        try {
            Thread.sleep(Math.min(wait, 60_000));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while waiting for the stream");
        }
    }

    /** A direct audio stream: its container ("webm" or "m4a"), size in bytes (-1 if unknown) and URL. */
    public record AudioStream(String ext, long size, String url) {
    }

    /**
     * The direct URL of the best audio stream of one YouTube link, in a container lavaplayer streams itself (Opus in
     * WebM, else AAC in M4A). Like {@link #videoUrl} it works only from this server's IP and expires after hours,
     * so it is looked up when the track starts playing. Blocks: never call this on the server thread.
     */
    public AudioStream audioStream(String url) throws IOException {
        String output = lookUp(url, "--format", "bestaudio[ext=webm]/bestaudio[ext=m4a]", "--print", "%(available_at)s %(ext)s %(filesize)s %(url)s");
        for (String line : output.lines().toList().reversed()) {
            String[] parts = line.strip().split(" ", 4);
            if (parts.length == 4 && parts[3].startsWith("https://") && (parts[1].equals("webm") || parts[1].equals("m4a"))) {
                waitUntil(parts[0]);
                return new AudioStream(parts[1], parts[2].matches("\\d+") ? Long.parseLong(parts[2]) : -1, parts[3]);
            }
        }
        throw new IOException("No audio stream");
    }

    /** Runs yt-dlp on one link without downloading anything and returns what it printed. */
    private String lookUp(String url, String... args) throws IOException {
        if (url == null || parse(url) == null || !shouldHandle(url)) throw new IOException("not a yt-dlp link");
        awaitTools();
        List<String> command = new ArrayList<>(List.of(options.path(),
                "--ignore-config", "--no-warnings", "--no-playlist", "--match-filters", "!is_live"));
        command.addAll(List.of(args));
        addShared(command, url);
        lookups.acquireUninterruptibly();
        try {
            return runYtDlp(command, url, OUTPUT_TAIL);
        } finally {
            lookups.release();
        }
    }

    /** YouTube links and searches: streamed through lavaplayer instead of downloaded. SoundCloud and extra-domains still download. */
    public boolean canStream(String query) {
        Matcher search = SEARCH.matcher(query);
        if (search.matches()) return !search.group(1).equals("scsearch");
        URI uri = parse(query);
        return uri != null && (isHost(uri, "youtube.com") || isHost(uri, "youtu.be") || isHost(uri, "youtube-nocookie.com"));
    }

    /** Twitch links (channels, past broadcasts, clips): screens play these through {@link #twitchPipe}. */
    public static boolean isTwitch(String query) {
        URI uri = parse(query);
        return uri != null && isHost(uri, "twitch.tv");
    }

    /** What a Twitch link is: title, streamer, length (Long.MAX_VALUE when live) and its canonical link. */
    public record TwitchInfo(String title, String author, long durationMs, String url, boolean live) {
    }

    /** Looks up a Twitch link (fails for an offline channel). Blocks: never call this on the server thread. */
    public TwitchInfo twitchInfo(String url) throws IOException {
        if (!isTwitch(url)) throw new IllegalArgumentException("Not a Twitch link: " + url);
        awaitTools();
        List<String> command = new ArrayList<>(List.of(options.path(), "--ignore-config", "--no-warnings", "--no-playlist",
                "--print", "%(.{title,uploader,channel,duration,webpage_url,is_live})j"));
        addShared(command, url);
        String output;
        lookups.acquireUninterruptibly();
        try {
            output = runYtDlp(command, url, OUTPUT_TAIL);
        } finally {
            lookups.release();
        }
        String line = output.lines().filter(l -> l.startsWith("{")).reduce((a, b) -> b).orElseThrow(() -> new IOException("Nothing found"));
        com.google.gson.JsonObject json;
        try {
            json = com.google.gson.JsonParser.parseString(line).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("Unreadable yt-dlp output", e);
        }
        boolean live = json.has("is_live") && json.get("is_live").isJsonPrimitive() && json.get("is_live").getAsBoolean();
        boolean timed = !live && json.has("duration") && json.get("duration").isJsonPrimitive() && json.getAsJsonPrimitive("duration").isNumber();
        String author = text(json, "uploader") != null ? text(json, "uploader") : text(json, "channel");
        String link = text(json, "webpage_url");
        return new TwitchInfo(text(json, "title") != null ? text(json, "title") : url, author != null ? author : "Twitch",
                timed ? (long) (json.get("duration").getAsDouble() * 1000) : Long.MAX_VALUE,
                link != null && isTwitch(link) ? link : url, live);
    }

    /**
     * The HLS playlist (or, for a clip, MP4) link of a Twitch stream with sound and picture, at most maxHeight tall.
     * Only works from this server's IP and expires; ffmpeg reads it through {@code LocalStream}. Blocks.
     */
    public String twitchStreamUrl(String url, int maxHeight) throws IOException {
        if (!isTwitch(url)) throw new IllegalArgumentException("Not a Twitch link: " + url);
        awaitTools();
        List<String> command = new ArrayList<>(List.of(options.path(), "--ignore-config", "--no-warnings", "--no-playlist",
                "--format", "best[height<=" + maxHeight + "]/best", "--print", "urls"));
        addShared(command, url);
        String output;
        lookups.acquireUninterruptibly();
        try {
            output = runYtDlp(command, url, OUTPUT_TAIL);
        } finally {
            lookups.release();
        }
        return output.lines().map(String::strip).filter(l -> l.startsWith("https://"))
                .reduce((first, last) -> last).orElseThrow(() -> new IOException("No Twitch stream (offline?)"));
    }

    /** One video of a resolved query: what the queue shows, and the link to stream it from later. */
    public record Entry(String title, String author, long durationMs, String url) {
    }

    /** What a query resolved to. search: play the first; playlist: queue them all, named name. */
    public record Resolved(boolean search, boolean playlist, String name, List<Entry> entries) {
    }

    /**
     * Looks up the titles and links of a query (a video, a playlist or a search) without fetching any stream, so even a
     * long playlist resolves in a second or two. Blocks: never call this on the server thread.
     */
    public Resolved resolve(String query, int maxTracks) throws IOException {
        if (!canStream(query)) throw new IllegalArgumentException("Not a streamable query: " + query);
        String target = normalize(query);
        return list(target, SEARCH.matcher(target).matches(), isPlaylist(target), maxTracks);
    }

    /**
     * Videos related to a YouTube video, in YouTube's order: its auto-generated mix (the video itself usually comes
     * first). Blocks: never call this on the server thread.
     */
    public List<Entry> related(String url, int maxTracks) throws IOException {
        URI uri = parse(url);
        String id = null;
        if (uri != null && isHost(uri, "youtu.be") && uri.getPath() != null) id = uri.getPath().substring(1);
        if (uri != null && uri.getRawQuery() != null) {
            for (String pair : uri.getRawQuery().split("&")) if (pair.startsWith("v=")) id = pair.substring(2);
        }
        if (id == null || !id.matches("[A-Za-z0-9_-]{6,20}")) throw new IOException("not a YouTube video: " + url);
        return list("https://www.youtube.com/watch?v=" + id + "&list=RD" + id, false, true, maxTracks).entries();
    }

    private Resolved list(String target, boolean search, boolean playlist, int maxTracks) throws IOException {
        awaitTools();
        List<String> command = new ArrayList<>(List.of(options.path(),
                "--ignore-config", "--no-warnings", "--flat-playlist", "--match-filters", "!is_live",
                playlist ? "--yes-playlist" : "--no-playlist", "--playlist-end", String.valueOf(playlist ? Math.max(1, maxTracks) : 1),
                "--print", "%(.{id,title,uploader,channel,duration,webpage_url,url,playlist_title,live_status})j"));
        addShared(command, target);
        String output;
        lookups.acquireUninterruptibly();
        try {
            output = runYtDlp(command, target, 4 * 1024 * 1024);
        } finally {
            lookups.release();
        }
        List<Entry> entries = new ArrayList<>();
        String name = null;
        boolean skippedLive = false;
        for (String line : output.lines().filter(l -> l.startsWith("{")).toList()) {
            com.google.gson.JsonObject json;
            try {
                json = com.google.gson.JsonParser.parseString(line).getAsJsonObject();
            } catch (RuntimeException e) {
                continue;
            }
            // YouTube live streams are turned off (see ModUtils.isYoutubeLive); flat search results carry live_status, not is_live
            String live = text(json, "live_status");
            if ("is_live".equals(live) || "is_upcoming".equals(live)) {
                skippedLive = true;
                continue;
            }
            String link = text(json, "webpage_url");
            if (link == null || !link.startsWith("https://")) link = text(json, "url");
            if ((link == null || !link.startsWith("https://")) && text(json, "id") != null) link = "https://www.youtube.com/watch?v=" + text(json, "id");
            // only links the plugin would accept from a player anyway
            if (link == null || parse(link) == null || !canStream(link)) continue;
            String author = text(json, "uploader") != null ? text(json, "uploader") : text(json, "channel");
            boolean timed = json.has("duration") && json.get("duration").isJsonPrimitive() && json.getAsJsonPrimitive("duration").isNumber();
            entries.add(new Entry(text(json, "title") != null ? text(json, "title") : link, author != null ? author : "Unknown artist",
                    timed ? (long) (json.get("duration").getAsDouble() * 1000) : Long.MAX_VALUE, link));
            if (name == null) name = text(json, "playlist_title");
        }
        if (entries.isEmpty() && (skippedLive || !search && !playlist && output.isBlank())) {
            // a single live video prints nothing at all: --match-filters !is_live drops it
            throw new IOException("YouTube live streams are turned off on this server");
        }
        return new Resolved(search, playlist, name != null ? name : "playlist", entries);
    }

    private static String text(com.google.gson.JsonObject json, String key) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : null;
    }

    /** What to tell a player about a failure: yt-dlp's last ERROR line, or the first line of our own message. */
    public static String reason(Exception e) {
        // these messages are server paths or internal details
        if (e instanceof java.nio.file.FileSystemException || !(e instanceof IOException)) return "internal error, check server logs";
        String message = String.valueOf(e.getMessage());
        String line = message.lines().filter(l -> l.startsWith("ERROR:")).reduce((a, b) -> b)
                .orElseGet(() -> message.lines().findFirst().orElse("unknown error"));
        return line.length() > 200 ? line.substring(0, 197) + "..." : line;
    }

    /** The ffmpeg command or path yt-dlp uses, for decoding video. */
    /** The ffmpeg screens run, the same one yt-dlp uses. Waits, like every lookup, while tools install or reload. */
    public String ffmpegPath() throws IOException {
        awaitTools();
        return options.ffmpegPath();
    }

    private void fetch(Path dir, String target, boolean playlist, int limit) throws IOException {
        // SoundCloud only has AAC, which lavaplayer can't play: convert right away instead of downloading twice
        URI uri = parse(target);
        boolean soundCloud = target.startsWith("scsearch") || (uri != null && isHost(uri, "soundcloud.com"));
        boolean convert = options.convertToMp3() || (soundCloud && hasFfmpeg());
        if (convert && !hasFfmpeg()) throw new IOException(NO_FFMPEG);

        run(dir, target, playlist, limit, convert);
        if (!convert && audioFiles(dir).stream().anyMatch(f -> f.getName().endsWith(".m4a") || f.getName().endsWith(".mp4"))) {
            if (!hasFfmpeg()) throw new IOException(NO_FFMPEG);
            delete(dir);
            run(dir, target, playlist, limit, true);
        }
        if (audioFiles(dir).isEmpty()) {
            throw new IOException("Nothing to download (no results, or it is a live stream, which yt-dlp playback does not support)");
        }
    }

    private void run(Path dir, String target, boolean playlist, int limit, boolean convert) throws IOException {
        Files.createDirectories(dir);
        List<String> command = new ArrayList<>(List.of(options.path(),
                "--ignore-config", "--no-warnings", "--no-progress", "--no-simulate", "--print", "after_move:filepath",
                "--retries", "3", "--fragment-retries", "3", "--concurrent-fragments", "4",
                "--match-filters", "!is_live", // a live stream would download until the timeout
                playlist ? "--yes-playlist" : "--no-playlist",
                "--playlist-end", String.valueOf(limit), // also stops channel/user URLs from downloading everything
                // ASCII names: titles come from the info json, so a non-UTF-8 server locale can't break file paths
                "--restrict-filenames", "--write-info-json", "--no-write-playlist-metafiles",
                "--paths", dir.toString(),
                "--output", playlist ? "%(playlist_index)05d-%(id)s.%(ext)s" : "%(id)s.%(ext)s",
                "--format", FORMAT));
        if (convert) command.addAll(List.of("-x", "--audio-format", "mp3", "--audio-quality", "0"));
        addShared(command, target);
        runYtDlp(command, target, OUTPUT_TAIL);
    }

    /** Flags every yt-dlp run shares: extractor limits, cookies, ffmpeg and deno, extra-args. */
    private void addShared(List<String> command, String target) {
        // the generic extractor fetches any URL it is redirected to; only short links need it
        URI uri = parse(target);
        if (options.extraDomains().isBlank() && !(uri != null && isHost(uri, "soundcloud.app.goo.gl"))) {
            command.addAll(List.of("--use-extractors", "default,-generic"));
        }
        if (!options.cookiesFile().isBlank()) command.addAll(List.of("--cookies", options.cookiesFile()));
        if (options.ffmpegPath().contains("/") || options.ffmpegPath().contains(File.separator)) {
            command.addAll(List.of("--ffmpeg-location", options.ffmpegPath()));
        }
        if (!options.denoPath().isBlank()) command.addAll(List.of("--js-runtimes", "deno:" + options.denoPath()));
        if (!options.extraArgs().isBlank()) command.addAll(List.of(options.extraArgs().strip().split("\\s+")));
    }

    /** Runs yt-dlp with the target last, behind "--", and returns its output. */
    private String runYtDlp(List<String> command, String target, int maxOutput) throws IOException {
        command.add("--"); // the query is user input, it must never be read as an option
        command.add(target);

        Result result = exec(command, options.timeoutSeconds(), maxOutput);
        if (result.timedOut()) {
            throw new IOException("yt-dlp timed out after " + options.timeoutSeconds() + " seconds\n" + result.output());
        }
        if (result.exit() != 0) throw new IOException("yt-dlp exited with code " + result.exit() + "\n" + result.output());
        return result.output();
    }

    private record Result(int exit, String output, boolean timedOut) {
    }

    private Result exec(List<String> command, long timeoutSeconds) throws IOException {
        return exec(command, timeoutSeconds, OUTPUT_TAIL);
    }

    /** @param maxOutput how much of the end of the output to keep */
    private Result exec(List<String> command, long timeoutSeconds, int maxOutput) throws IOException {
        // output goes to a file: reading a pipe could block past the timeout
        Path log = Files.createTempFile("ytdlp", ".log");
        try {
            if (closed) throw new IOException("Plugin is shutting down");
            ProcessBuilder builder = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile());
            // the standalone yt-dlp unpacks itself into TMPDIR, and hosted panels often mount /tmp noexec
            Path tmp = Files.createDirectories(root.resolve(".tmp"));
            builder.environment().put("TMPDIR", tmp.toString());
            Process process = builder.start();
            running.add(process);
            try {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    kill(process);
                    return new Result(-1, tail(log, maxOutput), true);
                }
            } catch (InterruptedException e) {
                kill(process);
                Thread.currentThread().interrupt();
                throw new IOException("Download interrupted");
            } finally {
                running.remove(process);
            }
            return new Result(process.exitValue(), tail(log, maxOutput), false);
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static final int OUTPUT_TAIL = 4000;

    private static String tail(Path log, int max) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(log.toFile(), "r")) {
            byte[] bytes = new byte[(int) Math.min(file.length(), max)];
            file.seek(file.length() - bytes.length);
            file.readFully(bytes);
            return ANSI.matcher(new String(bytes, StandardCharsets.UTF_8)).replaceAll("");
        }
    }

    private static void kill(Process process) {
        process.descendants().forEach(ProcessHandle::destroyForcibly); // ffmpeg would outlive yt-dlp
        process.destroyForcibly();
    }

    /** Kills running downloads. */
    public void shutdown() {
        closed = true;
        running.forEach(YtDlp::kill);
    }

    private static List<File> audioFiles(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> files = Files.list(dir)) {
            return files.map(Path::toFile)
                    .filter(f -> f.isFile() && !f.getName().equals(".complete") && !f.getName().endsWith(".info.json")
                            && !f.getName().endsWith(".part") && !f.getName().endsWith(".ytdl"))
                    .sorted(Comparator.comparing(File::getName))
                    .toList();
        }
    }

    /** Applies max-cache-mb at startup, so lowering it takes effect even before the next download. */
    public void evictNow() {
        try {
            evict();
        } catch (IOException | UncheckedIOException e) {
            Logger.getLogger("VoiceChatMedia").log(Level.WARNING, "Could not clean the yt-dlp cache", e);
        }
    }

    // shortcut: a file still waiting in a queue can be evicted (that song is then skipped), raise max-cache-mb if seen
    private void evict() throws IOException {
        if (!Files.isDirectory(root)) return;
        synchronized (active) {
            List<Path> dirs;
            try (Stream<Path> entries = Files.list(root)) {
                // only directories this class named: a cache-dir pointing somewhere unexpected must not lose data
                dirs = new ArrayList<>(entries.filter(p -> Files.isDirectory(p) && p.getFileName().toString().matches("[0-9a-f]{32}")).toList());
            }
            long total = 0;
            for (Path dir : dirs) total += size(dir);
            dirs.sort(Comparator.comparingLong(p -> p.toFile().lastModified()));
            for (Path dir : dirs) {
                if (total <= options.maxCacheMb() * 1024 * 1024) break;
                if (active.contains(dir.getFileName().toString())) continue;
                total -= size(dir);
                delete(dir);
            }
        }
    }

    private static long size(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return files.mapToLong(p -> p.toFile().isFile() ? p.toFile().length() : 0).sum();
        }
    }

    private static void delete(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 16);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
