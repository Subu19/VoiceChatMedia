package io.github.subu19.voicechatmedia.video;

import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.MutableAudioFrame;
import io.github.subu19.voicechatmedia.audio.YtDlp;
import org.bukkit.block.BlockFace;
import org.bukkit.map.MapPalette;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays a track the way a screen does, without Minecraft: the real ScreenPlayer (sound pulled every 20 ms, video on a
 * virtual screen), with a seek in the middle like the control panel's Go button. Saves a few frames as PNG (map colours) to look at.
 */
public final class VideoCheck {

    /**
     * Screen.right must be the right hand of a player looking at the wall, or pictures show mirrored on that wall.
     * Checked against an independent formula: looking along (dx, dz), with x east and z south, right is (-dz, dx).
     */
    public static void cornerSelfCheck() {
        for (org.bukkit.block.BlockFace face : new org.bukkit.block.BlockFace[]{
                org.bukkit.block.BlockFace.NORTH, org.bukkit.block.BlockFace.SOUTH,
                org.bukkit.block.BlockFace.EAST, org.bukkit.block.BlockFace.WEST}) {
            org.bukkit.block.BlockFace look = face.getOppositeFace(), right = Screen.right(face);
            if (right.getModX() != -look.getModZ() || right.getModZ() != look.getModX() || right.getModY() != 0) {
                throw new AssertionError("wall facing " + face + ": right is " + right);
            }
        }
    }

