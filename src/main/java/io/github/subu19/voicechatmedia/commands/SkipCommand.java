package io.github.subu19.voicechatmedia.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.github.subu19.voicechatmedia.util.ModUtils;
import io.github.subu19.voicechatmedia.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static io.github.subu19.voicechatmedia.util.ModUtils.checkPlayerGroup;

public class SkipCommand implements Command {
    public int execute(Player context, String[] args) throws Exception {
        ModUtils.CheckPlayerGroup result = checkPlayerGroup(context);
        if (result == null) return 1;

        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
            gm.broadcast(Messages.get("skipped", "player", result.source().getName()));
            gm.nextTrack();
        });

        return 0;
    }

}
