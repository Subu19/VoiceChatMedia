package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.util.Dialogs;
import io.github.subu19.voicechatmedia.util.Messages;
import io.github.subu19.voicechatmedia.util.ModUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static io.github.subu19.voicechatmedia.util.ModUtils.checkPlayerGroup;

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
