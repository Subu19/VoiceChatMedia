package io.github.subu19.voicechatmedia.audio;

import com.sedmelluq.discord.lavaplayer.container.matroska.MatroskaAudioTrack;
import com.sedmelluq.discord.lavaplayer.container.mpeg.MpegAudioTrack;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.tools.Units;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpClientTools;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterface;
import com.sedmelluq.discord.lavaplayer.tools.io.HttpInterfaceManager;
import com.sedmelluq.discord.lavaplayer.tools.io.PersistentHttpStream;
import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import com.sedmelluq.discord.lavaplayer.track.BasicAudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.DelegatedAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.LocalAudioTrackExecutor;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.net.URI;
import java.util.List;

/**
 * Streams YouTube through lavaplayer, with yt-dlp only finding the links: "ytdlp:<query>" resolves titles and links
 * (no streams), and each track asks yt-dlp for its audio URL when it starts, so links in a long queue never expire.
 * Only queries {@link YtDlp#canStream} accepts are handled, the same ones a player could already send to yt-dlp.
 */
public class YtDlpSourceManager implements AudioSourceManager {
    public static final String PREFIX = "ytdlp:";
    // shortcut: fixed cap on resolved playlist entries; PlayLoadHandler trims to max-playlist-tracks anyway
    private static final int MAX_ENTRIES = 100;

    private final YtDlp ytDlp;
    private final HttpInterfaceManager http = HttpClientTools.createDefaultThreadLocalManager();

    public YtDlpSourceManager(YtDlp ytDlp) {
        this.ytDlp = ytDlp;
    }

    @Override
    public String getSourceName() {
        return "ytdlp";
    }

    @Override
    public AudioItem loadItem(AudioPlayerManager manager, AudioReference reference) {
        if (!reference.identifier.startsWith(PREFIX)) return null;
        String query = reference.identifier.substring(PREFIX.length());
        if (!ytDlp.isEnabled() || !ytDlp.canStream(query)) return null;
        YtDlp.Resolved resolved;
        try {
            resolved = ytDlp.resolve(query, MAX_ENTRIES);
        } catch (IOException e) {
            throw new FriendlyException(YtDlp.reason(e), FriendlyException.Severity.COMMON, e);
        }
        if (resolved.entries().isEmpty()) return AudioReference.NO_TRACK;
        List<AudioTrack> tracks = resolved.entries().stream().<AudioTrack>map(e ->
                new StreamTrack(new AudioTrackInfo(e.title(), e.author(), e.durationMs(), e.url(), false, e.url()), this)).toList();
        if (!resolved.playlist()) return tracks.getFirst(); // a video, or the top search result
        return new BasicAudioPlaylist(resolved.name(), tracks, null, resolved.search());
    }

    @Override
    public boolean isTrackEncodable(AudioTrack track) {
        return true;
    }

    @Override
    public void encodeTrack(AudioTrack track, DataOutput output) {
        // the track info is all a stream track needs
    }

    @Override
    public AudioTrack decodeTrack(AudioTrackInfo trackInfo, DataInput input) {
        return new StreamTrack(trackInfo, this);
    }

    @Override
    public void shutdown() {
        try {
            http.close();
        } catch (IOException ignored) {
            // shutting down anyway
        }
    }

    /** One YouTube video, streamed from the audio URL yt-dlp finds when playback starts. */
    static final class StreamTrack extends DelegatedAudioTrack {
        private final YtDlpSourceManager source;

        StreamTrack(AudioTrackInfo info, YtDlpSourceManager source) {
            super(info);
            this.source = source;
        }

        @Override
        public void process(LocalAudioTrackExecutor executor) throws Exception {
            YtDlp.AudioStream stream;
            try {
                stream = source.ytDlp.audioStream(trackInfo.uri);
            } catch (IOException e) {
                throw new FriendlyException(YtDlp.reason(e), FriendlyException.Severity.COMMON, e);
            }
            try (HttpInterface http = source.http.getInterface();
                 PersistentHttpStream in = new PersistentHttpStream(http, new URI(stream.url()),
                         stream.size() > 0 ? stream.size() : Units.CONTENT_LENGTH_UNKNOWN)) {
                processDelegate(stream.ext().equals("webm") ? new MatroskaAudioTrack(trackInfo, in) : new MpegAudioTrack(trackInfo, in), executor);
            }
        }

        @Override
        protected AudioTrack makeShallowClone() {
            return new StreamTrack(trackInfo, source);
        }

        @Override
        public AudioSourceManager getSourceManager() {
            return source;
        }
    }
}
