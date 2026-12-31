package com.oneswap.gui;

import com.oneswap.config.LabeledOption;
import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.SpearFilterMode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.Click;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.cursor.StandardCursors;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.IntConsumer;

/** 分页设置界面；只创建可视行，重建请求在控件遍历结束后落地。 */
public final class OneSwapConfigScreen extends Screen {
    private static final int MARGIN = 10;
    private static final int TITLE_X = 20;
    private static final int TITLE_Y = 10;
    private static final int NAV_Y = 26;
    private static final int NAV_HEIGHT = 20;
    private static final int NAV_GAP = 2;
    /** 分类按钮与列表之间的留白。 */
    private static final int LIST_GAP = 8;
    private static final int ROW_HEIGHT = 22;
    private static final int CONTROL_HEIGHT = 20;
    /** 给左侧标签留的最小宽度，窗口再窄也不让控件压上来。 */
    private static final int LABEL_MIN_WIDTH = 96;
    /** 控件与重置按钮之间的缝。 */
    private static final int RESET_GAP = 2;
    /** 底部「完成」按钮占的高度，正文不会压到它。 */
    private static final int FOOTER_HEIGHT = 26;
    /** 滚动条与正文之间的缝。 */
    private static final int SCROLL_GAP = 2;
    private static final double EPSILON = 1.0E-6;

    private enum Tab {
        GENERAL("oneswap.gui.tab.general"),
        /** 胸甲槽与飞行相关的全部开关：穿脱、右键护航、F 起飞及其三个参数。 */
        ELYTRA("oneswap.gui.tab.elytra"),
        MACE("oneswap.gui.tab.mace"),
        SPEAR("oneswap.gui.tab.spear"),
        /** 一键投掷：风弹的角度与回槽、珍珠投掷。 */
        THROW("oneswap.gui.tab.throw"),
        SURVIVAL("oneswap.gui.tab.survival"),
        HUD("oneswap.gui.tab.hud");

        private final String labelKey;

        Tab(String labelKey) {
            this.labelKey = labelKey;
        }
    }

    /** 行标签：只在渲染时画文字，不占控件。 */
    private record Row(Text label, int x, int y) {
    }

    /** 行背景范围，用于悬停高亮。 */
    private record Bounds(int x, int y, int width, int height) {
        boolean contains(double mouseX, double mouseY) {
            return mouseX >= this.x && mouseX < this.x + this.width
                    && mouseY >= this.y && mouseY < this.y + this.height;
        }
    }

    private final Screen parent;
    private Tab tab = Tab.GENERAL;
    /** 待切换的目标页，在 render 开头落地。 */
    private Tab pendingTab;
    /** 滚动/结构变化引发的重建，同样在 render 开头落地。 */
    private boolean pendingRebuild;

    private final List<Row> rows = new ArrayList<>();
    private final List<Bounds> rowBounds = new ArrayList<>();
    private final ScrollBar scrollBar = new ScrollBar(this::setFirstRow);
    private ButtonWidget resetDefaultsButton;

    private int listLeft;
    private int listRight;
    private int listTop;
    private int listBottom;
    /** 控件列（值按钮/滑块）与右侧重置按钮的位置。 */
    private int controlX;
    private int controlWidth;
    private int resetWidth;
    private int resetX;

    /** 当前页的总行数，由构建过程累加；上一轮的值决定本轮的滚动上限。 */
    private int pageRows;
    /** 最上面那一行的下标，滚动的唯一状态。 */
    private int firstRow;

    /** 构建过程中的行游标与当前行顶点。 */
    private int rowCursor;
    private int currentRowY = -1;

    public OneSwapConfigScreen(Screen parent) {
        super(Text.translatable("oneswap.gui.title", modVersion()));
        this.parent = parent;
    }

    /** 标题里的版本号，取 {@code fabric.mod.json} 里的 version；开发环境取不到时退回 dev。 */
    private static String modVersion() {
        return FabricLoader.getInstance().getModContainer("oneswap")
                .map(container -> container.getMetadata().getVersion().getFriendlyString())
                .orElse("dev");
    }

    @Override
    protected void init() {
        this.rows.clear();
        this.rowBounds.clear();

        this.listLeft = MARGIN;
        this.listRight = this.width - MARGIN - ScrollBar.WIDTH - SCROLL_GAP;
        this.listTop = addNavBar() + LIST_GAP;
        this.listBottom = this.height - MARGIN - FOOTER_HEIGHT;

        // 控件列从屏幕中线起，一路铺到「重置」按钮左侧；窄窗口时退回 LABEL_MIN_WIDTH
        this.controlX = Math.max(this.listLeft + LABEL_MIN_WIDTH, Math.round(this.width * 0.5F));
        this.resetWidth = Math.max(44, this.textRenderer.getWidth(Text.translatable("oneswap.gui.reset")) + 14);
        this.controlWidth = Math.max(60, this.listRight - this.resetWidth - RESET_GAP - this.controlX);
        this.resetX = this.controlX + this.controlWidth + RESET_GAP;

        this.scrollBar.layout(this.width - MARGIN - ScrollBar.WIDTH, this.listTop,
                this.listBottom - this.listTop, ROW_HEIGHT);
        this.scrollBar.wheelArea(this.listLeft, this.listTop, this.width - MARGIN - this.listLeft,
                this.listBottom - this.listTop);
        this.scrollBar.setRows(this.pageRows);
        this.firstRow = Math.min(this.firstRow, this.scrollBar.maxFirstRow());
        this.rowCursor = 0;

        addPage(OneSwapConfig.get());
        this.pageRows = this.rowCursor;
        this.scrollBar.setRows(this.pageRows);
        addFooter();
    }

