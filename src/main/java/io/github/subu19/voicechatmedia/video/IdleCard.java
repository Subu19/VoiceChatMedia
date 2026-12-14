package io.github.subu19.voicechatmedia.video;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.MultipleGradientPaint;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;
import java.awt.geom.Point2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.Random;

/**
 * The picture a screen shows when nothing plays: a dark cinema card with film-strip edges, the server's logo (or a
 * play button) in a soft glow, a spaced-out title between a crimson and a blue rule, and a hint. Plain AWT, no Bukkit.
 */
final class IdleCard {
    private static final Color CRIMSON = new Color(0xDC143C), BLUE = new Color(0x2F6BFF);

    private IdleCard() {
    }

    /**
     * @param box  where the picture goes: {left, top, width, height}; the rest stays black
     * @param logo drawn in the upper part, or null for a play button
     */
    static BufferedImage draw(int width, int height, int[] box, BufferedImage logo, String title, String hint, long seed) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            g.translate(box[0], box[1]);
            g.clipRect(0, 0, box[2], box[3]);
            draw(g, box[2], box[3], logo, title, hint, seed);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void draw(Graphics2D g, int w, int h, BufferedImage logo, String title, String hint, long seed) {
        float u = h / 100f; // one percent of the height
        float cx = w / 2f;

        // night-blue backdrop, lighter in the middle
        g.setPaint(new RadialGradientPaint(new Point2D.Float(cx, h * 0.42f), Math.max(w, h) * 0.75f,
                new float[]{0f, 0.55f, 1f}, new Color[]{new Color(0x16294F), new Color(0x0A1328), new Color(0x03050B)}));
        g.fillRect(0, 0, w, h);

        // sparkles, like the snow on the logo: the same every time for a screen, so a re-draw sends nothing
        Random random = new Random(seed);
        for (int i = 0; i < w * h / 2500; i++) {
            float x = random.nextFloat() * w, y = h * 0.1f + random.nextFloat() * h * 0.8f;
            float size = u * (0.25f + random.nextFloat() * 0.45f);
            g.setColor(new Color(0.75f, 0.92f, 1f, 0.08f + random.nextFloat() * 0.22f));
            g.fill(new java.awt.geom.Ellipse2D.Float(x, y, size, size));
        }

        // film strip along the top and bottom
        float band = 7 * u;
        g.setColor(new Color(0x05070D));
        g.fill(new java.awt.geom.Rectangle2D.Float(0, 0, w, band));
        g.fill(new java.awt.geom.Rectangle2D.Float(0, h - band, w, band));
        g.setColor(new Color(0x1C2740));
        float hole = 3.2f * u, gap = 2.6f * u;
        int holes = (int) (w / (hole * 1.5f + gap));
        float start = (w - holes * (hole * 1.5f + gap) + gap) / 2;
        for (int i = 0; i < holes; i++) {
            float x = start + i * (hole * 1.5f + gap);
            g.fill(new RoundRectangle2D.Float(x, (band - hole) / 2, hole * 1.5f, hole, u, u));
            g.fill(new RoundRectangle2D.Float(x, h - band + (band - hole) / 2, hole * 1.5f, hole, u, u));
        }
        g.setPaint(new GradientPaint(0, band, new Color(0, 0, 0, 120), 0, band + 3 * u, new Color(0, 0, 0, 0)));
        g.fill(new java.awt.geom.Rectangle2D.Float(0, band, w, 3 * u));
        g.setPaint(new GradientPaint(0, h - band, new Color(0, 0, 0, 120), 0, h - band - 3 * u, new Color(0, 0, 0, 0)));
        g.fill(new java.awt.geom.Rectangle2D.Float(0, h - band - 3 * u, w, 3 * u));

        // the logo (or a play button) in a cyan glow
        float artTop = 11 * u, artHeight = 50 * u, artMiddle = artTop + artHeight / 2;
        g.setPaint(new RadialGradientPaint(new Point2D.Float(cx, artMiddle), artHeight * 0.95f,
                new float[]{0f, 1f}, new Color[]{new Color(63, 208, 240, 70), new Color(63, 208, 240, 0)},
                MultipleGradientPaint.CycleMethod.NO_CYCLE));
        g.fill(new java.awt.geom.Ellipse2D.Float(cx - artHeight * 1.4f, artMiddle - artHeight * 0.95f, artHeight * 2.8f, artHeight * 1.9f));
        if (logo != null) {
            double fit = Math.min(artHeight / logo.getHeight(), w * 0.7 / logo.getWidth());
            int lw = (int) (logo.getWidth() * fit), lh = (int) (logo.getHeight() * fit);
            // a soft shadow under it, then the logo
            g.setComposite(AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f));
            g.drawImage(silhouette(logo), (int) (cx - lw / 2f + u * 0.8f), (int) (artMiddle - lh / 2f + u * 1.2f), lw, lh, null);
            g.setComposite(AlphaComposite.SrcOver);
            g.drawImage(logo, (int) (cx - lw / 2f), (int) (artMiddle - lh / 2f), lw, lh, null);
        } else {
            float r = 13 * u;
            g.setColor(new Color(0xD8E6F5));
            g.setStroke(new BasicStroke(1.6f * u));
            g.draw(new java.awt.geom.Ellipse2D.Float(cx - r, artMiddle - r, 2 * r, 2 * r));
            java.awt.geom.Path2D.Float play = new java.awt.geom.Path2D.Float();
            play.moveTo(cx - r * 0.35f, artMiddle - r * 0.5f);
            play.lineTo(cx - r * 0.35f, artMiddle + r * 0.5f);
            play.lineTo(cx + r * 0.5f, artMiddle);
            play.closePath();
            g.fill(play);
        }

