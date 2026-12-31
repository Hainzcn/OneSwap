package com.oneswap.gui;

import com.google.gson.JsonParser;
import com.oneswap.OneSwapClient;
import com.oneswap.core.ThreatSource;
import net.minecraft.client.gl.RenderPipelines;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.PlayerSkinDrawer;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** 头像只跟随入选的内弧，固定朝上。原版 GUI 图集负责纹理加载和资源重载。 */
final class ThreatHeads {
    private static final int SIZE = 8;
    private static final Map<Identifier, Face> FACES = readIndex();

    private ThreatHeads() {}

    private record Face(Identifier sprite, int width, int height, Map<String, Identifier> variants) {}

    private static Map<Identifier, Face> readIndex() {
        var result = new HashMap<Identifier, Face>();
        try (var stream = ThreatHeads.class.getResourceAsStream("/assets/oneswap/mob_heads.json")) {
            if (stream == null) throw new IOException("Missing mob_heads.json");
            var root = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8)).getAsJsonObject();
            for (var entry : root.entrySet()) {
                var json = entry.getValue().getAsJsonObject().getAsJsonObject("8x8");
                var variants = new HashMap<String, Identifier>();
                if (json.has("variants")) {
                    json.getAsJsonObject("variants").entrySet().forEach(e ->
                            variants.put(e.getKey(), Identifier.of(e.getValue().getAsString())));
                }
                result.put(Identifier.of(entry.getKey()), new Face(Identifier.of(json.get("sprite").getAsString()),
                        json.get("width").getAsInt(), json.get("height").getAsInt(), Map.copyOf(variants)));
            }
            return Map.copyOf(result);
        } catch (IOException | RuntimeException e) {
            OneSwapClient.LOGGER.warn("Unable to read mob head index", e);
            return Map.of();
        }
    }

    record Head(Identifier sprite, SkinTextures skin, int x, int y, int width, int height, int color) {
        void draw(DrawContext draw) {
            if (skin != null) PlayerSkinDrawer.draw(draw, skin, x, y, SIZE, color);
            else draw.drawGuiTexture(RenderPipelines.GUI_TEXTURED, sprite, x, y, width, height, color);
        }

        HudLayout.Shape bounds() {
            return new HudLayout.Shape(x + width / 2f, y + height / 2f, width / 2f, height / 2f, false);
        }
    }

    static Head place(ThreatSource source, double angle, int color, int width, int height) {
        if (source == null || color >>> 24 == 0) return null;
        // 固定退让距离包含 1.5 倍峰值线宽、正立方形的半对角线和像素取整余量。
        double radius = ThreatArcs.innerRadius(Math.min(width, height)) - 10;
        if (radius < 15) return null;
        int w = SIZE, h = SIZE;
        Identifier sprite = null;
        if (source.skin() == null) {
            var face = FACES.get(source.type());
            if (face == null) return null;
            sprite = face.variants.getOrDefault(source.variant(), face.sprite);
            double scale = (double) SIZE / Math.max(face.width, face.height);
            w = (int) Math.round(face.width * scale);
            h = (int) Math.round(face.height * scale);
        }
        int x = width / 2 + (int) Math.round(Math.cos(angle) * radius - w / 2.0);
        int y = height / 2 + (int) Math.round(Math.sin(angle) * radius - h / 2.0);
        return new Head(sprite, source.skin(), x, y, w, h, color | 0xFFFFFF);
    }

    static void submit(HudLayout layout, List<ThreatArcs.Arc> inner, int width, int height, Consumer<Head> paint) {
        for (int i = 0; i < inner.size(); i++) {
            var arc = inner.get(i);
            var head = place(arc.source(), arc.angle(), arc.color(), width, height);
            if (head != null) {
                layout.add(null, HudLayout.Layer.PORTRAIT, i, List.of(head.bounds()), () -> paint.accept(head));
            }
        }
    }
}
