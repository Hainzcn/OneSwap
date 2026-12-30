package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimField;
import com.oneswap.core.AimGuide;
import com.oneswap.core.ArrowAim;
import com.oneswap.gui.AimProjection.Pixel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

import java.util.List;
import java.util.Locale;

import static com.oneswap.core.AimField.SIZE;

/** 只在同一目标的连续预测之间插值，所有坐标在当前帧重新投影。 */
final class ForecastHud {
    private static final Identifier HEAT = Identifier.of("oneswap", "dynamic/aim_heat");
    private static NativeImageBackedTexture texture;
    private static AimField uploaded;

    private final MinecraftClient mc;
    private final DrawContext draw;
    private final int width, height;
    private final float progress;

    ForecastHud(MinecraftClient mc, DrawContext draw, float progress) {
        this.mc = mc;
        this.draw = draw;
        this.width = draw.getScaledWindowWidth();
        this.height = draw.getScaledWindowHeight();
        this.progress = progress;
    }

    private Pixel pixel(Vec3d direction) {
        return AimProjection.pixel(mc.gameRenderer, direction, width, height);
    }

    private Pixel world(Vec3d position) {
        return pixel(position.subtract(mc.gameRenderer.getCamera().getCameraPos()).normalize());
    }

    void render(ArrowAim shot, AimGuide.Marker marker, OneSwapConfig cfg) {
        ArrowAim old = AimGuide.previous();
        AimField field = shot.field();
        path(shot.targetPath(), 0x72DDFF);
        path(shot.projectilePath(), 0xFFE9B4);
        if (field != null) {
            if (cfg.aimHeat && cfg.heatOpacity > 0) {
                heat(field, old == null ? null : old.field(), cfg.heatOpacity);
            }
            Pixel from = pixel(marker.direction());
            for (int i = 0; i < shot.releases().size(); i++) {
                Vec3d next = shot.releases().get(i);
                if (old != null && i < old.releases().size()) {
                    next = old.releases().get(i).lerp(next, progress);
                }
                Pixel to = pixel(next);
                int alpha = (int) ((235 - i * 32) * (0.5 + 0.5 * field.peak()));
                segment(from, to, alpha << 24 | 0xFFDC87, true);
                from = to;
            }
            if (cfg.aimStats) {
                stats(shot);
            }
        }
        if (cfg.releaseRing) {
            ring(shot);
        }
    }

    static int color(double score) {
        if (score < 0.015) {
            return 0;
        }
        int alpha = (int) Math.round(255 * Math.pow(score, 0.68));
        int green = (int) Math.round(213 - 176 * Math.clamp((score - 0.12) / 0.68, 0, 1));
        return alpha << 24 | 0xFF0028 | green << 8;
    }

