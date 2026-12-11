package dev.klash.simpleVoiceChatMusic.commands;

import dev.klash.simpleVoiceChatMusic.util.Dialogs;
import org.bukkit.entity.Player;

/** /music playing: the control panel shows the song, progress and settings. */
public class NowPlayingCommand implements Command {
    public int execute(Player context, String[] args) {
        Dialogs.panel(context);
        return 0;
    }
}
