package io.github.subu19.voicechatmedia.audio;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class GroupSettingsManager {
    private static final ConcurrentHashMap<UUID, GroupSettingsManager> settings = new ConcurrentHashMap<>();

    public float bassboost = 0;
    public int volume = 100;
    // when the queue runs out, play a related video (YouTube's mix of the last one)
    public volatile boolean autoplay = false;
    // the links played lately, so autoplay doesn't go round in circles; guarded by itself
    final java.util.LinkedHashSet<String> played = new java.util.LinkedHashSet<>();

    void remember(String link) {
        if (link == null) return;
        synchronized (played) {
            played.remove(link);
            played.add(link);
            while (played.size() > 100) played.removeFirst();
        }
    }

    boolean playedLately(String link) {
        synchronized (played) {
            return played.contains(link);
        }
    }

    public static GroupSettingsManager getGroup(UUID id) {
        return GroupSettingsManager.settings.computeIfAbsent(id, (u) -> new GroupSettingsManager());
    }
}
