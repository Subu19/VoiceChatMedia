package io.github.subu19.voicechatmedia.audio;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import de.maxhenkel.voicechat.api.Group;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import dev.lavalink.youtube.YoutubeAudioSourceManager;
import dev.lavalink.youtube.clients.AndroidVr;
import dev.lavalink.youtube.clients.Music;
import dev.lavalink.youtube.clients.Tv;
import dev.lavalink.youtube.clients.Web;
import dev.lavalink.youtube.clients.WebEmbedded;
import dev.lavalink.youtube.clients.skeleton.Client;
import org.bukkit.Server;
import org.bukkit.configuration.file.FileConfiguration;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MusicManager {
    public AudioPlayerManager playerManager;
    public final YtDlp ytDlp;
    // touched from the main thread and each group's executor thread
    private final ConcurrentHashMap<UUID, GroupManager> groups = new ConcurrentHashMap<>();

    public MusicManager() {
        VoiceChatMedia.LOGGER.info("Loading sources...");
        FileConfiguration config = VoiceChatMedia.get().getConfig();
        Path dataFolder = VoiceChatMedia.get().getDataFolder().toPath();
        YtDlp.Options options = ytDlpOptions(config, dataFolder);
        this.ytDlp = new YtDlp(options);
        installTools(config, dataFolder, options);
        ytDlp.evictNow();
        this.playerManager = createPlayerManager(
                config.getBoolean("allow-direct-urls", true),
                config.getBoolean("youtube.oauth", false) ? config.getString("youtube.oauth-refresh-token", "") : null,
                ytDlp.cacheRoot(), ytDlp);
        VoiceChatMedia.LOGGER.info("Loaded all sources!");
    }

    private static YtDlp.Options ytDlpOptions(FileConfiguration config, Path dataFolder) {
        String cookies = config.getString("ytdlp.cookies-file", "");
        return new YtDlp.Options(
                config.getBoolean("ytdlp.enabled", true),
                config.getString("ytdlp.path", "yt-dlp"),
                dataFolder.resolve(config.getString("ytdlp.cache-dir", "cache")),
                config.getLong("ytdlp.max-cache-mb", 2048),
                cookies.isBlank() ? "" : dataFolder.resolve(cookies).toAbsolutePath().toString(),
                config.getLong("ytdlp.timeout-seconds", 600),
                config.getBoolean("ytdlp.convert-to-mp3", false),
                config.getString("ytdlp.ffmpeg-path", "ffmpeg"),
                config.getString("ytdlp.extra-domains", ""),
                config.getString("ytdlp.extra-args", ""), "");
    }

    /**
     * Downloads yt-dlp, ffmpeg and deno into bin/ on a background thread (auto-install), so the server starts at once.
     * A path the user changed from its default always wins over the managed copy.
     */
    private void installTools(FileConfiguration config, Path dataFolder, YtDlp.Options options) {
        boolean auto = config.getBoolean("auto-install", true) && options.enabled();
        CompletableFuture<YtDlp.Options> resolved = CompletableFuture.supplyAsync(() -> {
            if (!auto) return options;
            ToolInstaller installer = new ToolInstaller(dataFolder.resolve("bin"), ToolInstaller.Platform.current());
            String path = options.path();
            String ffmpeg = options.ffmpegPath();
            if (path.equals("yt-dlp")) path = orDefault(installer.ensure(ToolInstaller.Tool.YTDLP), path);
            if (ffmpeg.equals("ffmpeg")) ffmpeg = orDefault(installer.ensure(ToolInstaller.Tool.FFMPEG), ffmpeg);
            return options.withTools(path, ffmpeg, orDefault(installer.ensure(ToolInstaller.Tool.DENO), ""));
        }, runnable -> {
            Thread thread = new Thread(runnable, "VoiceChatMediaToolInstaller");
            thread.setDaemon(true);
            thread.start();
        }).exceptionally(e -> {
            VoiceChatMedia.LOGGER.log(Level.WARNING, "Installing tools failed, using config.yml paths", e);
            return options;
        });
        ytDlp.useTools(resolved);
        resolved.thenRun(() -> VoiceChatMedia.LOGGER.log(ytDlp.isEnabled() ? Level.INFO : Level.WARNING, ytDlp.status()));
    }

    /**
     * /vcm reload: config.yml's yt-dlp settings again (enabled, the yt-dlp and ffmpeg paths, cookies, timeouts, extra
     * args and domains), with the tool check and auto-install redone. Lookups already running finish with the old ones.
     * The cache folder, allow-direct-urls and YouTube sign-in are built into the sources at startup: those need a restart.
     */
    public void reloadTools() {
        FileConfiguration config = VoiceChatMedia.get().getConfig();
        Path dataFolder = VoiceChatMedia.get().getDataFolder().toPath();
        installTools(config, dataFolder, ytDlpOptions(config, dataFolder));
    }

    private static String orDefault(Path path, String fallback) {
        return path == null ? fallback : path.toString();
    }

    /**
     * All lavaplayer setup lives here (no Bukkit), so SourceCheck can test the exact same sources outside Minecraft.
     * @param youtubeOauthToken null = no YouTube sign-in; blank = start YouTube's device-login flow (instructions and the
     *                          resulting refresh token are printed to the log); otherwise a saved refresh token.
     * @param cacheDir the yt-dlp cache, the only place local files may be played from.
     * @param ytDlp streams "ytdlp:" queries (YouTube); null = no streaming source
     */
    public static AudioPlayerManager createPlayerManager(boolean allowDirectUrls, String youtubeOauthToken, Path cacheDir, YtDlp ytDlp) {
        AudioPlayerManager manager = new DefaultAudioPlayerManager();
        // first: it only takes "ytdlp:" queries, which no other source understands
        if (ytDlp != null) manager.registerSourceManager(new YtDlpSourceManager(ytDlp));
        // a streamed track asks yt-dlp for its link before the first frame (seconds when YouTube wants a JS check):
        // lavaplayer's default 10 s would call that "stuck" and TrackScheduler would skip the song
        manager.setTrackStuckThreshold(30_000);

        // allow hotswapping EQ levels
        manager.getConfiguration().setFilterHotSwapEnabled(true);

        // Sources are tried in registration order: youtube-source must come before the HTTP source,
        // or the HTTP source claims YouTube links and fails with "Unknown file format".
        YoutubeAudioSourceManager youtube;
        if (youtubeOauthToken == null) {
            youtube = new YoutubeAudioSourceManager();
        } else {
            // Of the default clients none uses the OAuth token, so add TV, the client that plays signed-in.
            youtube = new YoutubeAudioSourceManager(true, new Client[]{new Music(), new Tv(), new AndroidVr(), new Web(), new WebEmbedded()});
            try {
                youtube.useOauth2(youtubeOauthToken.isBlank() ? null : youtubeOauthToken, false);
            } catch (RuntimeException e) {
                Logger.getLogger("VoiceChatMedia").log(Level.SEVERE,
                        "YouTube sign-in failed (bad or expired youtube.oauth-refresh-token?), continuing without it", e);
                youtube = new YoutubeAudioSourceManager(); // the failed one would keep retrying the token
            }
        }
        manager.registerSourceManager(youtube);

        // lavaplayer's built-in YouTube source is deprecated; youtube-source (above) replaces it.
        // Without the HTTP source, players can't make the server fetch arbitrary (e.g. internal) URLs.
        AudioSourceManagers.registerRemoteSources(manager, allowDirectUrls
                ? new Class[]{com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager.class}
                : new Class[]{com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager.class, HttpAudioSourceManager.class});
        // instead of AudioSourceManagers.registerLocalSource, which would open any path a player types
        manager.registerSourceManager(new CacheAudioSourceManager(cacheDir));
        return manager;
    }

    public static MusicManager getInstance() {
        return Holder.INSTANCE;
    }

    // lazy so that calling createPlayerManager() doesn't construct the Bukkit-dependent singleton
    private static class Holder {
        static final MusicManager INSTANCE = new MusicManager();
    }

    /** Key for the server-wide broadcast, which is stored like a group whose Group is null. */
    public static final UUID BROADCAST_ID = new UUID(0, 0);

    public static UUID keyOf(Group group) {
        return group == null ? BROADCAST_ID : group.getId();
    }

    /** group == null means the server-wide broadcast that plays to everyone connected to voice chat. */
    public GroupManager getGroup(Group group, Server server) {
        return groups.computeIfAbsent(keyOf(group), id -> new GroupManager(group, playerManager.createPlayer(), server));
    }

    /** Removes the group only if it still maps to this manager, so a stale cleanup can't drop its replacement. */
    public void deleteGroup(Group group, GroupManager manager) {
        groups.remove(keyOf(group), manager);
    }

    /**
     * Destroys all groups
     */
    public void cleanup() {
        for (GroupManager gm : groups.values()) {
            gm.cleanup(false);
        }

        groups.clear();
        ytDlp.shutdown();
        playerManager.shutdown();
    }
}