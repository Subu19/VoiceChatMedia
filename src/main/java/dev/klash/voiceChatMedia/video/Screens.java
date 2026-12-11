package dev.klash.voiceChatMedia.video;

import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import dev.klash.voiceChatMedia.VoiceChatMedia;
import dev.klash.voiceChatMedia.VoiceChatPlugin;
import dev.klash.voiceChatMedia.audio.MusicManager;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapPalette;
import org.bukkit.map.MapView;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.util.BoundingBox;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;

/** All screens and what they play: saved in screens.yml, sent to the players near them every tick. Main thread unless noted. */
public final class Screens {
    private final VoiceChatMedia plugin;
    private final File file;
    private final NamespacedKey key;
    private final Map<String, Screen> screens = new ConcurrentHashMap<>();
    private final List<Integer> freeMapIds = new ArrayList<>(); // from removed screens, reused so map_*.dat doesn't grow
    private volatile Dither dither;
    private volatile byte black;

    // sender state, main thread only
    private final Map<UUID, Viewer> viewers = new HashMap<>();
    private final Map<String, ScreenPlayer> players = new ConcurrentHashMap<>();

    public Screens(VoiceChatMedia plugin) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), "screens.yml");
        this.key = new NamespacedKey(plugin, "screen");
        reload();
        load();
        Bukkit.getScheduler().runTaskTimer(plugin, this::send, 1L, 1L);
    }

    @SuppressWarnings("deprecation") // the byte palette is what maps are made of
    private static int[] palette() {
        List<Integer> colours = new ArrayList<>();
        for (int i = 0; i < 256; i++) {
            try {
                java.awt.Color colour = MapPalette.getColor((byte) i);
                colours.add(colour.getAlpha() < 128 ? -1 : colour.getRGB() & 0xFFFFFF);
            } catch (IndexOutOfBoundsException end) {
                break;
            }
        }
        return colours.stream().mapToInt(Integer::intValue).toArray();
    }

    /** Applies config.yml's video.dither (the other video settings are read when used). Videos playing keep theirs. */
    public void reload() {
        dither = new Dither(palette(), !"none".equalsIgnoreCase(plugin.getConfig().getString("video.dither", "bayer")));
        black = dither.nearest(0, 0, 0);
    }

    public Dither dither() {
        return dither;
    }

    public byte black() {
        return black;
    }

    public Collection<Screen> all() {
        return screens.values();
    }

    public Screen get(String name) {
        return screens.get(name.toLowerCase(Locale.ROOT));
    }

    // ─── storage ───

    private void load() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        freeMapIds.addAll(yaml.getIntegerList("free-map-ids"));
        ConfigurationSection section = yaml.getConfigurationSection("screens");
        if (section == null) return;
        for (String name : section.getKeys(false)) {
            ConfigurationSection s = section.getConfigurationSection(name);
            if (s == null) continue;
            try {
                Screen screen = new Screen(name, s.getString("world"), s.getInt("x"), s.getInt("y"), s.getInt("z"),
                        BlockFace.valueOf(s.getString("facing")), s.getInt("width"), s.getInt("height"),
                        s.getIntegerList("maps").stream().mapToInt(Integer::intValue).toArray());
                if (screen.mapIds.length != screen.width * screen.height) throw new IllegalArgumentException("wrong number of maps");
                for (int tile = 0; tile < screen.mapIds.length; tile++) {
                    MapView view = Bukkit.getMap(screen.mapIds[tile]);
                    if (view == null) throw new IllegalArgumentException("map " + screen.mapIds[tile] + " no longer exists");
                    screen.attach(view, tile);
                }
                screens.put(name, screen);
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Skipping screen " + name + " in screens.yml: " + e.getMessage());
            }
        }
    }

    private void save() {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("free-map-ids", freeMapIds);
        for (Screen screen : screens.values()) {
            String path = "screens." + screen.name;
            yaml.set(path + ".world", screen.world);
            yaml.set(path + ".x", screen.x);
            yaml.set(path + ".y", screen.y);
            yaml.set(path + ".z", screen.z);
            yaml.set(path + ".facing", screen.facing.name());
            yaml.set(path + ".width", screen.width);
            yaml.set(path + ".height", screen.height);
            yaml.set(path + ".maps", java.util.Arrays.stream(screen.mapIds).boxed().toList());
        }
        try {
            yaml.save(file);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not save screens.yml", e);
        }
    }

    // ─── commands ───

    /**
     * Builds a wall of frames between two selected corners: blocks clicked on the same side of one flat wall, any size.
     * Returns null, or the messages.yml key of the problem.
     */
    public String create(String name, Block a, BlockFace faceA, Block b, BlockFace faceB) {
        name = name.toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]{1,32}")) return "screen-bad-name";
        if (screens.containsKey(name)) return "screen-exists";
        boolean wallFace = faceA == BlockFace.NORTH || faceA == BlockFace.SOUTH || faceA == BlockFace.EAST || faceA == BlockFace.WEST;
        boolean samePlane = faceA.getModX() != 0 ? a.getX() == b.getX() : a.getZ() == b.getZ();
        if (!wallFace || faceA != faceB || !a.getWorld().equals(b.getWorld()) || !samePlane) return "screen-not-flat";

        BlockFace right = Screen.right(faceA);
        int columnA = a.getX() * right.getModX() + a.getZ() * right.getModZ();
        int columnB = b.getX() * right.getModX() + b.getZ() * right.getModZ();
        int width = Math.abs(columnA - columnB) + 1, height = Math.abs(a.getY() - b.getY()) + 1;
        if (width * height > plugin.getConfig().getInt("video.max-maps", 48)) return "screen-too-big";
        Block left = columnA <= columnB ? a : b;
        BlockFace face = faceA;
        World world = a.getWorld();
        Screen screen = new Screen(name, world.getName(), left.getX(), Math.max(a.getY(), b.getY()), left.getZ(), face,
                width, height, new int[width * height]);
        for (int tile = 0; tile < width * height; tile++) {
            Block wall = screen.wallBlock(world, tile);
            Block space = wall.getRelative(face);
            if (!wall.getType().isSolid() || !space.getType().isAir()
                    || !world.getNearbyEntities(BoundingBox.of(space), e -> e instanceof Hanging).isEmpty()) {
                return "screen-blocked";
            }
        }

        for (int tile = 0; tile < width * height; tile++) {
            MapView view = freeMapIds.isEmpty() ? null : Bukkit.getMap(freeMapIds.removeFirst());
            if (view == null) view = Bukkit.createMap(world);
            screen.mapIds[tile] = view.getId();
            screen.attach(view, tile);
            ItemStack item = new ItemStack(Material.FILLED_MAP);
            MapMeta meta = (MapMeta) item.getItemMeta();
            meta.setMapView(view);
            item.setItemMeta(meta);
            Location at = screen.wallBlock(world, tile).getRelative(face).getLocation();
            String screenName = name;
            world.spawn(at, ItemFrame.class, frame -> {
                frame.setFacingDirection(face, true);
                frame.setItem(item, false);
                frame.setVisible(false);
                frame.setFixed(true);
                frame.setInvulnerable(true);
                frame.getPersistentDataContainer().set(key, PersistentDataType.STRING, screenName);
            });
        }
        screen.publish(screen.blank(black));
        screens.put(name, screen);
        save();
        return null;
    }

    // shortcut: only frames in loaded chunks are removed, so run it near the screen; track frame UUIDs if that bites
    public boolean remove(String name) {
        Screen screen = screens.remove(name.toLowerCase(Locale.ROOT));
        if (screen == null) return false;
        ScreenPlayer player = players.get(screen.name);
        if (player != null) player.close();
        World world = screen.bukkitWorld();
        if (world != null) {
            double reach = Math.max(screen.width, screen.height) + 2;
            for (Entity entity : world.getNearbyEntities(screen.center(world), reach, reach, reach)) {
                if (entity instanceof ItemFrame && screen.name.equals(entity.getPersistentDataContainer().get(key, PersistentDataType.STRING))) {
                    entity.remove();
                }
            }
        }
        for (int id : screen.mapIds) freeMapIds.add(id);
        save();
        return true;
    }

    // ─── playing ───

    /** What the screen is playing, or null. Thread-safe. */
    public ScreenPlayer player(Screen screen) {
        return players.get(screen.name);
    }

    /** The screen's player, made if needed, with its sound coming from the screen through voice chat. Main thread. */
    public ScreenPlayer playerFor(Screen screen) {
        ScreenPlayer existing = players.get(screen.name);
        if (existing != null) return existing;
        Consumer<byte[]> sound = frame -> {
        };
        VoicechatServerApi api = VoiceChatPlugin.voicechatServerApi;
        World world = screen.bukkitWorld();
        if (api != null && world != null) {
            Location c = screen.center(world);
            LocationalAudioChannel channel = api.createLocationalAudioChannel(UUID.randomUUID(), api.fromServerLevel(world),
                    api.createPosition(c.getX(), c.getY(), c.getZ()));
            if (channel != null) {
                channel.setCategory(VoiceChatPlugin.MUSIC_CATEGORY);
                channel.setDistance((float) range());
                sound = channel::send;
            }
        } else {
            plugin.getLogger().warning("Simple Voice Chat isn't connected: screen " + screen.name + " plays without sound");
        }
        MusicManager music = MusicManager.getInstance();
        ScreenPlayer[] made = new ScreenPlayer[1];
        made[0] = new ScreenPlayer(music.playerManager, music.ytDlp, screen, dither, black, settings(), sound,
                () -> players.remove(screen.name, made[0]));
        players.put(screen.name, made[0]);
        return made[0];
    }

    /** Stops every screen; on plugin disable. */
    public void stopAll() {
        for (ScreenPlayer player : List.copyOf(players.values())) player.close();
    }

    private VideoSession.Settings settings() {
        return new VideoSession.Settings(Math.clamp(plugin.getConfig().getInt("video.fps", 20), 1, 20),
                plugin.getConfig().getInt("video.max-height", 480),
                // more than this restarts ffmpeg on every frame (see VideoSession's drift limits)
                Math.clamp(plugin.getConfig().getLong("video.av-offset-ms", 0), -2000, 2000),
                // a power of two, so it divides a map's 128 pixels
                Integer.highestOneBit(Math.clamp(plugin.getConfig().getInt("video.pixel-size", 2), 1, 4)));
    }

    private double range() {
        return plugin.getConfig().getDouble("video.view-distance", 48);
    }

    /** Players within view distance of the screen: they see the video and hear it. Main thread. */
    public List<Player> near(Screen screen) {
        World world = screen.bukkitWorld();
        if (world == null) return List.of();
        Location center = screen.center(world);
        double range = range();
        List<Player> near = new ArrayList<>();
        for (Player player : world.getPlayers()) {
            if (player.getLocation().distanceSquared(center) <= range * range) near.add(player);
        }
        return near;
    }

    /** The closest screen within view distance, or null. Main thread. */
    public Screen nearest(Player player) {
        Screen best = null;
        double bestDistance = range() * range();
        for (Screen screen : screens.values()) {
            World world = screen.bukkitWorld();
            if (world == null || !world.equals(player.getWorld())) continue;
            double distance = player.getLocation().distanceSquared(screen.center(world));
            if (distance <= bestDistance) {
                best = screen;
                bestDistance = distance;
            }
        }
        return best;
    }

    /** The screen this item frame is part of, or null. */
    public Screen of(Entity entity) {
        if (!(entity instanceof ItemFrame)) return null;
        String name = entity.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return name == null ? null : screens.get(name);
    }

    // ─── sending ───

    // a player's budget can save up at most this many ticks: the most map data that can sit in their connection at once
    private static final int BURST_TICKS = 5;

    /** What one player was sent: their bandwidth budget, and per screen the tile versions they have. */
    private static final class Viewer {
        double budget;
        final Map<String, long[]> sent = new HashMap<>();
        final Map<String, int[]> cursor = new HashMap<>();
        final Set<String> near = new HashSet<>(); // screens in range this tick
    }

    /**
     * Every tick: the tiles that changed go to each player near the screen, as many as their bandwidth budget
     * (video.max-mbps-per-player) allows. The rest wait, never queue: a slow connection gets fewer frames, not lag.
     * Someone who just came in range starts with every tile stale.
     */
    private void send() {
        double perTick = Math.max(0.1, plugin.getConfig().getDouble("video.max-mbps-per-player", 8)) * 1_000_000 / 8 / 20;
        Map<UUID, Viewer> now = new HashMap<>();
        for (Screen screen : screens.values()) {
            for (Player player : near(screen)) {
                Viewer viewer = now.get(player.getUniqueId());
                if (viewer == null) {
                    viewer = viewers.getOrDefault(player.getUniqueId(), new Viewer());
                    // at least one whole tile can always be saved up, or a low cap would never send anything
                    viewer.budget = Math.min(viewer.budget + perTick, Math.max(perTick * BURST_TICKS, Screen.TILE * Screen.TILE + 64));
                    viewer.near.clear();
                    now.put(player.getUniqueId(), viewer);
                }
                viewer.near.add(screen.name);
                long[] sent = viewer.sent.computeIfAbsent(screen.name, n -> fresh(screen.views.length));
                int[] cursor = viewer.cursor.computeIfAbsent(screen.name, n -> new int[1]);
                long[] versions = new long[screen.views.length];
                int[] sizes = new int[screen.views.length];
                for (int tile = 0; tile < versions.length; tile++) {
                    versions[tile] = screen.version(tile);
                    sizes[tile] = screen.size(tile);
                }
                viewer.budget = pick(versions, sizes, sent, cursor, viewer.budget, tile -> player.sendMap(screen.views[tile]));
            }
        }
        // whoever left a screen's range gets all its tiles again when they come back
        for (Viewer viewer : now.values()) {
            viewer.sent.keySet().retainAll(viewer.near);
            viewer.cursor.keySet().retainAll(viewer.near);
        }
        viewers.clear();
        viewers.putAll(now);
    }

    private static long[] fresh(int tiles) {
        long[] sent = new long[tiles];
        Arrays.fill(sent, -1);
        return sent;
    }

    /**
     * Sends the stale tiles (sent[t] != versions[t]) that fit the budget, starting at cursor[0] and going round, so
     * every tile gets its turn. Stops at the first tile that doesn't fit and starts there next time. Returns the
     * budget left. Pure apart from {@code send}; checked by SourceCheck.
     */
    static double pick(long[] versions, int[] sizes, long[] sent, int[] cursor, double budget, java.util.function.IntConsumer send) {
        int tiles = versions.length;
        for (int i = 0; i < tiles; i++) {
            int tile = (cursor[0] + i) % tiles;
            if (sent[tile] == versions[tile]) continue;
            if (budget < sizes[tile]) {
                cursor[0] = tile;
                return budget;
            }
            send.accept(tile);
            sent[tile] = versions[tile];
            budget -= sizes[tile];
        }
        return budget;
    }
}
