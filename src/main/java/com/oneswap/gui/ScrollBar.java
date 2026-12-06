package com.oneswap.gui;

import net.minecraft.client.gui.DrawContext;

/** 列表滚动条：几何、命中判定与绘制。首行下标由调用方维护。 */
final class ScrollBar {
    static final int WIDTH = 6;
    private static final int MIN_THUMB = 16;
    private static final int TRACK_COLOR = 0x40000000;
    private static final int THUMB_COLOR = 0xFF8A8A8A;

    private int x;
    private int top;
    private int viewHeight;
    private int rowHeight;
    private int rows;

    /** 视口几何；行数在内容变化时用 {@link #setRows} 单独更新。 */
    void layout(int x, int top, int viewHeight, int rowHeight) {
        this.x = x;
        this.top = top;
        this.viewHeight = viewHeight;
        this.rowHeight = rowHeight;
    }

    void setRows(int rows) {
        this.rows = rows;
    }

    int visibleRows() {
        return Math.max(1, this.viewHeight / this.rowHeight);
    }

    int maxFirstRow() {
        return Math.max(0, this.rows - visibleRows());
    }

    boolean needsScrollbar() {
        return this.rows > visibleRows();
    }

    int thumbHeight() {
        if (!needsScrollbar()) {
            return this.viewHeight;
        }
        return Math.max(MIN_THUMB, (int) ((long) this.viewHeight * this.viewHeight / (this.rows * this.rowHeight)));
    }

    int thumbY(int firstRow) {
        int travel = this.viewHeight - thumbHeight();
        int max = maxFirstRow();
        if (!needsScrollbar() || travel <= 0 || max <= 0) {
            return this.top;
        }
        return this.top + (int) ((long) travel * firstRow / max);
    }

    boolean contains(double mouseX, double mouseY) {
        return mouseX >= this.x && mouseX < this.x + WIDTH
                && mouseY >= this.top && mouseY < this.top + this.viewHeight;
    }

    /** 滑块中心对齐鼠标位置时对应的首行。 */
    int firstRowAt(double mouseY) {
        int travel = this.viewHeight - thumbHeight();
        int max = maxFirstRow();
        if (travel <= 0 || max <= 0) {
            return 0;
        }
        int offset = Math.clamp((int) (mouseY - this.top - thumbHeight() / 2.0), 0, travel);
        return Math.round((float) offset / travel * max);
    }

    void draw(DrawContext context, int firstRow) {
        if (!needsScrollbar()) {
            return;
        }
        context.fill(this.x, this.top, this.x + WIDTH, this.top + this.viewHeight, TRACK_COLOR);
        int thumbY = thumbY(firstRow);
        context.fill(this.x, thumbY, this.x + WIDTH, thumbY + thumbHeight(), THUMB_COLOR);
    }
}
