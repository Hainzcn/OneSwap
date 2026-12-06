package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.SpearFilterMode;
import com.oneswap.core.TriggerFilter;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/** 名单编辑界面；编辑使用工作副本，保存后才写回配置。 */
public final class SpearFilterScreen extends Screen {
    private static final int DIALOG_WIDTH = 400;
    private static final int PADDING = 10;
    /** 标题占位高度；列表从这里往下开始。 */
    private static final int HEADER_HEIGHT = 32;
    private static final int FOOTER_HEIGHT = 30;
    private static final int ROW_HEIGHT = 22;
    private static final int BTN_SIZE = 18;
    private static final int BTN_GAP = 2;
    private static final int BUTTONS_WIDTH = (BTN_SIZE + BTN_GAP) * 4;
    /** 序号列宽。 */
    private static final int INDEX_WIDTH = 22;
    private static final int MAX_LENGTH = 128;
    private static final int TEXT_COLOR = 0xFFE0E0E0;
    private static final int ERROR_COLOR = 0xFFFF5555;

    private final Screen parent;
    private final SpearFilterMode mode;
    /** 工作副本，保存时才写回配置，避免编辑到一半把配置写脏。 */
    private final List<String> entries = new ArrayList<>();
    /** 当前可见行的输入框，按显示顺序，用于重建后恢复焦点。 */
    private final List<TextFieldWidget> visibleFields = new ArrayList<>();
    private final ScrollBar scrollBar = new ScrollBar();

    private int dialogLeft;
    private int dialogTop;
    private int dialogHeight;
    private int listX;
    private int listY;
    private int listWidth;
    private int listHeight;
    /** 列表顶部显示的第一行在 entries 里的下标。 */
    private int firstRow;
    private boolean draggingScrollbar;
    private boolean pendingRebuild;
    /** 重建后要聚焦的行下标，-1 表示不聚焦。 */
    private int focusRow = -1;

    public SpearFilterScreen(Screen parent, SpearFilterMode mode) {
        super(Text.translatable(mode == SpearFilterMode.WHITELIST
                ? "oneswap.gui.filter.title.whitelist"
                : "oneswap.gui.filter.title.blacklist"));
        this.parent = parent;
        this.mode = mode;
        this.entries.addAll(mode == SpearFilterMode.WHITELIST
                ? OneSwapConfig.get().spearWhitelist
                : OneSwapConfig.get().spearBlacklist);
    }

    @Override
    protected void init() {
        this.dialogHeight = Math.max(160, this.height - 90);
        this.dialogLeft = (this.width - DIALOG_WIDTH) / 2;
        this.dialogTop = Math.max(6, (this.height - this.dialogHeight) / 2);
        this.listX = this.dialogLeft + PADDING;
        this.listY = this.dialogTop + HEADER_HEIGHT;
        this.listWidth = DIALOG_WIDTH - PADDING * 2;
        this.listHeight = this.dialogHeight - HEADER_HEIGHT - FOOTER_HEIGHT;

        rebuild();
    }

    // ═══════════════════════════════════════════════════════════════
    // 控件构建
    // ═══════════════════════════════════════════════════════════════

    private void rebuild() {
        this.clearChildren();
        this.visibleFields.clear();
        this.scrollBar.layout(this.listX + this.listWidth - ScrollBar.WIDTH, this.listY, this.listHeight,
                ROW_HEIGHT);
        this.scrollBar.setRows(this.entries.size());
        this.firstRow = Math.clamp(this.firstRow, 0, this.scrollBar.maxFirstRow());

        if (this.entries.isEmpty()) {
            // 空名单必须留一个新建入口，否则用户没有任何办法添加第一条
            addEmptyRow();
        } else {
            int visible = this.scrollBar.visibleRows();
            for (int i = 0; i < visible && this.firstRow + i < this.entries.size(); i++) {
                addRow(this.firstRow + i, this.listY + i * ROW_HEIGHT);
            }
        }

        if (this.focusRow >= 0) {
            int slot = this.focusRow - this.firstRow;
            if (slot >= 0 && slot < this.visibleFields.size()) {
                this.setFocused(this.visibleFields.get(slot));
            }
            this.focusRow = -1;
        }

        addFooter();
    }

