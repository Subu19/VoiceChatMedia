package io.github.subu19.voicechatmedia.video;

import java.io.DataInputStream;
import java.io.EOFException;
import java.util.Arrays;
import java.util.Locale;
import java.util.zip.Deflater;

/**
 * What each picture trick saves on the wire: decodes a local video at the screen's size and counts, per frame, the
 * bytes of the map packets that would go out (changed tiles only, zlib like Minecraft). Not part of the plugin.
 * Usage: MapBench <ffmpeg> <video file> <start s> <seconds> <maps wide> <maps high> <fps>
 */
public final class MapBench {
    static final int TILE = 128;

    public static void main(String[] a) throws Exception {
        String ffmpeg = a[0], file = a[1];
        int start = Integer.parseInt(a[2]), seconds = Integer.parseInt(a[3]);
        int mw = Integer.parseInt(a[4]), mh = Integer.parseInt(a[5]), fps = Integer.parseInt(a[6]);
        int[] palette = palette();
        PALETTE = palette;
        Dither bayer = new Dither(palette, true), flat = new Dither(palette, false);
        int w = mw * TILE, h = mh * TILE;
        System.out.printf("%s, %dx%d maps, %d fps, %d s from %d s%n", file.replaceAll(".*/", ""), mw, mh, fps, seconds, start);
        System.out.println("variant                         KB/frame  changed tiles  fps at 8 Mbit/s");
        if (a.length > 7) { // quick: only the candidates, with a picture of each
            run("bayer (now)", ffmpeg, file, start, seconds, w, h, fps, "", 1, (rgb, out, st) -> bayer.apply(rgb, st.w, st.h, out), 6);
            run("no dither", ffmpeg, file, start, seconds, w, h, fps, "", 1, (rgb, out, st) -> flat.apply(rgb, st.w, st.h, out), 6);
            run("half res, bayer", ffmpeg, file, start, seconds, w, h, fps, "", 2, (rgb, out, st) -> bayer.apply(rgb, st.w, st.h, out), 6);
            run("half res, no dither", ffmpeg, file, start, seconds, w, h, fps, "", 2, (rgb, out, st) -> flat.apply(rgb, st.w, st.h, out), 6);
            return;
        }
        run("bayer (now)", ffmpeg, file, start, seconds, w, h, fps, "", 1, (rgb, out, st) -> bayer.apply(rgb, st.w, st.h, out), 6);
        run("bayer, zlib level 9", ffmpeg, file, start, seconds, w, h, fps, "", 1, (rgb, out, st) -> bayer.apply(rgb, st.w, st.h, out), 9);
        run("no dither", ffmpeg, file, start, seconds, w, h, fps, "", 1, (rgb, out, st) -> flat.apply(rgb, st.w, st.h, out), 6);
        run("bayer + denoise", ffmpeg, file, start, seconds, w, h, fps, ",hqdn3d=4:3:6:4.5", 1, (rgb, out, st) -> bayer.apply(rgb, st.w, st.h, out), 6);
        for (int t : new int[]{24, 48}) {
            run("bayer + hold " + t, ffmpeg, file, start, seconds, w, h, fps, "", 1, hold(bayer, t), 6);
        }
        run("half res, bayer", ffmpeg, file, start, seconds, w, h, fps, "", 2, (rgb, out, st) -> bayer.apply(rgb, st.w, st.h, out), 6);
        run("half res, bayer + hold 24", ffmpeg, file, start, seconds, w, h, fps, "", 2, hold(bayer, 24), 6);
    }

    interface Convert {
        void apply(byte[] rgb, byte[] out, State st);
    }

    static final class State {
        int w, h;
        int[] ref; // rgb each pixel was last drawn from
    }

    /** Keeps a pixel's previous byte unless its colour moved more than t (sum of |dr|+|dg|+|db|) since last drawn. */
    static Convert hold(Dither dither, int t) {
        return (rgb, out, st) -> {
            if (st.ref == null) {
                st.ref = new int[st.w * st.h];
                Arrays.fill(st.ref, -1);
            }
            byte[] fresh = new byte[out.length];
            dither.apply(rgb, st.w, st.h, fresh);
            for (int i = 0; i < out.length; i++) {
                int r = rgb[i * 3] & 255, g = rgb[i * 3 + 1] & 255, b = rgb[i * 3 + 2] & 255, p = st.ref[i];
                if (p < 0 || Math.abs(r - (p >> 16 & 255)) + Math.abs(g - (p >> 8 & 255)) + Math.abs(b - (p & 255)) > t) {
                    st.ref[i] = r << 16 | g << 8 | b;
                    out[i] = fresh[i];
                }
            }
        };
    }

