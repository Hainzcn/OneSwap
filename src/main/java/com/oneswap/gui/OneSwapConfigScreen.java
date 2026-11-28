package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.cursor.StandardCursors;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/**
 * 配置界面，按「总设置 / 重锤 / 长矛」分页。
 *
 * <p>只用原版 {@link Screen} + {@link ButtonWidget} + {@link SliderWidget}，不依赖 Cloth Config，
 * 这样少一个运行期强依赖，也不会因为 Cloth 版本跟 MC 对不上而炸。Mod Menu 通过
 * {@code com.oneswap.compat.ModMenuIntegration} 把这个界面挂到模组列表里。</p>
 *
 * <p>所有改动即时写回 {@link OneSwapConfig} 的单例，关闭界面时落盘。</p>
 *
 * <p>切页不直接在点击回调里调 {@code clearAndInit()}：那时 {@code Screen#mouseClicked}
 * 正在遍历同一批控件，清空列表会打乱遍历。这里先记下目标页，到下一次 {@code render}
 * 开头（遍历之外）再重建，代价是最多晚一帧。</p>
 */
public final class OneSwapConfigScreen extends Screen {
    private static final int COLUMN_WIDTH = 170;
    private static final int COLUMN_GAP = 12;
    private static final int ROW_HEIGHT = 20;
    private static final int ROW_SPACING = 24;
    private static final int BOTTOM_MARGIN = 16;
    private static final int TAB_HEIGHT = 20;
    private static final int TITLE_HEIGHT = 12;
    /** 标题与页签栏之间的留白。 */
    private static final int TAB_GAP = 6;
    /** 页签栏与正文之间的留白。 */
    private static final int CONTENT_GAP = 14;

    private enum Tab {
        GENERAL("oneswap.gui.tab.general", 3, 0),
        MACE("oneswap.gui.tab.mace", 6, 5),
        SPEAR("oneswap.gui.tab.spear", 1, 4);

        private final String labelKey;
        /** 该页左列的行数；0 表示没有左列。 */
        private final int leftRows;
        /** 该页右列的行数；0 表示没有右列。 */
        private final int rightRows;

        Tab(String labelKey, int leftRows, int rightRows) {
            this.labelKey = labelKey;
            this.leftRows = leftRows;
            this.rightRows = rightRows;
        }

        int rows() {
            return Math.max(this.leftRows, this.rightRows);
        }

        /** 双列页签左开关右数值；只有一列时把那一列摆到正中。 */
        boolean twoColumns() {
            return this.leftRows > 0 && this.rightRows > 0;
        }
    }

    private final Screen parent;
    private Tab tab = Tab.GENERAL;
    /** 待切换的目标页，在 render 开头落地。 */
    private Tab pendingTab;

    private int left;
    private int contentTop;
    private int contentBottom;

