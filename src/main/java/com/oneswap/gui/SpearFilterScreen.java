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

/**
 * 名单编辑界面。版式照搬 MaLiLib 的 {@code GuiStringListEdit}（Tweakermore 的物品白名单用的就是它），
 * 数值取自那边源码：
 *
 * <ul>
 *   <li>对话框宽 {@code 400}，高 {@code 屏幕高 - 90}，相对父界面居中；</li>
 *   <li>标题在 {@code (左上 + 10, 左上 + 6)}，列表区在 {@code (左上 + 10, 上 + 20)}，右侧留滚动条；</li>
 *   <li>每行：序号 {@code "%3d:"} → 可编辑文本框 → 四个按钮
 *       {@code + / - / ↓ / ↑}（顺序与 MaLiLib 的 ADD/REMOVE/MOVE_DOWN/MOVE_UP 一致），
 *       奇偶行交替底色 {@code 0x20FFFFFF / 0x30FFFFFF}；</li>
 *   <li>列表为空时给一条「整行置灰的第一行」（{@code WidgetListStringListEdit} 里的 dummy entry）：
 *       序号、文本框、四个按钮的位置都在，只有「+」能点，悬停提示「添加第一条」，
 *       否则空名单会没有任何新建入口。</li>
 * </ul>
 *
 * <p>标题下面那行语法示例（「例：minecraft:xxx · #minecraft:xxx · * · minecraft:air」）不再绘制，
 * 但它在版式里占的那一行留着，列表起点不变。</p>
 *
 * <p>与 MaLiLib 的差异是这里多了底部三个按钮：<b>恢复默认 / 取消 / 保存</b>。编辑走工作副本，
 * 只有「保存」才写回配置并落盘，「取消」或 ESC 直接丢弃；「恢复默认」只把工作副本换成该模式的
 * 默认条目，仍需保存才生效（误点可以取消）。</p>
 *
 * <p>MaLiLib 那边行高 22、按钮是 15×15 贴图；这里没有它的纹理，按钮换成原版文字按钮。</p>
 *
 * <p>结构性改动（增/删/移/滚动）不在回调里直接重建控件——那时 {@code mouseClicked}
 * 正在遍历同一批控件。统一记 {@code pendingRebuild}，到下一帧 {@code render} 开头重建。</p>
 */
public final class SpearFilterScreen extends Screen {
    private static final int DIALOG_WIDTH = 400;
    private static final int PADDING = 10;
    /** 标题一行 + 语法提示一行；提示文字现在不画了，但这两行的位置留着（列表仍从第二行下面开始）。 */
    private static final int HEADER_HEIGHT = 32;
    /** 底部「恢复默认 / 取消 / 保存」占的高度。 */
    private static final int FOOTER_HEIGHT = 30;
    private static final int ROW_HEIGHT = 22;
    private static final int BTN_SIZE = 18;
    private static final int BTN_GAP = 2;
    private static final int BUTTONS_WIDTH = (BTN_SIZE + BTN_GAP) * 4;
    /** 序号列宽，MaLiLib 用 20。 */
    private static final int INDEX_WIDTH = 22;
    private static final int SCROLL_WIDTH = 6;
    private static final int MAX_LENGTH = 128;
    private static final int TEXT_COLOR = 0xFFE0E0E0;
    private static final int ERROR_COLOR = 0xFFFF5555;

    private final Screen parent;
    private final SpearFilterMode mode;
    /** 工作副本，保存时才写回配置，避免编辑到一半把配置写脏。 */
    private final List<String> entries = new ArrayList<>();
    /** 当前可见行的输入框，按显示顺序，用于重建后恢复焦点。 */
    private final List<TextFieldWidget> visibleFields = new ArrayList<>();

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
        List<String> source = mode == SpearFilterMode.WHITELIST
                ? OneSwapConfig.get().spearWhitelist
                : OneSwapConfig.get().spearBlacklist;
        if (source != null) {
            this.entries.addAll(source);
        }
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
        this.firstRow = clamp(this.firstRow, 0, maxFirstRow());

