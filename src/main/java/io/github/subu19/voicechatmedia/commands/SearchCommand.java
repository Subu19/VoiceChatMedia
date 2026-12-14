package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.audio.SearchLoadHandler;
import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.util.Messages;
import io.github.subu19.voicechatmedia.util.ModUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.logging.Level;

import static io.github.subu19.voicechatmedia.util.ModUtils.checkPlayerGroup;
import static io.github.subu19.voicechatmedia.util.ModUtils.parseTrackId;

public class SearchCommand implements Command {
    public int execute(Player context, String[] args) throws Exception {
        final String input = String.join(" ", args);
        if (input.isBlank()) throw new IllegalArgumentException("Usage: /music search <song or artist>");
        final String query = parseTrackId(input);

        ModUtils.CheckPlayerGroup result = checkPlayerGroup(context);
        if (result == null) return 1;

        VoiceChatMedia.LOGGER.log(Level.INFO, "Searching for " + query);

        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
            Messages.actionBar(result.source(), "loading", "query", input);
            MusicManager.getInstance().playerManager.loadItemOrdered(
                gm.getPlayer(),
                query,
                new SearchLoadHandler(result.source(), gm, input)
            );
        });

        return 0;
    }

}
