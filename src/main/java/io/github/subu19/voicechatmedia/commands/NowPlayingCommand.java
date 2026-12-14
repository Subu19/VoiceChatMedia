package io.github.subu19.voicechatmedia.commands;

import io.github.subu19.voicechatmedia.util.Dialogs;
import org.bukkit.entity.Player;

/** /music playing: the control panel shows the song, progress and settings. */
public class NowPlayingCommand implements Command {
    public int execute(Player context, String[] args) {
        Dialogs.panel(context);
        return 0;
    }
}
