package com.oneswap.gui;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.oneswap.core.ThreatAwareness.Basis;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatSource;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.ScreenRect;
import net.minecraft.client.gui.render.state.SimpleGuiElementRenderState;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.texture.TextureSetup;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

/** 内圈和推进带分别占位。所有半透明面共用扇片端点，交界处只提交一层颜色。 */
final class ThreatArcs {
    static final double SPAN = Math.toRadians(16);
    private static final double PEAK_SPAN = Math.toRadians(21.6);
    static final int RED = 0xFF425A;
    static final int YELLOW = 0xFFD65A;
    static final int ORANGE = 0xFF9138;
    static final int AMBER = 0xFFB347;

    enum Priority { SOLE_DANGER, RELEASE, AIM, FLIGHT, FEEDBACK, FADE }

    record Wave(int rgb, double progress, double fill, double outer, boolean edge) {}

    // GUI 的 Y 轴向下，角度递增即屏幕顺时针。分界点始终以弧心为参照。
    record Sweep(double fraction, boolean reverse) {
        static Sweep of(Charge charge, float partial) {
            if (charge == null || charge.basis() == Basis.UNKNOWN) return null;
            return new Sweep(charge.amount(partial), charge.basis() == Basis.INTERVAL);
        }

        double boundary() {
            return (reverse ? 0.5 - fraction : fraction - 0.5) * SPAN;
        }

        boolean filled(double offset) {
            return reverse ? offset > boundary() : offset < boundary();
        }
    }

    record Arc(UUID id, double angle, Priority priority, double time, boolean direct, int color, double kick,
               Wave wave, Sweep sweep, ThreatSource source) {
        boolean danger() { return Double.isFinite(time); }
        double span() { return SPAN + kick * (PEAK_SPAN - SPAN); }

        int tint(double mid) {
            return sweep != null && sweep.filled(delta(mid - angle)) ? (color & 0xff000000) | AimStyle.PREPARING : color;
        }
    }

    record Plan(List<Arc> inner, List<Arc> waves, Set<UUID> covered) {
        static final Plan EMPTY = new Plan(List.of(), List.of(), Set.of());

        AimProjection arrow(AimProjection point, int width, int height) {
            if (inner.isEmpty() && waves.isEmpty()) return point;
            int cx = width / 2, cy = height / 2;
            double dx = point.x() - cx, dy = point.y() - cy;
            int side = Math.min(width, height);
            double radius = Math.hypot(dx, dy);
            double minimum = Math.min(side / 2.0 - 9, outerRadius(side) + 11);
            if (radius >= minimum || radius == 0) return point;
            return new AimProjection((float) (cx + dx * minimum / radius), (float) (cy + dy * minimum / radius), true);
        }

        boolean warning(boolean edge, UUID id) { return !edge || !covered.contains(id); }
    }

    private ThreatArcs() {}

    static int color(int rgb, double opacity) {
        return (int) Math.round(255 * Math.clamp(opacity, 0, 1)) << 24 | rgb & 0xffffff;
    }

    static double delta(double angle) {
        return Math.IEEEremainder(angle, 2 * Math.PI);
    }

    private static List<Arc> select(List<Arc> ordered) {
        var selected = new ArrayList<Arc>();
        for (var arc : ordered) {
            if (selected.stream().noneMatch(a -> Math.abs(delta(a.angle - arc.angle)) < SPAN)) selected.add(arc);
        }
        return List.copyOf(selected);
    }

    static Plan prioritize(List<Arc> choices, Plan old) {
        if (choices.isEmpty()) return Plan.EMPTY;
        var danger = Comparator.comparingDouble(Arc::time).thenComparing(a -> !a.direct);
        var inner = select(choices.stream().filter(a -> a.color >>> 24 != 0)
                .sorted(Comparator.comparing(Arc::priority).thenComparing(danger)
                        .thenComparing(a -> old.inner.stream().noneMatch(b -> b.id.equals(a.id)))
                        .thenComparing(Arc::id)).toList());
        var waves = select(choices.stream().filter(a -> a.wave != null)
                .sorted(danger.thenComparing(a -> old.waves.stream().noneMatch(b -> b.id.equals(a.id)))
                        .thenComparing(Arc::id)).toList());
        var covered = choices.stream().filter(Arc::danger).filter(a ->
                matches(inner, a) || matches(waves, a)).map(Arc::id).collect(Collectors.toUnmodifiableSet());
        return new Plan(inner, waves, covered);
    }

    private static boolean matches(List<Arc> selected, Arc candidate) {
        return selected.stream().anyMatch(a -> a.danger() && Math.abs(delta(a.angle - candidate.angle)) < SPAN);
    }

    // 常规窗口在底部预留 42 个 GUI 像素。更小的窗口限制向心收缩，保持两圈间距。
    static double outerRadius(int side) {
        return Math.clamp(side * 0.5 - 42, side * 0.32, side * 0.39);
    }

