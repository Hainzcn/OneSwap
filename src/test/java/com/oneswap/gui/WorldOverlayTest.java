package com.oneswap.gui;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.render.state.WorldRenderState;
import net.minecraft.client.util.BufferAllocator;
import net.minecraft.client.util.math.MatrixStack;
import net.minecraft.util.math.Vec3d;
import org.joml.Matrix4f;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorldOverlayTest {
    @Test
    void frameDataIsClearedByTheVanillaWorldPass() {
        var state = new WorldRenderState();
        var key = RenderStateDataKey.<String>create();
        state.setData(key, "frame");
        assertEquals("frame", state.getData(key));
        state.clear();
        assertNull(state.getData(key));
    }

    @Test
    void vanillaQuadBufferContainsOnlyCameraRelativeVerticesWithHalfOpacity() {
        var origin = new Vec3d(27_000_000, 90, -25_000_000);
        var face = new WorldMarkers.Face(origin.add(0.1, -1, -4), origin.add(0.7, -1, -4),
                origin.add(0.7, -1, -3.4), origin.add(0.1, -1, -3.4), 0x8051E5D6);
        var format = VertexFormats.POSITION_COLOR;
        try (var allocator = new BufferAllocator(1024)) {
            var buffer = new BufferBuilder(allocator, VertexFormat.DrawMode.QUADS, format);
            WorldOverlay.fill(buffer, new MatrixStack().peek(), origin, face);
            try (var mesh = buffer.end()) {
                assertEquals(4, mesh.getDrawParameters().vertexCount());
                assertEquals(6, mesh.getDrawParameters().indexCount());
                var data = mesh.getBuffer().order(ByteOrder.nativeOrder());
                for (int i = 0; i < 4; i++) {
                    int base = i * format.getVertexSize();
                    int pos = base + format.getOffset(VertexFormatElement.POSITION);
                    assertEquals(i == 0 || i == 3 ? 0.1 : 0.7, data.getFloat(pos), 1e-6);
                    assertEquals(-1, data.getFloat(pos + 4));
                    assertEquals(i < 2 ? -4 : -3.4, data.getFloat(pos + 8), 1e-6);
                    int color = base + format.getOffset(VertexFormatElement.COLOR);
                    assertEquals(0x51, data.get(color) & 255);
                    assertEquals(0xE5, data.get(color + 1) & 255);
                    assertEquals(0xD6, data.get(color + 2) & 255);
                    assertEquals(0x80, data.get(color + 3) & 255);
                }
            }
        }
    }

    @Test
    void theNativeLineFormatRetainsBothWidthsAndANondegenerateScreenTangent() {
        var view = new Matrix4f();
        var projection = new Matrix4f().perspective((float) Math.toRadians(70), 16f / 9, 0.05f, 250);
        var transform = WorldOverlay.lineTransform(view, projection);
        var line = new WorldLines(Vec3d.ZERO, transform, 1920, 1080);
        var format = VertexFormats.POSITION_COLOR_NORMAL_LINE_WIDTH;
        var a = new Vec3d(0, 0, -2);
        var b = new Vec3d(0.012, 0.016, -80);
        try (var allocator = new BufferAllocator(1024)) {
            var buffer = new BufferBuilder(allocator, VertexFormat.DrawMode.LINES, format);
            line.draw(new WorldLines.Stroke(List.of(a, b), false, 0xDCCF94FF, WorldLines.Fade.NONE),
                    WorldOverlay.lines(buffer, new MatrixStack().peek()));
            try (var mesh = buffer.end()) {
                assertEquals(4, mesh.getDrawParameters().vertexCount());
                assertEquals(6, mesh.getDrawParameters().indexCount());
                var data = mesh.getBuffer().order(ByteOrder.nativeOrder());
                for (int i = 0; i < 4; i++) {
                    int base = i * format.getVertexSize();
                    var expected = i < 2 ? a : b;
                    assertEquals(expected.z, data.getFloat(base + format.getOffset(VertexFormatElement.POSITION) + 8));
                    assertEquals(WorldLines.width(expected), data.getFloat(base + format.getOffset(VertexFormatElement.LINE_WIDTH)));
                    int normal = base + format.getOffset(VertexFormatElement.NORMAL);
                    assertEquals(0.6, data.get(normal) / 127.0, 0.009);
                    assertEquals(0.8, data.get(normal + 1) / 127.0, 0.009);
                    assertEquals(0, data.get(normal + 2));
                }
            }
        }
    }

    @Test
    void bobbedAndRotatedViewPreservesDashSpacingAndDoesNotMutateTheGameMatrices() {
        var view = new Matrix4f().rotateX(0.1f).rotateY(0.35f);
        var projection = new Matrix4f().perspective((float) Math.toRadians(80), 16f / 9, 0.05f, 500)
                .translate(0.04f, -0.08f, 0.02f).rotateZ(0.08f);
        var originalView = new Matrix4f(view);
        var originalProjection = new Matrix4f(projection);
        var transform = WorldOverlay.lineTransform(view, projection);
        assertEquals(originalView, view);
        assertEquals(originalProjection, projection);
        var lines = new WorldLines(Vec3d.ZERO, transform, 1920, 1080);
        var points = List.of(new Vec3d(0.08, 0, -0.5), new Vec3d(-8, 5, -90));
        int[] dashes = {0};
        var start = screen(transform, points.getFirst());
        lines.draw(new WorldLines.Stroke(points, true, 0xDCFFA568, WorldLines.Fade.NONE), (first, last, tangent) -> {
            var a = first.position();
            var b = last.position();
            var from = screen(transform, a);
            var to = screen(transform, b);
            assertEquals(dashes[0]++ * 15, start.distanceTo(from), 1e-5);
            if (b.distanceTo(points.getLast()) > 1e-7) assertEquals(10, from.distanceTo(to), 1e-5);
            var axis = screen(transform, a.add(tangent)).subtract(from).normalize();
            assertEquals(1, axis.dotProduct(to.subtract(from).normalize()), 1e-5);
        });
        assertTrue(dashes[0] > 10);
    }

    @Test
    void vanillaLinesReceiveDistinctAlphaAndWidthAtEachEndOfAFadedDash() {
        var projection = new Matrix4f().perspective((float) Math.toRadians(90), 16f / 9, 0.05f, 250);
        var lines = new WorldLines(Vec3d.ZERO, WorldOverlay.lineTransform(new Matrix4f(), projection), 1920, 1080);
        var format = VertexFormats.POSITION_COLOR_NORMAL_LINE_WIDTH;
        var start = new Vec3d(0, 0, -1.1);
        var end = new Vec3d(0.01, 0, -1.2);
        var stroke = new WorldLines.Stroke(List.of(start, end), true, 0xDCCF94FF, WorldLines.Fade.CAMERA);
        try (var allocator = new BufferAllocator(1024)) {
            var buffer = new BufferBuilder(allocator, VertexFormat.DrawMode.LINES, format);
            lines.draw(stroke, WorldOverlay.lines(buffer, new MatrixStack().peek()));
            try (var mesh = buffer.end()) {
                assertEquals(4, mesh.getDrawParameters().vertexCount());
                var data = mesh.getBuffer().order(ByteOrder.nativeOrder());
                for (int i = 0; i < 4; i++) {
                    int base = i * format.getVertexSize();
                    int color = base + format.getOffset(VertexFormatElement.COLOR);
                    assertEquals(0xCF, data.get(color) & 255);
                    assertEquals(0x94, data.get(color + 1) & 255);
                    assertEquals(0xFF, data.get(color + 2) & 255);
                    assertEquals(i < 2 ? 110 : 143, data.get(color + 3) & 255);
                    assertEquals(WorldLines.width(i < 2 ? start : end),
                            data.getFloat(base + format.getOffset(VertexFormatElement.LINE_WIDTH)));
                }
            }
        }
    }

    private static Vec3d screen(Matrix4f transform, Vec3d point) {
        var p = new Vector4d(point.x, point.y, point.z, 1).mul(transform);
        return new Vec3d(p.x * 960 / p.w, p.y * 540 / p.w, 0);
    }
}
