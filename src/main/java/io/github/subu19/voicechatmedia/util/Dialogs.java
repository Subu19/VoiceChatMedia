package io.github.subu19.voicechatmedia.util;

import io.github.subu19.voicechatmedia.commands.ScreenCommand;
import io.github.subu19.voicechatmedia.video.Screen;
import io.github.subu19.voicechatmedia.video.ScreenPlayer;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.audio.GroupManager;
import io.github.subu19.voicechatmedia.audio.GroupSettingsManager;
import io.github.subu19.voicechatmedia.audio.MusicManager;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * The music menus: small native dialog screens (Minecraft 1.21.6+). Every button closes its menu
 * straight away; the result shows as one short chat line. Buttons run the same /music subcommands
 * a player could type, so permissions and the "skipped by X" lines stay in one place.
 */
public final class Dialogs {
    private static final ClickCallback.Options CALLBACK = ClickCallback.Options.builder()
            .uses(ClickCallback.UNLIMITED_USES).lifetime(Duration.ofMinutes(10)).build();
    private static final int WIDTH = 300;
    private static final int SMALL_BUTTON = 72; // 4 per row
    private static final int PANEL_TITLE_LENGTH = 34;
    private static final int LIST_TITLE_LENGTH = 44;
    private static final int QUEUE_LINES = 12;

    private Dialogs() {
    }

    /** The control panel: what's playing, what's next, a search box and the controls. Fits without scrolling. */
    public static void panel(Player player) {
        ModUtils.CheckPlayerGroup result = ModUtils.checkPlayerGroup(player);
        if (result == null) return;
        GroupManager gm = MusicManager.getInstance().getGroup(result.group(), player.getServer());
        AudioTrack track = gm.getPlayer().getPlayingTrack();
        boolean paused = gm.getPlayer().isPaused();

        List<DialogBody> body = new ArrayList<>();
        Component status = track == null
                ? Messages.raw("dialog-nothing-playing")
                : Messages.raw(paused ? "dialog-now-paused" : "dialog-now-playing", playing(track, PANEL_TITLE_LENGTH));
        // plain text, centred like everything below it (an item icon sat far off to the left of the centred text)
        body.add(DialogBody.plainMessage(status, WIDTH));

        AudioTrack next = gm.getQueue().peek();
        if (next != null) {
            int more = gm.getQueue().size() - 1;
            body.add(DialogBody.plainMessage(Messages.raw(more > 0 ? "dialog-up-next-more" : "dialog-up-next",
                    "title", ModUtils.shorten(ModUtils.title(next.getInfo()), PANEL_TITLE_LENGTH), "count", more), WIDTH));
        }

        List<DialogInput> inputs = List.of(
                DialogInput.text("query", Messages.raw("dialog-query")).width(WIDTH).maxLength(256).build());

        // two full rows of four: what to play under the box, then the controls for what's on
        List<ActionButton> buttons = new ArrayList<>();
        buttons.add(button("dialog-play", "dialog-play-tooltip", (view, p) -> withQuery(p, view, "play")));
        buttons.add(button("dialog-search", "dialog-search-tooltip", (view, p) -> withQuery(p, view, "search")));
        buttons.add(button("dialog-queue", null, (view, p) -> queue(p)));
        buttons.add(button("dialog-sound", null, (view, p) -> sound(p)));
        if (track != null) {
            buttons.add(button(paused ? "dialog-resume" : "dialog-pause", null,
                    (view, p) -> p.performCommand(paused ? "music resume" : "music pause")));
            buttons.add(button("dialog-skip", null, (view, p) -> p.performCommand("music skip")));
            buttons.add(button("dialog-stop", "dialog-stop-tooltip", (view, p) -> p.performCommand("music stop")));
        }
        boolean autoplay = gm.getSettingsStore().autoplay;
        buttons.add(button(autoplay ? "dialog-autoplay-on" : "dialog-autoplay-off", "dialog-autoplay-tooltip", (view, p) -> {
            gm.getSettingsStore().autoplay = !autoplay;
            gm.broadcast(Messages.get(autoplay ? "autoplay-off" : "autoplay-on", "player", p.getName()));
            panel(p);
        }));

        show(player, Messages.raw("dialog-panel-title", "group", result.group().getName()), body, inputs,
                DialogType.multiAction(buttons).columns(4).exitAction(plain("dialog-close")).build());
    }

