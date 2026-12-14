package io.github.subu19.voicechatmedia.audio;

import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.util.Messages;
import org.bukkit.entity.Player;

import java.util.List;

public class PlayLoadHandler extends SearchLoadHandler {
    public PlayLoadHandler(Player source, GroupManager group) {
        super(source, group);
    }

    @Override
    public void playlistLoaded(AudioPlaylist playlist) {
        List<AudioTrack> tracks = playlist.getTracks();
        if (tracks.isEmpty()) {
            noMatches();
            return;
        }

        // a search returns a "playlist" of results: play the top one
        if (playlist.isSearchResult()) {
            super.trackLoaded(tracks.get(0));
            return;
        }

        int max = VoiceChatMedia.get().getConfig().getInt("max-playlist-tracks", 50);
        int queued = 0;
        for (AudioTrack track : tracks.subList(0, Math.min(Math.max(max, 1), tracks.size()))) {
            if (io.github.subu19.voicechatmedia.util.ModUtils.isYoutubeLive(track.getInfo())) continue;
            if (group.enqueueSong(track) == GroupManager.EnqueueResult.FULL) break; // queue full
            queued++;
        }

        if (queued == 0) {
            Messages.send(source, "queue-full");
            return;
        }

        group.broadcast(Messages.get("playlist-queued",
                "player", source.getName(),
                "count", queued,
                "total", tracks.size(),
                "playlist", playlist.getName()));
    }
}
