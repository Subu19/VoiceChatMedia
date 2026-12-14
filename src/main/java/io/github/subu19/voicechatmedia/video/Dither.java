package io.github.subu19.voicechatmedia.video;

/**
 * Turns rgb24 frames into map palette bytes. Ordered (Bayer 4x4) dithering: unlike error diffusion it doesn't
 * "boil" between frames, so still parts of the picture stay byte-identical and their maps aren't resent.
 * No Bukkit here: the palette is passed in.
 */
public final class Dither {
    private static final int[] BAYER = {0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5};

    private final byte[] lut = new byte[1 << 15]; // rgb555 -> nearest palette index
    private final boolean ordered;
    private final int[] palette;

    /** @param palette RGB of each palette index; null entries (transparent) are never picked */
    public Dither(int[] palette, boolean ordered) {
        this.ordered = ordered;
        this.palette = palette;
        for (int i = 0; i < lut.length; i++) {
            int r = (i >> 10 & 31) << 3 | 4, g = (i >> 5 & 31) << 3 | 4, b = (i & 31) << 3 | 4;
            long best = Long.MAX_VALUE;
            for (int p = 0; p < palette.length; p++) {
                if (palette[p] == -1) continue;
                int dr = r - (palette[p] >> 16 & 255), dg = g - (palette[p] >> 8 & 255), db = b - (palette[p] & 255);
                // weighted RGB ("redmean"): close enough to perceptual for 248 colours
                long distance = (long) (512 + (r + (palette[p] >> 16 & 255)) / 2) * dr * dr + 4L * 256 * dg * dg
                        + (long) (767 - (r + (palette[p] >> 16 & 255)) / 2) * db * db;
                if (distance < best) {
                    best = distance;
                    lut[i] = (byte) p;
                }
            }
        }
    }

    /** Palette index of the colour, without dithering. */
    public byte nearest(int r, int g, int b) {
        return lut[(r >> 3) << 10 | (g >> 3) << 5 | b >> 3];
    }

    /** rgb24 (width*height*3 bytes) into out (width*height palette bytes). */
    public void apply(byte[] rgb, int width, int height, byte[] out) {
        apply(rgb, width, height, 1, out);
    }

    /**
     * rgb24 (width*height*3 bytes) into out (width*scale by height*scale palette bytes), each pixel drawn as a
     * scale x scale block. Repeated pixels compress far better: at 2, map packets are about half the size.
     */
    public void apply(byte[] rgb, int width, int height, int scale, byte[] out) {
        int i = 0, stride = width * scale;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++, i++) {
                int r = rgb[i * 3] & 255, g = rgb[i * 3 + 1] & 255, b = rgb[i * 3 + 2] & 255;
                // spread of +-15: about half the gap between neighbouring map colours. Pure black stays pure black,
                // so the bars around the picture don't sparkle.
                int offset = ordered && (r | g | b) != 0 ? 2 * BAYER[(y & 3) << 2 | (x & 3)] - 15 : 0;
                r = clamp(r + offset);
                g = clamp(g + offset);
                b = clamp(b + offset);
                byte colour = lut[(r >> 3) << 10 | (g >> 3) << 5 | b >> 3];
                for (int dy = 0; dy < scale; dy++) {
                    int row = (y * scale + dy) * stride + x * scale;
                    for (int dx = 0; dx < scale; dx++) out[row + dx] = colour;
                }
            }
        }
    }

    /**
     * rgb24 into palette bytes with error diffusion (Floyd-Steinberg): finer gradients than {@link #apply}, but a
     * small change anywhere reshuffles the dots after it, so only for still pictures.
     */
    public void applyDiffused(byte[] rgb, int width, int height, byte[] out) {
        int[] error = new int[(width + 2) * 3 * 2]; // this row and the next, one pixel of padding each side
        for (int y = 0; y < height; y++) {
            int here = (y & 1) * (width + 2) * 3, next = ((y + 1) & 1) * (width + 2) * 3;
            java.util.Arrays.fill(error, next, next + (width + 2) * 3, 0);
            // serpentine: every other row right to left, which breaks up the "worms" plain left-to-right leaves in dark gradients
            int dir = (y & 1) == 0 ? 1 : -1;
            for (int step = 0; step < width; step++) {
                int x = dir > 0 ? step : width - 1 - step;
                int i = y * width + x, e = here + (x + 1) * 3;
                int r = clamp((rgb[i * 3] & 255) + error[e] / 16), g = clamp((rgb[i * 3 + 1] & 255) + error[e + 1] / 16),
                        b = clamp((rgb[i * 3 + 2] & 255) + error[e + 2] / 16);
                // a little fixed noise in the choice (not in the error) breaks up the streaks dark gradients leave with
                // only a few dark map colours; black stays black
                int noise = (r | g | b) == 0 ? 0 : ((i * 0x9E3779B1) >>> 27) - 16;
                byte colour = lut[(clamp(r + noise) >> 3) << 10 | (clamp(g + noise) >> 3) << 5 | clamp(b + noise) >> 3];
                out[i] = colour;
                int p = palette[colour & 255];
                int[] diff = {r - (p >> 16 & 255), g - (p >> 8 & 255), b - (p & 255)};
                for (int c = 0; c < 3; c++) {
                    int d = diff[c];
                    error[e + dir * 3 + c] += d * 7; // ahead on this row
                    error[next + (x + 1 - dir) * 3 + c] += d * 3; // below, behind
                    error[next + (x + 1) * 3 + c] += d * 5; // below
                    error[next + (x + 1 + dir) * 3 + c] += d; // below, ahead
                }
            }
        }
    }

    private static int clamp(int v) {
        return v < 0 ? 0 : Math.min(v, 255);
    }
}
