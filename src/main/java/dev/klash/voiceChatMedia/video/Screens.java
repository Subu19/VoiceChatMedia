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
    private final Map<String, long[]> sent = new HashMap<>();
    private final Map<String, Set<UUID>> viewers = new HashMap<>();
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
        sent.remove(screen.name);
        viewers.remove(screen.name);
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
                Math.clamp(plugin.getConfig().getLong("video.av-offset-ms", 0), -2000, 2000));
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

    /**
     * Every tick: tiles that changed go to the players near the screen; someone who just came in range gets every
     * tile. Players further away still see the server's own slow map updates of the frames.
     */
    private void send() {
        for (Screen screen : screens.values()) {
            List<Player> players = near(screen);
            Set<UUID> now = new HashSet<>();
            for (Player player : players) now.add(player.getUniqueId());
            long[] last = sent.computeIfAbsent(screen.name, n -> new long[screen.views.length]);
            Set<UUID> before = viewers.getOrDefault(screen.name, Set.of());
            for (int tile = 0; tile < screen.views.length; tile++) {
                long version = screen.version(tile);
                boolean changed = version != last[tile];
                last[tile] = version;
                for (Player player : players) {
                    if (changed || !before.contains(player.getUniqueId())) player.sendMap(screen.views[tile]);
                }
            }
            viewers.put(screen.name, now);
        }
    }
}
