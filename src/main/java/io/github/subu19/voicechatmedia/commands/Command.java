package io.github.subu19.voicechatmedia.commands;

import org.bukkit.entity.Player;

public interface Command {
    int execute(Player player, String[] args) throws Exception;
}