    /**
     * 空名单的占位行：整行置灰，只有「+」能点。
     *
     * <p>文本框 {@code active = false} 后原版会换成禁用纹理，也顺带吃掉点击。</p>
     */
    private void addEmptyRow() {
        int y = this.listY;
        int rowWidth = this.listWidth - ScrollBar.WIDTH - 2;
        int fieldWidth = rowWidth - INDEX_WIDTH - BUTTONS_WIDTH - 4;

        TextFieldWidget field = new TextFieldWidget(this.textRenderer,
                this.listX + INDEX_WIDTH, y + 1, fieldWidth, ROW_HEIGHT - 2, Text.empty());
        field.setMaxLength(MAX_LENGTH);
        field.setPlaceholder(Text.translatable("oneswap.gui.filter.placeholder"));
        field.setEditable(false);
        field.active = false;
        addDrawableChild(field);

        int bx = this.listX + INDEX_WIDTH + fieldWidth + 4;
        addDrawableChild(ButtonWidget.builder(Text.literal("+"), b -> insertAfter(-1))
                .dimensions(bx, y + 2, BTN_SIZE, BTN_SIZE)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.filter.addFirst")))
                .build());
        bx += BTN_SIZE + BTN_GAP;
        addDrawableChild(disabledIconButton(bx, y + 2, "-", "oneswap.gui.filter.remove"));
        bx += BTN_SIZE + BTN_GAP;
        addDrawableChild(disabledIconButton(bx, y + 2, "↓", "oneswap.gui.filter.down"));
        bx += BTN_SIZE + BTN_GAP;
        addDrawableChild(disabledIconButton(bx, y + 2, "↑", "oneswap.gui.filter.up"));
    }

    /** 纯装饰的置灰按钮：占住位置，不响应点击。 */
    private ButtonWidget disabledIconButton(int x, int y, String glyph, String tooltipKey) {
        ButtonWidget button = iconButton(x, y, glyph, tooltipKey, b -> {
        });
        button.active = false;
        return button;
    }

    private void addRow(int index, int y) {
        int rowWidth = this.listWidth - ScrollBar.WIDTH - 2;
        int fieldWidth = rowWidth - INDEX_WIDTH - BUTTONS_WIDTH - 4;

        TextFieldWidget field = new TextFieldWidget(this.textRenderer,
                this.listX + INDEX_WIDTH, y + 1, fieldWidth, ROW_HEIGHT - 2, Text.empty());
        field.setMaxLength(MAX_LENGTH);
        field.setText(this.entries.get(index));
        field.setPlaceholder(Text.translatable("oneswap.gui.filter.placeholder"));
        // 语法不对的条目直接标红：手写 id 最容易多打空格或大写
        field.setEditableColor(TriggerFilter.isValidEntry(this.entries.get(index)) ? TEXT_COLOR : ERROR_COLOR);
        field.setChangedListener(value -> {
            if (index < this.entries.size()) {
                this.entries.set(index, value);
            }
            field.setEditableColor(TriggerFilter.isValidEntry(value) ? TEXT_COLOR : ERROR_COLOR);
        });
        addDrawableChild(field);
        this.visibleFields.add(field);

        int bx = this.listX + INDEX_WIDTH + fieldWidth + 4;
        addDrawableChild(iconButton(bx, y + 2, "+", "oneswap.gui.filter.add", b -> insertAfter(index)));
        bx += BTN_SIZE + BTN_GAP;

        addDrawableChild(iconButton(bx, y + 2, "-", "oneswap.gui.filter.remove", b -> remove(index)));
        bx += BTN_SIZE + BTN_GAP;

        ButtonWidget down = iconButton(bx, y + 2, "↓", "oneswap.gui.filter.down", b -> move(index, true));
        down.active = index < this.entries.size() - 1;
        addDrawableChild(down);
        bx += BTN_SIZE + BTN_GAP;

        ButtonWidget up = iconButton(bx, y + 2, "↑", "oneswap.gui.filter.up", b -> move(index, false));
        up.active = index > 0;
        addDrawableChild(up);
    }