    /** The per-player bandwidth cap: whole frames when they fit or soon will, else what fits in order; and partial map patches. */
    public static void budgetSelfCheck() {
        int[] tiles = {2, 0, 1};
        int[] costs = {100, 100, 100};
        if (!Screens.choose(tiles, costs, 300, 500, true).equals(List.of(2, 0, 1))) throw new AssertionError("whole frame");
        if (!Screens.choose(tiles, costs, 250, 500, true).isEmpty()) throw new AssertionError("should save up for the whole frame");
        if (!Screens.choose(tiles, costs, 250, 500, false).equals(List.of(2, 0))) throw new AssertionError("waited enough: send what fits");
        if (!Screens.choose(tiles, costs, 250, 200, true).equals(List.of(2, 0))) throw new AssertionError("frame bigger than the burst: send what fits");
        if (!Screens.choose(tiles, new int[]{300, 50, 50}, 120, 100, true).equals(List.of(0, 1))) throw new AssertionError("skip what doesn't fit");
        // changed rectangle: two pixels differ on tile 1 of a 2x1 screen
        Screen two = new Screen("t", "world", 0, 0, 0, BlockFace.NORTH, 2, 1, new int[2]);
        byte[] old = new byte[256 * 128], after = old.clone();
        after[10 * 256 + 128 + 5] = 7;
        after[20 * 256 + 128 + 30] = 9;
        int[] rect = two.changed(old, after, 1);
        if (!java.util.Arrays.equals(rect, new int[]{5, 10, 26, 11})) throw new AssertionError("changed: " + java.util.Arrays.toString(rect));
        if (two.changed(old, after, 0).length != 0) throw new AssertionError("tile 0 didn't change");
        byte[] patch = two.cut(after, 1, rect);
        if (patch.length != 26 * 11 || patch[0] != 7 || patch[10 * 26 + 25] != 9) throw new AssertionError("cut");
        System.out.println("PASS  self-check: bandwidth cap");
        // each player's rate: grows while they want more and ping is calm, cut once per lag spike, never past the cap
        double cap = 20e6 / 8 / 20;
        Screens.Link link = new Screens.Link();
        for (int s = 0; s < 10; s++) {
            link.limited = true;
            link.update(50, cap);
        }
        if (link.rate != Screens.Link.START + 10 * Screens.Link.STEP) throw new AssertionError("ramp: " + link.rate);
        double before = link.rate;
        link.update(200, cap);
        link.update(200, cap); // same spike, still averaging in: no second cut
        if (link.rate != before * 0.7) throw new AssertionError("cut: " + link.rate);
        link.limited = true;
        link.update(50, cap); // calm after a cut: no growth yet
        if (link.rate != before * 0.7) throw new AssertionError("calm: " + link.rate);
        for (int s = 0; s < 1000; s++) {
            link.limited = true;
            link.update(50, cap);
        }
        if (link.rate != cap) throw new AssertionError("ceiling: " + link.rate);
        Screens.Link piled = new Screens.Link();
        piled.backlog = 200_000; // bytes stuck in their connection: cut at once, even with a calm ping
        piled.update(50, cap);
        if (piled.rate != Screens.Link.START * 0.7) throw new AssertionError("backlog cut: " + piled.rate);
        System.out.println("PASS  self-check: per-player rate");
        // screen frame step: slower when most can't keep up or the server lags, faster after easy seconds, 1..4
        if (Screens.nextStep(1, 3, 0, 20) != 2 || Screens.nextStep(1, 2, 0, 20) != 1 || Screens.nextStep(2, 0, 0, 50) != 3
                || Screens.nextStep(4, 9, 0, 20) != 4 || Screens.nextStep(3, 0, 15, 20) != 2 || Screens.nextStep(1, 0, 99, 20) != 1
                || Screens.nextStep(2, 0, 5, 20) != 2) {
            throw new AssertionError("frame step");
        }
        // a wall facing south (+z): seen from the south looking north, not from behind or looking away
        org.bukkit.util.Vector centre = new org.bukkit.util.Vector(0, 64, 0.5);
        if (!Screens.watching(new org.bukkit.util.Vector(0, 64, 10), new org.bukkit.util.Vector(0, 0, -1), centre, BlockFace.SOUTH, 4, 3)
                || Screens.watching(new org.bukkit.util.Vector(0, 64, 10), new org.bukkit.util.Vector(0, 0, 1), centre, BlockFace.SOUTH, 4, 3)
                || Screens.watching(new org.bukkit.util.Vector(0, 64, -10), new org.bukkit.util.Vector(0, 0, 1), centre, BlockFace.SOUTH, 4, 3)
                // close to the east end of a 12-wide wall, looking east along it: the centre is behind them, the end isn't
                || !Screens.watching(new org.bukkit.util.Vector(5, 64, 1.5), new org.bukkit.util.Vector(1, 0, -0.05).normalize(), centre, BlockFace.SOUTH, 12, 3)) {
            throw new AssertionError("watching");
        }
        System.out.println("PASS  self-check: frame step and line of sight");
        // pixel-size 2: each dithered pixel fills a 2x2 block of the 4x2 output
        Dither grey = new Dither(new int[]{0x000000, 0xFFFFFF}, false);
        byte[] out = new byte[8];
        grey.apply(new byte[]{0, 0, 0, (byte) 255, (byte) 255, (byte) 255}, 2, 1, 2, out);
        if (!java.util.Arrays.equals(out, new byte[]{0, 0, 1, 1, 0, 0, 1, 1})) throw new AssertionError("scaled: " + java.util.Arrays.toString(out));
        System.out.println("PASS  self-check: pixel-size");
        // error diffusion: mid grey comes out as about half black, half white dots
        byte[] mid = new byte[64 * 64 * 3];
        java.util.Arrays.fill(mid, (byte) 128);
        byte[] dots = new byte[64 * 64];
        grey.applyDiffused(mid, 64, 64, dots);
        int white = 0;
        for (byte b : dots) white += b;
        if (Math.abs(white - 64 * 64 / 2) > 64 * 64 / 10) throw new AssertionError("diffused: " + white + " white of " + dots.length);
        System.out.println("PASS  self-check: error diffusion");
    }

    public record Result(int audioFrames, int videoFrames, long firstAudioMs, long firstVideoMs, long audioMs, int invalidBytes,
                         List<Path> pngs, long seekAtMs, long firstFrameAfterSeekMs, int videoFramesAfterSeek, long positionAfterSeekMs) {
    }

