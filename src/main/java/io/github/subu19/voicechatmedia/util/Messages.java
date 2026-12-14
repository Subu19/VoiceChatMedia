package io.github.subu19.voicechatmedia.util;

import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * All player-facing text, from messages.yml. Every message is a MiniMessage template; chat messages
 * get {@code prefix}, dialog text and action bars don't.
 *
 * <p>Values passed to {@link #get} are inserted literally (never parsed as MiniMessage), so track
 * titles, player names and search terms can't inject colours, clicks or hovers.</p>
 */
public final class Messages {
    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final Logger LOGGER = Logger.getLogger("VoiceChatMedia");
    // replaced whole on reload, so messages sent from other threads meanwhile never see a half-loaded set
    private static volatile Map<String, String> TEMPLATES = new ConcurrentHashMap<>();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();
    // the bundled messages.yml is the one source of defaults, so the file and the code can't drift
    private static final Map<String, String> DEFAULTS = readDefaults();

    private Messages() {
    }

    private static Map<String, String> readDefaults() {
        Map<String, String> defaults = new LinkedHashMap<>();
        try (InputStream in = Messages.class.getResourceAsStream("/messages.yml")) {
            if (in == null) throw new IllegalStateException("messages.yml is missing from the plugin jar");
            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String key : yaml.getKeys(false)) defaults.put(key, yaml.getString(key, ""));
        } catch (IOException e) {
            throw new IllegalStateException("Couldn't read the bundled messages.yml", e);
        }
        TEMPLATES.putAll(defaults);
        applySmallCaps(TEMPLATES);
        return defaults;
    }

    /** Reads the server's messages.yml. Missing keys keep their built-in default. */
    public static void load(FileConfiguration config) {
        Map<String, String> templates = new ConcurrentHashMap<>();
        for (Map.Entry<String, String> entry : DEFAULTS.entrySet()) {
            String value = config.getString(entry.getKey(), entry.getValue());
            if (value != null) templates.put(entry.getKey(), value);
        }
        applySmallCaps(templates);
        TEMPLATES = templates;
    }

    private static final String SMALL_CAPS = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡxʏᴢ";

    private static void applySmallCaps(Map<String, String> templates) {
        if (!Boolean.parseBoolean(templates.get("small-caps"))) return;
        templates.replaceAll((key, template) -> key.equals("small-caps") ? template : smallCaps(template));
    }

    /**
     * ꜱᴍᴀʟʟ ᴄᴀᴘꜱ for the template's own words. Text inside tags (placeholders like {@code <song>}, colours,
     * hover text) is left alone, so song titles and player names keep their real spelling.
     */
    static String smallCaps(String template) {
        StringBuilder out = new StringBuilder(template.length());
        int depth = 0;
        for (int i = 0; i < template.length(); i++) {
            char c = template.charAt(i);
            if (c == '\\' && i + 1 < template.length()) {
                out.append(c).append(template.charAt(++i));
                continue;
            }
            if (c == '<') depth++;
            else if (c == '>' && depth > 0) depth--;
            else if (depth == 0 && c < 128 && Character.isLetter(c)) c = SMALL_CAPS.charAt(Character.toLowerCase(c) - 'a');
            out.append(c);
        }
        return out.toString();
    }

    /** The default templates, in file order, for the {@code --messages} preview. */
    public static Map<String, String> defaults() {
        return Collections.unmodifiableMap(DEFAULTS);
    }

    /** A chat message with the prefix. Pairs are (placeholder, value); components are inserted as-is, everything else literally. */
    public static Component get(String key, Object... pairs) {
        Component body = raw(key, pairs);
        if (isBlank(body)) return Component.empty();
        String prefix = template("prefix");
        if (prefix == null || prefix.isBlank()) return body;
        return render(prefix, new Object[0]).append(body);
    }

    /** A message without the prefix, for dialogs, list lines and continuation lines. */
    public static Component raw(String key, Object... pairs) {
        String template = template(key);
        if (template == null || template.isBlank()) return Component.empty();
        return render(template, pairs);
    }

    /** Sends a prefixed chat message, unless it is blank (an empty template hides it). */
    public static void send(CommandSender target, String key, Object... pairs) {
        if (target == null) return;
        Component message = get(key, pairs);
        if (!isBlank(message)) target.sendMessage(message);
    }

    /** Shows a message above the hotbar, for short-lived status that shouldn't clutter chat. */
    public static void actionBar(Player target, String key, Object... pairs) {
        if (target == null) return;
        Component message = raw(key, pairs);
        if (!isBlank(message)) target.sendActionBar(message);
    }

    public static boolean isBlank(Component component) {
        return component == null || PlainTextComponentSerializer.plainText().serialize(component).isBlank();
    }

    /** Placeholders for a track: song, title, artist and duration. */
    public static Object[] track(AudioTrackInfo info) {
        return new Object[]{
                "song", ModUtils.trackInfo(info),
                "title", ModUtils.title(info),
                "artist", ModUtils.artist(info),
                "duration", ModUtils.formatMMSS(info.length)
        };
    }

    private static String template(String key) {
        String template = TEMPLATES.get(key);
        return template != null ? template : DEFAULTS.get(key);
    }

    private static Component render(String template, Object[] pairs) {
        TagResolver[] resolvers = new TagResolver[pairs.length / 2];
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            String name = String.valueOf(pairs[i]);
            Object value = pairs[i + 1];
            resolvers[i / 2] = value instanceof Component component
                    ? Placeholder.component(name, component)
                    : Placeholder.unparsed(name, String.valueOf(value));
        }
        try {
            return MINI.deserialize(template, resolvers);
        } catch (RuntimeException e) {
            // a broken entry must not break playback: show it as plain text and say why once
            if (WARNED.add(template)) {
                LOGGER.log(Level.WARNING, "Invalid MiniMessage in messages.yml, showing it as plain text: " + template, e);
            }
            return Component.text(template);
        }
    }
}
