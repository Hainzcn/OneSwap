package com.oneswap.gui;

import com.google.gson.JsonParser;
import com.oneswap.core.ProjectileForecast.Kind;
import com.oneswap.core.ThreatAwareness.Basis;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatAwareness.Cue;
import com.oneswap.core.ThreatAwareness.Flight;
import com.oneswap.core.ThreatAwareness.Phase;
import com.oneswap.core.ThreatSource;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.oneswap.gui.ThreatArcsTest.*;
import static org.junit.jupiter.api.Assertions.*;

class ThreatHeadFramesTest {
    private static final int SIDE = 400;
    private static final int SCALE = 2;
    private static final int PANEL = SIDE * SCALE;

    private static Map<Identifier, BufferedImage> sprites() throws IOException {
        var assets = Path.of("src/main/resources/assets");
        var atlas = JsonParser.parseString(Files.readString(assets.resolve("minecraft/atlases/gui.json")));
        var images = new HashMap<Identifier, BufferedImage>();
        for (var element : atlas.getAsJsonObject().getAsJsonArray("sources")) {
            var entry = element.getAsJsonObject();
            var name = Identifier.of(entry.get("resource").getAsString());
            var image = ImageIO.read(assets.resolve("oneswap/textures/" + name.getPath() + ".png").toFile());
            if (entry.has("regions")) {
                assertEquals(image.getWidth(), entry.get("divisor_x").getAsInt());
                assertEquals(image.getHeight(), entry.get("divisor_y").getAsInt());
                for (var part : entry.getAsJsonArray("regions")) {
                    var r = part.getAsJsonObject();
                    images.put(Identifier.of(r.get("sprite").getAsString()), image.getSubimage(
                            r.get("x").getAsInt(), r.get("y").getAsInt(), r.get("width").getAsInt(), r.get("height").getAsInt()));
                }
            } else images.put(Identifier.of(entry.get("sprite").getAsString()), image);
        }
        return images;
    }

    private static Cue aim(int id, String type, String variant, Vec3d direction, float amount) {
        var source = new ThreatSource(new UUID(0, id), id, Identifier.ofVanilla(type), variant, null);
        var charge = new Charge(0, Basis.OBSERVED, amount, amount);
        return new Cue(source, direction, direction, 20, -100, -100, -100, charge);
    }

    private static void paint(Graphics2D g, Map<Identifier, BufferedImage> images, ThreatArcs.Plan plan) {
        int samples = 4;
        var mesh = new BufferedImage(PANEL * samples, PANEL * samples, BufferedImage.TYPE_INT_RGB);
        var canvas = mesh.createGraphics();
        canvas.setColor(new Color(0x162131));
        canvas.fillRect(0, 0, mesh.getWidth(), mesh.getHeight());
        canvas.translate(mesh.getWidth() / 2, mesh.getHeight() / 2);
        canvas.scale(SCALE * samples, SCALE * samples);
        ThreatArcFramesTest.paintMesh(canvas, plan, SIDE);
        canvas.dispose();
        g.drawImage(mesh.getScaledInstance(PANEL, PANEL, java.awt.Image.SCALE_AREA_AVERAGING), 0, 0, null);
        g.translate(PANEL / 2, PANEL / 2);
        g.scale(SCALE, SCALE);
        g.setColor(new Color(0xA5B2C4));
        g.fillRect(-4, 0, 9, 1);
        g.fillRect(0, -4, 1, 9);
        g.translate(-SIDE / 2, -SIDE / 2);
        var heads = new ArrayList<ThreatHeads.Head>();
        var layout = new HudLayout();
        ThreatHeads.submit(layout, plan.inner(), SIDE, SIDE, heads::add);
        layout.render();
        assertEquals(4, heads.size());
        for (var head : heads) {
            g.setComposite(AlphaComposite.SrcOver.derive((head.color() >>> 24) / 255f));
            var image = images.get(head.sprite());
            assertNotNull(image);
            g.drawImage(image, head.x(), head.y(), head.width(), head.height(), null);
        }
    }

    @Test
    void exportFourBearingsThroughPreparationReleaseAndFlight() throws IOException {
        var images = sprites();
        String[] phases = {"准备中", "确认出手 · " + ThreatMotion.PEAK_MS + " ms", "预计直击 · 剩余 8 刻"};
        int header = 86;
        var sheet = new BufferedImage(PANEL * phases.length, PANEL + header, BufferedImage.TYPE_INT_RGB);
        var g = sheet.createGraphics();
        g.setColor(new Color(0xF6F8FB));
        g.fillRect(0, 0, sheet.getWidth(), sheet.getHeight());
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        var motion = new ThreatMotion();
        for (int i = 0; i < phases.length; i++) {
            int x = PANEL * i;
            g.setColor(new Color(0x1C2636));
            ThreatArcFramesTest.label(g, phases[i], 32, x + PANEL / 2, 55);
            var cues = new ArrayList<Cue>();
            if (i == 0) cues.add(preparation(FRONT, Basis.OBSERVED, 0.7f));
            cues.add(aim(6, "parched", "", new Vec3d(-1, 0, 0), 0.25f));
            cues.add(aim(7, "creeper", "charged_creeper", new Vec3d(1, 0, 1), 1));
            cues.add(aim(8, "creeper", "", new Vec3d(-1, 0, 2), 0.45f));
            var shot = new Flight(new UUID(7, 1), 1, Kind.ARROW, SHOT, source("skeleton"), FRONT,
                    Phase.DIRECT, i == 2 ? 8 : 18, 20);
            if (i == 1) frame(motion, 1, cues, shot);
            var plan = i == 0 ? frame(motion, 0, cues) : frame(motion, i == 1 ? 1 + ThreatMotion.PEAK_MS : 501, cues, shot);
            var panel = (Graphics2D) g.create();
            panel.translate(x, header);
            panel.clipRect(0, 0, PANEL - 1, PANEL);
            paint(panel, images, plan);
            panel.dispose();
        }
        g.dispose();
        var output = Path.of("build", "reports", "threat-heads.png");
        Files.createDirectories(output.getParent());
        assertTrue(ImageIO.write(sheet, "PNG", output.toFile()));
    }
}