    /**
     * 底部一条：左「恢复默认」（整份配置）、右「完成」。
     *
     * <p>与各行重置按钮同语义——只改内存，关界面时才落盘；值没动过就置灰。</p>
     */
    private void addFooter() {
        int y = this.height - MARGIN - CONTROL_HEIGHT;

        Text resetText = Text.translatable("oneswap.gui.resetDefaults");
        int width = this.textRenderer.getWidth(resetText) + 16;
        ButtonWidget reset = ButtonWidget.builder(resetText, b -> {
            OneSwapConfig.resetToDefaults();
            rebuildLater();
        }).dimensions(MARGIN, y, width, CONTROL_HEIGHT)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.resetAll.tip")))
                .build();
        reset.active = OneSwapConfig.get().isModified();
        this.resetDefaultsButton = reset;
        addDrawableChild(reset);

        // 「完成」与「恢复默认」同宽，靠右贴边
        addDrawableChild(ButtonWidget.builder(Text.translatable("oneswap.gui.done"), b -> close())
                .dimensions(this.width - MARGIN - width, y, width, CONTROL_HEIGHT)
                .build());
    }

    /**
     * 分类按钮：当前页用原版的「按下/不可用」样式，顺带让它不再响应点击。
     */
    private int addNavBar() {
        int x = MARGIN;
        int y = NAV_Y;
        for (Tab value : Tab.values()) {
            Text label = Text.translatable(value.labelKey);
            int width = Math.max(40, this.textRenderer.getWidth(label) + 14);
            if (x + width > this.width - MARGIN && x > MARGIN) {
                x = MARGIN;
                y += NAV_HEIGHT + NAV_GAP;
            }
            ButtonWidget button = new TabButton(x, y, width, NAV_HEIGHT, label, b -> {
                if (value != this.tab) {
                    this.pendingTab = value;
                }
            });
            button.active = value != this.tab;
            addDrawableChild(button);
            x += width + NAV_GAP;
        }
        return y + NAV_HEIGHT;
    }

    /**
     * 只改一处行为：不可交互时不要「禁止」光标，其余完全照原版按钮。
     *
     * <p>选中的页签只是看起来按下，不是不能点。</p>
     *
     * <p>参数类型必须写全名：本类继承 {@code ButtonWidget.Text}，简单名 {@code Text} 在类体内
     * 会解析成那个内部类。</p>
     */
    private static final class TabButton extends ButtonWidget.Text {
        private TabButton(int x, int y, int width, int height, net.minecraft.text.Text message,
                          PressAction onPress) {
            super(x, y, width, height, message, onPress, DEFAULT_NARRATION_SUPPLIER);
        }

        @Override
        protected void setCursor(DrawContext context) {
            if (this.active) {
                super.setCursor(context);
            } else if (this.isHovered()) {
                context.setCursor(StandardCursors.ARROW);
            }
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 行构建（只建可见行）
    // ═══════════════════════════════════════════════════════════════

    /**
     * 推进一行。
     *
     * @return true 表示这一行落在可视区内，紧跟着的标签/控件应当创建
     */
    private boolean beginRow() {
        int index = this.rowCursor++;
        this.currentRowY = this.listTop + (index - this.firstRow) * ROW_HEIGHT;
        boolean visible = index >= this.firstRow && index < this.firstRow + this.scrollBar.visibleRows();
        if (visible) {
            this.rowBounds.add(new Bounds(this.listLeft, this.currentRowY,
                    this.listRight - this.listLeft, ROW_HEIGHT));
        }
        return visible;
    }

    private void addLabel(String labelKey) {
        this.rows.add(new Row(Text.translatable(labelKey), this.listLeft + 4,
                this.currentRowY + (ROW_HEIGHT - 8) / 2));
    }

    private int controlY() {
        return this.currentRowY + (ROW_HEIGHT - CONTROL_HEIGHT) / 2;
    }

    private ButtonWidget addResetButton(boolean modified, Runnable action) {
        ButtonWidget reset = ButtonWidget.builder(Text.translatable("oneswap.gui.reset"), b -> action.run())
                .dimensions(this.resetX, controlY(), this.resetWidth, CONTROL_HEIGHT)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.reset.tip")))
                .build();
        reset.active = modified;
        addDrawableChild(reset);
        return reset;
    }

    private void toggleRow(String labelKey, boolean value, boolean defaultValue, Consumer<Boolean> setter) {
        toggleRow(labelKey, null, value, defaultValue, setter);
    }

    /** @param tipKey 悬停在值按钮上的提示，null 表示这条不需要 */
    private void toggleRow(String labelKey, String tipKey, boolean value, boolean defaultValue,
                           Consumer<Boolean> setter) {
        if (!beginRow()) {
            return;
        }
        addLabel(labelKey);
        boolean[] state = {value};
        // 重置按钮要等控件建好才存在，用数组兜一下
        ButtonWidget[] resetRef = new ButtonWidget[1];
        ButtonWidget.Builder builder = ButtonWidget.builder(valueLabel(value), b -> {
            state[0] = !state[0];
            setter.accept(state[0]);
            b.setMessage(valueLabel(state[0]));
            if (resetRef[0] != null) {
                resetRef[0].active = state[0] != defaultValue;
            }
            refreshResetDefaults();
        }).dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT);
        if (tipKey != null) {
            builder.tooltip(Tooltip.of(Text.translatable(tipKey)));
        }
        ButtonWidget button = builder.build();
        addDrawableChild(button);
        resetRef[0] = addResetButton(value != defaultValue, () -> {
            state[0] = defaultValue;
            setter.accept(defaultValue);
            button.setMessage(valueLabel(defaultValue));
            resetRef[0].active = false;
            refreshResetDefaults();
        });
    }

    private void intSliderRow(String labelKey, int value, int defaultValue, int min, int max, int step,
                              IntConsumer setter) {
        intSliderRow(labelKey, null, "oneswap.unit.ms", value, defaultValue, min, max, step, setter);
    }

    /** @param tipKey 悬停在滑块上的提示，null 表示这条不需要 */
    private void intSliderRow(String labelKey, String tipKey, int value, int defaultValue,
                              int min, int max, int step, IntConsumer setter) {
        intSliderRow(labelKey, tipKey, "oneswap.unit.ms", value, defaultValue, min, max, step, setter);
    }