    static double innerRadius(int side) {
        return outerRadius(side) - side * 0.05;
    }

    static void draw(DrawContext draw, Plan plan, HudLayout layout) {
        if (plan == Plan.EMPTY) return;
        int width = draw.getScaledWindowWidth(), height = draw.getScaledWindowHeight();
        int side = Math.min(width, height);
        if (side < 64) return;
        int bound = (int) Math.ceil(outerRadius(side) + 2);
        var pose = new Matrix3x2f(draw.getMatrices()).translate(width / 2, height / 2);
        var bounds = new ScreenRect(-bound, -bound, 2 * bound, 2 * bound).transformEachVertex(pose);
        draw.state.addSimpleElement(new Band(plan, pose, side, bounds));
        ThreatHeads.submit(layout, plan.inner, width, height, head -> head.draw(draw));
    }

    @FunctionalInterface
    interface Strip {
        void draw(double a, double b, double inside, double outside, int fromColor, int toColor);
    }

    private static void cuts(TreeSet<Double> cuts, double angle, double span) {
        for (int i = -6; i <= 6; i++) cuts.add(delta(angle + SPAN * i / 12));
        if (span > SPAN) {
            double step = SPAN / 12;
            for (double d = SPAN / 2 + step; d < span / 2; d += step) {
                cuts.add(delta(angle - d));
                cuts.add(delta(angle + d));
            }
            cuts.add(delta(angle - span / 2));
            cuts.add(delta(angle + span / 2));
        }
    }

    private static Arc covering(List<Arc> arcs, double angle, boolean inner) {
        Arc best = null;
        double closest = Double.MAX_VALUE;
        for (var arc : arcs) {
            double d = Math.abs(delta(angle - arc.angle));
            if (d < (inner ? arc.span() : SPAN) / 2 && d < closest) {
                best = arc;
                closest = d;
            }
        }
        return best;
    }

    static void mesh(Plan plan, int side, Strip strip) {
        double radius = innerRadius(side), outer = outerRadius(side);
        double width = Math.clamp(side / 140.0, 2, 3);
        var cuts = new TreeSet<Double>();
        for (var arc : plan.inner) {
            cuts(cuts, arc.angle, arc.span());
            if (arc.sweep != null && arc.sweep.fraction > 0 && arc.sweep.fraction < 1) {
                cuts.add(delta(arc.angle + arc.sweep.boundary()));
            }
        }
        for (var arc : plan.waves) cuts(cuts, arc.angle, SPAN);
        if (cuts.isEmpty()) return;
        double a = cuts.last() - 2 * Math.PI;
        for (double b : cuts) {
            double mid = (a + b) * 0.5;
            var inner = covering(plan.inner, mid, true);
            double half = width * (inner == null ? 1 : 1 + inner.kick) / 2;
            if (inner != null) {
                int tint = inner.tint(mid);
                strip.draw(a, b, radius - half, radius + half, tint, tint);
            }
            var radial = covering(plan.waves, mid, false);
            if (radial != null) {
                var wave = radial.wave;
                double start = radius + half, end = outer - width / 2;
                double edge = start + (end - start) * wave.progress;
                double front = wave.edge && wave.progress < 1 ? Math.max(start, edge - 1) : edge;
                if (wave.fill > 0 && front > start) strip.draw(a, b, start, front,
                        color(wave.rgb, wave.fill * 0.5), color(wave.rgb, wave.fill * 0.3));
                if (front < edge) {
                    int tint = color(wave.rgb, 0.3 + 0.4 * Math.min(1, end - edge));
                    strip.draw(a, b, front, edge, tint, tint);
                }
                if (wave.outer > 0) {
                    int tint = color(wave.rgb, wave.outer);
                    strip.draw(a, b, end, outer + width / 2, tint, tint);
                }
            }
            a = b;
        }
    }

    record Band(Plan plan, Matrix3x2fc pose, int side, ScreenRect bounds) implements SimpleGuiElementRenderState {
        public RenderPipeline pipeline() { return RenderPipelines.GUI; }
        public TextureSetup textureSetup() { return TextureSetup.empty(); }
        public ScreenRect scissorArea() { return null; }

        public void setupVertices(VertexConsumer vertices) {
            mesh(plan, side, (a, b, inside, outside, from, to) -> {
                float x = (float) Math.cos(a), y = (float) Math.sin(a);
                float u = (float) Math.cos(b), v = (float) Math.sin(b);
                vertices.vertex(pose, x * (float) inside, y * (float) inside).color(from);
                vertices.vertex(pose, u * (float) inside, v * (float) inside).color(from);
                vertices.vertex(pose, u * (float) outside, v * (float) outside).color(to);
                vertices.vertex(pose, x * (float) outside, y * (float) outside).color(to);
            });
        }
    }
}