    private ButtonWidget iconButton(int x, int y, String glyph, String tooltipKey, Consumer<ButtonWidget> onPress) {
        return ButtonWidget.builder(Text.literal(glyph), b -> onPress.accept((ButtonWidget) b))
                .dimensions(x, y, BTN_SIZE, BTN_SIZE)
                .tooltip(Tooltip.of(Text.translatable(tooltipKey)))
                .build();
    }

    /** 底部：左「恢复默认」，右「取消 / 保存」。 */
    private void addFooter() {
        int y = this.dialogTop + this.dialogHeight - FOOTER_HEIGHT + 5;
        int height = 20;

        Text resetText = Text.translatable("oneswap.gui.resetDefaults");
        int resetWidth = this.textRenderer.getWidth(resetText) + 16;
        addDrawableChild(ButtonWidget.builder(resetText, b -> restoreDefaults())
                .dimensions(this.dialogLeft + PADDING, y, resetWidth, height)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.resetDefaults.tip")))
                .build());

        Text cancelText = Text.translatable("oneswap.gui.cancel");
        Text saveText = Text.translatable("oneswap.gui.save");
        int cancelWidth = this.textRenderer.getWidth(cancelText) + 20;
        int saveWidth = this.textRenderer.getWidth(saveText) + 24;
        int saveX = this.dialogLeft + DIALOG_WIDTH - PADDING - saveWidth;
        int cancelX = saveX - 4 - cancelWidth;

        addDrawableChild(ButtonWidget.builder(cancelText, b -> exitToParent())
                .dimensions(cancelX, y, cancelWidth, height)
                .build());
        addDrawableChild(ButtonWidget.builder(saveText, b -> saveAndClose())
                .dimensions(saveX, y, saveWidth, height)
                .build());
    }

    // ═══════════════════════════════════════════════════════════════
    // 列表操作（只改工作副本，重建延后一帧）
    // ═══════════════════════════════════════════════════════════════

    private void insertAfter(int index) {
        int at = Math.min(this.entries.size(), index + 1);
        this.entries.add(at, "");
        this.focusRow = at;
        ensureVisible(at);
        rebuildLater();
    }

    private void remove(int index) {
        if (index >= 0 && index < this.entries.size()) {
            this.entries.remove(index);
            rebuildLater();
        }
    }

    private void move(int index, boolean down) {
        int target = down ? index + 1 : index - 1;
        if (index < 0 || index >= this.entries.size() || target < 0 || target >= this.entries.size()) {
            return;
        }
        this.entries.add(target, this.entries.remove(index));
        ensureVisible(target);
        rebuildLater();
    }

    /** 把工作副本换成该模式的默认条目；不落盘，仍需「保存」。 */
    private void restoreDefaults() {
        this.entries.clear();
        this.entries.addAll(OneSwapConfig.defaultSpearFilter(this.mode));
        this.firstRow = 0;
        this.focusRow = -1;
        rebuildLater();
    }

    private void ensureVisible(int index) {
        int visible = this.scrollBar.visibleRows();
        if (index < this.firstRow) {
            this.firstRow = index;
        } else if (index >= this.firstRow + visible) {
            this.firstRow = index - visible + 1;
        }
        this.firstRow = Math.clamp(this.firstRow, 0, this.scrollBar.maxFirstRow());
    }

    /** 结构变化延后到下一帧。 */
    private void rebuildLater() {
        this.pendingRebuild = true;
    }

    // ═══════════════════════════════════════════════════════════════
    // 渲染
    // ═══════════════════════════════════════════════════════════════

