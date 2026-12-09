package com.oneswap.gui;

import net.minecraft.client.gui.DrawContext;

import java.util.function.IntConsumer;

/**
 * 列表滚动条：几何、绘制与鼠标交互。
 *
 * <p>首行下标仍由调用方持有，滚动条只通过构造时给的回调请求改值——重建、夹取都归调用方。</p>
 */
final class ScrollBar {
    static final int WIDTH = 6;
    private static final int MIN_THUMB = 16;
    private static final int TRACK_COLOR = 0x40000000;
    private static final int THUMB_COLOR = 0xFF8A8A8A;

    private final IntConsumer scrollTo;
    private int x;
    private int top;
    private int viewHeight;
    private int rowHeight;
    private int rows;
    /** 滚轮生效的区域：整个列表，不只是滚动条那一条。 */
    private int wheelX;
    private int wheelY;
    private int wheelWidth;
    private int wheelHeight;
    private boolean dragging;

    ScrollBar(IntConsumer scrollTo) {
        this.scrollTo = scrollTo;
    }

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

    /** 滚轮只在列表区域内生效，两个界面统一这个手感。 */
    void wheelArea(int x, int y, int width, int height) {
        this.wheelX = x;
        this.wheelY = y;
        this.wheelWidth = width;
        this.wheelHeight = height;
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

    // ── 鼠标事件：返回 true 表示这一下已被滚动条吃掉 ─────────────

    boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0 || !needsScrollbar() || !contains(mouseX, mouseY)) {
            return false;
        }
        this.dragging = true;
        this.scrollTo.accept(firstRowAt(mouseY));
        return true;
    }

    boolean mouseDragged(double mouseY) {
        if (!this.dragging) {
            return false;
        }
        this.scrollTo.accept(firstRowAt(mouseY));
        return true;
    }

    boolean mouseReleased() {
        boolean wasDragging = this.dragging;
        this.dragging = false;
        return wasDragging;
    }

    boolean mouseScrolled(double mouseX, double mouseY, double vertical, int firstRow) {
        if (vertical == 0.0 || !needsScrollbar()
                || mouseX < this.wheelX || mouseX >= this.wheelX + this.wheelWidth
                || mouseY < this.wheelY || mouseY >= this.wheelY + this.wheelHeight) {
            return false;
        }
        this.scrollTo.accept(firstRow - (int) Math.signum(vertical));
        return true;
    }
}
