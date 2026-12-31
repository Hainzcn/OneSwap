package com.oneswap.gui;

import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexFormatElement;
import com.oneswap.gui.ThreatArcs.Arc;
import net.minecraft.client.gui.ScreenRect;
import net.minecraft.client.render.BufferBuilder;
import net.minecraft.client.render.VertexFormats;
import net.minecraft.client.util.BufferAllocator;
import org.joml.Matrix3x2f;
import org.junit.jupiter.api.Test;

import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ThreatArcsTest {
    @Test
    void attacksWinAcrossTheAngleSeamAndSeparateDirectionsSurvive() {
        var yellow = new Arc(Math.PI - 0.03, false, 1);
        var red = new Arc(-Math.PI + 0.02, true, 0.5f);
        var other = new Arc(0, false, 1);
        var dimmer = new Arc(-Math.PI + 0.05, true, 0.1f);
        for (var list : List.of(List.of(yellow, other, red, dimmer), List.of(dimmer, red, other, yellow))) {
            var result = ThreatArcs.prioritize(new ArrayList<>(list));
            assertEquals(List.of(red, other), result);
            assertEquals(0x73FF425A, result.getFirst().color());
            assertEquals(0xE6FFD65A, result.getLast().color());
        }
        var dense = new ArrayList<Arc>();
        for (int i = 0; i < 360; i++) dense.add(new Arc(Math.toRadians(i), i % 90 == 0, 1));
        var selected = ThreatArcs.prioritize(dense);
        assertEquals(4, selected.stream().filter(Arc::attack).count());
        for (var a : selected) for (var b : selected) {
            if (a != b) assertTrue(Math.abs(Math.IEEEremainder(a.angle() - b.angle(), Math.PI * 2)) >= ThreatArcs.SPAN);
        }
    }

    @Test
    void arcIsOneContinuousTranslucentStripWithoutOutline() {
        var arc = new Arc(-Math.PI / 2, true, 0.75f);
        var band = new ThreatArcs.Band(List.of(arc), new Matrix3x2f().translate(150, 100), 40, 2,
                new ScreenRect(108, 58, 84, 84));
        var format = VertexFormats.POSITION_COLOR;
        try (var allocator = new BufferAllocator(1024)) {
            var buffer = new BufferBuilder(allocator, VertexFormat.DrawMode.QUADS, format);
            band.setupVertices(buffer);
            try (var mesh = buffer.end()) {
                assertEquals(48, mesh.getDrawParameters().vertexCount());
                var data = mesh.getBuffer().order(ByteOrder.nativeOrder());
                for (int i = 0; i < 48; i++) {
                    int pos = i * format.getVertexSize() + format.getOffset(VertexFormatElement.POSITION);
                    double x = data.getFloat(pos) - 150, y = data.getFloat(pos + 4) - 100;
                    assertEquals(i % 4 < 2 ? 39 : 41, Math.hypot(x, y), 1e-4);
                    assertEquals(arc.angle() + ((i / 4 + (i % 4 == 1 || i % 4 == 2 ? 1 : 0)) / 12.0 - 0.5)
                            * ThreatArcs.SPAN, Math.atan2(y, x), 1e-5);
                    int c = i * format.getVertexSize() + format.getOffset(VertexFormatElement.COLOR);
                    assertEquals(0xFF, data.get(c) & 255);
                    assertEquals(0x42, data.get(c + 1) & 255);
                    assertEquals(0x5A, data.get(c + 2) & 255);
                    assertEquals(arc.color() >>> 24, data.get(c + 3) & 255);
                }
            }
        }
    }
}