    void heat(AimField field, AimField old, int opacity) {
        Vec3d center = old == null ? field.axis() : old.axis().lerp(field.axis(), progress);
        Vec3d right = old == null ? field.rightEdge() : old.rightEdge().lerp(field.rightEdge(), progress);
        Vec3d top = old == null ? field.topEdge() : old.topEdge().lerp(field.topEdge(), progress);
        Pixel origin = pixel(center), r = pixel(right), u = pixel(top);
        if (origin == null || r == null || u == null) {
            return;
        }
        if (texture == null || texture.getImage() == null) {
            texture = new NativeImageBackedTexture("OneSwap aim heat", SIZE, SIZE, false);
            mc.getTextureManager().registerTexture(HEAT, texture);
            uploaded = null;
        }
        if (uploaded != field) {
            var image = texture.getImage();
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    image.setColorArgb(x, SIZE - y - 1, color(field.score(x, y)));
                }
            }
            texture.upload();
            uploaded = field;
        }
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(origin.x(), origin.y());
        float scale = 2f / (SIZE - 1);
        matrix.mul(new org.joml.Matrix3x2f((r.x() - origin.x()) * scale, (r.y() - origin.y()) * scale,
                (origin.x() - u.x()) * scale, (origin.y() - u.y()) * scale, 0, 0));
        matrix.translate(-SIZE * 0.5F, -SIZE * 0.5F);
        draw.drawTexture(RenderPipelines.GUI_TEXTURED, HEAT, 0, 0, 0, 0, SIZE, SIZE, SIZE, SIZE,
                (opacity * 255 / 100) << 24 | 0xFFFFFF);
        matrix.popMatrix();
    }

    void area(AimGuide.Area area, int color) {
        var box = area.bounds();
        int alpha = (int) (95 + 150 * area.confidence());
        int tint = alpha << 24 | color & 0xFFFFFF;
        Pixel[] corners = new Pixel[8];
        for (int i = 0; i < (box.getLengthY() == 0 ? 4 : 8); i++) {
            corners[i] = world(new Vec3d((i & 1) == 0 ? box.minX : box.maxX,
                    i < 4 ? box.minY : box.maxY, (i & 2) == 0 ? box.minZ : box.maxZ));
            for (int bit = 1; bit <= 4; bit *= 2) {
                if ((i & bit) != 0) {
                    segment(corners[i - bit], corners[i], tint, false);
                }
            }
        }
        Pixel center = world(box.getCenter());
        if (center != null && Math.hypot(center.x() - width / 2f, center.y() - height / 2f) > 24) {
            var label = Text.translatable("oneswap.hud.forecastTicks", area.ticks());
            draw.drawCenteredTextWithShadow(mc.textRenderer, label, Math.round(center.x()), Math.round(center.y()) - 10, tint);
        }
    }

    private void path(List<Vec3d> path, int rgb) {
        Pixel previous = null;
        for (int i = 0; i < path.size(); i++) {
            Pixel point = world(path.get(i));
            int alpha = 205 - 135 * i / path.size();
            segment(previous, point, alpha << 24 | rgb, i == path.size() - 1);
            previous = point;
        }
    }

    private void segment(Pixel from, Pixel to, int color, boolean node) {
        if (from == null || to == null) {
            return;
        }
        float dx = to.x() - from.x(), dy = to.y() - from.y();
        float length = (float) Math.hypot(dx, dy);
        if (length < 0.6F) {
            return;
        }
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(from.x(), from.y());
        matrix.rotate((float) Math.atan2(dy, dx));
        int step = Math.max(6, (int) length / 32);
        for (int i = 0; i < length; i += step) {
            draw.fill(i, 0, Math.min(Math.round(length), i + step / 2), 1, color);
        }
        if (node) {
            matrix.translate(length, 0);
            matrix.rotate((float) Math.PI / 4);
            draw.fill(-1, -1, 2, 2, color);
        }
        matrix.popMatrix();
    }

    private void stats(ArrowAim shot) {
        int cx = width / 2, y = height / 2 + 17;
        int level = (int) Math.ceil(shot.field().peak() * 5);
        for (int i = 0; i < 5; i++) {
            int x = cx - 12 + i * 5;
            draw.fill(x, y, x + 4, y + 2, i < level ? 0xFF93EAD9 : 0x90303A47);
        }
        var time = Text.translatable("oneswap.hud.flight", String.format(Locale.ROOT, "%.2f", shot.flight() / 20));
        draw.drawCenteredTextWithShadow(mc.textRenderer, time, cx, y + 4, 0xFFE9F3FE);
    }

    private void ring(ArrowAim shot) {
        var cue = shot.cue(mc.player.getRotationVector());
        int color = switch (cue) {
            case DRAW -> 0xFFF0F6FF;
            case READY -> 0xFFFFB653;
            case RELEASE -> 0xFF6DFFC8;
            case UNCERTAIN -> 0xFFFFDE69;
            case BLOCKED -> 0xFFFF6565;
        };
        int radius = cue == ArrowAim.Cue.RELEASE ? 10 : 12;
        var matrix = draw.getMatrices();
        matrix.pushMatrix();
        matrix.translate(width / 2, height / 2);
        for (int i = 0; i < 24; i++) {
            if (cue != ArrowAim.Cue.UNCERTAIN || i % 2 == 0) {
                draw.fill(-1, -radius, 1, -radius + 1, i < shot.charge() * 24 ? color : 0x80465160);
            }
            matrix.rotate((float) Math.PI / 12);
        }
        matrix.popMatrix();
    }
}
