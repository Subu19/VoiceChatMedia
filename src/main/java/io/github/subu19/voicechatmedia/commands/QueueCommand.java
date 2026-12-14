package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.util.Dialogs;
import org.bukkit.entity.Player;

public class QueueCommand implements Command {
    public int execute(Player context, String[] args) {
        Dialogs.queue(context);
        return 0;
    }
}
