package dev.klash.simpleVoiceChatMusic.audio;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class GroupSettingsManager {
    private static final ConcurrentHashMap<UUID, GroupSettingsManager> settings = new ConcurrentHashMap<>();

    public float bassboost = 0;
    public int volume = 100;

    public static GroupSettingsManager getGroup(UUID id) {
        return GroupSettingsManager.settings.computeIfAbsent(id, (u) -> new GroupSettingsManager());
    }
}
