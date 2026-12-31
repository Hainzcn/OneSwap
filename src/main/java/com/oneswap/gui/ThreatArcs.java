package com.oneswap.gui;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.oneswap.core.HudView;
import com.oneswap.core.ThreatAwareness.Cue;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.ScreenRect;
import net.minecraft.client.gui.render.state.SimpleGuiElementRenderState;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.texture.TextureSetup;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** 水平来向独立于目标的屏幕投影。相交的短弧只绘制一次，攻击优先。 */
final class ThreatArcs {
    static final double SPAN = Math.toRadians(16);
    static final int RED = 0xFF425A;
    static final int YELLOW = 0xFFD65A;

    record Arc(double angle, boolean attack, float strength) {
        int color() {
            return Math.round(230 * strength) << 24 | (attack ? RED : YELLOW);
        }
    }

    private ThreatArcs() {}

    static List<Arc> select(List<Cue> cues, HudView view, Vec3d observer, int tick, float progress) {
        var choices = new ArrayList<Arc>(cues.size());
        for (var cue : cues) {
            float red = cue.attackStrength(tick + (double) progress);
            float strength = Math.max(red, cue.aimStrength(tick + (double) progress));
            double angle = view.bearing(cue.position(tick, progress).subtract(observer));
            if (strength > 0) choices.add(new Arc(angle, red > 0, strength));
        }
        return prioritize(choices);
    }

    static List<Arc> prioritize(List<Arc> choices) {
        choices.sort(Comparator.comparing(Arc::attack).thenComparing(Arc::strength).reversed()
                .thenComparingDouble(Arc::angle));
        var selected = new ArrayList<Arc>();
        for (var arc : choices) {
            boolean overlap = false;
            for (var prior : selected) {
                if (Math.abs(Math.IEEEremainder(arc.angle - prior.angle, 2 * Math.PI)) < SPAN) {
                    overlap = true;
                    break;
                }
            }
            if (!overlap) selected.add(arc);
        }
        return selected;
    }

    static void draw(DrawContext draw, CombatFrame frame, HudView view, Vec3d observer) {
        var scene = frame.scene();
        if (scene.threats().isEmpty()) return;
        int width = draw.getScaledWindowWidth(), height = draw.getScaledWindowHeight();
        int side = Math.min(width, height);
        if (side < 64) return;
        var arcs = select(scene.threats(), view, observer, scene.tick(), frame.progress());
        if (arcs.isEmpty()) return;
        float radius = side * 0.23f;
        int bound = (int) Math.ceil(radius + 2);
        var pose = new Matrix3x2f(draw.getMatrices()).translate(width / 2, height / 2);
        var bounds = new ScreenRect(-bound, -bound, 2 * bound, 2 * bound).transformEachVertex(pose);
        draw.state.addSimpleElement(new Band(arcs, pose, radius, Math.clamp(side / 140f, 2, 3), bounds));
    }

    record Band(List<Arc> arcs, Matrix3x2fc pose, float radius, float thickness,
                ScreenRect bounds) implements SimpleGuiElementRenderState {
        public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        public TextureSetup textureSetup() { return TextureSetup.empty(); }
        public ScreenRect scissorArea() { return null; }

        public void setupVertices(VertexConsumer vertices) {
            float inside = radius - thickness / 2, outside = radius + thickness / 2;
            for (var arc : arcs) {
                int color = arc.color();
                double start = arc.angle - SPAN / 2;
                float x = (float) Math.cos(start), y = (float) Math.sin(start);
                for (int i = 1; i <= 12; i++) {
                    double a = start + SPAN * i / 12;
                    float u = (float) Math.cos(a), v = (float) Math.sin(a);
                    vertices.vertex(pose, x * inside, y * inside).color(color);
                    vertices.vertex(pose, u * inside, v * inside).color(color);
                    vertices.vertex(pose, u * outside, v * outside).color(color);
                    vertices.vertex(pose, x * outside, y * outside).color(color);
                    x = u;
                    y = v;
                }
            }
        }
    }
}
