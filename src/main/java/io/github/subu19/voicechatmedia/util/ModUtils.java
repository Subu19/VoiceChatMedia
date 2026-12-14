package io.github.subu19.voicechatmedia.util;

import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import io.github.subu19.voicechatmedia.VoiceChatPlugin;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.concurrent.TimeUnit;

public class ModUtils {

    private static final int CHAT_TITLE_LENGTH = 32;

    /** A short title for chat; hovering shows the full title, artist and length. No link: chat stays clean. */
    public static Component trackInfo(AudioTrackInfo track) {
        String title = title(track);
        Component hover = Text.literal(title).color(NamedTextColor.WHITE)
                .append(Component.newline())
                .append(Text.literal(artist(track)).color(NamedTextColor.GRAY))
                .append(Component.newline())
                .append(Text.literal(formatMMSS(track.length)).color(NamedTextColor.DARK_GRAY));
        return Text.literal(shorten(title, CHAT_TITLE_LENGTH))
                .color(NamedTextColor.AQUA)
                .hoverEvent(HoverEvent.showText(hover));
    }

    public static String title(AudioTrackInfo track) {
        return track.title == null || track.title.isBlank() ? "Unknown title" : track.title.strip();
    }

    public static String artist(AudioTrackInfo track) {
        return track.author == null || track.author.isBlank() ? "Unknown artist" : track.author.strip();
    }

    /** Cuts to at most max characters, ending in "…". */
    /** A YouTube live stream: turned off (the server owner saw YouTube bot flags with them). Catches LavaPlayer's YouTube source. */
    public static boolean isYoutubeLive(AudioTrackInfo track) {
        if (track == null || !track.isStream || track.uri == null) return false;
        String uri = track.uri.toLowerCase(java.util.Locale.ROOT);
        return uri.contains("youtube.com/") || uri.contains("youtu.be/") || uri.contains("youtube-nocookie.com/");
    }

    public static String shorten(String text, int max) {
        String s = text.strip();
        return s.length() <= max ? s : s.substring(0, max - 1).stripTrailing() + "…";
    }

    public static String formatMMSS(long millis) {
        // radio streams report an unknown (absurdly long) duration
        if (millis >= TimeUnit.DAYS.toMillis(1)) return "live";

        String seconds = Long.valueOf(TimeUnit.MILLISECONDS.toSeconds(millis) -
                    TimeUnit.MINUTES.toSeconds(TimeUnit.MILLISECONDS.toMinutes(millis))).toString();

        if (seconds.length() == 1) seconds = "0" + seconds;

        return String.format("%d:%s",
            TimeUnit.MILLISECONDS.toMinutes(millis),
            seconds
        );
    }

    public static String parseTrackId(String userInput) {
        if (userInput.startsWith("ytsearch:") || userInput.startsWith("ytmsearch:") || userInput.startsWith("scsearch:")) {
            return userInput;
        }


        // if starts with id:, parse ourselves
        if (userInput.startsWith("id:")) {
            return userInput.substring(3);
        }

        // try and parse as URL
        try {
            new URL(userInput);
        } catch (MalformedURLException e) {
            return "ytsearch:" + userInput;
        }

        return userInput;
    }

    public static CheckPlayerGroup checkPlayerGroup(Player source) {

        if (VoiceChatPlugin.voicechatServerApi == null) {
            Messages.send(source, "no-voicechat");
            return null;
        }

        VoicechatConnection connection = VoiceChatPlugin.voicechatServerApi.getConnectionOf(source.getUniqueId());

        if (connection == null) {
            Messages.send(source, "not-connected");
            return null;
        }

        Group group = connection.getGroup();

        if (group == null) {
            Messages.send(source, "no-group");
            return null;
        }
        CheckPlayerGroup result = new CheckPlayerGroup(source, group);
        return result;
    }

    public record CheckPlayerGroup(Player source, Group group) {
    }
}