    /**
     * A screen's controls: what's on and where, a link/search box with Play, a time box with Go, and pause, -10 s,
     * +10 s and stop. Pause, the skips and Go reopen it, so it works like a remote.
     */
    public static void screen(Player player, Screen screen) {
        ScreenPlayer playing = VoiceChatMedia.get().screens.player(screen);
        AudioTrackInfo info = playing == null ? null : playing.info();
        boolean paused = info != null && playing.paused();
        boolean seekable = info != null && playing.seekable();

        Component status = info == null
                ? Messages.raw("dialog-screen-idle")
                : Messages.raw(playing.loading() ? "dialog-screen-loading" : paused ? "dialog-now-paused" : "dialog-now-playing",
                "title", ModUtils.shorten(ModUtils.title(info), PANEL_TITLE_LENGTH),
                "artist", ModUtils.shorten(ModUtils.artist(info), PANEL_TITLE_LENGTH),
                "position", ModUtils.formatMMSS(playing.position()),
                "duration", ModUtils.formatMMSS(info.length));
        List<DialogBody> body = List.of(DialogBody.item(new ItemStack(Material.PAINTING))
                .description(DialogBody.plainMessage(status, WIDTH - 40))
                .showTooltip(false)
                .build());

        List<DialogInput> inputs = new ArrayList<>();
        inputs.add(DialogInput.text("query", Messages.raw("dialog-screen-query")).width(WIDTH).maxLength(256).build());
        if (seekable) {
            inputs.add(DialogInput.text("time", Messages.raw("dialog-screen-time")).width(WIDTH).maxLength(16)
                    .initial(ModUtils.formatMMSS(playing.position())).build());
        }

        BiConsumer<Player, String[]> act = (p, command) -> {
            // the screen may have been removed while the menu was open
            if (VoiceChatMedia.get().screens.get(screen.name()) != screen) return;
            ScreenCommand.control(p, screen, command[0], command[1]);
        };
        List<ActionButton> buttons = new ArrayList<>();
        buttons.add(button("dialog-play", "dialog-screen-play-tooltip", (view, p) -> {
            String query = Objects.requireNonNullElse(view.getText("query"), "").strip();
            if (query.isEmpty()) Messages.actionBar(p, "dialog-need-query");
            else act.accept(p, new String[]{"play", query});
        }));
        if (info != null) {
            if (seekable) {
                buttons.add(button("dialog-screen-go", "dialog-screen-go-tooltip", (view, p) -> {
                    act.accept(p, new String[]{"seek", Objects.requireNonNullElse(view.getText("time"), "")});
                    screen(p, screen);
                }));
                buttons.add(button("dialog-screen-back", null, (view, p) -> {
                    act.accept(p, new String[]{"seek", "-10"});
                    screen(p, screen);
                }));
                buttons.add(button("dialog-screen-forward", null, (view, p) -> {
                    act.accept(p, new String[]{"seek", "+10"});
                    screen(p, screen);
                }));
            }
            buttons.add(button(paused ? "dialog-resume" : "dialog-pause", null, (view, p) -> {
                act.accept(p, new String[]{"toggle", ""});
                screen(p, screen);
            }));
            buttons.add(button("dialog-screen-stop", null, (view, p) -> act.accept(p, new String[]{"stop", ""})));
        }

        show(player, Messages.raw("dialog-screen-title", "name", screen.name()), body, inputs,
                DialogType.multiAction(buttons).columns(3).exitAction(plain("dialog-close")).build());
    }

    /** Volume and bass boost sliders. */
    public static void sound(Player player) {
        ModUtils.CheckPlayerGroup result = ModUtils.checkPlayerGroup(player);
        if (result == null) return;
        GroupSettingsManager settings = MusicManager.getInstance().getGroup(result.group(), player.getServer()).getSettingsStore();

        List<DialogInput> inputs = List.of(
                DialogInput.numberRange("volume", Messages.raw("dialog-volume"), 0, 200)
                        .initial((float) settings.volume).step(5f).width(WIDTH).labelFormat("%s: %s%%").build(),
                DialogInput.numberRange("bass", Messages.raw("dialog-bass"), 0, 200)
                        .initial(settings.bassboost).step(5f).width(WIDTH).labelFormat("%s: %s%%").build());

        ActionButton apply = ActionButton.builder(Messages.raw("dialog-apply")).action(callback((view, p) -> {
            int volume = Math.round(Objects.requireNonNullElse(view.getFloat("volume"), (float) settings.volume));
            int bass = Math.round(Objects.requireNonNullElse(view.getFloat("bass"), settings.bassboost));
            if (volume != settings.volume) p.performCommand("music volume " + volume);
            if (bass != Math.round(settings.bassboost)) p.performCommand("music bassboost " + bass);
        })).build();

        show(player, Messages.raw("dialog-sound-title"), List.of(), inputs, DialogType.confirmation(apply, back()));
    }

    /** Search results: one button per song (short title, full details on hover); clicking plays it. */
    public static void searchResults(Player player, String query, List<AudioTrack> tracks) {
        List<ActionButton> buttons = new ArrayList<>();
        for (AudioTrack track : tracks) {
            AudioTrackInfo info = track.getInfo();
            String target = Objects.requireNonNullElse(info.uri, track.getIdentifier());
            buttons.add(ActionButton.builder(Messages.raw("dialog-search-entry",
                            "title", ModUtils.shorten(ModUtils.title(info), LIST_TITLE_LENGTH)))
                    .tooltip(Messages.raw("dialog-search-entry-tooltip", Messages.track(info)))
                    .width(WIDTH)
                    .action(callback((view, p) -> p.performCommand("music play " + target)))
                    .build());
        }
        show(player, Messages.raw("dialog-search-title", "query", ModUtils.shorten(query, 32)), List.of(), List.of(),
                DialogType.multiAction(buttons).columns(1).exitAction(back()).build());
    }