    /** 带单位的整数滑条。单位是翻译键，画在数字后面（{@code 150 毫秒} / {@code 90 度}）。 */
    private void intSliderRow(String labelKey, String tipKey, String unitKey, int value, int defaultValue,
                              int min, int max, int step, IntConsumer setter) {
        sliderRow(labelKey, tipKey, unitKey, value, defaultValue, min, max, Math.max(1, step), true,
                v -> setter.accept((int) v));
    }

    private void doubleSliderRow(String labelKey, String unitKey, double value, double defaultValue,
                                 double min, double max, double step, DoubleConsumer setter) {
        doubleSliderRow(labelKey, null, unitKey, value, defaultValue, min, max, step, setter);
    }

    /** @param tipKey 悬停在滑块上的提示，null 表示这条不需要 */
    private void doubleSliderRow(String labelKey, String tipKey, String unitKey, double value,
                                 double defaultValue, double min, double max, double step,
                                 DoubleConsumer setter) {
        sliderRow(labelKey, tipKey, unitKey, value, defaultValue, min, max, step, false, setter);
    }

    private void sliderRow(String labelKey, String tipKey, String unitKey, double value, double defaultValue,
                           double min, double max, double step, boolean integral,
                           DoubleConsumer setter) {
        if (!beginRow()) {
            return;
        }
        addLabel(labelKey);
        ButtonWidget[] resetRef = new ButtonWidget[1];
        ValueSlider slider = new ValueSlider(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT,
                unitKey, value, min, max, step, integral, v -> {
            setter.accept(v);
            if (resetRef[0] != null) {
                resetRef[0].active = Math.abs(v - defaultValue) > EPSILON;
            }
            refreshResetDefaults();
        });
        if (tipKey != null) {
            slider.setTooltip(Tooltip.of(Text.translatable(tipKey)));
        }
        addDrawableChild(slider);
        resetRef[0] = addResetButton(Math.abs(slider.current() - defaultValue) > EPSILON, () -> {
            slider.setCurrent(defaultValue);
            setter.accept(defaultValue);
            resetRef[0].active = false;
            refreshResetDefaults();
        });
    }

    /** 行内控件只改内存里的配置，底部总「恢复默认」的可用状态要跟着变，否则一直是 init 时那一份。 */
    private void refreshResetDefaults() {
        if (this.resetDefaultsButton != null) {
            this.resetDefaultsButton.active = OneSwapConfig.get().isModified();
        }
    }

    /**
     * 一行「编辑某份名单」：控件显示这份名单的条目数，点进去编辑的就是这份；
     * 重置把这份名单换回该模式的默认条目（不落盘，和别的行一样等关界面时统一保存）。
     *
     * <p>白名单 / 黑名单各占一行，两份都能直接编辑，不用先切模式。</p>
     */
    private void filterListRow(String labelKey, List<String> target, List<String> initial, boolean entities) {
        if (!beginRow()) {
            return;
        }
        addLabel(labelKey);
        addDrawableChild(ButtonWidget.builder(entities && target.isEmpty() && target == OneSwapConfig.get().markerWhitelist
                ? Text.translatable("oneswap.gui.markerEmpty") : filterListLabel(target), b -> {
            if (this.client != null) {
                this.client.setScreen(new FilterScreen(this, labelKey, target, initial, entities));
            }
        }).dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.filter.edit.tip")))
                .build());
        addResetButton(!target.equals(initial), () -> {
            target.clear();
            target.addAll(initial);
            rebuildLater();
        });
    }

    private <T extends Enum<T> & LabeledOption> void choiceRow(String key, T value, T fallback, Consumer<T> set) {
        if (!beginRow()) {
            return;
        }
        addLabel(key);
        addDrawableChild(ButtonWidget.builder(Text.translatable(value.labelKey()), button -> {
            T[] choices = value.getDeclaringClass().getEnumConstants();
            set.accept(choices[(value.ordinal() + 1) % choices.length]);
            rebuildLater();
        }).dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT)
                .tooltip(Tooltip.of(Text.translatable(key + ".tip"))).build());
        addResetButton(value != fallback, () -> {
            set.accept(fallback);
            rebuildLater();
        });
    }