    @SuppressWarnings("deprecation")
    public static Result run(AudioPlayerManager manager, YtDlp ytDlp, AudioTrack track, int widthMaps, int heightMaps,
                             int seconds, long seekToMs, Path pngDir) throws Exception {
        int[] palette = new int[256];
        int colours = 0;
        for (; colours < 256; colours++) {
            try {
                java.awt.Color c = MapPalette.getColor((byte) colours);
                palette[colours] = c.getAlpha() < 128 ? -1 : c.getRGB() & 0xFFFFFF;
            } catch (IndexOutOfBoundsException end) {
                break;
            }
        }
        int[] used = java.util.Arrays.copyOf(palette, colours);
        Dither dither = new Dither(used, true);
        Screen screen = new Screen("check", "world", 0, 0, 0, BlockFace.NORTH, widthMaps, heightMaps, new int[widthMaps * heightMaps]);
        byte black = dither.nearest(0, 0, 0);

        // the real ScreenPlayer; its sound goes to this counter instead of a voice chat channel
        java.util.concurrent.atomic.AtomicInteger audio = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicLong firstAudioAt = new java.util.concurrent.atomic.AtomicLong(-1);
        long start = System.currentTimeMillis();
        ScreenPlayer player = new ScreenPlayer(manager, ytDlp, screen, dither, black, new VideoSession.Settings(20, 480, 0, 2),
                opus -> {
                    if (audio.getAndIncrement() == 0) firstAudioAt.set(System.currentTimeMillis() - start);
                },
                () -> System.out.println("screen player ended"));
        player.play(track);

        int video = 0, invalid = 0, videoAfterSeek = 0;
        long tileBytes = 0;
        long firstVideo = -1, seekAt = -1, firstAfterSeek = -1, positionAfterSeek = -1, resumedAt = -1;
        byte[] last = screen.frame();
        List<Path> pngs = new ArrayList<>();
        try {
            while (System.currentTimeMillis() - start < seconds * 1000L) {
                Thread.sleep(10);
                long now = System.currentTimeMillis() - start;
                // 10 s into the sound, jump to seekToMs like the control panel's Go button
                if (seekAt < 0 && firstAudioAt.get() >= 0 && now - firstAudioAt.get() > 10_000) {
                    seekAt = now;
                    System.out.println("seeking to " + seekToMs / 1000 + " s at " + now + " ms (position was " + track.getPosition() + " ms)");
                    if (!player.seek(seekToMs)) throw new AssertionError("seek refused");
                }
                // where the sound is 1 s after it resumed (LavaPlayer's position is stale for a moment right after)
                if (seekAt >= 0 && resumedAt < 0 && !player.loading() && now - seekAt > 200) resumedAt = now;
                if (resumedAt >= 0 && positionAfterSeek < 0 && now - resumedAt > 1000) positionAfterSeek = track.getPosition();
                byte[] current = screen.frame();
                if (current == last) continue;
                last = current;
                boolean blank = true;
                for (byte b : current) {
                    if (b != black) blank = false;
                    int index = b & 255;
                    if (index >= colours || palette[index] == -1) invalid++;
                }
                if (blank) continue;
                video++;
                for (int tile = 0; tile < widthMaps * heightMaps; tile++) tileBytes += screen.size(tile);
                if (firstVideo < 0) firstVideo = now;
                if (seekAt >= 0) {
                    if (videoAfterSeek++ == 0) firstAfterSeek = now - seekAt;
                }
                // a few snapshots spread over the run
                if (video == 1 || video == 60 || video == 150) pngs.add(png(current, screen, palette, pngDir.resolve("frame-" + video + ".png")));
            }
        } finally {
            long position = track.getPosition();
            player.close();
            lastPosition = position;
        }
        if (video > 0) {
            double perTile = tileBytes / (double) video / (widthMaps * heightMaps);
            System.out.printf("map packet: %.1f KB per tile compressed on average (16 KB raw); a full 7x4 frame = %.0f KB,"
                    + " so 8 Mbit/s per player = about %.1f full frames a second%n", perTile / 1024, perTile * 28 / 1024, 1_000_000.0 / (perTile * 28));
        }
        return new Result(audio.get(), video, firstAudioAt.get(), firstVideo, lastPosition, invalid, pngs,
                seekAt, firstAfterSeek, videoAfterSeek, positionAfterSeek);
    }

