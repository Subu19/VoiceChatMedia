package dev.klash.simpleVoiceChatMusic.commands;

import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import dev.klash.simpleVoiceChatMusic.VoiceChatPlugin;
import dev.klash.simpleVoiceChatMusic.audio.GroupManager;
import dev.klash.simpleVoiceChatMusic.audio.MusicManager;
import dev.klash.simpleVoiceChatMusic.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** /music broadcast <song|skip|stop>: plays to everyone connected to voice chat, in a group or not. */
public class BroadcastCommand extends PlayCommand {
    @Override
    public int execute(Player context, String[] args) throws Exception {
        if (!context.hasPermission("simplevoicechatmusic.broadcast")) {
            Messages.send(context, "broadcast-no-permission");
            return 1;
        }

        String control = args.length == 1 ? args[0].toLowerCase() : "";
        if (control.equals("skip") || control.equals("stop")) {
            if (target(context) == null) return 1;
            Bukkit.getScheduler().runTask(SimpleVoiceChatMusic.get(), () -> {
                GroupManager gm = MusicManager.getInstance().getGroup(null, context.getServer());
                gm.broadcast(Messages.get(control.equals("skip") ? "broadcast-skip" : "broadcast-stop",
                        "player", context.getName()));
                if (control.equals("skip")) gm.nextTrack();
                else gm.cleanup(false);
            });
            return 0;
        }

        if (args.length == 0) throw new IllegalArgumentException("Usage: /music broadcast <song or url | skip | stop>");
        return super.execute(context, args);
    }

    @Override
    protected GroupManager target(Player context) {
        if (VoiceChatPlugin.voicechatServerApi == null) {
            Messages.send(context, "no-voicechat");
            return null;
        }
        return MusicManager.getInstance().getGroup(null, context.getServer());
    }
}
