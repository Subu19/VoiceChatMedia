package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.util.ModUtils;
import io.github.subu19.voicechatmedia.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static io.github.subu19.voicechatmedia.util.ModUtils.checkPlayerGroup;

public class VolumeCommand implements Command {
    public int execute(Player context, String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Usage: /music volume <0-200>");
        int volume = Math.clamp(Long.parseLong(args[0]), 0, 200);
        ModUtils.CheckPlayerGroup result = checkPlayerGroup(context);
        if (result == null) return 1;

        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
            gm.broadcast(Messages.get("volume-set", "percent", volume, "player", result.source().getName()));
            gm.setVolume(volume);
        });

        return 0;
    }

}
