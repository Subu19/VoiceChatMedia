package io.github.subu19.voicechatmedia.audio;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads yt-dlp, ffmpeg and deno into a bin directory, checked with SHA-256, so the server needs nothing installed.
 * No Bukkit here. Every method blocks: call it off the server thread.
 */
public class ToolInstaller {

    public enum Tool { YTDLP, FFMPEG, DENO }

    public record Platform(String os, String arch, boolean musl) {
        public static Platform current() {
            String name = System.getProperty("os.name").toLowerCase(Locale.ROOT);
            String os = name.startsWith("linux") ? "linux" : name.startsWith("mac") ? "mac" : name.startsWith("windows") ? "windows" : name;
            String arch = switch (System.getProperty("os.arch").toLowerCase(Locale.ROOT)) {
                case "amd64", "x86_64" -> "x86_64";
                case "aarch64", "arm64" -> "aarch64";
                default -> System.getProperty("os.arch");
            };
            boolean musl = false;
            if (os.equals("linux")) {
                try (Stream<Path> lib = Files.list(Path.of("/lib"))) {
                    musl = lib.anyMatch(p -> p.getFileName().toString().startsWith("ld-musl-"));
                } catch (IOException ignored) {
                    // no /lib: assume glibc
                }
            }
            return new Platform(os, arch, musl);
        }

        String exe(String name) {
            return os.equals("windows") ? name + ".exe" : name;
        }
    }

    // ffmpeg-static's builds: one gzipped program each, statically linked on Linux (so they run on any distro, Alpine
    // too). Not bytedeco's jars: their libavdevice needs X11/ALSA/PulseAudio libraries servers don't have.
    // Version and hashes pinned (GitHub's asset digests, 2026-12-11).
    static final String FFMPEG_VERSION = "b6.1.1";
    private static final Map<String, String> FFMPEG_SHA256 = Map.of(
            "ffmpeg-darwin-arm64.gz", "8923876afa8db5585022d7860ec7e589af192f441c56793971276d450ed3bbfa",
            "ffmpeg-darwin-x64.gz", "929b375c1182d956c51f7ac25e0b2b0411fb01f6f407aa15c9758efeb4242106",
            "ffmpeg-linux-arm64.gz", "754a678672298bc68156adff58aa7385a592c2b30b1d0ae8750c45c915c4bac0",
            "ffmpeg-linux-x64.gz", "bfe8a8fc511530457b528c48d77b5737527b504a3797a9bc4866aeca69c2dffa",
            "ffmpeg-win32-x64.gz", "8883a3dffbd0a16cf4ef95206ea05283f78908dbfb118f73c83f4951dcc06d77",
            "ffprobe-darwin-arm64.gz", "d986a8ec7b030899fe66a8a288ed809a3543338705a3ce178cfb85869c5d80be",
            "ffprobe-darwin-x64.gz", "d4da574d6e2e197bd259b47d69cf262df9e312af24ad960444f6d806d3d4c186",
            "ffprobe-linux-arm64.gz", "2ab6aba60ee84412dff9188720703376cb4e7aaf7e0b5e43aa8249f2acae5bf8",
            "ffprobe-linux-x64.gz", "25d9b6ccb05e3d9de9e04e31e2506d8dd7f9f0418981965ac6df12e8d3afd067",
            "ffprobe-win32-x64.gz", "f309e6223ad89d2fe54bccd420a7709b66fd27540674e92309578ed491a43c8d");
    private static final long UPDATE_AFTER_MS = TimeUnit.HOURS.toMillis(24);