        if (this.entries.isEmpty()) {
            // 空名单必须留一个新建入口，否则用户没有任何办法添加第一条
            addEmptyRow();
        } else {
            int visible = visibleRows();
            for (int i = 0; i < visible; i++) {
                int index = this.firstRow + i;
                if (index >= this.entries.size()) {
                    break;
                }
                addRow(index, this.listY + i * ROW_HEIGHT);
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
     * 空名单的占位行：整行置灰，只有「+」能点（对应 MaLiLib 的 dummy entry）。
     *
     * <p>置灰靠「控件不可交互」实现：文本框 {@code active = false} 后原版会换成禁用纹理，
     * 也顺带吃掉点击；另外三个按钮同样 {@code active = false}，只留「+」。</p>
     */
    private void addEmptyRow() {
        int y = this.listY;
        int rowWidth = this.listWidth - SCROLL_WIDTH - 2;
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
        int rowWidth = this.listWidth - SCROLL_WIDTH - 2;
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
        ButtonWidget add = iconButton(bx, y + 2, "+", "oneswap.gui.filter.add", b -> insertAfter(index));
        addDrawableChild(add);
        bx += BTN_SIZE + BTN_GAP;

        ButtonWidget remove = iconButton(bx, y + 2, "-", "oneswap.gui.filter.remove", b -> remove(index));
        addDrawableChild(remove);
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
        this.ensureVisible(at);
        this.pendingRebuild = true;
    }

    private void remove(int index) {
        if (index < 0 || index >= this.entries.size()) {
            return;
        }
        this.entries.remove(index);
        this.pendingRebuild = true;
    }

    private void move(int index, boolean down) {
        int target = down ? index + 1 : index - 1;
        if (index < 0 || index >= this.entries.size() || target < 0 || target >= this.entries.size()) {
            return;
        }
        String moved = this.entries.remove(index);
        this.entries.add(target, moved);
        this.ensureVisible(target);
        this.pendingRebuild = true;
    }

    /** 把工作副本换成该模式的默认条目；不落盘，仍需「保存」。 */
    private void restoreDefaults() {
        this.entries.clear();
        this.entries.addAll(OneSwapConfig.defaultSpearFilter(this.mode));
        this.firstRow = 0;
        this.focusRow = -1;
        this.pendingRebuild = true;
    }

    private void ensureVisible(int index) {
        if (index < this.firstRow) {
            this.firstRow = index;
        } else if (index >= this.firstRow + visibleRows()) {
            this.firstRow = index - visibleRows() + 1;
        }
        this.firstRow = clamp(this.firstRow, 0, maxFirstRow());
    }

    // ═══════════════════════════════════════════════════════════════
    // 渲染
    // ═══════════════════════════════════════════════════════════════

    /** 与主配置界面一致：纯深色遮罩，不模糊（也避开「每帧只能模糊一次」的坑）。 */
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
        drawScrollbar(context);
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
        // 标题下面那行语法示例不画（用户要求），但位置保留：列表仍从这里往下开始
    }

    private void drawRows(DrawContext context) {
        int rowWidth = this.listWidth - SCROLL_WIDTH - 2;
        if (this.entries.isEmpty()) {
            // 空名单：第一行照常占位，但整体压暗——只留「+」可用
            context.fill(this.listX, this.listY, this.listX + rowWidth, this.listY + ROW_HEIGHT, 0x18FFFFFF);
            context.drawTextWithShadow(this.textRenderer,
                    Text.literal(String.format(Locale.ROOT, "%3d:", 1)),
                    this.listX + 2, this.listY + 7, 0xFF606060);
            return;
        }
        for (int i = 0; i < visibleRows(); i++) {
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

    private void drawScrollbar(DrawContext context) {
        if (!needsScrollbar()) {
            return;
        }
        int x = this.listX + this.listWidth - SCROLL_WIDTH;
        context.fill(x, this.listY, x + SCROLL_WIDTH, this.listY + this.listHeight, 0x40000000);
        int thumbHeight = thumbHeight();
        int thumbY = thumbY();
        context.fill(x, thumbY, x + SCROLL_WIDTH, thumbY + thumbHeight, 0xFF8A8A8A);
    }

    // ═══════════════════════════════════════════════════════════════
    // 滚动
    // ═══════════════════════════════════════════════════════════════

    private int visibleRows() {
        return Math.max(1, this.listHeight / ROW_HEIGHT);
    }

    private int maxFirstRow() {
        return Math.max(0, this.entries.size() - visibleRows());
    }

    private boolean needsScrollbar() {
        return this.entries.size() * ROW_HEIGHT > this.listHeight;
    }

    private int thumbHeight() {
        int content = this.entries.size() * ROW_HEIGHT;
        if (content <= this.listHeight) {
            return this.listHeight;
        }
        return Math.max(16, (int) ((long) this.listHeight * this.listHeight / content));
    }

    private int thumbY() {
        if (!needsScrollbar()) {
            return this.listY;
        }
        int travel = this.listHeight - thumbHeight();
        int max = maxFirstRow();
        if (max <= 0 || travel <= 0) {
            return this.listY;
        }
        return this.listY + (int) ((long) travel * this.firstRow / max);
    }

    private boolean insideScrollbar(double mouseX, double mouseY) {
        int x = this.listX + this.listWidth - SCROLL_WIDTH;
        return mouseX >= x && mouseX < x + SCROLL_WIDTH
                && mouseY >= this.listY && mouseY < this.listY + this.listHeight;
    }

    private void scrollToMouse(double mouseY) {
        int travel = this.listHeight - thumbHeight();
        if (travel <= 0) {
            return;
        }
        int max = maxFirstRow();
        if (max <= 0) {
            return;
        }
        int offset = clamp((int) (mouseY - this.listY - thumbHeight() / 2.0), 0, travel);
        int next = Math.round((float) offset / travel * max);
        if (next != this.firstRow) {
            this.firstRow = next;
            this.pendingRebuild = true;
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 输入事件
    // ═══════════════════════════════════════════════════════════════

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        if (click.button() == 0 && needsScrollbar() && insideScrollbar(click.x(), click.y())) {
            this.draggingScrollbar = true;
            scrollToMouse(click.y());
            return true;
        }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        if (this.draggingScrollbar) {
            scrollToMouse(click.y());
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
        int next = clamp(this.firstRow - (int) Math.signum(vertical), 0, maxFirstRow());
        if (next != this.firstRow) {
            this.firstRow = next;
            this.pendingRebuild = true;
        }
        return true;
    }

    // ═══════════════════════════════════════════════════════════════
    // 收尾：保存 / 取消
    // ═══════════════════════════════════════════════════════════════

    /** 「保存」：工作副本写回配置并落盘，然后回父界面。 */
    private void saveAndClose() {
        List<String> target = this.mode == SpearFilterMode.WHITELIST
                ? OneSwapConfig.get().spearWhitelist
                : OneSwapConfig.get().spearBlacklist;
        if (target == null) {
            exitToParent();
            return;
        }
        target.clear();
        for (String raw : this.entries) {
            if (raw == null) {
                continue;
            }
            String value = raw.trim();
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

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