    /** 与主设置界面一致：纯深色遮罩，不模糊。 */
    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, 0xB0000000);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        if (this.pendingRebuild) {
            this.pendingRebuild = false;
            rebuild();
        }
        drawDialog(context);
        drawRows(context);
        super.render(context, mouseX, mouseY, delta);
        this.scrollBar.draw(context, this.firstRow);
    }

    private void drawDialog(DrawContext context) {
        int right = this.dialogLeft + DIALOG_WIDTH;
        int bottom = this.dialogTop + this.dialogHeight;
        context.fill(this.dialogLeft, this.dialogTop, right, bottom, 0xF0101010);

        int border = 0xFF999999;
        context.fill(this.dialogLeft, this.dialogTop, right, this.dialogTop + 1, border);
        context.fill(this.dialogLeft, bottom - 1, right, bottom, border);
        context.fill(this.dialogLeft, this.dialogTop, this.dialogLeft + 1, bottom, border);
        context.fill(right - 1, this.dialogTop, right, bottom, border);

        context.drawTextWithShadow(this.textRenderer, this.title,
                this.dialogLeft + PADDING, this.dialogTop + 6, 0xFFFFFFFF);
    }

    private void drawRows(DrawContext context) {
        int rowWidth = this.listWidth - ScrollBar.WIDTH - 2;
        if (this.entries.isEmpty()) {
            // 空名单：第一行照常占位，但整体压暗——只留「+」可用
            context.fill(this.listX, this.listY, this.listX + rowWidth, this.listY + ROW_HEIGHT, 0x18FFFFFF);
            context.drawTextWithShadow(this.textRenderer,
                    Text.literal(String.format(Locale.ROOT, "%3d:", 1)),
                    this.listX + 2, this.listY + 7, 0xFF606060);
            return;
        }
        for (int i = 0; i < this.scrollBar.visibleRows(); i++) {
            int index = this.firstRow + i;
            if (index >= this.entries.size()) {
                break;
            }
            int y = this.listY + i * ROW_HEIGHT;
            context.fill(this.listX, y, this.listX + rowWidth, y + ROW_HEIGHT,
                    index % 2 == 0 ? 0x30FFFFFF : 0x20FFFFFF);
            context.drawTextWithShadow(this.textRenderer,
                    Text.literal(String.format(Locale.ROOT, "%3d:", index + 1)),
                    this.listX + 2, y + 7, 0xC0C0C0C0);
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 输入事件
    // ═══════════════════════════════════════════════════════════════

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (click.button() == 0 && this.scrollBar.needsScrollbar()
                && this.scrollBar.contains(click.x(), click.y())) {
            this.draggingScrollbar = true;
            setFirstRow(this.scrollBar.firstRowAt(click.y()));
            return true;
        }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        if (this.draggingScrollbar) {
            setFirstRow(this.scrollBar.firstRowAt(click.y()));
            return true;
        }
        return super.mouseDragged(click, offsetX, offsetY);
    }

    @Override
    public boolean mouseReleased(Click click) {
        if (this.draggingScrollbar) {
            this.draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(click);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (vertical == 0 || mouseX < this.listX || mouseX >= this.listX + this.listWidth
                || mouseY < this.listY || mouseY >= this.listY + this.listHeight) {
            return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
        }
        setFirstRow(this.firstRow - (int) Math.signum(vertical));
        return true;
    }

    private void setFirstRow(int value) {
        int next = Math.clamp(value, 0, this.scrollBar.maxFirstRow());
        if (next != this.firstRow) {
            this.firstRow = next;
            rebuildLater();
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 收尾：保存 / 取消
    // ═══════════════════════════════════════════════════════════════

    /** 「保存」：工作副本写回配置并落盘，然后回父界面。 */
    private void saveAndClose() {
        List<String> target = this.mode == SpearFilterMode.WHITELIST
                ? OneSwapConfig.get().spearWhitelist
                : OneSwapConfig.get().spearBlacklist;
        target.clear();
        for (String raw : this.entries) {
            String value = raw == null ? "" : raw.trim();
            if (!value.isEmpty()) {
                target.add(value);
            }
        }
        OneSwapConfig.get().save();
        exitToParent();
    }

    private void exitToParent() {
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }

    /** ESC 等关闭路径一律按「取消」处理：不写回任何改动。 */
    @Override
    public void close() {
        exitToParent();
    }
}