    private void addPage(OneSwapConfig cfg) {
        OneSwapConfig defaults = OneSwapConfig.defaults();
        switch (this.tab) {
            case GENERAL -> {
                toggleRow("oneswap.gui.enabled", cfg.enabled, defaults.enabled, v -> cfg.enabled = v);
                toggleRow("oneswap.gui.cheatsEnabled", "oneswap.gui.cheatsEnabled.tip",
                        cfg.cheatsEnabled, defaults.cheatsEnabled, v -> cfg.cheatsEnabled = v);
                toggleRow("oneswap.gui.aimAssist", "oneswap.gui.aimAssist.tip",
                        cfg.aimAssist, defaults.aimAssist, v -> cfg.aimAssist = v);
                toggleRow("oneswap.gui.assistDetach", "oneswap.gui.assistDetach.tip",
                        cfg.assistDetach, defaults.assistDetach, v -> cfg.assistDetach = v);
                toggleRow("oneswap.gui.assistKeyRequired", "oneswap.gui.assistKeyRequired.tip",
                        cfg.assistKeyRequired, defaults.assistKeyRequired, v -> cfg.assistKeyRequired = v);
                intSliderRow("oneswap.gui.assistAngle", "oneswap.gui.assistAngle.tip", "oneswap.unit.degrees",
                        cfg.assistAngle, defaults.assistAngle, 1, 15, 1, v -> cfg.assistAngle = v);
                toggleRow("oneswap.gui.redThroughWalls", "oneswap.gui.redThroughWalls.tip",
                        cfg.redThroughWalls, defaults.redThroughWalls, v -> cfg.redThroughWalls = v);
                toggleRow("oneswap.gui.jitterEnabled", "oneswap.gui.jitterEnabled.tip",
                        cfg.jitterEnabled, defaults.jitterEnabled, v -> cfg.jitterEnabled = v);
                intSliderRow("oneswap.gui.utilityDelay", "oneswap.gui.utilityDelay.tip",
                        cfg.utilityDelayMs, defaults.utilityDelayMs, 0, 150, 5, v -> cfg.utilityDelayMs = v);
                intSliderRow("oneswap.gui.utilityMin", "oneswap.gui.utilityDelay.tip",
                        cfg.utilityMinDelayMs, defaults.utilityMinDelayMs, 0, 150, 5, v -> cfg.utilityMinDelayMs = v);
                intSliderRow("oneswap.gui.utilityMax", "oneswap.gui.utilityDelay.tip",
                        cfg.utilityMaxDelayMs, defaults.utilityMaxDelayMs, 0, 150, 5, v -> cfg.utilityMaxDelayMs = v);
                toggleRow("oneswap.gui.stopUsingItem", cfg.stopUsingItemOnSwap, defaults.stopUsingItemOnSwap,
                        v -> cfg.stopUsingItemOnSwap = v);
                toggleRow("oneswap.gui.showMessage", cfg.showToggleMessage, defaults.showToggleMessage,
                        v -> cfg.showToggleMessage = v);
            }
            case ELYTRA -> {
                toggleRow("oneswap.gui.elytraSwap", "oneswap.gui.elytraSwap.tip",
                        cfg.elytraSwap, defaults.elytraSwap, v -> cfg.elytraSwap = v);
                // 滑翔 + 剑/斧时右键让给烟花护航
                toggleRow("oneswap.gui.glideFirework", "oneswap.gui.glideFirework.tip",
                        cfg.glideFirework, defaults.glideFirework, v -> cfg.glideFirework = v);
                // F 起飞：按下先穿鞘翅，长按才起跳
                toggleRow("oneswap.gui.takeoff", "oneswap.gui.takeoff.tip",
                        cfg.takeoff, defaults.takeoff, v -> cfg.takeoff = v);
                // 起飞之后的按键语义：切换（现状）/ 长按（松手切回）
                choiceRow("oneswap.gui.takeoffMode", cfg.takeoffMode, defaults.takeoffMode,
                        v -> cfg.takeoffMode = v);
                toggleRow("oneswap.gui.glideBoost", "oneswap.gui.glideBoost.tip",
                        cfg.glideBoost, defaults.glideBoost, v -> cfg.glideBoost = v);
                // 滑条按 tick 走（50ms 一格）：判定本来就是整 tick，25ms 的档位只是显示不同
                intSliderRow("oneswap.gui.takeoffHold", "oneswap.gui.takeoffHold.tip",
                        cfg.takeoffHoldMs, defaults.takeoffHoldMs, 50, 600, 50,
                        v -> cfg.takeoffHoldMs = v);
                // 长按模式松手就切回，没有「松开还续发」这回事
                intSliderRow("oneswap.gui.takeoffEscort", "oneswap.gui.takeoffEscort.tip",
                        cfg.takeoffMinEscortMs, defaults.takeoffMinEscortMs, 0, 3000, 100,
                        v -> cfg.takeoffMinEscortMs = v);
                intSliderRow("oneswap.gui.takeoffDeploy", "oneswap.gui.takeoffDeploy.tip",
                        cfg.takeoffDeployMs, defaults.takeoffDeployMs, 100, 800, 50,
                        v -> cfg.takeoffDeployMs = v);
            }
            case MACE -> {
                toggleRow("oneswap.gui.maceSwap", cfg.maceSwap, defaults.maceSwap, v -> cfg.maceSwap = v);
                // 先两个「切到重锤」，再两个「切回」
                toggleRow("oneswap.gui.swordToMace", cfg.swordToMace, defaults.swordToMace, v -> cfg.swordToMace = v);
                toggleRow("oneswap.gui.axeToMace", cfg.axeToMace, defaults.axeToMace, v -> cfg.axeToMace = v);
                toggleRow("oneswap.gui.maceToSword", cfg.maceToSword, defaults.maceToSword, v -> cfg.maceToSword = v);
                toggleRow("oneswap.gui.maceToAxe", cfg.maceToAxe, defaults.maceToAxe, v -> cfg.maceToAxe = v);
                toggleRow("oneswap.gui.onlyWhenFalling", cfg.onlySwapWhenFalling, defaults.onlySwapWhenFalling,
                        v -> cfg.onlySwapWhenFalling = v);
                // 举盾目标：斧破盾 + 补锤，与上面的「斧切重锤」是两条路
                toggleRow("oneswap.gui.shieldSlam", "oneswap.gui.shieldSlam.tip",
                        cfg.shieldSlam, defaults.shieldSlam, v -> cfg.shieldSlam = v);
                intSliderRow("oneswap.gui.stunSlamDelay", "oneswap.gui.stunSlamDelay.tip", "oneswap.unit.ticks",
                        cfg.stunSlamDelayTicks, defaults.stunSlamDelayTicks, 0, 5, 1,
                        v -> cfg.stunSlamDelayTicks = v);
                toggleRow("oneswap.gui.inventoryMace", cfg.inventoryMaceSwap, defaults.inventoryMaceSwap,
                        v -> cfg.inventoryMaceSwap = v);
                toggleRow("oneswap.gui.preferHotbarMace", "oneswap.gui.preferHotbarMace.tip",
                        cfg.preferHotbarMace, defaults.preferHotbarMace,
                        v -> cfg.preferHotbarMace = v);

                intSliderRow("oneswap.gui.returnDelay", cfg.returnDelayMs, defaults.returnDelayMs, 0, 500, 5,
                        v -> cfg.returnDelayMs = v);
                toggleRow("oneswap.gui.randomize", cfg.randomizeDelay, defaults.randomizeDelay,
                        v -> cfg.randomizeDelay = v);
                intSliderRow("oneswap.gui.minDelay", cfg.minDelayMs, defaults.minDelayMs, 0, 500, 5,
                        v -> cfg.minDelayMs = v);
                intSliderRow("oneswap.gui.maxDelay", cfg.maxDelayMs, defaults.maxDelayMs, 0, 500, 5,
                        v -> cfg.maxDelayMs = v);
                doubleSliderRow("oneswap.gui.fallThreshold", "oneswap.unit.blocks",
                        cfg.fallThreshold, defaults.fallThreshold, 0.0, 5.0, 0.5, v -> cfg.fallThreshold = v);
                // 跌距过了这条线就换成「密度优先」：低于它交给风爆维持高度
                doubleSliderRow("oneswap.gui.highFallThreshold", "oneswap.gui.highFallThreshold.tip",
                        "oneswap.unit.blocks",
                        cfg.highFallThreshold, defaults.highFallThreshold, 1.5, 8.0, 0.5,
                        v -> cfg.highFallThreshold = v);

                // 群怪判定：总开关 + 半径 + 阈值，最后是默认关闭的玩家敌友区分
                toggleRow("oneswap.gui.crowdAwareness", "oneswap.gui.crowdAwareness.tip",
                        cfg.crowdAwareness, defaults.crowdAwareness, v -> cfg.crowdAwareness = v);
                doubleSliderRow("oneswap.gui.crowdRadius", "oneswap.gui.crowdRadius.tip",
                        "oneswap.unit.blocks",
                        cfg.crowdRadius, defaults.crowdRadius, 2.0, 16.0, 1.0, v -> cfg.crowdRadius = v);
                intSliderRow("oneswap.gui.crowdThreshold", "oneswap.gui.crowdThreshold.tip",
                        cfg.crowdThreshold, defaults.crowdThreshold, 1, 8, 1,
                        v -> cfg.crowdThreshold = v);
                toggleRow("oneswap.gui.hostilePlayer", "oneswap.gui.hostilePlayer.tip",
                        cfg.hostilePlayerTracking, defaults.hostilePlayerTracking,
                        v -> cfg.hostilePlayerTracking = v);
            }
            case SPEAR -> {
                toggleRow("oneswap.gui.spearSwap", cfg.spearSwap, defaults.spearSwap, v -> cfg.spearSwap = v);
                toggleRow("oneswap.gui.inventorySpear", cfg.inventorySpearSwap, defaults.inventorySpearSwap,
                        v -> cfg.inventorySpearSwap = v);
                toggleRow("oneswap.gui.spearRightClick", "oneswap.gui.spearRightClick.tip",
                        cfg.spearRightClick, defaults.spearRightClick,
                        v -> cfg.spearRightClick = v);
                toggleRow("oneswap.gui.spearDirectionalLunge", "oneswap.gui.spearDirectionalLunge.tip",
                        cfg.spearDirectionalLunge, defaults.spearDirectionalLunge,
                        v -> cfg.spearDirectionalLunge = v);
                // 开关只管左键：右键那条路的起点必然是剑/斧，原版门禁读到的永远是它们的攻速
                toggleRow("oneswap.gui.spearResetCooldown", "oneswap.gui.spearResetCooldown.tip",
                        cfg.spearResetLungeCooldown, defaults.spearResetLungeCooldown,
                        v -> cfg.spearResetLungeCooldown = v);
                intSliderRow("oneswap.gui.spearLungeInterval", "oneswap.gui.spearLungeInterval.tip",
                        cfg.spearLungeIntervalMs, defaults.spearLungeIntervalMs, 0, 1000, 10,
                        v -> cfg.spearLungeIntervalMs = v);

                // 名单模式挂在「配置触发名单」这一行的右端按钮上：点一下就在黑名单 / 白名单之间切换
                choiceRow("oneswap.gui.spearFilter", cfg.spearFilterMode, defaults.spearFilterMode,
                        v -> cfg.spearFilterMode = v);

                // 两份名单各占一行：白名单在上、黑名单在下
                filterListRow("oneswap.gui.spearFilterWhitelist", cfg.spearWhitelist,
                        OneSwapConfig.defaultSpearFilter(SpearFilterMode.WHITELIST), false);
                filterListRow("oneswap.gui.spearFilterBlacklist", cfg.spearBlacklist,
                        OneSwapConfig.defaultSpearFilter(SpearFilterMode.BLACKLIST), false);

                // 延迟这一列与重锤页复用同一组翻译键，只是绑定不同字段
                intSliderRow("oneswap.gui.returnDelay", cfg.spearReturnDelayMs, defaults.spearReturnDelayMs, 0, 500, 5,
                        v -> cfg.spearReturnDelayMs = v);
                toggleRow("oneswap.gui.randomize", cfg.spearRandomizeDelay, defaults.spearRandomizeDelay,
                        v -> cfg.spearRandomizeDelay = v);
                intSliderRow("oneswap.gui.minDelay", cfg.spearMinDelayMs, defaults.spearMinDelayMs, 0, 500, 5,
                        v -> cfg.spearMinDelayMs = v);
                intSliderRow("oneswap.gui.maxDelay", cfg.spearMaxDelayMs, defaults.spearMaxDelayMs, 0, 500, 5,
                        v -> cfg.spearMaxDelayMs = v);
            }
            case HUD -> {
                toggleRow("oneswap.gui.hudEnabled", "oneswap.gui.hudEnabled.tip",
                        cfg.hudEnabled, defaults.hudEnabled, v -> cfg.hudEnabled = v);
                intSliderRow("oneswap.gui.markerView", "oneswap.gui.markerView.tip", "oneswap.unit.percent",
                        cfg.markerView, defaults.markerView, 30, 100, 5, v -> cfg.markerView = v);
                toggleRow("oneswap.gui.maceGuide", "oneswap.gui.maceGuide.tip",
                        cfg.maceGuide, defaults.maceGuide, v -> cfg.maceGuide = v);
                intSliderRow("oneswap.gui.maceLeadMs", "oneswap.gui.maceLeadMs.tip",
                        cfg.maceLeadMs, defaults.maceLeadMs, 0, 500, 10, v -> cfg.maceLeadMs = v);
                toggleRow("oneswap.gui.pearlGuide", "oneswap.gui.pearlGuide.tip",
                        cfg.pearlGuide, defaults.pearlGuide, v -> cfg.pearlGuide = v);
                toggleRow("oneswap.gui.arrowGuide", "oneswap.gui.arrowGuide.tip",
                        cfg.arrowGuide, defaults.arrowGuide, v -> cfg.arrowGuide = v);
                intSliderRow("oneswap.gui.aimSmoothing", "oneswap.gui.aimSmoothing.tip", "oneswap.unit.percent",
                        cfg.aimSmoothing, defaults.aimSmoothing, 0, 100, 5, v -> cfg.aimSmoothing = v);
                toggleRow("oneswap.gui.aimHeat", "oneswap.gui.aimHeat.tip",
                        cfg.aimHeat, defaults.aimHeat, v -> cfg.aimHeat = v);
                toggleRow("oneswap.gui.aimTrail", "oneswap.gui.aimTrail.tip",
                        cfg.aimTrail, defaults.aimTrail, v -> cfg.aimTrail = v);
                intSliderRow("oneswap.gui.aimWidth", "oneswap.gui.aimWidth.tip", "oneswap.unit.pixels",
                        cfg.aimWidth, defaults.aimWidth, 4, 24, 1, v -> cfg.aimWidth = v);
                intSliderRow("oneswap.gui.aimThickness", "oneswap.gui.aimThickness.tip", "oneswap.unit.pixels",
                        cfg.aimThickness, defaults.aimThickness, 1, 3, 1, v -> cfg.aimThickness = v);
                toggleRow("oneswap.gui.aimStats", "oneswap.gui.aimStats.tip",
                        cfg.aimStats, defaults.aimStats, v -> cfg.aimStats = v);
                intSliderRow("oneswap.gui.secondaryCount", "oneswap.gui.secondaryCount.tip", null,
                        cfg.secondaryCount, defaults.secondaryCount, 0, 7, 1, v -> cfg.secondaryCount = v);
                toggleRow("oneswap.gui.targetTrail", "oneswap.gui.targetTrail.tip",
                        cfg.targetTrail, defaults.targetTrail, v -> cfg.targetTrail = v);
                toggleRow("oneswap.gui.projectileTrail", "oneswap.gui.projectileTrail.tip",
                        cfg.projectileTrail, defaults.projectileTrail, v -> cfg.projectileTrail = v);
                toggleRow("oneswap.gui.targetHealth", "oneswap.gui.targetHealth.tip",
                        cfg.targetHealth, defaults.targetHealth, v -> cfg.targetHealth = v);
                toggleRow("oneswap.gui.airLanding", "oneswap.gui.airLanding.tip",
                        cfg.airLanding, defaults.airLanding, v -> cfg.airLanding = v);
                toggleRow("oneswap.gui.pearlLanding", "oneswap.gui.pearlLanding.tip",
                        cfg.pearlLanding, defaults.pearlLanding, v -> cfg.pearlLanding = v);
                toggleRow("oneswap.gui.threatAwareness", "oneswap.gui.threatAwareness.tip",
                        cfg.threatAwareness, defaults.threatAwareness, v -> cfg.threatAwareness = v);
                toggleRow("oneswap.gui.incomingAim", "oneswap.gui.incomingAim.tip",
                        cfg.incomingAim, defaults.incomingAim, v -> cfg.incomingAim = v);
                toggleRow("oneswap.gui.incomingPaths", "oneswap.gui.incomingPaths.tip",
                        cfg.incomingPaths, defaults.incomingPaths, v -> cfg.incomingPaths = v);
                toggleRow("oneswap.gui.dangerWarning", "oneswap.gui.dangerWarning.tip",
                        cfg.dangerWarning, defaults.dangerWarning, v -> cfg.dangerWarning = v);
                toggleRow("oneswap.gui.combatForecast", "oneswap.gui.combatForecast.tip",
                        cfg.combatForecast, defaults.combatForecast, v -> cfg.combatForecast = v);
                intSliderRow("oneswap.gui.heatOpacity", "oneswap.gui.heatOpacity.tip", "oneswap.unit.percent",
                        cfg.heatOpacity, defaults.heatOpacity, 0, 100, 5, v -> cfg.heatOpacity = v);
                toggleRow("oneswap.gui.landingGuide", "oneswap.gui.landingGuide.tip",
                        cfg.landingGuide, defaults.landingGuide, v -> cfg.landingGuide = v);
                toggleRow("oneswap.gui.markerOnly", "oneswap.gui.markerOnly.tip",
                        cfg.markerOnly, defaults.markerOnly, v -> cfg.markerOnly = v);
                filterListRow("oneswap.gui.markerWhitelist", cfg.markerWhitelist, List.of(), true);
                filterListRow("oneswap.gui.markerBlacklist", cfg.markerBlacklist, List.of(), true);
                toggleRow("oneswap.gui.hideTeammates", "oneswap.gui.hideTeammates.tip",
                        cfg.hideTeammates, defaults.hideTeammates, v -> cfg.hideTeammates = v);
                toggleRow("oneswap.gui.ignorePets", "oneswap.gui.ignorePets.tip",
                        cfg.ignorePets, defaults.ignorePets, v -> cfg.ignorePets = v);
                toggleRow("oneswap.gui.ignorePassive", "oneswap.gui.ignorePassive.tip",
                        cfg.ignorePassive, defaults.ignorePassive, v -> cfg.ignorePassive = v);
                toggleRow("oneswap.gui.targetLock", "oneswap.gui.targetLock.tip",
                        cfg.targetLock, defaults.targetLock, v -> cfg.targetLock = v);
                toggleRow("oneswap.gui.enemyMarks", "oneswap.gui.enemyMarks.tip",
                        cfg.enemyMarks, defaults.enemyMarks, v -> cfg.enemyMarks = v);
            }
            case SURVIVAL -> {
                toggleRow("oneswap.gui.smartOffhand", "oneswap.gui.smartOffhand.tip",
                        cfg.smartOffhand, defaults.smartOffhand, v -> cfg.smartOffhand = v);
                toggleRow("oneswap.gui.smartTotem", "oneswap.gui.smartTotem.tip",
                        cfg.smartTotem, defaults.smartTotem, v -> cfg.smartTotem = v);
                intSliderRow("oneswap.gui.smartLowHealth", "oneswap.gui.smartLowHealth.tip", null,
                        cfg.smartLowHealth, defaults.smartLowHealth, 1, 39, 1, v -> {
                            cfg.smartLowHealth = v;
                            if (cfg.smartRecoverHealth <= v) {
                                cfg.smartRecoverHealth = v + 1;
                                rebuildLater();
                            }
                        });
                intSliderRow("oneswap.gui.smartRecoverHealth", "oneswap.gui.smartRecoverHealth.tip", null,
                        cfg.smartRecoverHealth, defaults.smartRecoverHealth, 2, 40, 1, v -> {
                            cfg.smartRecoverHealth = v;
                            if (cfg.smartLowHealth >= v) {
                                cfg.smartLowHealth = v - 1;
                                rebuildLater();
                            }
                        });
                toggleRow("oneswap.gui.smartShield", "oneswap.gui.smartShield.tip",
                        cfg.smartShield, defaults.smartShield, v -> cfg.smartShield = v);
                toggleRow("oneswap.gui.smartFirework", "oneswap.gui.smartFirework.tip",
                        cfg.smartFirework, defaults.smartFirework, v -> cfg.smartFirework = v);
                toggleRow("oneswap.gui.autoTotem", "oneswap.gui.autoTotem.tip",
                        cfg.autoTotem, defaults.autoTotem, v -> cfg.autoTotem = v);
                choiceRow("oneswap.gui.landingMode", cfg.landingMode, defaults.landingMode, v -> cfg.landingMode = v);
                intSliderRow("oneswap.gui.landingMinFall", "oneswap.gui.landingMinFall.tip", "oneswap.unit.blocks",
                        cfg.landingMinFall, defaults.landingMinFall, 4, 32, 1, v -> cfg.landingMinFall = v);
            }
            case THROW -> {
                toggleRow("oneswap.gui.windChargeThrow", "oneswap.gui.windChargeThrow.tip",
                        cfg.windChargeThrow, defaults.windChargeThrow, v -> cfg.windChargeThrow = v);
                // 模式本身是个两态枚举，点一下切换
                choiceRow("oneswap.gui.windChargeMode", cfg.windChargeMode, defaults.windChargeMode,
                        v -> cfg.windChargeMode = v);
                // 俯角只给自动模式用：手动模式的角度就是玩家的视角
                intSliderRow("oneswap.gui.windChargeAimPitch", "oneswap.gui.windChargeAimPitch.tip",
                        "oneswap.unit.degrees",
                        cfg.windChargeAimPitch, defaults.windChargeAimPitch, 0, 90, 5,
                        v -> cfg.windChargeAimPitch = v);
                toggleRow("oneswap.gui.windChargeReturnSlot", "oneswap.gui.windChargeReturnSlot.tip",
                        cfg.windChargeReturnSlot, defaults.windChargeReturnSlot,
                        v -> cfg.windChargeReturnSlot = v);
                toggleRow("oneswap.gui.pearlThrow", "oneswap.gui.pearlThrow.tip",
                        cfg.pearlThrow, defaults.pearlThrow, v -> cfg.pearlThrow = v);
                toggleRow("oneswap.gui.diagonalPearl", "oneswap.gui.diagonalPearl.tip",
                        cfg.diagonalPearl, defaults.diagonalPearl, v -> cfg.diagonalPearl = v);
                intSliderRow("oneswap.gui.diagonalHeight", "oneswap.gui.diagonalHeight.tip", "oneswap.unit.blocks",
                        cfg.diagonalHeight, defaults.diagonalHeight, 4, 24, 1, v -> cfg.diagonalHeight = v);
                toggleRow("oneswap.gui.pearlCatch", "oneswap.gui.pearlCatch.tip",
                        cfg.pearlCatch, defaults.pearlCatch, v -> cfg.pearlCatch = v);
                // 站地面上先起跳：珍珠会继承起跳那一 tick 的位移，顶点从 28 格抬到 39 格
                toggleRow("oneswap.gui.pearlCatchAutoJump", "oneswap.gui.pearlCatchAutoJump.tip",
                        cfg.pearlCatchAutoJump, defaults.pearlCatchAutoJump,
                        v -> cfg.pearlCatchAutoJump = v);
                // 间隔只影响珍珠风弹：珍珠与风弹各占一 tick，调小更贴，调大让珍珠先升一段
                intSliderRow("oneswap.gui.pearlCatchDelay", "oneswap.gui.pearlCatchDelay.tip",
                        "oneswap.unit.ticks",
                        cfg.pearlCatchDelayTicks, defaults.pearlCatchDelayTicks, 1, 10, 1,
                        v -> cfg.pearlCatchDelayTicks = v);
                // 漂移补偿也只服务珍珠风弹：关掉就是纯竖直向上
                toggleRow("oneswap.gui.pearlCatchAimTrack", "oneswap.gui.pearlCatchAimTrack.tip",
                        cfg.pearlCatchAimTrack, defaults.pearlCatchAimTrack,
                        v -> cfg.pearlCatchAimTrack = v);
            }
        }
    }

