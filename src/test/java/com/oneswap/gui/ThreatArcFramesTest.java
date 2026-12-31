package com.oneswap.gui;

import com.oneswap.core.ThreatAwareness.Basis;
import com.oneswap.core.ThreatAwareness.Burst;
import com.oneswap.core.ThreatAwareness.Phase;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static com.oneswap.gui.ThreatArcsTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ThreatArcFramesTest {
    private static final int SIDE = 480;
    private static final int WIDTH = 288;
    private static final int HEIGHT = 304;
    private static final int SCALE = 4;
    private static final int AA = 3;

    private static ThreatArcs.Plan sample(Vec3d direction, int column) {
        var motion = new ThreatMotion();
        var aim = frame(motion, 0, List.of(aim(20, direction)));
        if (column == 0) return aim;
        var burst = new Burst(SHOT.volley(), SHOOTER, 5, 20, direction);
        var phase = switch (column) {
            case 3 -> Phase.MISS;
            case 4 -> Phase.UNKNOWN;
            case 6 -> Phase.BLAST;
            default -> Phase.DIRECT;
        };
        double t = column == 5 ? 10.5 : column == 6 ? 5 : column == 7 ? 3 : 18;
        var shot = shot(1, burst, phase, t, direction);
        frame(motion, 0, shot);
        return frame(motion, column == 1 ? 0 : column == 2 ? ThreatMotion.PEAK_MS : ThreatMotion.SETTLE_MS, shot);
    }

    private static BufferedImage render(double angle, ThreatArcs.Plan plan, Color background, double radius) {
        double x = Math.cos(angle), y = Math.sin(angle);
        var image = new BufferedImage(WIDTH * AA, HEIGHT * AA, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(background);
        g.fillRect(0, 0, image.getWidth(), image.getHeight());
        g.translate(image.getWidth() / 2, image.getHeight() / 2);
        g.scale(SCALE * AA, SCALE * AA);
        g.translate(-radius * x, -radius * y);
        paintMesh(g, plan, SIDE);
        g.dispose();
        return image;
    }

    static void paintMesh(Graphics2D g, ThreatArcs.Plan plan, int side) {
        ThreatArcs.mesh(plan, side, (a, b, inner, outer, from, to) -> {
            double mid = (a + b) / 2;
            float u = (float) Math.cos(mid), v = (float) Math.sin(mid);
            var path = new Path2D.Double();
            path.moveTo(inner * Math.cos(a), inner * Math.sin(a));
            path.lineTo(inner * Math.cos(b), inner * Math.sin(b));
            path.lineTo(outer * Math.cos(b), outer * Math.sin(b));
            path.lineTo(outer * Math.cos(a), outer * Math.sin(a));
            path.closePath();
            g.setPaint(new GradientPaint((float) inner * u, (float) inner * v, new Color(from, true),
                    (float) outer * u, (float) outer * v, new Color(to, true)));
            g.fill(path);
        });
    }

    static void label(Graphics2D g, String text, int size, int x, int y) {
        g.setFont(new Font("Microsoft YaHei", Font.PLAIN, size));
        g.drawString(text, x - g.getFontMetrics().stringWidth(text) / 2, y);
    }

    private static void assertUnclipped(BufferedImage frame, Color background) {
        int right = frame.getWidth() - 1, bottom = frame.getHeight() - 1;
        for (int x = 0; x <= right; x++) {
            assertEquals(background.getRGB(), frame.getRGB(x, 0));
            assertEquals(background.getRGB(), frame.getRGB(x, bottom));
        }
        for (int y = 0; y <= bottom; y++) {
            assertEquals(background.getRGB(), frame.getRGB(0, y));
            assertEquals(background.getRGB(), frame.getRGB(right, y));
        }
    }

    @Test
    void exportTheSameSectorMeshOnBothBackgrounds() throws IOException {
        String[] labels = {"瞄准", "出手", "弹出峰值", "预计射偏", "依据不足", "直击半程", "范围波及", "紧急直击"};
        String settled = ThreatMotion.SETTLE_MS + " ms";
        String[] times = {"16°", "0 ms", ThreatMotion.PEAK_MS + " ms", settled, settled, "10.5 刻", "5 刻", "3 刻"};
        int margin = 118, header = 90;
        var sheet = new BufferedImage(margin + labels.length * WIDTH, header + 4 * HEIGHT, BufferedImage.TYPE_INT_RGB);
        var g = sheet.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0xFAFBFC));
        g.fillRect(0, 0, sheet.getWidth(), header);
        for (int col = 0; col < labels.length; col++) {
            int x = margin + WIDTH * col + WIDTH / 2;
            g.setColor(new Color(0x1C2636));
            label(g, labels[col], 21, x, 36);
            g.setColor(new Color(0x495666));
            label(g, times[col], 17, x, 64);
        }
        for (int row = 0; row < 4; row++) {
            int y = header + row * HEIGHT;
            boolean dark = row % 2 == 0;
            var background = new Color(dark ? 0x162131 : 0xE1E6EB);
            g.setColor(background);
            g.fillRect(0, y, sheet.getWidth(), HEIGHT);
            g.setColor(new Color(dark ? 0xE5EBF3 : 0x273341));
            label(g, row < 2 ? "正前" : "右后", 20, margin / 2, y + HEIGHT / 2 + 6);
            for (int col = 0; col < labels.length; col++) {
                double angle = row < 2 ? -Math.PI / 2 : Math.PI / 4;
                var plan = sample(new Vec3d(Math.cos(angle), 0, Math.sin(angle)), col);
                var tile = render(angle, plan, background, (ThreatArcs.innerRadius(SIDE) + ThreatArcs.outerRadius(SIDE)) / 2);
                assertUnclipped(tile, background);
                g.drawImage(tile.getScaledInstance(WIDTH, HEIGHT, java.awt.Image.SCALE_AREA_AVERAGING),
                        margin + col * WIDTH, y, null);
            }
        }
        g.dispose();
        var output = Path.of("build", "reports", "threat-arcs.png");
        Files.createDirectories(output.getParent());
        assertTrue(ImageIO.write(sheet, "PNG", output.toFile()));
        for (int col = 0; col < labels.length; col++) {
            int center = margin + col * WIDTH + WIDTH / 2;
            assertNotEquals(sheet.getRGB(1, header), sheet.getRGB(center, header + HEIGHT / 2 + 48));
        }
    }
    @Test
    void exportChargeDirectionAndConfirmedRelease() throws IOException {
        String[] labels = {"0%", "25%", "50%", "75%", "100% 就绪", "确认出手", ThreatMotion.PEAK_MS + " ms 峰值"};
        int margin = 212, header = 72, rowHeight = 114;
        var sheet = new BufferedImage(margin + labels.length * WIDTH, header + 4 * rowHeight, BufferedImage.TYPE_INT_RGB);
        var g = sheet.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(new Color(0xFAFBFC));
        g.fillRect(0, 0, sheet.getWidth(), header);
        g.setColor(new Color(0x1C2636));
        for (int col = 0; col < labels.length; col++) {
            label(g, labels[col], 22, margin + WIDTH * col + WIDTH / 2, 45);
        }
        for (int row = 0; row < 4; row++) {
            boolean front = row < 2;
            var basis = row % 2 == 0 ? Basis.OBSERVED : Basis.INTERVAL;
            var direction = front ? FRONT : FRONT.negate();
            var motion = new ThreatMotion();
            int y = header + row * rowHeight;
            var background = new Color(front ? 0x162131 : 0xE1E6EB);
            g.setColor(background);
            g.fillRect(0, y, sheet.getWidth(), rowHeight);
            g.setColor(new Color(front ? 0xE5EBF3 : 0x273341));
            label(g, (front ? "正前" : "正后") + (row % 2 == 0 ? " · 顺时针" : " · 逆时针"), 20,
                    margin / 2, y + rowHeight / 2 + 6);
            for (int col = 0; col < labels.length; col++) {
                var burst = new Burst(SHOT.volley(), SHOOTER, 5, 20, direction);
                var plan = col <= 4 ? frame(motion, col, List.of(preparation(direction, basis, col / 4f)))
                        : frame(motion, col == 5 ? 5 : 5 + ThreatMotion.PEAK_MS, shot(7, burst, Phase.DIRECT, 20, direction));
                var tile = render(front ? -Math.PI / 2 : Math.PI / 2, plan, background, ThreatArcs.innerRadius(SIDE));
                var crop = tile.getSubimage(0, (HEIGHT - rowHeight) * AA / 2, WIDTH * AA, rowHeight * AA);
                assertUnclipped(crop, background);
                g.drawImage(crop.getScaledInstance(WIDTH, rowHeight, java.awt.Image.SCALE_AREA_AVERAGING),
                        margin + col * WIDTH, y, null);
            }
        }
        g.dispose();
        var output = Path.of("build", "reports", "threat-charge.png");
        Files.createDirectories(output.getParent());
        assertTrue(ImageIO.write(sheet, "PNG", output.toFile()));
    }
}
