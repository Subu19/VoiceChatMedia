package io.github.subu19.voicechatmedia.video;

import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import io.github.subu19.voicechatmedia.VoiceChatMedia;
import io.github.subu19.voicechatmedia.VoiceChatPlugin;
import io.github.subu19.voicechatmedia.audio.MusicManager;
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
import org.bukkit.entity.GlowItemFrame;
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
        for (Screen screen : screens.values()) showIdle(screen); // messages.yml may have changed
    }

    /** Draws the screen's idle card, and shows it unless something is playing. */
    private void showIdle(Screen screen) {
        try {
            screen.idle(idleCard(screen));
        } catch (RuntimeException | Error e) { // a server without fonts: plain black is fine
            plugin.getLogger().warning("Couldn't draw the idle picture of screen " + screen.name + ": " + e);
        }
        if (players.get(screen.name) == null) screen.publish(screen.idle(black));
    }

    /**
     * What a screen shows when nothing plays: idle-&lt;screen&gt;.png or idle.png from the plugin folder if there is one
     * (fitted into the 16:9 area), else the {@link IdleCard} with idle-logo.png (if there is one) and messages.yml's
     * screen-idle-title and screen-idle. Sent only once, so it's drawn at full detail with error diffusion.
     */
    private byte[] idleCard(Screen screen) {
        int width = screen.pixelWidth(), height = screen.pixelHeight();
        int[] box = screen.videoBox();
        java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(java.awt.RenderingHints.KEY_RENDERING, java.awt.RenderingHints.VALUE_RENDER_QUALITY);
            java.io.File custom = new java.io.File(plugin.getDataFolder(), "idle-" + screen.name + ".png");
            if (!custom.isFile()) custom = new java.io.File(plugin.getDataFolder(), "idle.png");
            java.awt.image.BufferedImage picture = readImage(custom);
            if (picture != null) {
                double fit = Math.min((double) box[2] / picture.getWidth(), (double) box[3] / picture.getHeight());
                int w = (int) (picture.getWidth() * fit), h = (int) (picture.getHeight() * fit);
                // shortcut: one bicubic pass blurs big downscales a little; scale in halves if posters look soft
                g.drawImage(picture, box[0] + (box[2] - w) / 2, box[1] + (box[3] - h) / 2, w, h, null);
                return toMap(image, width, height, g);
            }
            java.awt.image.BufferedImage logo = readImage(new java.io.File(plugin.getDataFolder(), "idle-logo.png"));
            // the whole wall, not just the video's 16:9 area: a still picture has no shape to keep
            java.awt.image.BufferedImage card = IdleCard.draw(width, height, new int[]{0, 0, width, height}, logo,
                    plain("screen-idle-title", screen.name), plain("screen-idle", screen.name), screen.name.hashCode());
            g.drawImage(card, 0, 0, null);
            return toMap(image, width, height, g);
        } finally {
            g.dispose();
        }
    }

    /** The picture in the file, or null if there's none or it can't be read (said in the console). */
    private java.awt.image.BufferedImage readImage(java.io.File file) {
        if (!file.isFile()) return null;
        try {
            return javax.imageio.ImageIO.read(file);
        } catch (IOException e) {
            plugin.getLogger().warning("Couldn't read " + file.getName() + ": " + e.getMessage());
            return null;
        }
    }

    /** A messages.yml line as plain text, for drawing. */
    private static String plain(String key, String name) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(io.github.subu19.voicechatmedia.util.Messages.raw(key, "name", name));
    }

        private byte[] toMap(java.awt.image.BufferedImage image, int width, int height, java.awt.Graphics2D g) {
        g.dispose();
        byte[] rgb = new byte[width * height * 3];
        int[] pixels = image.getRGB(0, 0, width, height, null, 0, width);
        for (int i = 0; i < pixels.length; i++) {
            rgb[i * 3] = (byte) (pixels[i] >> 16);
            rgb[i * 3 + 1] = (byte) (pixels[i] >> 8);
            rgb[i * 3 + 2] = (byte) pixels[i];
        }
        byte[] out = new byte[width * height];
        dither.applyDiffused(rgb, width, height, out);
        return out;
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
                showIdle(screen); // a fresh Screen's frame is all 0, which is see-through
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
            hang(screen, world, tile);
        }
        screens.put(name, screen);
        showIdle(screen);
        save();
        return null;
    }

    private static ItemStack mapItem(MapView view) {
        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(view);
        item.setItemMeta(meta);
        return item;
    }

    /** Hangs the tile's map on an invisible glow item frame: maps in plain frames go dark at night. */
    private void hang(Screen screen, World world, int tile) {
        hidden.remove(screen.name); // the new frame is visible to everyone: fence() hides it again from the far ones
        Location at = screen.wallBlock(world, tile).getRelative(screen.facing).getLocation();
        ItemStack item = mapItem(Bukkit.getMap(screen.mapIds[tile]));
        world.spawn(at, GlowItemFrame.class, frame -> {
            frame.setFacingDirection(screen.facing, true);
            frame.setItem(item, false);
            frame.setVisible(false);
            frame.setFixed(true);
            frame.setInvulnerable(true);
            frame.getPersistentDataContainer().set(key, PersistentDataType.STRING, screen.name);
        });
    }

    /**
     * Puts back the screen's frames that are gone (/kill, other plugins) or hold the wrong item, and swaps plain frames
     * (older screens) for glow ones. Skips tiles whose entities aren't loaded, so it never doubles a frame.
     * Main thread. Returns how many couldn't be hung (the wall behind them is gone).
     */
    public int repair(Screen screen) {
        World world = screen.bukkitWorld();
        if (world == null) return 0;
        int failed = 0;
        for (int tile = 0; tile < screen.mapIds.length; tile++) {
            Block space = screen.wallBlock(world, tile).getRelative(screen.facing);
            if (!world.isChunkLoaded(space.getX() >> 4, space.getZ() >> 4) || !space.getChunk().isEntitiesLoaded()) continue;
            MapView view = Bukkit.getMap(screen.mapIds[tile]);
            if (view == null) continue;
            boolean hung = false;
            for (Entity entity : world.getNearbyEntities(BoundingBox.of(space), e -> e instanceof ItemFrame
                    && screen.name.equals(e.getPersistentDataContainer().get(key, PersistentDataType.STRING)))) {
                if (hung || !(entity instanceof GlowItemFrame frame)) {
                    entity.remove(); // a plain frame, or a second one
                    continue;
                }
                hung = true;
                if (!(frame.getItem().getItemMeta() instanceof MapMeta meta) || meta.getMapView() == null
                        || meta.getMapView().getId() != view.getId()) {
                    frame.setItem(mapItem(view), false);
                }
            }
            if (hung) continue;
            try {
                hang(screen, world, tile);
            } catch (IllegalArgumentException noWall) {
                if (failed++ == 0) plugin.getLogger().warning("Screen " + screen.name + ": can't hang a frame at "
                        + space.getX() + " " + space.getY() + " " + space.getZ() + ": " + noWall.getMessage());
            }
        }
        return failed;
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
                channels.put(screen.name, channel);
                sound = channel::send;
            }
        } else {
            plugin.getLogger().warning("Simple Voice Chat isn't connected: screen " + screen.name + " plays without sound");
        }
        MusicManager music = MusicManager.getInstance();
        ScreenPlayer[] made = new ScreenPlayer[1];
        made[0] = new ScreenPlayer(music.playerManager, music.ytDlp, screen, dither, black, settings(), sound,
                () -> {
                    if (players.remove(screen.name, made[0])) channels.remove(screen.name);
                });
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
    // the longest a player waits to save up for a whole frame before getting part of it
    private static final int WAIT_TICKS = 10;
    // every tile goes whole to each viewer at least this often, in case their map got out of step with what we think it shows
    private static final int FULL_EVERY_TICKS = 200;
    private int ticks;
    private final Map<UUID, Link> links = new HashMap<>(); // each player's learned rate, kept while they're online
    private final Map<String, Pace> paces = new HashMap<>();
    private final Map<String, LocationalAudioChannel> channels = new ConcurrentHashMap<>(); // so a reload's view-distance reaches the sound
    private final Map<String, Set<UUID>> audiences = new HashMap<>(); // per screen, who gets the video
    private final Map<String, Set<UUID>> hidden = new HashMap<>(); // per screen, the players its frames are hidden from
    private boolean warnedSend;

    /** What one player was sent: their bandwidth budget, and per screen what their maps show. */
    private static final class Viewer {
        double budget;
        double rate; // what their budget grows by each tick
        final Map<String, Seen> seen = new HashMap<>();
        final Set<String> near = new HashSet<>(); // screens they're in the audience of this tick
        final Set<String> watched = new HashSet<>(); // screens they looked at this second
        final Set<String> limited = new HashSet<>(); // screens that had tiles left over for them this second
    }

    /** What a player's maps of one screen show: per tile the version and the frame it came from, and when it was sent. */
    private static final class Seen {
        final long[] sent;
        final byte[][] have;
        final int[] at;
        final int[] wholeAt; // when the tile last went whole
        int waited; // ticks spent saving up for a whole frame

        Seen(int tiles) {
            sent = new long[tiles];
            Arrays.fill(sent, -1);
            have = new byte[tiles][];
            at = new int[tiles];
            wholeAt = new int[tiles];
        }
    }

    /**
     * A player's connection, learned while they watch (AIMD, like TCP): the rate grows while they want more and their
     * connection keeps up, and is cut when it doesn't: bytes piling up in their connection (seen at once), or their
     * ping climbing above its lowest (Paper's 5 s average, so slower). Pure; checked by VideoCheck.
     */
    static final class Link {
        static final double START = 4e6 / 8 / 20, STEP = 0.5e6 / 8 / 20, FLOOR = 0.5e6 / 8 / 20; // bytes per tick
        double rate = START;
        int baseline = -1; // lowest ping lately: the connection with nothing queued
        int calm; // seconds before another cut, so one lag spike isn't cut for several times
        boolean limited; // wanted more than the rate this second
        long backlog; // most bytes seen waiting in their connection this second, -1 if unknown

        /** Once a second, with the player's ping and video.max-mbps-per-player in bytes per tick. */
        void update(int ping, double ceiling) {
            // creeps up 1 ms a second, so a slower route after a reconnect isn't taken for lag forever
            if (ping > 0) baseline = baseline < 0 ? ping : Math.min(baseline + 1, ping);
            if (calm > 0) calm--;
            // a quarter second of their rate still waiting to go out: we're sending faster than it drains
            boolean piling = backlog > Math.max(32 * 1024, rate * 5);
            boolean slow = ping > 0 && ping > baseline + Math.max(40, baseline / 2);
            if (piling || slow) {
                if (calm == 0) {
                    rate *= 0.7;
                    calm = piling ? 2 : 5;
                }
            } else if (limited && calm == 0) {
                rate += STEP;
            }
            rate = Math.clamp(rate, Math.min(FLOOR, ceiling), ceiling);
            limited = false;
            backlog = 0;
        }
    }

    /** A screen's frame rate, picked for the people watching it. */
    private static final class Pace {
        int calm; // seconds before the next change
        int tight; // seconds in a row most viewers were short of budget
        int easy; // seconds in a row most viewers took every frame
    }

    /**
     * Once a second: the screen's frame step (1 = every frame, 2 = every other, ...). Fewer whole frames look better
     * than every frame half-sent (torn), and cost the server less. Goes up when most viewers were short of budget for
     * 3 seconds in a row or the server's ticks are slow; down after 15 easy seconds, to try for more. Pure; checked by VideoCheck.
     */
    static int nextStep(int step, int tight, int easy, double mspt) {
        if ((tight >= 3 || mspt > 45) && step < 4) return step + 1;
        if (step > 1 && easy >= 15 && mspt < 35) return step - 1;
        return step;
    }

    /**
     * In front of the wall and facing towards it (some corner within 90 degrees of where they look, which for a flat
     * rectangle means some part of it is): else they can't see it. Sizes in blocks.
     */
    static boolean watching(org.bukkit.util.Vector eye, org.bukkit.util.Vector look, org.bukkit.util.Vector center, BlockFace facing,
                            double width, double height) {
        org.bukkit.util.Vector to = center.clone().subtract(eye);
        if (to.getX() * facing.getModX() + to.getZ() * facing.getModZ() >= 0) return false;
        BlockFace right = Screen.right(facing);
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                org.bukkit.util.Vector corner = to.clone().add(new org.bukkit.util.Vector(right.getModX() * sx * width / 2, sy * height / 2, right.getModZ() * sx * width / 2));
                if (corner.dot(look) > 0) return true;
            }
        }
        return false;
    }

    /**
     * Which of the stale tiles (in the order to send them) go now. All of them if the budget covers it, so the player
     * sees whole frames; nothing if it soon will (mayWait and the total fits what can be saved up), to save up for the
     * whole frame; else as many as fit, in order. Pure; checked by VideoCheck.
     */
    static List<Integer> choose(int[] tiles, int[] costs, double budget, double cap, boolean mayWait) {
        long total = 0;
        for (int cost : costs) total += cost;
        List<Integer> chosen = new ArrayList<>();
        if (total > budget && mayWait && total <= cap) return chosen;
        for (int i = 0; i < tiles.length; i++) {
            if (costs[i] > budget) continue;
            chosen.add(tiles[i]);
            budget -= costs[i];
        }
        return chosen;
    }

    /** Who gets the screen's video: players in range, at most video.max-viewers-per-screen. Whoever has a place keeps it. */
    private Set<UUID> audience(Screen screen, List<Player> near, Location center) {
        Set<UUID> audience = audiences.computeIfAbsent(screen.name, n -> new HashSet<>());
        int max = plugin.getConfig().getInt("video.max-viewers-per-screen", 0);
        Set<UUID> inRange = new HashSet<>();
        for (Player player : near) inRange.add(player.getUniqueId());
        audience.retainAll(inRange);
        if (max <= 0) {
            audience.addAll(inRange);
            return audience;
        }
        List<Player> closest = new ArrayList<>(near);
        closest.sort(java.util.Comparator.comparingDouble(p -> p.getLocation().distanceSquared(center)));
        for (Player player : closest) {
            if (audience.size() >= max) break;
            audience.add(player.getUniqueId());
        }
        return audience;
    }

    /**
     * Every tick: what changed goes to each player in a screen's audience who is looking at it, as much as their
     * bandwidth budget allows (their {@link Link} rate, halved in the far half of the view distance). Only the changed
     * rectangle of each map is sent. The rest waits, never queues: a slow connection gets fewer frames, not lag.
     * Someone who just came in range gets everything. Once a second the rates and the screens' frame steps are adjusted.
     */
    private void send() {
        double ceiling = Math.max(0.1, plugin.getConfig().getDouble("video.max-mbps-per-player", 20)) * 1_000_000 / 8 / 20;
        double range = range();
        boolean second = ++ticks % 20 == 0;
        Map<UUID, Viewer> now = new HashMap<>();
        audiences.keySet().retainAll(screens.keySet());
        for (Screen screen : screens.values()) {
            World world = screen.bukkitWorld();
            if (world == null) continue;
            screen.store();
            Location centerAt = screen.center(world);
            org.bukkit.util.Vector center = centerAt.toVector();
            List<Player> near = near(screen);
            Set<UUID> audience = audience(screen, near, centerAt);
            Map<byte[], int[][]> rects = new java.util.IdentityHashMap<>(); // per old frame, its changed rectangles: shared by viewers this tick
            // one snapshot for every viewer this tick, so a cached rectangle always matches the pixels sent
            long[] versions = new long[screen.views.length];
            for (int tile = 0; tile < versions.length; tile++) versions[tile] = screen.version(tile);
            byte[] frame = screen.frame(); // after the versions: it may be newer than they say, never older
            for (Player player : near) {
                if (!audience.contains(player.getUniqueId())) continue;
                Link link = links.computeIfAbsent(player.getUniqueId(), id -> new Link());
                link.rate = Math.min(link.rate, ceiling);
                Viewer viewer = now.get(player.getUniqueId());
                if (viewer == null) {
                    viewer = viewers.getOrDefault(player.getUniqueId(), new Viewer());
                    viewer.rate = player.getLocation().distanceSquared(centerAt) > range * range / 4 ? link.rate / 2 : link.rate;
                    viewer.budget = Math.min(viewer.budget + viewer.rate, cap(viewer.rate));
                    viewer.near.clear();
                    if (MapPackets.AVAILABLE) link.backlog = Math.max(link.backlog, MapPackets.backlog(player));
                    now.put(player.getUniqueId(), viewer);
                }
                viewer.near.add(screen.name);
                Seen seen = viewer.seen.computeIfAbsent(screen.name, n -> new Seen(screen.views.length));
                // looking away: nothing sent, but what they have is remembered, so a paused picture isn't resent
                Location eye = player.getEyeLocation();
                if (!watching(eye.toVector(), eye.getDirection(), center, screen.facing, screen.width, screen.height)) continue;
                viewer.watched.add(screen.name);
                if (sendTo(player, screen, seen, viewer, rects, versions, frame)) {
                    viewer.limited.add(screen.name);
                    link.limited = true;
                }
            }
        }
        // whoever left a screen's audience gets all its tiles again when they come back
        for (Viewer viewer : now.values()) viewer.seen.keySet().retainAll(viewer.near);
        viewers.clear();
        viewers.putAll(now);
        if (second) adapt(ceiling);
        if (ticks % 10 == 0) fence();
    }

    /** The most budget a player can save up: at least one whole tile, or a low rate would never send anything. */
    private static double cap(double rate) {
        return Math.max(rate * BURST_TICKS, Screen.TILE * Screen.TILE + 64);
    }

    /** Sends one player what changed on one screen, within their budget. Returns true if some of it had to wait. */
    private boolean sendTo(Player player, Screen screen, Seen seen, Viewer viewer, Map<byte[], int[][]> rects, long[] versions, byte[] frame) {
        int tiles = screen.views.length;
        List<Integer> stale = new ArrayList<>();
        int[][] rect = new int[tiles][];
        for (int tile = 0; tile < tiles; tile++) {
            if (seen.sent[tile] == versions[tile]) continue;
            byte[] had = seen.have[tile];
            if (!MapPackets.AVAILABLE || had == null || ticks - seen.wholeAt[tile] > FULL_EVERY_TICKS) {
                rect[tile] = new int[]{0, 0, Screen.TILE, Screen.TILE};
            } else {
                int[][] changed = rects.computeIfAbsent(had, h -> new int[tiles][]);
                if (changed[tile] == null) changed[tile] = screen.changed(had, frame, tile);
                rect[tile] = changed[tile];
                if (rect[tile].length == 0) { // a new version with the same pixels: nothing to send
                    seen.sent[tile] = versions[tile];
                    seen.have[tile] = frame;
                    continue;
                }
            }
            stale.add(tile);
        }
        if (stale.isEmpty()) {
            seen.waited = 0;
            return false;
        }
        // longest-waiting first, then from the middle of the screen out: where people look
        double cx = (screen.width - 1) / 2.0, cy = (screen.height - 1) / 2.0;
        stale.sort(java.util.Comparator.<Integer>comparingInt(t -> seen.at[t])
                .thenComparingDouble(t -> Math.pow(t % screen.width - cx, 2) + Math.pow(t / screen.width - cy, 2)));
        int[] order = stale.stream().mapToInt(Integer::intValue).toArray();
        int[] costs = new int[order.length];
        for (int i = 0; i < order.length; i++) {
            int[] r = rect[order[i]];
            costs[i] = 32 + (int) ((long) screen.size(order[i]) * r[2] * r[3] / (Screen.TILE * Screen.TILE));
        }
        List<Integer> chosen = choose(order, costs, viewer.budget, cap(viewer.rate), seen.waited < WAIT_TICKS);
        if (chosen.isEmpty()) {
            seen.waited++;
            return true;
        }
        for (int i = 0; i < order.length; i++) {
            int tile = order[i];
            if (!chosen.contains(tile)) continue;
            int[] r = rect[tile];
            if (!sendTile(player, screen, tile, r, frame)) continue;
            viewer.budget -= costs[i];
            seen.sent[tile] = versions[tile];
            seen.have[tile] = frame;
            seen.at[tile] = ticks;
            if (r[2] == Screen.TILE && r[3] == Screen.TILE) seen.wholeAt[tile] = ticks;
        }
        boolean all = chosen.size() == order.length;
        if (all) seen.waited = 0;
        return !all;
    }

    private boolean sendTile(Player player, Screen screen, int tile, int[] rect, byte[] frame) {
        if (!MapPackets.AVAILABLE) {
            player.sendMap(screen.views[tile]);
            return true;
        }
        try {
            MapPackets.send(player, screen.mapIds[tile], rect[0], rect[1], rect[2], rect[3], screen.cut(frame, tile, rect));
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            if (!warnedSend) {
                warnedSend = true;
                plugin.getLogger().log(Level.WARNING, "Couldn't send a map update to " + player.getName(), e);
            }
            return false;
        }
    }

    /**
     * Hides each screen's frames from players outside its audience (beyond view distance, or past
     * video.max-viewers-per-screen). The server sends a framed map whole to everyone who starts seeing the frame, so
     * without this anyone could see the screen. Coming into the audience shows the frames and the sender resends every tile.
     */
    private void fence() {
        hidden.keySet().retainAll(screens.keySet());
        for (Screen screen : screens.values()) {
            World world = screen.bukkitWorld();
            Set<UUID> hiddenFrom = hidden.computeIfAbsent(screen.name, n -> new HashSet<>());
            hiddenFrom.removeIf(id -> Bukkit.getPlayer(id) == null); // a player's hidden entities are forgotten when they leave
            if (world == null) continue;
            Set<UUID> audience = audiences.getOrDefault(screen.name, Set.of());
            List<Entity> frames = null;
            for (Player player : Bukkit.getOnlinePlayers()) {
                boolean far = !audience.contains(player.getUniqueId());
                if (far == hiddenFrom.contains(player.getUniqueId())) continue;
                if (frames == null) frames = frames(screen, world);
                if (frames.isEmpty()) break; // not loaded: try again later (hiding is by entity id, so it lasts through unloads)
                for (Entity frame : frames) {
                    if (far) player.hideEntity(plugin, frame);
                    else player.showEntity(plugin, frame);
                }
                if (far) hiddenFrom.add(player.getUniqueId());
                else hiddenFrom.remove(player.getUniqueId());
            }
        }
    }

    // shortcut: on a screen split over loaded and unloaded chunks, only the loaded frames are hidden; track frame UUIDs if that bites
    private List<Entity> frames(Screen screen, World world) {
        double reach = Math.max(screen.width, screen.height) + 2;
        List<Entity> frames = new ArrayList<>();
        for (Entity entity : world.getNearbyEntities(screen.center(world), reach, reach, reach)) {
            if (entity instanceof ItemFrame && screen.name.equals(entity.getPersistentDataContainer().get(key, PersistentDataType.STRING))) {
                frames.add(entity);
            }
        }
        return frames;
    }

    /** Once a second: each watcher's rate from their connection, then each screen's frame step from its watchers. */
    private void adapt(double ceiling) {
        links.keySet().removeIf(id -> Bukkit.getPlayer(id) == null);
        for (Map.Entry<UUID, Viewer> entry : viewers.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            Link link = links.get(entry.getKey());
            if (player != null && link != null) link.update(player.getPing(), ceiling);
        }
        for (LocationalAudioChannel channel : channels.values()) channel.setDistance((float) range());
        double mspt = Bukkit.getAverageTickTime();
        paces.keySet().retainAll(screens.keySet());
        for (Screen screen : screens.values()) {
            Pace pace = paces.computeIfAbsent(screen.name, n -> new Pace());
            int watching = 0, easy = 0;
            for (Viewer viewer : viewers.values()) {
                if (!viewer.watched.contains(screen.name)) continue;
                watching++;
                if (!viewer.limited.contains(screen.name)) easy++;
            }
            if (watching == 0) continue; // nobody watching: keep the step
            boolean mostEasy = easy * 2 >= watching;
            pace.easy = mostEasy ? pace.easy + 1 : 0;
            pace.tight = mostEasy ? 0 : pace.tight + 1;
            if (pace.calm > 0) {
                pace.calm--;
                continue;
            }
            int step = nextStep(screen.frameStep(), pace.tight, pace.easy, mspt);
            if (step != screen.frameStep()) {
                screen.frameStep(step);
                pace.calm = 5;
                pace.easy = 0;
                pace.tight = 0;
            }
        }
        for (Viewer viewer : viewers.values()) {
            viewer.watched.clear();
            viewer.limited.clear();
        }
    }
}