    static void run(String name, String ffmpeg, String file, int start, int seconds, int w, int h, int fps, String extra,
                    int div, Convert convert, int level) throws Exception {
        int bw = w, bh = w * 9 / 16; // 16:9 box, centred
        String vf = String.format(Locale.ROOT, "scale=%d:%d:force_original_aspect_ratio=decrease,pad=%d:%d:(ow-iw)/2:(oh-ih)/2,fps=%d%s",
                bw / div, bh / div, w / div, h / div, fps, extra);
        Process p = new ProcessBuilder(ffmpeg, "-v", "error", "-nostdin", "-ss", String.valueOf(start), "-t", String.valueOf(seconds),
                "-i", file, "-vf", vf, "-an", "-f", "rawvideo", "-pix_fmt", "rgb24", "-").redirectError(ProcessBuilder.Redirect.INHERIT).start();
        State st = new State();
        st.w = w / div;
        st.h = h / div;
        byte[] rgb = new byte[st.w * st.h * 3], small = new byte[st.w * st.h], frame = new byte[w * h], prev = null;
        Deflater deflater = new Deflater(level);
        byte[] tile = new byte[TILE * TILE], buf = new byte[TILE * TILE + 1024];
        long bytes = 0, changedTiles = 0;
        int frames = 0, tiles = (w / TILE) * (h / TILE);
        try (DataInputStream in = new DataInputStream(p.getInputStream())) {
            while (true) {
                try {
                    in.readFully(rgb);
                } catch (EOFException end) {
                    break;
                }
                convert.apply(rgb, small, st);
                if (div == 1) System.arraycopy(small, 0, frame, 0, frame.length);
                else for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) frame[y * w + x] = small[(y / div) * st.w + x / div];
                for (int t = 0; t < tiles; t++) {
                    int left = t % (w / TILE) * TILE, top = t / (w / TILE) * TILE;
                    boolean changed = prev == null;
                    for (int row = 0; row < TILE && !changed; row++) {
                        int from = (top + row) * w + left;
                        changed = !Arrays.equals(prev, from, from + TILE, frame, from, from + TILE);
                    }
                    if (!changed) continue;
                    for (int row = 0; row < TILE; row++) System.arraycopy(frame, (top + row) * w + left, tile, row * TILE, TILE);
                    deflater.reset();
                    deflater.setInput(tile);
                    deflater.finish();
                    while (!deflater.finished()) bytes += deflater.deflate(buf);
                    bytes += 32;
                    changedTiles++;
                }
                prev = frame.clone();
                frames++;
                if (frames == 50 && PNG_DIR != null) png(frame, w, h, PNG_DIR + "/" + file.replaceAll(".*/|\\..*", "") + "-" + name.replaceAll("[^a-z]+", "_") + ".png");
            }
        }
        p.waitFor();
        if (frames < 2) throw new IllegalStateException("no frames decoded for " + name);
        double kb = bytes / 1024.0 / frames;
        System.out.printf("%-30s %8.1f  %8.1f/%d  %8.1f%n", name, kb, changedTiles / (double) frames, tiles,
                Math.min(fps, 1_000_000.0 / (bytes / (double) frames)));
    }

    static final String PNG_DIR = System.getenv("PNG_DIR");
    static int[] PALETTE;

    static void png(byte[] frame, int w, int h, String path) throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        for (int i = 0; i < frame.length; i++) img.setRGB(i % w, i / w, PALETTE[frame[i] & 255]);
        javax.imageio.ImageIO.write(img, "png", new java.io.File(path));
    }

    static int[] palette() {
        int[] palette = new int[256];
        int colours = 0;
        for (; colours < 256; colours++) {
            try {
                java.awt.Color c = org.bukkit.map.MapPalette.getColor((byte) colours);
                palette[colours] = c.getAlpha() < 128 ? -1 : c.getRGB() & 0xFFFFFF;
            } catch (IndexOutOfBoundsException end) {
                break;
            }
        }
        return Arrays.copyOf(palette, colours);
    }
}