    public OneSwapConfigScreen(Screen parent) {
        super(Text.translatable("oneswap.gui.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        OneSwapConfig cfg = OneSwapConfig.get();
        int totalWidth = COLUMN_WIDTH * 2 + COLUMN_GAP;
        this.left = (this.width - totalWidth) / 2;

        // 垂直布局：标题 → 页签栏 → 正文（居中） → 底部「完成」
        int titleY = titleY(this.height);
        int tabY = titleY + TITLE_HEIGHT + TAB_GAP;
        int buttonY = this.height - BOTTOM_MARGIN - ROW_HEIGHT;
        this.contentBottom = buttonY - 10;
        this.contentTop = tabY + TAB_HEIGHT + CONTENT_GAP;

        int rows = this.tab.rows();
        int spacing = ROW_SPACING;
        int contentHeight = rows * spacing - (spacing - ROW_HEIGHT);
        if (rows > 0 && contentHeight > this.contentBottom - this.contentTop) {
            // 窗口太矮时压缩行距，宁可挤一点也不让最后一行压到底部按钮上
            spacing = Math.max(ROW_HEIGHT + 1, (this.contentBottom - this.contentTop) / rows);
            contentHeight = rows * spacing - (spacing - ROW_HEIGHT);
        }
        int top = this.contentTop;
        int spare = this.contentBottom - this.contentTop - contentHeight;
        if (spare > 0) {
            // 只往下挪一点点：分页后每页行数不多，完全居中会和页签栏脱开一大截
            top = this.contentTop + Math.min(16, spare / 2);
        }

        addTabBar(totalWidth, tabY);
        addPage(cfg, top, spacing);

        addDrawableChild(ButtonWidget.builder(Text.translatable("oneswap.gui.done"), b -> close())
                .dimensions(this.width / 2 - 60, buttonY, 120, ROW_HEIGHT)
                .build());
    }

    /**
     * 顶部三个页签。当前页用原版的「按钮按下/不可用」样式：{@code active = false} 会走
     * {@code widget/button_disabled} 这张变暗的纹理，和游戏里其它被禁用的按钮一致，
     * 也顺带让它不再响应点击（本来也不需要重建当前页）。
     *
     * <p>但原版 {@code ClickableWidget#setCursor} 对「悬停 + 不可交互」的控件一律设成
     * {@code StandardCursors.NOT_ALLOWED}（禁止光标）。选中的页签只是看起来按下，
     * 并不是不能点，所以这里用 {@link TabButton} 把这个光标盖掉。</p>
     */
    private void addTabBar(int totalWidth, int y) {
        Tab[] tabs = Tab.values();
        int gap = 4;
        int tabWidth = (totalWidth - gap * (tabs.length - 1)) / tabs.length;
        int x = this.left;
        for (Tab value : tabs) {
            ButtonWidget button = new TabButton(x, y, tabWidth, TAB_HEIGHT,
                    Text.translatable(value.labelKey), b -> {
                        if (value != this.tab) {
                            this.pendingTab = value;
                        }
                    });
            button.active = value != this.tab;
            addDrawableChild(button);
            x += tabWidth + gap;
        }
    }

    /**
     * 只改一处行为：不可交互时不要「禁止」光标，其余完全照原版按钮。
     *
     * <p>继承 {@code ButtonWidget.Text}（原版builder造出来的那个只带文字的按钮），
     * 所以它已经实现好了 {@code drawIcon} 与标签绘制，这里不用再碰渲染。</p>
     */
    private static final class TabButton extends ButtonWidget.Text {
        private TabButton(int x, int y, int width, int height, net.minecraft.text.Text message, PressAction onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION_SUPPLIER);
        }

        @Override
        protected void setCursor(DrawContext context) {
            if (this.active) {
                super.setCursor(context);
            } else if (this.isHovered()) {
                // 选中的页签只是渲染成按下态，并非不能点：显式给回普通箭头
                context.setCursor(StandardCursors.ARROW);
            }
        }
    }

    private void addPage(OneSwapConfig cfg, int top, int spacing) {
        boolean twoColumns = this.tab.twoColumns();
        int leftX = twoColumns ? this.left : (this.width - COLUMN_WIDTH) / 2;
        int rightX = this.left + COLUMN_WIDTH + COLUMN_GAP;

        switch (this.tab) {
            case GENERAL -> {
                int y = top;
                addDrawableChild(toggle(leftX, y, "oneswap.gui.enabled", cfg.enabled, v -> cfg.enabled = v));
                y += spacing;
                addDrawableChild(toggle(leftX, y, "oneswap.gui.stopUsingItem", cfg.stopUsingItemOnSwap, v -> cfg.stopUsingItemOnSwap = v));
                y += spacing;
                addDrawableChild(toggle(leftX, y, "oneswap.gui.showMessage", cfg.showToggleMessage, v -> cfg.showToggleMessage = v));
            }
            case MACE -> {
                // 先两个「切到重锤」，再两个「从重锤切回」，左右各成一组
                int leftY = top;
                addDrawableChild(toggle(leftX, leftY, "oneswap.gui.swordToMace", cfg.swordToMace, v -> cfg.swordToMace = v));
                leftY += spacing;
                addDrawableChild(toggle(leftX, leftY, "oneswap.gui.axeToMace", cfg.axeToMace, v -> cfg.axeToMace = v));
                leftY += spacing;
                addDrawableChild(toggle(leftX, leftY, "oneswap.gui.maceToSword", cfg.maceToSword, v -> cfg.maceToSword = v));
                leftY += spacing;
                addDrawableChild(toggle(leftX, leftY, "oneswap.gui.maceToAxe", cfg.maceToAxe, v -> cfg.maceToAxe = v));
                leftY += spacing;
                addDrawableChild(toggle(leftX, leftY, "oneswap.gui.onlyWhenFalling", cfg.onlySwapWhenFalling, v -> cfg.onlySwapWhenFalling = v));
                leftY += spacing;
                addDrawableChild(toggle(leftX, leftY, "oneswap.gui.inventoryMace", cfg.inventoryMaceSwap, v -> cfg.inventoryMaceSwap = v));

                int rightY = top;
                addDrawableChild(new IntSlider(rightX, rightY, "oneswap.gui.returnDelay", cfg.returnDelayMs, 0, 500, 5,
                        v -> cfg.returnDelayMs = v));
                rightY += spacing;
                addDrawableChild(toggle(rightX, rightY, "oneswap.gui.randomize", cfg.randomizeDelay, v -> cfg.randomizeDelay = v));
                rightY += spacing;
                addDrawableChild(new IntSlider(rightX, rightY, "oneswap.gui.minDelay", cfg.minDelayMs, 0, 500, 5,
                        v -> cfg.minDelayMs = v));
                rightY += spacing;
                addDrawableChild(new IntSlider(rightX, rightY, "oneswap.gui.maxDelay", cfg.maxDelayMs, 0, 500, 5,
                        v -> cfg.maxDelayMs = v));
                rightY += spacing;
                addDrawableChild(new DoubleSlider(rightX, rightY, "oneswap.gui.fallThreshold", "oneswap.unit.blocks",
                        cfg.fallThreshold, 0.0, 5.0, 0.5, v -> cfg.fallThreshold = v));
            }
            case SPEAR -> {
                addDrawableChild(toggle(leftX, top, "oneswap.gui.spearSwap", cfg.spearSwap, v -> cfg.spearSwap = v));

                // 延迟这一列与重锤页字面完全一致（复用同一组翻译键），只是绑定的字段不同
                int rightY = top;
                addDrawableChild(new IntSlider(rightX, rightY, "oneswap.gui.returnDelay", cfg.spearReturnDelayMs, 0, 500, 5,
                        v -> cfg.spearReturnDelayMs = v));
                rightY += spacing;
                addDrawableChild(toggle(rightX, rightY, "oneswap.gui.randomize", cfg.spearRandomizeDelay, v -> cfg.spearRandomizeDelay = v));
                rightY += spacing;
                addDrawableChild(new IntSlider(rightX, rightY, "oneswap.gui.minDelay", cfg.spearMinDelayMs, 0, 500, 5,
                        v -> cfg.spearMinDelayMs = v));
                rightY += spacing;
                addDrawableChild(new IntSlider(rightX, rightY, "oneswap.gui.maxDelay", cfg.spearMaxDelayMs, 0, 500, 5,
                        v -> cfg.spearMaxDelayMs = v));
            }
        }
    }

    private static int titleY(int height) {
        return Math.max(8, height / 8 - TITLE_HEIGHT);
    }

    private ButtonWidget toggle(int x, int y, String labelKey, boolean initial, Consumer<Boolean> setter) {
        boolean[] state = {initial};
        return ButtonWidget.builder(label(labelKey, initial), button -> {
            state[0] = !state[0];
            setter.accept(state[0]);
            button.setMessage(label(labelKey, state[0]));
        }).dimensions(x, y, COLUMN_WIDTH, ROW_HEIGHT).build();
    }

    private static Text label(String labelKey, boolean value) {
        return Text.translatable(labelKey).append(": ")
                .append(Text.translatable(value ? "oneswap.value.on" : "oneswap.value.off"));
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // 切页在这里落地：render 不在控件遍历中，重建控件安全
        if (this.pendingTab != null) {
            this.tab = this.pendingTab;
            this.pendingTab = null;
            this.clearAndInit();
        }
        // 不要再调 renderBackground：Screen#renderWithTooltip 已在 render 之前调过一次，
        // 它内部会 applyBlur，而 GuiRenderState 每帧只允许模糊一次，重复调用直接抛
        // IllegalStateException("Can only blur once per frame")。
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, titleY(this.height), 0xFFFFFF);
    }