    /** The queue, one compact line per song. */
    public static void queue(Player player) {
        ModUtils.CheckPlayerGroup result = ModUtils.checkPlayerGroup(player);
        if (result == null) return;
        AudioTrack[] queued = MusicManager.getInstance().getGroup(result.group(), player.getServer())
                .getQueue().toArray(AudioTrack[]::new);

        Component text;
        if (queued.length == 0) {
            text = Messages.raw("dialog-queue-empty");
        } else {
            text = Component.empty();
            for (int i = 0; i < Math.min(QUEUE_LINES, queued.length); i++) {
                AudioTrackInfo info = queued[i].getInfo();
                if (i > 0) text = text.append(Component.newline());
                text = text.append(Messages.raw("dialog-queue-entry",
                        "index", i + 1,
                        "title", ModUtils.shorten(ModUtils.title(info), LIST_TITLE_LENGTH - 8),
                        "artist", ModUtils.artist(info),
                        "duration", ModUtils.formatMMSS(info.length)));
            }
            if (queued.length > QUEUE_LINES) {
                text = text.append(Component.newline())
                        .append(Messages.raw("dialog-queue-more", "count", queued.length - QUEUE_LINES));
            }
        }
        show(player, Messages.raw("dialog-queue-title", "count", queued.length),
                List.of(DialogBody.plainMessage(text, WIDTH)), List.of(), DialogType.notice(back()));
    }

    /** Asks before /music kill, which can make a burst of noise. */
    public static void confirmKill(Player player) {
        ActionButton yes = ActionButton.builder(Messages.raw("dialog-kill-yes"))
                .action(callback((view, p) -> p.performCommand("music kill confirm"))).build();
        show(player, Messages.raw("dialog-kill-title"),
                List.of(DialogBody.plainMessage(Messages.raw("dialog-kill-body"), WIDTH)), List.of(),
                DialogType.confirmation(yes, plain("dialog-kill-no")));
    }

    private static void show(Player player, Component title, List<DialogBody> body, List<DialogInput> inputs, DialogType type) {
        Dialog dialog = Dialog.create(factory -> factory.empty()
                .base(DialogBase.builder(title)
                        .body(body)
                        .inputs(inputs)
                        .canCloseWithEscape(true)
                        // close on click: the answer comes as a chat line or the next menu, never a "waiting" screen
                        .afterAction(DialogBase.DialogAfterAction.CLOSE)
                        .build())
                .type(type));
        // search results arrive on a LavaPlayer thread
        if (Bukkit.isPrimaryThread()) player.showDialog(dialog);
        else if (VoiceChatMedia.get().isEnabled()) Bukkit.getScheduler().runTask(VoiceChatMedia.get(), () -> player.showDialog(dialog));
    }

    private static void withQuery(Player player, DialogResponseView view, String subcommand) {
        String query = Objects.requireNonNullElse(view.getText("query"), "").strip();
        if (query.isEmpty()) {
            Messages.actionBar(player, "dialog-need-query");
            return;
        }
        player.performCommand("music " + subcommand + " " + query);
    }

    private static Object[] playing(AudioTrack track, int titleLength) {
        return new Object[]{
                "title", ModUtils.shorten(ModUtils.title(track.getInfo()), titleLength),
                "artist", ModUtils.shorten(ModUtils.artist(track.getInfo()), titleLength),
                "position", ModUtils.formatMMSS(track.getPosition()),
                "duration", ModUtils.formatMMSS(track.getDuration())
        };
    }

    private static ActionButton button(String labelKey, String tooltipKey, BiConsumer<DialogResponseView, Player> onClick) {
        ActionButton.Builder builder = ActionButton.builder(Messages.raw(labelKey)).width(SMALL_BUTTON).action(callback(onClick));
        if (tooltipKey != null) builder.tooltip(Messages.raw(tooltipKey));
        return builder.build();
    }

    /** A button that only closes the menu. */
    private static ActionButton plain(String labelKey) {
        return ActionButton.builder(Messages.raw(labelKey)).build();
    }

    private static ActionButton back() {
        return ActionButton.builder(Messages.raw("dialog-back")).action(callback((view, p) -> panel(p))).build();
    }

    private static DialogAction callback(BiConsumer<DialogResponseView, Player> onClick) {
        return DialogAction.customClick((view, audience) -> {
            if (audience instanceof Player player) onClick.accept(view, player);
        }, CALLBACK);
    }
}
