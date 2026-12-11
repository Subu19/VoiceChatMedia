package dev.klash.voiceChatMedia.commands;

import dev.klash.voiceChatMedia.VoiceChatMedia;
import dev.klash.voiceChatMedia.audio.GroupManager;
import dev.klash.voiceChatMedia.audio.MusicManager;
import dev.klash.voiceChatMedia.util.Dialogs;
import dev.klash.voiceChatMedia.util.Messages;
import dev.klash.voiceChatMedia.util.ModUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static dev.klash.voiceChatMedia.util.ModUtils.checkPlayerGroup;

public class KillCommand implements Command {
    public int execute(Player player, String[] args) throws Exception {
        ModUtils.CheckPlayerGroup result = checkPlayerGroup(player);
        if (result == null) return 1;

        if (args.length == 0 || !args[0].equalsIgnoreCase("confirm")) {
            Dialogs.confirmKill(player);
            return 0;
        }

        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
            gm.broadcast(Messages.get("killed", "player", result.source().getName()));
            gm.cleanup(false);
        });

        return 0;
    }

}
