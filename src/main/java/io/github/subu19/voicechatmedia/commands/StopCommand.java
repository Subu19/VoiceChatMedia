package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.util.ModUtils;
import io.github.subu19.voicechatmedia.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static io.github.subu19.voicechatmedia.util.ModUtils.checkPlayerGroup;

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