        // title, letter-spaced, between a crimson and a blue rule (the flag's colours)
        float titleBase = 75 * u;
        Font titleFont = new Font(Font.SANS_SERIF, Font.BOLD, Math.round(8.5f * u));
        if (!title.isBlank() && titleFont.canDisplayUpTo(title) == -1) {
            g.setFont(titleFont.deriveFont(java.util.Map.of(java.awt.font.TextAttribute.TRACKING, 0.25f)));
            java.awt.FontMetrics metrics = g.getFontMetrics();
            float tw = metrics.stringWidth(title.toUpperCase(java.util.Locale.ROOT));
            g.setColor(new Color(0, 0, 0, 140));
            g.drawString(title.toUpperCase(java.util.Locale.ROOT), cx - tw / 2 + u * 0.4f, titleBase + u * 0.5f);
            g.setColor(Color.WHITE);
            g.drawString(title.toUpperCase(java.util.Locale.ROOT), cx - tw / 2, titleBase);
            float ruleY = titleBase - 3.2f * u, ruleLength = Math.min(22 * u, (w - tw) / 2 - 6 * u);
            if (ruleLength > 2 * u) {
                g.setPaint(new GradientPaint(cx - tw / 2 - 3 * u - ruleLength, ruleY, new Color(220, 20, 60, 0), cx - tw / 2 - 3 * u, ruleY, CRIMSON));
                g.fill(new java.awt.geom.Rectangle2D.Float(cx - tw / 2 - 3 * u - ruleLength, ruleY - 0.4f * u, ruleLength, 0.8f * u));
                g.setPaint(new GradientPaint(cx + tw / 2 + 3 * u, ruleY, BLUE, cx + tw / 2 + 3 * u + ruleLength, ruleY, new Color(47, 107, 255, 0)));
                g.fill(new java.awt.geom.Rectangle2D.Float(cx + tw / 2 + 3 * u, ruleY - 0.4f * u, ruleLength, 0.8f * u));
            }
        }

        // the hint
        Font hintFont = new Font(Font.SANS_SERIF, Font.PLAIN, Math.round(4.2f * u));
        if (!hint.isBlank() && hintFont.canDisplayUpTo(hint) == -1) {
            g.setFont(hintFont);
            g.setColor(new Color(0x9FC7DA));
            g.drawString(hint, cx - g.getFontMetrics().stringWidth(hint) / 2f, 84 * u);
        }
    }

    /** The logo's shape in black, for its shadow. */
    private static BufferedImage silhouette(BufferedImage logo) {
        BufferedImage shadow = new BufferedImage(logo.getWidth(), logo.getHeight(), BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < logo.getHeight(); y++) {
            for (int x = 0; x < logo.getWidth(); x++) shadow.setRGB(x, y, logo.getRGB(x, y) & 0xFF000000);
        }
        return shadow;
    }
}