    @Override
    public void close() {
        OneSwapConfig.get().save();
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }

    private static final class IntSlider extends SliderWidget {
        private final String labelKey;
        private final int min;
        private final int max;
        private final int step;
        private final IntConsumer onChange;

        IntSlider(int x, int y, String labelKey, int value, int min, int max, int step, IntConsumer onChange) {
            super(x, y, COLUMN_WIDTH, ROW_HEIGHT, Text.translatable(labelKey), toProgress(value, min, max));
            this.labelKey = labelKey;
            this.min = min;
            this.max = max;
            this.step = Math.max(1, step);
            this.onChange = onChange;
            updateMessage();
        }

        private static double toProgress(int value, int min, int max) {
            if (max <= min) {
                return 0.0;
            }
            int clamped = Math.max(min, Math.min(max, value));
            return (double) (clamped - min) / (double) (max - min);
        }

        private int current() {
            int raw = this.min + (int) Math.round(this.value * (this.max - this.min));
            if (this.step > 1) {
                raw = Math.round((float) raw / this.step) * this.step;
            }
            return Math.max(this.min, Math.min(this.max, raw));
        }

        @Override
        protected void updateMessage() {
            setMessage(Text.translatable(this.labelKey).append(Text.literal(": " + current() + " ms")));
        }

