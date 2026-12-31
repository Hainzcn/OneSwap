package com.oneswap.gui;

import com.mojang.blaze3d.systems.ProjectionType;
import com.oneswap.core.AimGuide;
import com.oneswap.core.CombatScene;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.RenderLayers;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.VertexConsumer;
import net.minecraft.client.render.state.WorldRenderState;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;

import java.util.List;

/** 世界标记与相机参数绑定到同一帧，顶点交由原版半透明图层完成深度测试。 */
public final class WorldOverlay {
    private record Frame(Vec3d camera, WorldLines lines, List<WorldMarkers.Face> faces, List<WorldMarkers.Stroke> strokes) {}
    private static final RenderStateDataKey<Frame> FRAME = RenderStateDataKey.create(() -> "oneswap:world_markers");

    private WorldOverlay() {}

    public static void extract(WorldRenderState state, Camera camera, RenderTickCounter ticks,
                               Matrix4fc view, Matrix4fc projection) {
        var mc = MinecraftClient.getInstance();
        var scene = AimGuide.current();
        if (scene == null || !CombatScene.active(mc) || camera != mc.gameRenderer.getCamera()) return;
        long start = System.nanoTime();
        var origin = camera.getCameraPos();
        var world = new AimProjection.World(origin, new Matrix4f(projection).mul(view));
        var sample = CombatHud.prepare(mc, scene, ticks.getTickProgress(false), world);
        var markers = new WorldMarkers();
        markers.collect(mc, sample);
        var window = mc.getWindow();
        if ((!markers.strokes.isEmpty() || !markers.faces.isEmpty())
                && window.getFramebufferWidth() > 0 && window.getFramebufferHeight() > 0) {
            var lines = new WorldLines(origin, lineTransform(view, projection),
                    window.getFramebufferWidth(), window.getFramebufferHeight());
            state.setData(FRAME, new Frame(origin, lines, List.copyOf(markers.faces), List.copyOf(markers.strokes)));
        }
        AimGuide.recordWorld(System.nanoTime() - start);
    }

    // 1.21.11 的 linesTranslucent 图层应用视深偏移，rendertype_lines.vsh 再压缩视图空间。
    static Matrix4f lineTransform(Matrix4fc view, Matrix4fc projection) {
        var modelView = new Matrix4f(view);
        ProjectionType.PERSPECTIVE.apply(modelView, 1);
        return new Matrix4f(projection).scale(255f / 256).mul(modelView);
    }

    public static void render(WorldRenderContext context) {
        var frame = context.worldState().getData(FRAME);
        if (frame == null) return;
        long start = System.nanoTime();
        var matrix = context.matrices().peek();
        if (!frame.faces.isEmpty()) {
            var quads = context.consumers().getBuffer(RenderLayers.debugQuads());
            for (var face : frame.faces) fill(quads, matrix, frame.camera, face);
        }
        if (!frame.strokes.isEmpty()) {
            var sink = lines(context.consumers().getBuffer(RenderLayers.linesTranslucent()), matrix);
            for (var stroke : frame.strokes) frame.lines.draw(stroke.points(), stroke.dashed(), stroke.color(), sink);
        }
        AimGuide.recordWorld(System.nanoTime() - start);
    }

    static void fill(VertexConsumer quads, MatrixStack.Entry matrix, Vec3d camera, WorldMarkers.Face face) {
        vertex(quads, matrix, face.a().subtract(camera), face.color());
        vertex(quads, matrix, face.b().subtract(camera), face.color());
        vertex(quads, matrix, face.c().subtract(camera), face.color());
        vertex(quads, matrix, face.d().subtract(camera), face.color());
    }

    static WorldLines.Sink lines(VertexConsumer lines, MatrixStack.Entry matrix) {
        return (a, b, tangent, color, first, last) -> {
            float x = (float) tangent.x, y = (float) tangent.y, z = (float) tangent.z;
            vertex(lines, matrix, a, color).normal(matrix, x, y, z).lineWidth(first);
            vertex(lines, matrix, b, color).normal(matrix, x, y, z).lineWidth(last);
        };
    }

    private static VertexConsumer vertex(VertexConsumer consumer, MatrixStack.Entry matrix, Vec3d p, int color) {
        return consumer.vertex(matrix, (float) p.x, (float) p.y, (float) p.z).color(color);
    }
}
