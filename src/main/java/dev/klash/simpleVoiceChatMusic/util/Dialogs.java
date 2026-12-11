package dev.klash.simpleVoiceChatMusic.util;

import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.AudioTrackInfo;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import dev.klash.simpleVoiceChatMusic.audio.GroupManager;
import dev.klash.simpleVoiceChatMusic.audio.GroupSettingsManager;
import dev.klash.simpleVoiceChatMusic.audio.MusicManager;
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
        body.add(DialogBody.item(new ItemStack(track == null ? Material.JUKEBOX : paused ? Material.MUSIC_DISC_11 : Material.MUSIC_DISC_CAT))
                .description(DialogBody.plainMessage(status, WIDTH - 40))
                .showTooltip(false)
                .build());

        AudioTrack next = gm.getQueue().peek();
        if (next != null) {
            int more = gm.getQueue().size() - 1;
            body.add(DialogBody.plainMessage(Messages.raw(more > 0 ? "dialog-up-next-more" : "dialog-up-next",
                    "title", ModUtils.shorten(ModUtils.title(next.getInfo()), PANEL_TITLE_LENGTH), "count", more), WIDTH));
        }

        List<DialogInput> inputs = List.of(
                DialogInput.text("query", Messages.raw("dialog-query")).width(WIDTH).maxLength(256).build());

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

        show(player, Messages.raw("dialog-panel-title", "group", result.group().getName()), body, inputs,
                DialogType.multiAction(buttons).columns(4).exitAction(plain("dialog-close")).build());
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
        else if (SimpleVoiceChatMusic.get().isEnabled()) Bukkit.getScheduler().runTask(SimpleVoiceChatMusic.get(), () -> player.showDialog(dialog));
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
