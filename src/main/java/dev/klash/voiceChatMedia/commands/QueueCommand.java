package dev.klash.voiceChatMedia.commands;

import dev.klash.voiceChatMedia.util.Dialogs;
import org.bukkit.entity.Player;

public class QueueCommand implements Command {
    public int execute(Player context, String[] args) {
        Dialogs.queue(context);
        return 0;
    }
}
