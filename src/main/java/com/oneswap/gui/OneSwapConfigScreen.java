package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.Text;

import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/**
 * 配置界面。
 *
 * <p>只用原版 {@link Screen} + {@link ButtonWidget} + {@link SliderWidget}，不依赖 Cloth Config，
 * 这样少一个运行期强依赖，也不会因为 Cloth 版本跟 MC 对不上而炸。Mod Menu 通过
 * {@code com.oneswap.compat.ModMenuIntegration} 把这个界面挂到模组列表里。</p>
 *
 * <p>所有改动即时写回 {@link OneSwapConfig} 的单例，关闭界面时落盘。</p>
 */
public final class OneSwapConfigScreen extends Screen {
    private static final int COLUMN_WIDTH = 170;
    private static final int COLUMN_GAP = 12;
    private static final int ROW_HEIGHT = 20;
    private static final int ROW_SPACING = 24;
    private static final int LEFT_ROWS = 9;
    private static final int RIGHT_ROWS = 5;
    private static final int BOTTOM_MARGIN = 16;

    private final Screen parent;
    private int left;
    private int top;

    public OneSwapConfigScreen(Screen parent) {
        super(Text.translatable("oneswap.gui.title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        OneSwapConfig cfg = OneSwapConfig.get();
        int totalWidth = COLUMN_WIDTH * 2 + COLUMN_GAP;
        this.left = (this.width - totalWidth) / 2;

        // 「完成」钉在页面底部，正文块在剩余空间里垂直居中，避免内容贴顶而按钮悬在半空
        int buttonY = this.height - BOTTOM_MARGIN - ROW_HEIGHT;
        int rows = Math.max(LEFT_ROWS, RIGHT_ROWS);
        int spacing = ROW_SPACING;
        int topLimit = 28;
        int bottomLimit = buttonY - 8;
        int contentHeight = rows * spacing - (spacing - ROW_HEIGHT);
        if (contentHeight > bottomLimit - topLimit) {
            // 窗口太矮时压缩行距，宁可挤一点也不让最后一行压到底部按钮上
            spacing = Math.max(ROW_HEIGHT + 1, (bottomLimit - topLimit) / rows);
            contentHeight = rows * spacing - (spacing - ROW_HEIGHT);
        }
        this.top = Math.max(topLimit, topLimit + (bottomLimit - topLimit - contentHeight) / 2);

        int leftX = this.left;
        int rightX = this.left + COLUMN_WIDTH + COLUMN_GAP;
        int leftY = this.top;
        int rightY = this.top;

        // 左列：开关
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.enabled", cfg.enabled, v -> cfg.enabled = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.swordToMace", cfg.swordToMace, v -> cfg.swordToMace = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.axeToMace", cfg.axeToMace, v -> cfg.axeToMace = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.onlyWhenFalling", cfg.onlySwapWhenFalling, v -> cfg.onlySwapWhenFalling = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.inventoryMace", cfg.inventoryMaceSwap, v -> cfg.inventoryMaceSwap = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.maceToSword", cfg.maceToSword, v -> cfg.maceToSword = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.maceToAxe", cfg.maceToAxe, v -> cfg.maceToAxe = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.stopUsingItem", cfg.stopUsingItemOnSwap, v -> cfg.stopUsingItemOnSwap = v));
        leftY += spacing;
        addDrawableChild(toggle(leftX, leftY, "oneswap.gui.showMessage", cfg.showToggleMessage, v -> cfg.showToggleMessage = v));

        // 右列：数值。延迟一律用毫秒，步进 5ms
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
        addDrawableChild(new DoubleSlider(rightX, rightY, "oneswap.gui.fallThreshold", cfg.fallThreshold, 0.0, 5.0, 0.5,
                v -> cfg.fallThreshold = v));

        addDrawableChild(ButtonWidget.builder(Text.translatable("oneswap.gui.done"), b -> close())
                .dimensions(this.width / 2 - 60, buttonY, 120, ROW_HEIGHT)
                .build());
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
        // 不要再调 renderBackground：Screen#renderWithTooltip 已在 render 之前调过一次，
        // 它内部会 applyBlur，而 GuiRenderState 每帧只允许模糊一次，重复调用直接抛
        // IllegalStateException("Can only blur once per frame")。
        super.render(context, mouseX, mouseY, delta);
        context.drawCenteredTextWithShadow(this.textRenderer, this.title, this.width / 2, this.top - 20, 0xFFFFFF);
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
        private final double min;
        private final double max;
        private final double step;
        private final DoubleConsumer onChange;

        DoubleSlider(int x, int y, String labelKey, double value, double min, double max, double step, DoubleConsumer onChange) {
            super(x, y, COLUMN_WIDTH, ROW_HEIGHT, Text.translatable(labelKey), toProgress(value, min, max));
            this.labelKey = labelKey;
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
            setMessage(Text.translatable(this.labelKey).append(Text.literal(": " + shown)));
        }

        @Override
        protected void applyValue() {
            this.onChange.accept(current());
        }
    }
}
