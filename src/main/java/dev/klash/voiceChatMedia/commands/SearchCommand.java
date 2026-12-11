package dev.klash.voiceChatMedia.commands;

import dev.klash.voiceChatMedia.audio.SearchLoadHandler;
import dev.klash.voiceChatMedia.audio.GroupManager;
import dev.klash.voiceChatMedia.audio.MusicManager;
import dev.klash.voiceChatMedia.VoiceChatMedia;
import dev.klash.voiceChatMedia.util.Messages;
import dev.klash.voiceChatMedia.util.ModUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.logging.Level;

import static dev.klash.voiceChatMedia.util.ModUtils.checkPlayerGroup;
import static dev.klash.voiceChatMedia.util.ModUtils.parseTrackId;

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