    /**
     * 控件里只放值，标签一律留在左边。
     *
     * <p>颜色区分状态：关闭用红色，方便一眼扫到。</p>
     */
    private static Text valueLabel(boolean value) {
        return Text.translatable(value ? "oneswap.value.on" : "oneswap.value.off")
                .styled(style -> style.withColor(value ? 0xFFFFFFFF : 0xFFFF5555));
    }

    /** 「编辑 (N)」，N 是这一份名单的条目数；从编辑器返回时 init 重跑，数字自动更新。 */
    private static Text filterListLabel(List<String> list) {
        return Text.translatable("oneswap.gui.filter.edit").append(" (" + list.size() + ")");
    }

    // ═══════════════════════════════════════════════════════════════
    // 滚动
    // ═══════════════════════════════════════════════════════════════

    private void setFirstRow(int value) {
        int next = Math.clamp(value, 0, this.scrollBar.maxFirstRow());
        if (next != this.firstRow) {
            this.firstRow = next;
            rebuildLater();
        }
    }

    /** 结构变化延后到下一帧，避免在事件遍历中改动 children 列表。 */
    private void rebuildLater() {
        this.pendingRebuild = true;
    }

    // ═══════════════════════════════════════════════════════════════
    // 输入事件
    // ═══════════════════════════════════════════════════════════════

