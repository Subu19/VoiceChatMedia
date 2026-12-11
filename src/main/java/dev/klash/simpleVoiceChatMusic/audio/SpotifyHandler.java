package dev.klash.simpleVoiceChatMusic.audio;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import org.bukkit.configuration.file.FileConfiguration;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class SpotifyHandler {

    // id is restricted to alphanumerics so user input can't alter the API URL; also matches /intl-xx/ links
    private static final Pattern TRACK_URL = Pattern.compile("open\\.spotify\\.com/(?:intl-[A-Za-z-]+/)?track/([A-Za-z0-9]+)");
    private static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** Returns the track id if the input is a Spotify track link, otherwise null. */
    public static String extractTrackId(String input) {
        Matcher matcher = TRACK_URL.matcher(input);
        return matcher.find() ? matcher.group(1) : null;
    }

    /** Looks the track up on Spotify and returns "title artist1 artist2..." for a YouTube search. */
    // shortcut: fetches a fresh token per lookup, cache it (expires_in) if Spotify rate-limits you
    public static String fetchSearchQuery(String trackId) throws IOException, InterruptedException {
        FileConfiguration config = SimpleVoiceChatMusic.get().getConfig();
        String clientId = config.getString("spotify.client-id", "");
        String clientSecret = config.getString("spotify.client-secret", "");
        if (clientId.isBlank() || clientSecret.isBlank()) {
            throw new IOException("Spotify links are not set up on this server (spotify.client-id / client-secret in config.yml).");
        }

        String basic = Base64.getEncoder().encodeToString((clientId + ":" + clientSecret).getBytes(StandardCharsets.UTF_8));
        JsonObject token = send(HttpRequest.newBuilder(URI.create("https://accounts.spotify.com/api/token"))
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")));

        JsonObject track = send(HttpRequest.newBuilder(URI.create("https://api.spotify.com/v1/tracks/" + trackId))
                .header("Authorization", "Bearer " + token.get("access_token").getAsString()));

        StringBuilder query = new StringBuilder(track.get("name").getAsString());
        for (JsonElement artist : track.getAsJsonArray("artists")) {
            query.append(' ').append(artist.getAsJsonObject().get("name").getAsString());
        }
        return query.toString();
    }

    private static JsonObject send(HttpRequest.Builder request) throws IOException, InterruptedException {
        HttpResponse<String> response = HTTP.send(request.timeout(Duration.ofSeconds(10)).build(), HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IOException("Spotify returned HTTP " + response.statusCode());
        }
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }
}
