package dev.klash.voiceChatMedia.commands;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.sedmelluq.discord.lavaplayer.filter.equalizer.EqualizerFactory;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import dev.klash.voiceChatMedia.VoiceChatMedia;
import dev.klash.voiceChatMedia.audio.GroupManager;
import dev.klash.voiceChatMedia.audio.MusicManager;
import dev.klash.voiceChatMedia.util.ModUtils;
import dev.klash.voiceChatMedia.util.Messages;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import static dev.klash.voiceChatMedia.util.ModUtils.checkPlayerGroup;

public class BassboostCommand implements Command {
    public int execute(Player player, String[] args) throws Exception {
        if (args.length == 0) throw new IllegalArgumentException("Usage: /music bassboost <0-200>");
        int bass = Math.clamp(Long.parseLong(args[0]), 0, 200);
        ModUtils.CheckPlayerGroup result = checkPlayerGroup(player);
        if (result == null) return 1;

        Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> {
            GroupManager gm = MusicManager.getInstance().getGroup(result.group(), result.source().getServer());
            gm.broadcast(Messages.get("bass-set", "percent", bass, "player", player.getName()));
            gm.setBassBoost(bass);
        });

        return 0;
    }

}
