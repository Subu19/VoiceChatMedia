package io.github.subu19.voicechatmedia.audio;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.local.LocalAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.local.LocalAudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioItem;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * Lavaplayer's local file source, restricted to the yt-dlp cache: every load query reaches the sources, so the stock
 * one would let players open any audio file on the server. Also takes title/author/link from yt-dlp's info json.
 */
class CacheAudioSourceManager extends LocalAudioSourceManager {
    private final Path root;

    CacheAudioSourceManager(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    @Override
    public AudioItem loadItem(AudioPlayerManager manager, AudioReference reference) {
        Path file;
        try {
            file = Path.of(reference.identifier).toAbsolutePath().normalize();
        } catch (InvalidPathException e) {
            return null;
        }
        if (!file.startsWith(root)) return null;

        AudioItem item = super.loadItem(manager, new AudioReference(file.toString(), reference.title));
        if (!(item instanceof LocalAudioTrack track)) return item;

        String name = file.getFileName().toString();
        String base = name.substring(0, Math.max(name.lastIndexOf('.'), 0));
        JsonObject json = new JsonObject();
        try {
            json = JsonParser.parseString(Files.readString(file.resolveSibling(base + ".info.json"))).getAsJsonObject();
        } catch (IOException | RuntimeException ignored) {
            // no metadata: use the file name
        }
        AudioTrackInfo info = track.getInfo();
        String url = text(json, "webpage_url", null);
        long length = json.has("duration") && !json.get("duration").isJsonNull()
                ? (long) (json.get("duration").getAsDouble() * 1000) : info.length;
        // uri is shown to players as a link: never leave the server file path in it
        return new LocalAudioTrack(new AudioTrackInfo(
                text(json, "title", base),
                text(json, "uploader", "Unknown artist"),
                length,
                info.identifier,
                false,
                url != null && url.startsWith("http") ? url : null
        ), track.getContainerTrackFactory(), this);
    }

    private static String text(JsonObject json, String key, String fallback) {
        return json.has(key) && !json.get(key).isJsonNull() ? json.get(key).getAsString() : fallback;
    }
}
