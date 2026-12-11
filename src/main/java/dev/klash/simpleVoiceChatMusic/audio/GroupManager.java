package dev.klash.simpleVoiceChatMusic.audio;

import com.sedmelluq.discord.lavaplayer.filter.equalizer.EqualizerFactory;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import dev.klash.simpleVoiceChatMusic.SimpleVoiceChatMusic;
import dev.klash.simpleVoiceChatMusic.VoiceChatPlugin;
import dev.klash.simpleVoiceChatMusic.util.Messages;
import dev.klash.simpleVoiceChatMusic.util.ModUtils;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;

import static dev.klash.simpleVoiceChatMusic.util.Constants.BASS_BOOST;

public class GroupManager {
    private final Group group; // null = broadcast to everyone connected to voice chat
    private final AudioPlayer lavaplayer;
    private final Server server;
    private final BlockingQueue<AudioTrack> queue;
    private final GroupSettingsManager settingsStore;

    private final ConcurrentHashMap<UUID, StaticAudioChannel> connections = new ConcurrentHashMap<>();
    private final MutableAudioFrame currentFrame;
    private final EqualizerFactory equalizer = new EqualizerFactory();
    private final AtomicBoolean cleanedUp = new AtomicBoolean(false);

    // main thread only
    private final BossBar bossBar = BossBar.bossBar(Component.empty(), 0f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
    private final Set<UUID> bossBarViewers = new HashSet<>();
    private BukkitTask bossBarTask = null;

    private ScheduledFuture<?> audioFrameSendingTask = null;
    private ScheduledFuture<?> playerTrackingTask = null;
    private final ScheduledExecutorService executorService = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "SVCGroupMusicExecutor");
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler(
            (t, e) -> SimpleVoiceChatMusic.LOGGER.log(Level.SEVERE, "Uncaught exception in thread " + t.getName(), e)
        );

