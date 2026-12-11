package dev.klash.voiceChatMedia.commands;

import dev.klash.voiceChatMedia.VoiceChatMedia;
import dev.klash.voiceChatMedia.audio.GroupManager;
import dev.klash.voiceChatMedia.audio.MusicManager;
import dev.klash.voiceChatMedia.util.ModUtils;
import dev.klash.voiceChatMedia.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static dev.klash.voiceChatMedia.util.ModUtils.checkPlayerGroup;

public class StopCommand implements Command {
    public int execute(Player context, String[] args) throws Exception {
        ModUtils.CheckPlayerGroup result = checkPlayerGroup(context);
        if (result == null) return 1;

        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
            gm.broadcast(Messages.get("stopped", "player", result.source().getName()));
            gm.getQueue().clear();
            gm.getPlayer().stopTrack();
        });

        return 0;
    }

}
