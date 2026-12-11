package dev.klash.simpleVoiceChatMusic;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManager;
import com.sedmelluq.discord.lavaplayer.source.AudioSourceManagers;
import com.sedmelluq.discord.lavaplayer.source.youtube.YoutubeAudioSourceManager;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.VolumeCategory;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import org.apache.http.Header;
import org.apache.http.HttpEntity;

import java.util.UUID;

public class VoiceChatPlugin implements VoicechatPlugin {

    public static String MUSIC_CATEGORY = "streamed_music";

    public static VoicechatApi voicechatApi;
    public static VoicechatServerApi voicechatServerApi;
    public static VolumeCategory musicVolumeCategory;

    @Override
    public String getPluginId() {
        return "simplevoice_paper_chat_music";
    }

    @Override
    public void initialize(VoicechatApi api) {
        SimpleVoiceChatMusic.LOGGER.info("Voicechat API initialized!");
        voicechatApi = api;
        SimpleVoiceChatMusic.vcRegistered = true;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, this::onServerStart);
    }

    private void onServerStart(VoicechatServerStartedEvent event) {
        voicechatServerApi = event.getVoicechat();
        musicVolumeCategory = voicechatServerApi.volumeCategoryBuilder()
                .setId(MUSIC_CATEGORY)
                .setName("Music")
                .setDescription("The volume of streamed music.")
                .build();

        voicechatServerApi.registerVolumeCategory(musicVolumeCategory);
        createMusicGroup();
    }

    /** A group that always exists, like a Discord music channel. Players can still play in their own groups. */
    public static void createMusicGroup() {
        var config = SimpleVoiceChatMusic.get().getConfig();
        if (!config.getBoolean("music-group.enabled", true)) return;
        String name = config.getString("music-group.name", "Music");
        // fixed id, so re-registering the service doesn't make a second group
        UUID id = UUID.nameUUIDFromBytes(("svcmusic:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (voicechatServerApi.getGroup(id) != null) return;
        String password = config.getString("music-group.password", "");
        voicechatServerApi.groupBuilder()
                .setId(id)
                .setName(name)
                .setPassword(password == null || password.isBlank() ? null : password)
                .setPersistent(true)
                .setType(Group.Type.NORMAL)
                .build();
        SimpleVoiceChatMusic.LOGGER.info("Created the persistent voice chat group \"" + name + "\".");
    }

}