        return thread;
    });

    public GroupManager(Group group, AudioPlayer player, Server server) {
        this.group = group;
        this.server = server;
        this.lavaplayer = player;
        this.currentFrame = new MutableAudioFrame();
        this.settingsStore = GroupSettingsManager.getGroup(MusicManager.keyOf(group));

        // apply EQ
        this.lavaplayer.setFilterFactory(this.equalizer);
        this.lavaplayer.setFrameBufferDuration(500);

        // buffer for storing current opus frame
        ByteBuffer buffer = ByteBuffer.allocate(1024);
        currentFrame.setBuffer(buffer);

        this.queue = new LinkedBlockingQueue<>(Math.max(1, SimpleVoiceChatMusic.get().getConfig().getInt("max-queue-size", 100)));

        // register events
        player.addListener(new TrackScheduler(this));

        // schedule task
        startGroupTracking();
        startAudioFrameSending();

        if (SimpleVoiceChatMusic.get().isEnabled() && SimpleVoiceChatMusic.get().getConfig().getBoolean("now-playing-bossbar", true)) {
            this.bossBarTask = Bukkit.getScheduler().runTaskTimer(SimpleVoiceChatMusic.get(), this::updateBossBar, 1L, 20L);
        }

        // restore settings
        this.setVolume(this.settingsStore.volume);
        this.setBassBoost(this.settingsStore.bassboost);
    }

    private void startAudioFrameSending() {
        if (this.audioFrameSendingTask != null && !this.audioFrameSendingTask.isDone()) {
            // already started, so leave it.
            SimpleVoiceChatMusic.LOGGER.info("Not starting new audio frame sending task.");
            return;
        }

        if (this.audioFrameSendingTask != null && this.audioFrameSendingTask.isDone()) {
            // stop and restart
            SimpleVoiceChatMusic.LOGGER.info("Frame task in stuck state, attempting to revive");
            this.audioFrameSendingTask.cancel(true);
        }

        SimpleVoiceChatMusic.LOGGER.info("Starting new audio frame sending task.");
        this.audioFrameSendingTask = this.executorService.scheduleAtFixedRate(() -> {
            if (VoiceChatPlugin.voicechatServerApi == null) {
                return;
            }

            // check if playback is paused
            if (this.lavaplayer == null || this.lavaplayer.isPaused() || this.lavaplayer.getPlayingTrack() == null) {
                return;
            }

            try {
                if (lavaplayer.provide(this.currentFrame)) {
                    for (StaticAudioChannel channel : connections.values()) {
                        channel.send(this.currentFrame.getData());
                    }
                }
            } catch (RuntimeException e) {
                // an uncaught exception would cancel the fixed-rate task forever
                SimpleVoiceChatMusic.LOGGER.log(Level.WARNING, "Failed to send audio frame", e);
            }
        }, 1000L, 20L, TimeUnit.MILLISECONDS);
    }

    private void startGroupTracking() {
        this.playerTrackingTask = executorService.scheduleAtFixedRate(() -> {
            try {
                trackGroupMembers();
            } catch (RuntimeException e) {
                SimpleVoiceChatMusic.LOGGER.log(Level.WARNING, "Failed to update group members", e);
            }
        }, 0L, 100L, TimeUnit.MILLISECONDS);
    }

    private void trackGroupMembers() {
            if (VoiceChatPlugin.voicechatServerApi == null) return;

            HashSet<UUID> uuids = new HashSet<>();

            for (Player serverPlayer : server.getOnlinePlayers()) {
                VoicechatConnection playerConnection = VoiceChatPlugin.voicechatServerApi.getConnectionOf(serverPlayer.getUniqueId());

                if (playerConnection == null || !playerConnection.isConnected()) continue;
                Group playerGroup = playerConnection.getGroup();
                if (this.group != null && (playerGroup == null || !playerGroup.getId().equals(this.group.getId()))) continue;

                uuids.add(serverPlayer.getUniqueId());

                connections.computeIfAbsent(
                    serverPlayer.getUniqueId(),
                    (uuid) -> {
                        StaticAudioChannel channel = VoiceChatPlugin.voicechatServerApi.createStaticAudioChannel(
                            UUID.randomUUID(),
                            VoiceChatPlugin.voicechatServerApi.fromServerLevel(serverPlayer.getWorld()),
                            playerConnection
                        );

                        if (channel == null) return null;
                        channel.setCategory(VoiceChatPlugin.MUSIC_CATEGORY);

                        return channel;
                    }
                );
            }

            // now remove all that aren't here anymore
            for (UUID uuid : connections.keySet()) {
                if (uuids.contains(uuid)) continue;
                connections.remove(uuid);
            }

            // clean up if no players
            if (this.connections.isEmpty()) {
                SimpleVoiceChatMusic.LOGGER.info((this.group == null ? "Broadcast" : "Group " + this.group.getName()) + " is now empty. Cleaning up...");
                this.cleanup(false);
            }

            // stop if no songs queued
            // if (this.lavaplayer.getPlayingTrack() == null && this.queue.isEmpty() && this.audioFrameSendingTask != null) {
            //     SimpleVoiceChatMusic.LOGGER.info("Pausing playback in {} due to empty queue", this.group.getName());
            //     this.audioFrameSendingTask.cancel(false);
            //     this.audioFrameSendingTask = null;
            // }
    }

    /** Whether the track started immediately, joined the queue, or was rejected because the queue is full. */
    public enum EnqueueResult { STARTED, QUEUED, FULL }

    public EnqueueResult enqueueSong(AudioTrack track) {
        // a load can finish after this manager was cleaned up; hand the track to the group's live manager
        if (cleanedUp.get()) {
            GroupManager live = MusicManager.getInstance().getGroup(group, server);
            return live != this ? live.enqueueSong(track) : EnqueueResult.FULL;
        }

        // noInterrupt true => false return if smth already playing
        //                     true return if nothing playing
        if (lavaplayer.startTrack(track, true)) return EnqueueResult.STARTED;
        return this.queue.offer(track) ? EnqueueResult.QUEUED : EnqueueResult.FULL;
    }

    public BlockingQueue<AudioTrack> getQueue() {
        return queue;
    }

    public void nextTrack() {
        // ensure this happens in the correct thread
        this.executorService.execute(() -> {
            // poll returns track or null
            // if null, lavaplayer stops
            AudioTrack track = queue.poll();
            lavaplayer.startTrack(track, false);

            // revive task if needed
            if (track != null) {
                this.startAudioFrameSending();
            } else {
                // no more songs to play, so quit and say goodbye
                this.cleanup(true);
            }
        });
    }

    public AudioPlayer getPlayer() {
        return this.lavaplayer;
    }

    public void broadcast(Component text) {
        // scheduling on a disabled plugin throws, which used to abort shutdown cleanup
        if (!SimpleVoiceChatMusic.get().isEnabled()) return;
        if (Messages.isBlank(text)) return;
        // execute on main thread
        Bukkit.getScheduler().runTask(SimpleVoiceChatMusic.get(), ()->{
            Player[] players = server.getOnlinePlayers().stream().filter(
                    (player) -> this.connections.containsKey(player.getUniqueId())
            ).toArray(Player[]::new);

            for (Player player : players) {
                player.sendMessage(text);
            }
        });
    }

    /** Shows the song and its progress at the top of the screen of everyone listening. Runs every second. */
    private void updateBossBar() {
        AudioTrack track = cleanedUp.get() ? null : lavaplayer.getPlayingTrack();
        Set<UUID> listeners = track == null ? Set.of() : connections.keySet();

        for (var it = bossBarViewers.iterator(); it.hasNext(); ) {
            UUID uuid = it.next();
            if (listeners.contains(uuid)) continue;
            Player player = Bukkit.getPlayer(uuid);
            if (player != null) player.hideBossBar(bossBar);
            it.remove();
        }
        if (cleanedUp.get()) {
            if (bossBarTask != null) bossBarTask.cancel();
            return;
        }
        if (track == null) return;

        boolean paused = lavaplayer.isPaused();
        long duration = track.getDuration();
        boolean live = duration <= 0 || duration >= TimeUnit.DAYS.toMillis(1);
        bossBar.name(Messages.raw(paused ? "bossbar-paused" : "bossbar",
                "title", ModUtils.shorten(ModUtils.title(track.getInfo()), 40),
                "artist", ModUtils.artist(track.getInfo()),
                "position", ModUtils.formatMMSS(track.getPosition()),
                "duration", ModUtils.formatMMSS(duration)));
        bossBar.progress(live ? 1f : Math.clamp((float) track.getPosition() / duration, 0f, 1f));
        bossBar.color(paused ? BossBar.Color.YELLOW : BossBar.Color.PURPLE);

        for (UUID uuid : listeners) {
            if (bossBarViewers.contains(uuid)) continue;
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) continue;
            player.showBossBar(bossBar);
            bossBarViewers.add(uuid);
        }
    }

    /** @param announce whether to tell the listeners the queue finished, rather than just tearing down */
    public void cleanup(boolean announce) {
        if (!cleanedUp.compareAndSet(false, true)) return;
        if (announce) this.broadcast(Messages.get("queue-finished"));
        if (this.audioFrameSendingTask != null) this.audioFrameSendingTask.cancel(true);
        this.lavaplayer.destroy();
        MusicManager.getInstance().deleteGroup(this.group, this);
        if (this.playerTrackingTask != null) this.playerTrackingTask.cancel(false);
        this.executorService.shutdown();
        // otherwise the boss bar task tidies up on its next run; on plugin disable it won't get one
        if (Bukkit.isPrimaryThread()) updateBossBar();
    }

    public void setBassBoost(float percentage) {
        this.settingsStore.bassboost = percentage;
        final float multiplier = percentage / 100.00f;

        for (int i = 0; i < BASS_BOOST.length; i++) {
            this.equalizer.setGain(i, BASS_BOOST[i] * multiplier);
        }
    }

    public void setVolume(int volume) {
        this.settingsStore.volume = volume;
        this.getPlayer().setVolume(volume);
    }

    public final GroupSettingsManager getSettingsStore() {
        return this.settingsStore;
    }
}
