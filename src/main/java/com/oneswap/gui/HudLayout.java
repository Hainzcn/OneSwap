package com.oneswap.gui;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 所有图形先按真实投影提交，仅最终可见的图形占用网格。同一实体的不同提示允许共存。 */
final class HudLayout {
    enum Layer { ASSIST, AIM, IMMINENT, WARNING, LOCK, PRIMARY, HOVER, GUIDE, RED, YELLOW, NORMAL, PORTRAIT }
    record Shape(float x, float y, float dx, float dy, boolean diamond) {
        static Shape square(float x, float y, float size) {
            return new Shape(x, y, size / 2, size / 2, false);
        }

        static Shape diamond(float x, float y, float size) {
            return new Shape(x, y, size / 2, size / 2, true);
        }

        boolean intersects(Shape other) {
            float xGap = Math.abs(x - other.x), yGap = Math.abs(y - other.y);
            if (xGap >= dx + other.dx || yGap >= dy + other.dy) return false;
            if (diamond && other.diamond) return xGap + yGap < dx + other.dx;
            if (!diamond && !other.diamond) return true;
            Shape box = diamond ? other : this;
            return Math.max(0, xGap - box.dx) + Math.max(0, yGap - box.dy) < (diamond ? dx : other.dx);
        }
    }

    private record Key(UUID id, Layer layer) {}
    private record Entry(Key key, double order, List<Shape> shapes, Runnable draw) {}
    private record Occupant(UUID id, Shape shape) {}
    private final Long2ObjectOpenHashMap<List<Occupant>> cells = new Long2ObjectOpenHashMap<>();
    private final List<Entry> entries = new ArrayList<>();
    private final Set<Key> shown = new HashSet<>();
    private final Comparator<Entry> priority = Comparator.comparing((Entry e) -> e.key.layer)
            .thenComparingDouble(e -> e.order - (e.key.layer != Layer.WARNING && shown.contains(e.key) ? 0.35 : 0))
            .thenComparing(e -> e.key.id, Comparator.nullsFirst(Comparator.naturalOrder()));

    void add(UUID id, Layer layer, double order, List<Shape> shapes, Runnable draw) {
        entries.add(new Entry(new Key(id, layer), order, shapes, draw));
    }

    void reset() {
        entries.clear();
        cells.clear();
        shown.clear();
    }

    void render() {
        entries.sort(priority);
        shown.clear();
        int visible = 0;
        for (Entry entry : entries) {
            if (blocked(entry)) continue;
            for (Shape s : entry.shapes) visit(s, entry.key.id, true);
            shown.add(entry.key);
            entries.set(visible++, entry);
        }
        // 连线不占格。按入选顺序逆向绘制，保证低优先级连线处于主瞄点下方。
        for (int i = visible - 1; i >= 0; i--) entries.get(i).draw.run();
        entries.clear();
        cells.clear();
    }

    private boolean blocked(Entry entry) {
        for (Shape s : entry.shapes) {
            if (visit(s, entry.key.id, false)) return true;
        }
        return false;
    }

    private boolean visit(Shape s, UUID id, boolean insert) {
        int left = (int) Math.floor((s.x - s.dx) / 12), right = (int) Math.floor((s.x + s.dx) / 12);
        int top = (int) Math.floor((s.y - s.dy) / 12), bottom = (int) Math.floor((s.y + s.dy) / 12);
        Occupant occupant = insert ? new Occupant(id, s) : null;
        for (int x = left; x <= right; x++) {
            for (int y = top; y <= bottom; y++) {
                long cell = (long) x << 32 | y & 0xffffffffL;
                var bucket = cells.get(cell);
                if (insert) {
                    if (bucket == null) {
                        bucket = new ArrayList<>(4);
                        cells.put(cell, bucket);
                    }
                    bucket.add(occupant);
                } else if (bucket != null) {
                    for (var other : bucket) {
                        if (id != null && id.equals(other.id)) continue;
                        if (s.intersects(other.shape)) return true;
                    }
                }
            }
        }
        return false;
    }
}
