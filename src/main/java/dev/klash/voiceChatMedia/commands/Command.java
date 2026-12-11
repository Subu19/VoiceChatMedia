package dev.klash.voiceChatMedia.commands;

import org.bukkit.entity.Player;

public interface Command {
    int execute(Player player, String[] args) throws Exception;
}