    private static long lastPosition;

    public record TwitchResult(int opusFrames, int videoFrames, long firstAudioMs, long firstVideoMs, long positionMs,
                               int invalidBytes, boolean live, String title) {
    }

    /** A Twitch stream on a virtual screen through the real ScreenPlayer and TwitchSession; Opus frames are counted. */
    @SuppressWarnings("deprecation")
    public static TwitchResult twitch(AudioPlayerManager manager, YtDlp ytDlp, String url, int seconds, Path pngDir) throws Exception {
        int[] palette = new int[256];
        int colours = 0;
        for (; colours < 256; colours++) {
            try {
                java.awt.Color c = MapPalette.getColor((byte) colours);
                palette[colours] = c.getAlpha() < 128 ? -1 : c.getRGB() & 0xFFFFFF;
            } catch (IndexOutOfBoundsException end) {
                break;
            }
        }
        Dither dither = new Dither(java.util.Arrays.copyOf(palette, colours), true);
        Screen screen = new Screen("twitch", "world", 0, 0, 0, BlockFace.NORTH, 4, 3, new int[12]);
        byte black = dither.nearest(0, 0, 0);

        YtDlp.TwitchInfo info = ytDlp.twitchInfo(url);
        java.util.concurrent.atomic.AtomicInteger opus = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicLong firstAudioAt = new java.util.concurrent.atomic.AtomicLong(-1);
        long start = System.currentTimeMillis();
        ScreenPlayer player = new ScreenPlayer(manager, ytDlp, screen, dither, black, new VideoSession.Settings(20, 480, 0, 2),
                frame -> {
                    if (frame.length == 0) throw new AssertionError("empty Opus frame");
                    if (opus.getAndIncrement() == 0) firstAudioAt.set(System.currentTimeMillis() - start);
                },
                () -> System.out.println("screen player ended"));
        player.play(info);
        int video = 0, invalid = 0;
        long firstVideo = -1;
        byte[] last = screen.frame();
        try {
            while (System.currentTimeMillis() - start < seconds * 1000L) {
                Thread.sleep(10);
                byte[] current = screen.frame();
                if (current == last) continue;
                last = current;
                boolean blank = true;
                for (byte b : current) {
                    if (b != black) blank = false;
                    int index = b & 255;
                    if (index >= colours || palette[index] == -1) invalid++;
                }
                if (blank) continue;
                video++;
                if (firstVideo < 0) firstVideo = System.currentTimeMillis() - start;
                if (video == 1 || video == 200) png(current, screen, palette, pngDir.resolve("twitch-" + video + ".png"));
            }
        } finally {
            long position = player.position();
            player.close();
            lastPosition = position;
        }
        return new TwitchResult(opus.get(), video, firstAudioAt.get(), firstVideo, lastPosition, invalid, info.live(), info.title());
    }

    private static Path png(byte[] pixels, Screen screen, int[] palette, Path file) throws Exception {
        BufferedImage image = new BufferedImage(screen.pixelWidth(), screen.pixelHeight(), BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < pixels.length; i++) {
            int rgb = palette[pixels[i] & 255];
            image.setRGB(i % screen.pixelWidth(), i / screen.pixelWidth(), rgb == -1 ? 0xFF00FF : rgb);
        }
        ImageIO.write(image, "png", file.toFile());
        return file;
    }
}