        @Override
        protected void applyValue() {
            this.onChange.accept(current());
        }
    }

    private static final class DoubleSlider extends SliderWidget {
        private final String labelKey;
        /** 数值后面的单位（翻译键），null 表示无单位。 */
        private final String unitKey;
        private final double min;
        private final double max;
        private final double step;
        private final DoubleConsumer onChange;

        DoubleSlider(int x, int y, String labelKey, String unitKey, double value, double min, double max, double step,
                     DoubleConsumer onChange) {
            super(x, y, COLUMN_WIDTH, ROW_HEIGHT, Text.translatable(labelKey), toProgress(value, min, max));
            this.labelKey = labelKey;
            this.unitKey = unitKey;
            this.min = min;
            this.max = max;
            this.step = step;
            this.onChange = onChange;
            updateMessage();
        }

        private static double toProgress(double value, double min, double max) {
            if (max <= min) {
                return 0.0;
            }
            double clamped = Math.max(min, Math.min(max, value));
            return (clamped - min) / (max - min);
        }

        private double current() {
            double raw = this.min + this.value * (this.max - this.min);
            if (this.step > 0) {
                raw = Math.round(raw / this.step) * this.step;
            }
            return Math.max(this.min, Math.min(this.max, raw));
        }

        @Override
        protected void updateMessage() {
            String shown = String.format(Locale.ROOT, "%.1f", current());
            // 单位跟在数字后面，标签本身只写名字
            MutableText value = Text.literal(shown);
            if (this.unitKey != null) {
                value.append(" ").append(Text.translatable(this.unitKey));
            }
            setMessage(Text.translatable(this.labelKey).append(": ").append(value));
        }

        @Override
        protected void applyValue() {
            this.onChange.accept(current());
        }
    }
}