    private static final Logger LOG = Logger.getLogger("VoiceChatMedia");
    private final Path bin;
    private final Platform platform;
    // NORMAL never follows an https -> http redirect
    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20)).build();

    public ToolInstaller(Path bin, Platform platform) {
        this.bin = bin.toAbsolutePath().normalize();
        this.platform = platform;
    }

    /** The bin directory, also used as yt-dlp's TMPDIR (hosted panels often mount /tmp noexec). */
    public Path bin() {
        return bin;
    }

    /**
     * The path of a working managed copy of the tool, downloaded if missing, or null when there is no build for this
     * platform, the download fails, or the file can't run here. The caller then falls back to PATH.
     */
    public Path ensure(Tool tool) {
        String asset = asset(tool, platform);
        if (asset == null) {
            LOG.warning("No " + name(tool) + " download for " + platform + ". Using the one on PATH, if any.");
            return null;
        }
        Path exe = switch (tool) {
            case YTDLP -> bin.resolve(platform.exe("yt-dlp"));
            case DENO -> bin.resolve(platform.exe("deno"));
            case FFMPEG -> bin.resolve("ffmpeg-" + FFMPEG_VERSION).resolve(platform.exe("ffmpeg"));
        };
        try {
            Files.createDirectories(bin);
            if (!Files.exists(exe)) {
                LOG.info("Downloading " + name(tool) + " (" + asset + ")...");
                install(tool, asset, exe);
            }
            if (!runs(exe, tool == Tool.FFMPEG ? "-version" : "--version")) return null;
            if (tool == Tool.YTDLP && System.currentTimeMillis() - Files.getLastModifiedTime(exe).toMillis() > UPDATE_AFTER_MS) {
                update(exe);
            }
            return exe;
        } catch (IOException e) {
            LOG.log(Level.WARNING, "Could not install " + name(tool) + " into " + bin + ", using the one on PATH, if any: " + e.getMessage());
            return null;
        }
    }

    private static String name(Tool tool) {
        return tool.name().equals("YTDLP") ? "yt-dlp" : tool.name().toLowerCase(Locale.ROOT);
    }

    /** Release asset for the platform, or null if there is none. Public for SourceCheck. */
    public static String asset(Tool tool, Platform p) {
        boolean x64 = p.arch().equals("x86_64"), arm = p.arch().equals("aarch64");
        if (!x64 && !arm) return null;
        return switch (tool) {
            case YTDLP -> switch (p.os()) {
                case "linux" -> p.musl() ? (x64 ? "yt-dlp_musllinux" : "yt-dlp_musllinux_aarch64") : (x64 ? "yt-dlp_linux" : "yt-dlp_linux_aarch64");
                case "mac" -> "yt-dlp_macos";
                case "windows" -> x64 ? "yt-dlp.exe" : "yt-dlp_arm64.exe";
                default -> null;
            };
            case DENO -> {
                String triple = switch (p.os()) {
                    case "linux" -> p.musl() ? null : "unknown-linux-gnu";
                    case "mac" -> "apple-darwin";
                    case "windows" -> "pc-windows-msvc";
                    default -> null;
                };
                yield triple == null ? null : "deno-" + p.arch() + "-" + triple + ".zip";
            }
            case FFMPEG -> {
                String os = switch (p.os()) {
                    case "linux" -> "linux"; // static: musl is fine
                    case "mac" -> "darwin";
                    case "windows" -> x64 ? "win32" : null;
                    default -> null;
                };
                yield os == null ? null : "ffmpeg-" + os + "-" + (x64 ? "x64" : "arm64") + ".gz";
            }
        };
    }

    private void install(Tool tool, String asset, Path exe) throws IOException {
        switch (tool) {
            case YTDLP -> {
                String base = "https://github.com/yt-dlp/yt-dlp/releases/latest/download/";
                Path part = download(URI.create(base + asset), sha256Line(fetch(URI.create(base + "SHA2-256SUMS")), asset));
                Files.move(part, exe, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                exe.toFile().setExecutable(true);
            }
            case DENO -> {
                String url = "https://github.com/denoland/deno/releases/latest/download/" + asset;
                Path zip = download(URI.create(url), sha256Line(fetch(URI.create(url + ".sha256sum")), asset));
                extract(zip, "", exe.getParent(), List.of(exe.getFileName().toString()));
            }
            case FFMPEG -> {
                // ffprobe first: yt-dlp wants it next to ffmpeg, and an existing ffmpeg means both are done
                String base = "https://github.com/eugeneware/ffmpeg-static/releases/download/" + FFMPEG_VERSION + "/";
                String probe = asset.replaceFirst("^ffmpeg-", "ffprobe-");
                gunzip(download(URI.create(base + probe), FFMPEG_SHA256.get(probe)), exe.resolveSibling(platform.exe("ffprobe")));
                gunzip(download(URI.create(base + asset), FFMPEG_SHA256.get(asset)), exe);
                deleteOtherFfmpegVersions(exe.getParent());
            }
        }
    }

    private String fetch(URI uri) throws IOException {
        try {
            HttpResponse<String> response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(60)).build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode() + " for " + uri);
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** The hash for file in a "hash  name" checksum list. */
    public static String sha256Line(String sums, String file) throws IOException {
        for (String line : sums.split("\n")) {
            String[] parts = line.strip().split("\\s+\\*?", 2);
            if (parts.length == 2 && parts[1].equals(file)) return parts[0].toLowerCase(Locale.ROOT);
        }
        throw new IOException("No checksum listed for " + file);
    }

    /** Downloads to bin/<name>.part and returns it only if its SHA-256 matches; deletes it otherwise. */
    private Path download(URI uri, String sha256) throws IOException {
        Path part = bin.resolve(Path.of(uri.getPath()).getFileName() + ".part");
        try {
            HttpResponse<Path> response = http.send(HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(10)).build(),
                    HttpResponse.BodyHandlers.ofFile(part));
            if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode() + " for " + uri);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            Files.deleteIfExists(part);
            throw new IOException("interrupted");
        } catch (IOException e) {
            Files.deleteIfExists(part);
            throw e;
        }
        verify(part, sha256);
        return part;
    }

    /** Throws, and deletes the file, unless its SHA-256 is the expected one. Public for SourceCheck. */
    public static void verify(Path file, String sha256) throws IOException {
        try (InputStream in = new DigestInputStream(Files.newInputStream(file), MessageDigest.getInstance("SHA-256"))) {
            in.transferTo(java.io.OutputStream.nullOutputStream());
            String actual = HexFormat.of().formatHex(((DigestInputStream) in).getMessageDigest().digest());
            if (!actual.equalsIgnoreCase(sha256)) {
                throw new IOException("Checksum mismatch for " + file.getFileName() + ": expected " + sha256 + ", got " + actual);
            }
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        } catch (IOException e) {
            Files.deleteIfExists(file);
            throw e;
        }
    }

    /**
     * Extracts the files directly under prefix (only those named in names, if given) into a temp folder, marks them
     * executable, then moves them into target. Entry paths are reduced to their file name, so nothing lands outside.
     */
    private static void extract(Path zip, String prefix, Path target, List<String> names) throws IOException {
        // inside target, so the final move never crosses disks (bin/ may be a mount of its own)
        Path tmp = target.resolve(".tmp-" + System.nanoTime());
        Files.createDirectories(tmp);
        try {
            try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
                for (ZipEntry entry; (entry = in.getNextEntry()) != null; ) {
                    String path = entry.getName();
                    if (entry.isDirectory() || !path.startsWith(prefix) || path.substring(prefix.length()).contains("/")) continue;
                    String file = path.substring(prefix.length());
                    if (file.isEmpty() || (names != null && !names.contains(file))) continue;
                    Path out = tmp.resolve(Path.of(file).getFileName().toString());
                    Files.copy(in, out);
                    out.toFile().setExecutable(true);
                }
            }
            Files.createDirectories(target);
            try (Stream<Path> files = Files.list(tmp)) {
                for (Path file : files.toList()) {
                    Files.move(file, target.resolve(file.getFileName()), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                }
            }
        } finally {
            deleteTree(tmp);
            Files.deleteIfExists(zip);
        }
    }

    /** Unpacks a verified .gz into an executable file, atomically, then deletes the .gz. */
    private static void gunzip(Path gz, Path exe) throws IOException {
        Path tmp = exe.resolveSibling(exe.getFileName() + ".tmp");
        try {
            Files.createDirectories(exe.getParent());
            try (InputStream in = new java.util.zip.GZIPInputStream(Files.newInputStream(gz))) {
                Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
            }
            tmp.toFile().setExecutable(true);
            Files.move(tmp, exe, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(tmp);
            Files.deleteIfExists(gz);
        }
    }

    private void deleteOtherFfmpegVersions(Path keep) throws IOException {
        try (Stream<Path> dirs = Files.list(bin)) {
            for (Path dir : dirs.filter(p -> Files.isDirectory(p) && p.getFileName().toString().startsWith("ffmpeg-") && !p.equals(keep)).toList()) {
                deleteTree(dir);
            }
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> files = Files.walk(dir)) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
        }
    }

    /** True if the program starts and exits 0 (a slow start counts). False, with one clear log line, otherwise. */
    private boolean runs(Path exe, String versionArg) {
        try {
            Process process = new ProcessBuilder(exe.toString(), versionArg).redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(60, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return true;
            }
            if (process.exitValue() == 0) return true;
            LOG.warning(exe + " exits with code " + process.exitValue() + " (too old a system library?). Using the one on PATH, if any.");
        } catch (IOException e) {
            LOG.warning("Cannot run " + exe + " (" + e.getMessage() + "). If the server's data folder does not allow"
                    + " programs to run (noexec), install the tool yourself and set its path in config.yml.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    /** yt-dlp breaks when YouTube changes, so the managed copy updates itself once a day (at startup). */
    private void update(Path exe) throws IOException {
        try {
            Process process = new ProcessBuilder(exe.toString(), "--update-to", "stable").redirectErrorStream(true)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(5, TimeUnit.MINUTES)) process.destroyForcibly();
            else if (process.exitValue() != 0) LOG.warning("yt-dlp --update-to stable failed with code " + process.exitValue());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        exe.toFile().setLastModified(System.currentTimeMillis());
    }
}