    @Override
    public boolean mouseClicked(Click click, boolean doubled) {
        return this.scrollBar.mouseClicked(click.x(), click.y(), click.button())
                || super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseDragged(Click click, double offsetX, double offsetY) {
        return this.scrollBar.mouseDragged(click.y()) || super.mouseDragged(click, offsetX, offsetY);
    }

    @Override
    public boolean mouseReleased(Click click) {
        return this.scrollBar.mouseReleased() || super.mouseReleased(click);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        return this.scrollBar.mouseScrolled(mouseX, mouseY, vertical, this.firstRow)
                || super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
    }

    // ═══════════════════════════════════════════════════════════════
    // 渲染
    // ═══════════════════════════════════════════════════════════════

    /** 只铺一层深色，不调 {@code applyBlur}：原版每帧只允许模糊一次。 */
    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        context.fill(0, 0, this.width, this.height, 0xB0000000);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        // 切页与滚动都在这里落地：render 不在控件遍历中，重建控件安全
        if (this.pendingTab != null || this.pendingRebuild) {
            if (this.pendingTab != null) {
                this.tab = this.pendingTab;
                this.pendingTab = null;
                this.firstRow = 0;
            }
            this.pendingRebuild = false;
            this.clearAndInit();
        }
        // 悬停行底色（画在控件之下）
        for (Bounds bounds : this.rowBounds) {
            if (bounds.contains(mouseX, mouseY)) {
                context.fill(bounds.x(), bounds.y(), bounds.x() + bounds.width(),
                        bounds.y() + bounds.height(), 0x20FFFFFF);
            }
        }
        super.render(context, mouseX, mouseY, delta);

        context.drawTextWithShadow(this.textRenderer, this.title, TITLE_X, TITLE_Y, 0xFFFFFFFF);
        OneSwapConfig cfg = OneSwapConfig.get();
        Text mode = Text.translatable(!cfg.enabled ? "oneswap.mode.disabled"
                : cfg.cheatsActive() ? "oneswap.mode.cheats" : "oneswap.mode.normal");
        int modeX = this.width - MARGIN - this.textRenderer.getWidth(mode);
        if (modeX > TITLE_X + this.textRenderer.getWidth(this.title) + 4) {
            int color = !cfg.enabled ? 0xFFB0B8C0 : cfg.cheatsActive() ? 0xFFFFAD70 : 0xFF89D9C4;
            context.drawTextWithShadow(this.textRenderer, mode, modeX, TITLE_Y, color);
        }
        for (Row row : this.rows) {
            context.drawTextWithShadow(this.textRenderer, row.label(), row.x(), row.y(), 0xFFFFFFFF);
        }
        this.scrollBar.draw(context, this.firstRow);
    }

