package com.oneswap.gui;

import com.oneswap.core.AimField;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.NativeImageBackedTexture;
import net.minecraft.util.Identifier;

import static com.oneswap.core.AimField.SIZE;

/** 纹理由客户端纹理管理器持有，只在新预测到达时上传。相同颜色分布复用同一纹理。 */
final class HeatTextures {
    private static final int[] PALETTE = palette();
    private float overlap;
    private Slot front = new Slot("dynamic/aim_heat");
    private Slot back = new Slot("dynamic/aim_heat_previous");

    private static int[] palette() {
        int[] colors = new int[1025];
        for (int i = 0; i < colors.length; i++) {
            double score = (double) i / (colors.length - 1);
            if (score >= 0.015) {
                int alpha = (int) Math.round(255 * Math.pow(score, 0.68));
                int green = (int) Math.round(213 - 176 * Math.clamp((score - 0.12) / 0.68, 0, 1));
                colors[i] = alpha << 24 | 0xFF0028 | green << 8;
            }
        }
        return colors;
    }

    static int color(double score) {
        return PALETTE[(int) Math.round(Math.clamp(score, 0, 1) * (PALETTE.length - 1))];
    }

    void draw(MinecraftClient mc, DrawContext draw, AimField field, AimField previous, float t, float opacity) {
        if (front.field != field) {
            Slot swap = back;
            back = front;
            front = swap;
        }
        if (front.field != field || !front.valid()) {
            front.prepare(mc, field);
            overlap = overlap(back.pixels, front.pixels);
        }
        float alpha = opacity / 100f;
        if (field.sameMask(previous) && back.field == previous && back.valid() && t < 1 && overlap >= 0) {
            float weight = t * alpha;
            back.draw(draw, previousOpacity(alpha, t, overlap));
            front.draw(draw, weight);
        } else {
            front.draw(draw, alpha);
        }
    }

    /** 源覆盖下，新图对旧图的平均遮蔽率按旧图的不透明度加权。负值表示无需过渡。 */
    static float overlap(int[] previous, int[] current) {
        int total = 0;
        int covered = 0;
        boolean changed = false;
        for (int i = 0; i < previous.length; i++) {
            int a = previous[i] >>> 24;
            int b = current[i] >>> 24;
            total += a;
            covered += a * b;
            changed |= previous[i] != current[i];
        }
        return !changed ? -1 : total == 0 ? 0 : covered / (255f * total);
    }

    static float previousOpacity(float opacity, float progress, float overlap) {
        return progress >= 1 ? 0 : opacity * (1 - progress) / (1 - opacity * progress * overlap);
    }

    private static final class Slot {
        private final Identifier id;
        private final int[] pixels = new int[SIZE * SIZE];
        private NativeImageBackedTexture texture;
        private AimField field;

        Slot(String path) {
            id = Identifier.of("oneswap", path);
        }

        boolean valid() {
            return texture != null && texture.getImage() != null;
        }

        void prepare(MinecraftClient mc, AimField next) {
            if (!valid()) {
                texture = new NativeImageBackedTexture("OneSwap aim heat", SIZE, SIZE, false);
                mc.getTextureManager().registerTexture(id, texture);
                field = null;
            }
            var image = texture.getImage();
            boolean dirty = field == null;
            for (int y = 0; y < SIZE; y++) {
                for (int x = 0; x < SIZE; x++) {
                    int value = color(next.score(x, y));
                    int index = y * SIZE + x;
                    if (field == null || pixels[index] != value) {
                        image.setColorArgb(x, SIZE - y - 1, value);
                        pixels[index] = value;
                        dirty = true;
                    }
                }
            }
            if (dirty) {
                texture.upload();
            }
            field = next;
        }

        void draw(DrawContext draw, float opacity) {
            int alpha = Math.round(opacity * 255);
            if (alpha > 0) {
                draw.drawTexture(RenderPipelines.GUI_TEXTURED, id, 0, 0, 0, 0, SIZE, SIZE, SIZE, SIZE,
                        alpha << 24 | 0xFFFFFF);
            }
        }
    }
}
