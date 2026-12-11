package dev.klash.voiceChatMedia.video;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * One wall of maps in item frames. The video thread publishes whole frames; the main thread sends the tiles that
 * changed. Tile i is column i % width, row i / width, counted from the top left as you face the wall.
 */
public final class Screen {
    public static final int TILE = 128;

    final String name;
    final String world;
    final int x, y, z; // the top-left block the frames hang on
    final BlockFace facing; // the way the frames face, towards the viewer
    final int width, height;
    final int[] mapIds;

    private final AtomicLongArray versions; // bumped per tile when its pixels change
    // about what a changed tile costs to send, compressed: a running average over one sampled tile per frame, because
    // compressing every changed tile costs ~1 ms each, too much for the video thread at 20 fps
    private volatile int averageSize = TILE * TILE / 4;
    private int sampled; // rotates which changed tile is measured; video thread
    private static final ThreadLocal<java.util.zip.Deflater> DEFLATER = ThreadLocal.withInitial(() -> new java.util.zip.Deflater(1));
    private static final ThreadLocal<byte[][]> BUFFERS = ThreadLocal.withInitial(() -> new byte[][]{new byte[TILE * TILE], new byte[TILE * TILE + 1024]});
    private volatile byte[] frame;
    final MapView[] views;

    Screen(String name, String world, int x, int y, int z, BlockFace facing, int width, int height, int[] mapIds) {
        this.name = name;
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.facing = facing;
        this.width = width;
        this.height = height;
        this.mapIds = mapIds;
        this.versions = new AtomicLongArray(width * height);
        this.views = new MapView[width * height];
        this.frame = new byte[pixelWidth() * pixelHeight()];
    }

    public String name() {
        return name;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }


    public int pixelWidth() {
        return width * TILE;
    }

    public int pixelHeight() {
        return height * TILE;
    }

    /**
     * The largest 16:9 area of the screen, centred, as {left, top, width, height} in pixels. Whatever shape the wall
     * is, the picture goes there and the rest stays black.
     */
    public int[] videoBox() {
        int w = pixelWidth(), h = pixelHeight();
        int bw = w * 9 >= h * 16 ? h * 16 / 9 : w;
        int bh = w * 9 >= h * 16 ? h : w * 9 / 16;
        return new int[]{(w - bw) / 2, (h - bh) / 2, bw, bh};
    }

    /** Hands a finished frame (palette bytes, row by row) to the main thread. Never modify it afterwards. */
    public void publish(byte[] next) {
        byte[] previous = frame;
        frame = next;
        int stride = pixelWidth();
        int changed = 0, sample = -1;
        for (int tile = 0; tile < width * height; tile++) {
            int left = tile % width * TILE, top = tile / width * TILE;
            for (int row = top; row < top + TILE; row++) {
                int from = row * stride + left;
                if (!Arrays.equals(previous, from, from + TILE, next, from, from + TILE)) {
                    if (changed++ == sampled % (width * height) || sample < 0) sample = tile;
                    versions.incrementAndGet(tile);
                    break;
                }
            }
        }
        if (sample >= 0) {
            sampled++;
            averageSize = (averageSize * 4 + compressedSize(next, sample)) / 5;
        }
    }

    /** The latest published frame (palette bytes, row by row). Read only. */
    byte[] frame() {
        return frame;
    }

    long version(int tile) {
        return versions.get(tile);
    }

    /** Bytes a changed tile's map packet takes on the wire, about: what the per-player bandwidth cap counts. */
    int size(int tile) {
        return averageSize;
    }

    /** The tile's pixels compressed like Minecraft compresses packets (zlib; fastest level, so a slight overestimate). */
    private int compressedSize(byte[] pixels, int tile) {
        byte[][] buffers = BUFFERS.get();
        byte[] raw = buffers[0];
        int stride = pixelWidth(), left = tile % width * TILE, top = tile / width * TILE;
        for (int row = 0; row < TILE; row++) System.arraycopy(pixels, (top + row) * stride + left, raw, row * TILE, TILE);
        java.util.zip.Deflater deflater = DEFLATER.get();
        deflater.reset();
        deflater.setInput(raw);
        deflater.finish();
        int size = 0;
        while (!deflater.finished()) size += deflater.deflate(buffers[1]);
        return size + 32; // packet header and map fields
    }

    /** A screen-sized frame of one colour. */
    public byte[] blank(byte colour) {
        byte[] pixels = new byte[pixelWidth() * pixelHeight()];
        Arrays.fill(pixels, colour);
        return pixels;
    }

    /** The direction "right" as you face the wall. Only wall faces are allowed, so x/z only. */
    static BlockFace right(BlockFace facing) {
        return switch (facing) {
            case NORTH -> BlockFace.WEST;
            case SOUTH -> BlockFace.EAST;
            case EAST -> BlockFace.NORTH;
            case WEST -> BlockFace.SOUTH;
            default -> throw new IllegalArgumentException("not a wall face: " + facing);
        };
    }

    /** The block the frame of this tile hangs on (the frame itself is on its facing side). */
    Block wallBlock(World w, int tile) {
        BlockFace right = right(facing);
        int column = tile % width, row = tile / width;
        return w.getBlockAt(x + right.getModX() * column, y - row, z + right.getModZ() * column);
    }

    World bukkitWorld() {
        return Bukkit.getWorld(world);
    }

    Location center(World w) {
        Block first = wallBlock(w, 0);
        BlockFace right = right(facing);
        return first.getLocation().add(0.5 + right.getModX() * (width - 1) / 2.0 + facing.getModX() * 0.5,
                0.5 - (height - 1) / 2.0, 0.5 + right.getModZ() * (width - 1) / 2.0 + facing.getModZ() * 0.5);
    }

    /** Puts our renderer on every map. MapViews forget renderers on restart, so this runs on every load. */
    void attach(MapView view, int tile) {
        for (MapRenderer renderer : view.getRenderers()) view.removeRenderer(renderer);
        view.setTrackingPosition(false);
        view.setUnlimitedTracking(false);
        view.setLocked(true);
        view.addRenderer(new TileRenderer(tile));
        views[tile] = view;
    }

    /** Copies its tile from the latest frame, only when that tile changed. Shared by all players (not contextual). */
    private final class TileRenderer extends MapRenderer {
        private final int tile;
        private long drawn = -1;

        TileRenderer(int tile) {
            super(false);
            this.tile = tile;
        }

        @Override
        public void render(MapView map, MapCanvas canvas, Player player) {
            long version = versions.get(tile);
            if (version == drawn) return;
            drawn = version;
            byte[] pixels = frame;
            int stride = pixelWidth(), left = tile % width * TILE, top = tile / width * TILE;
            for (int py = 0; py < TILE; py++) {
                int row = (top + py) * stride + left;
                for (int px = 0; px < TILE; px++) canvas.setPixel(px, py, pixels[row + px]);
            }
        }
    }
}