    @Override
    public void close() {
        OneSwapConfig.get().save();
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 控件
    // ═══════════════════════════════════════════════════════════════

    /**
     * 数值滑块：文字只显示值（+ 单位），名字由左边的行标签负责。
     *
     * <p>{@code integral} 区分整数档（毫秒、格数、个）与小数档（阈值，显示一位小数）。</p>
     */
    private static final class ValueSlider extends SliderWidget {
        private final String unitKey;
        private final double min;
        private final double max;
        private final double step;
        private final boolean integral;
        private final DoubleConsumer onChange;

        ValueSlider(int x, int y, int width, int height, String unitKey, double value,
                    double min, double max, double step, boolean integral, DoubleConsumer onChange) {
            super(x, y, width, height, Text.empty(), progress(value, min, max));
            this.unitKey = unitKey;
            this.min = min;
            this.max = max;
            this.step = step;
            this.integral = integral;
            this.onChange = onChange;
            updateMessage();
        }

        private static double progress(double value, double min, double max) {
            return max <= min ? 0.0 : (Math.clamp(value, min, max) - min) / (max - min);
        }

        double current() {
            double raw = this.min + this.value * (this.max - this.min);
            if (this.step > 0) {
                raw = Math.round(raw / this.step) * this.step;
            }
            if (this.integral) {
                raw = Math.round(raw);
            }
            return Math.clamp(raw, this.min, this.max);
        }

        /** 重置用：直接把滑块摆到目标值，不回调 onChange（调用方自己写回配置）。 */
        void setCurrent(double value) {
            this.value = progress(value, this.min, this.max);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String shown = this.integral
                    ? String.valueOf((int) current())
                    : String.format(Locale.ROOT, "%.1f", current());
            MutableText message = Text.literal(shown);
            if (this.unitKey != null) {
                message.append(" ").append(Text.translatable(this.unitKey));
            }
            setMessage(message);
        }

        @Override
        protected void applyValue() {
            this.onChange.accept(current());
        }
    }
}
