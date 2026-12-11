package dev.klash.voiceChatMedia.commands;

import dev.klash.voiceChatMedia.VoiceChatMedia;
import dev.klash.voiceChatMedia.audio.GroupManager;
import dev.klash.voiceChatMedia.audio.MusicManager;
import dev.klash.voiceChatMedia.util.ModUtils;
import dev.klash.voiceChatMedia.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static dev.klash.voiceChatMedia.util.ModUtils.checkPlayerGroup;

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
