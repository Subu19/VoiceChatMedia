package dev.klash.simpleVoiceChatMusic.audio;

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
                          String extraArgs) {
    }

    private static final String FORMAT = "bestaudio[ext=webm]/bestaudio[ext=mp3]/bestaudio[ext=ogg]/bestaudio[ext=flac]/bestaudio";
    // only used for the version check: the standalone macOS build can take a minute to start, so a timeout means "slow", not "missing"
    private static final long PROBE_SECONDS = 20;
    private static final String NO_FFMPEG = "This song needs converting and ffmpeg was not found. Ask an admin to install ffmpeg (ytdlp.ffmpeg-path).";
    private static final Pattern SEARCH = Pattern.compile("(?s)(ytsearch|ytmsearch|scsearch)(\\d*):(.*)");
    private static final Pattern ANSI = Pattern.compile("\u001B\\[[0-9;?]*[A-Za-z]");
    private static final List<String> DOMAINS = List.of("youtube.com", "youtu.be", "youtube-nocookie.com", "soundcloud.com", "soundcloud.app.goo.gl");

    private final Options options;
    private final Path root;
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    private final Set<String> active = new HashSet<>(); // cache keys in use, never evicted; guarded by itself
    private final Set<Process> running = ConcurrentHashMap.newKeySet();
    // shortcut: at most 3 downloads at once so command spam can't fork-bomb the server, make configurable if too low
    private final Semaphore slots = new Semaphore(3, true);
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

    /** Enabled in config and the executable runs. Checked once, then cached. */
    public synchronized boolean isEnabled() {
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
        if (isEnabled()) return "Found yt-dlp " + version + ": YouTube and SoundCloud are downloaded with it.";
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
                    Logger.getLogger("SimpleVoiceChatMusic").log(Level.WARNING, "Could not clean the yt-dlp cache", e);
                }
                return audioFiles(dir);
            } finally {
                synchronized (active) {
                    active.remove(key);
                }
            }
        }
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
                "--format", FORMAT,
                "--match-filters", "!is_live", // a live stream would download until the timeout
                playlist ? "--yes-playlist" : "--no-playlist",
                "--playlist-end", String.valueOf(limit), // also stops channel/user URLs from downloading everything
                // ASCII names: titles come from the info json, so a non-UTF-8 server locale can't break file paths
                "--restrict-filenames", "--write-info-json", "--no-write-playlist-metafiles",
                "--paths", dir.toString(),
                "--output", playlist ? "%(playlist_index)05d-%(id)s.%(ext)s" : "%(id)s.%(ext)s"));
        // the generic extractor fetches any URL it is redirected to; only short links need it
        URI uri = parse(target);
        if (options.extraDomains().isBlank() && !(uri != null && isHost(uri, "soundcloud.app.goo.gl"))) {
            command.addAll(List.of("--use-extractors", "default,-generic"));
        }
        if (!options.cookiesFile().isBlank()) command.addAll(List.of("--cookies", options.cookiesFile()));
        if (options.ffmpegPath().contains("/") || options.ffmpegPath().contains(File.separator)) {
            command.addAll(List.of("--ffmpeg-location", options.ffmpegPath()));
        }
        if (convert) command.addAll(List.of("-x", "--audio-format", "mp3", "--audio-quality", "0"));
        if (!options.extraArgs().isBlank()) command.addAll(List.of(options.extraArgs().strip().split("\\s+")));
        command.add("--"); // the query is user input, it must never be read as an option
        command.add(target);

        Result result = exec(command, options.timeoutSeconds());
        if (result.timedOut()) {
            throw new IOException("yt-dlp timed out after " + options.timeoutSeconds() + " seconds\n" + result.output());
        }
        if (result.exit() != 0) throw new IOException("yt-dlp exited with code " + result.exit() + "\n" + result.output());
    }

    private record Result(int exit, String output, boolean timedOut) {
    }

    private Result exec(List<String> command, long timeoutSeconds) throws IOException {
        // output goes to a file: reading a pipe could block past the timeout
        Path log = Files.createTempFile("ytdlp", ".log");
        try {
            if (closed) throw new IOException("Plugin is shutting down");
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            running.add(process);
            try {
                if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                    kill(process);
                    return new Result(-1, tail(log), true);
                }
            } catch (InterruptedException e) {
                kill(process);
                Thread.currentThread().interrupt();
                throw new IOException("Download interrupted");
            } finally {
                running.remove(process);
            }
            return new Result(process.exitValue(), tail(log), false);
        } finally {
            Files.deleteIfExists(log);
        }
    }

    private static String tail(Path log) throws IOException {
        try (RandomAccessFile file = new RandomAccessFile(log.toFile(), "r")) {
            byte[] bytes = new byte[(int) Math.min(file.length(), 4000)];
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
            Logger.getLogger("SimpleVoiceChatMusic").log(Level.WARNING, "Could not clean the yt-dlp cache", e);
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
