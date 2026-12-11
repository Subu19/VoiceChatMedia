package dev.klash.simpleVoiceChatMusic.audio;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import de.maxhenkel.voicechat.api.Group;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

public class MusicManager {
    public AudioPlayerManager playerManager;
    public final YtDlp ytDlp;
    // touched from the main thread and each group's executor thread
    private final ConcurrentHashMap<UUID, GroupManager> groups = new ConcurrentHashMap<>();

    public MusicManager() {
        SimpleVoiceChatMusic.LOGGER.info("Loading sources...");
        FileConfiguration config = SimpleVoiceChatMusic.get().getConfig();
        this.ytDlp = createYtDlp(config, SimpleVoiceChatMusic.get().getDataFolder().toPath());
        SimpleVoiceChatMusic.LOGGER.log(ytDlp.isEnabled() ? Level.INFO : Level.WARNING, ytDlp.status());
        ytDlp.evictNow();
        this.playerManager = createPlayerManager(
                config.getBoolean("allow-direct-urls", true),
                config.getBoolean("youtube.oauth", false) ? config.getString("youtube.oauth-refresh-token", "") : null,
                ytDlp.cacheRoot());
        SimpleVoiceChatMusic.LOGGER.info("Loaded all sources!");
    }

    private static YtDlp createYtDlp(FileConfiguration config, Path dataFolder) {
        String cookies = config.getString("ytdlp.cookies-file", "");
        return new YtDlp(new YtDlp.Options(
                config.getBoolean("ytdlp.enabled", true),
                config.getString("ytdlp.path", "yt-dlp"),
                dataFolder.resolve(config.getString("ytdlp.cache-dir", "cache")),
                config.getLong("ytdlp.max-cache-mb", 2048),
                cookies.isBlank() ? "" : dataFolder.resolve(cookies).toAbsolutePath().toString(),
                config.getLong("ytdlp.timeout-seconds", 600),
                config.getBoolean("ytdlp.convert-to-mp3", false),
                config.getString("ytdlp.ffmpeg-path", "ffmpeg"),
                config.getString("ytdlp.extra-domains", ""),
                config.getString("ytdlp.extra-args", "")));
    }

    /**
     * All lavaplayer setup lives here (no Bukkit), so SourceCheck can test the exact same sources outside Minecraft.
     * @param youtubeOauthToken null = no YouTube sign-in; blank = start YouTube's device-login flow (instructions and the
     *                          resulting refresh token are printed to the log); otherwise a saved refresh token.
     * @param cacheDir the yt-dlp cache, the only place local files may be played from.
     */
    public static AudioPlayerManager createPlayerManager(boolean allowDirectUrls, String youtubeOauthToken, Path cacheDir) {
        AudioPlayerManager manager = new DefaultAudioPlayerManager();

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
                Logger.getLogger("SimpleVoiceChatMusic").log(Level.SEVERE,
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