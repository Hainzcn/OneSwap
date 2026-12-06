package com.oneswap.gui;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.config.SpearFilterMode;
import com.oneswap.config.WindChargeMode;
import net.fabricmc.loader.api.FabricLoader;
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

/** 分页配置界面；仅创建可视行，并在控件遍历结束后应用重建请求。 */
public final class OneSwapConfigScreen extends Screen {
    private static final int MARGIN = 10;
    private static final int TITLE_X = 20;
    private static final int TITLE_Y = 10;
    private static final int NAV_Y = 26;
    private static final int NAV_HEIGHT = 20;
    private static final int NAV_GAP = 2;
    /** 分类按钮与列表之间的留白。 */
    private static final int LIST_GAP = 8;
    /** 固定行高，等价于 malilib 的 {@code browserEntryHeight = 22}。 */
    private static final int ROW_HEIGHT = 22;
    private static final int CONTROL_HEIGHT = 20;
    /** 给左侧标签留的最小宽度，窗口再窄也不让控件压上来。 */
    private static final int LABEL_MIN_WIDTH = 96;
    /** 控件与重置按钮之间的缝，malilib 也是 2。 */
    private static final int RESET_GAP = 2;
    /** 底部「完成」按钮占的高度，正文不会压到它。 */
    private static final int FOOTER_HEIGHT = 26;
    private static final int SCROLL_WIDTH = 6;
    /** 滚动条与右侧正文之间留的缝。 */
    private static final int SCROLL_GAP = 2;

    private enum Tab {
        GENERAL("oneswap.gui.tab.general", 3),
        /** 胸甲槽与飞行相关的全部开关：穿脱、右键护航、F 起飞及其三个参数。 */
        ELYTRA("oneswap.gui.tab.elytra", 7),
        MACE("oneswap.gui.tab.mace", 18),
        SPEAR("oneswap.gui.tab.spear", 12),
        WIND_CHARGE("oneswap.gui.tab.windCharge", 4);

        private final String labelKey;
        /** 该页的行数，决定可滚动范围。 */
        private final int rows;

        Tab(String labelKey, int rows) {
            this.labelKey = labelKey;
            this.rows = rows;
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

    private int listLeft;
    private int listRight;
    private int listTop;
    private int listBottom;
    /** 控件列（值按钮/滑块）与右侧重置按钮的位置。 */
    private int controlX;
    private int controlWidth;
    private int resetX;
    private int resetWidth;

    /** 最上面那一行的下标，滚动的唯一状态。 */
    private int firstRow;
    private int visibleRows = 1;

    /** 构建过程中的行游标与当前行顶点。 */
    private int rowCursor;
    private int currentRowY = -1;

    private boolean draggingScrollbar;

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
        OneSwapConfig cfg = OneSwapConfig.get();
        this.rows.clear();
        this.rowBounds.clear();

        this.listLeft = MARGIN;
        this.listRight = this.width - MARGIN - SCROLL_WIDTH - SCROLL_GAP;
        this.listTop = NAV_Y + NAV_HEIGHT + LIST_GAP;
        this.listBottom = this.height - MARGIN - FOOTER_HEIGHT;

        // 控件列从屏幕中线起，一路铺到「重置」按钮左侧：配置按钮整体落在屏幕右半边，
        // 左侧留出完整的标签列（窄窗口时退回 LABEL_MIN_WIDTH，避免控件压到文字上）
        this.controlX = Math.max(this.listLeft + LABEL_MIN_WIDTH, Math.round(this.width * 0.5F));
        this.resetWidth = Math.max(44, this.textRenderer.getWidth(Text.translatable("oneswap.gui.reset")) + 14);
        int resetLimitX = this.listRight - this.resetWidth;
        this.controlWidth = Math.max(60, resetLimitX - RESET_GAP - this.controlX);
        this.resetX = this.controlX + this.controlWidth + RESET_GAP;

        // 固定行高，能放下几行就放几行，剩下的交给滚动条
        this.visibleRows = Math.max(1, (this.listBottom - this.listTop) / ROW_HEIGHT);
        this.firstRow = clamp(this.firstRow, 0, maxFirstRow());
        this.rowCursor = 0;

        addNavBar();
        addPage(cfg);
        addFooter();
    }

    /**
     * 底部一条：左「恢复默认」（整份配置）、右「完成」。
     *
     * <p>「恢复默认」沿用各行重置按钮的语义——只改内存，关界面时才落盘；
     * 值没动过就置灰，和 malilib 的 {@code resetButton.setEnabled(config.isModified())} 一致。</p>
     */
    private void addFooter() {
        int y = this.height - MARGIN - 20;

        Text resetText = Text.translatable("oneswap.gui.resetDefaults");
        int resetWidth = this.textRenderer.getWidth(resetText) + 16;
        ButtonWidget reset = ButtonWidget.builder(resetText, b -> {
            OneSwapConfig.get().resetToDefaults();
            rebuildLater();
        }).dimensions(MARGIN, y, resetWidth, 20)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.resetAll.tip")))
                .build();
        reset.active = OneSwapConfig.get().isModified();
        addDrawableChild(reset);

        // 「完成」与「恢复默认」同宽，靠右贴边
        Text doneText = Text.translatable("oneswap.gui.done");
        addDrawableChild(ButtonWidget.builder(doneText, b -> close())
                .dimensions(this.width - MARGIN - resetWidth, y, resetWidth, 20)
                .build());
    }

    /**
     * 分类按钮：当前页用原版的「按下/不可用」样式（{@code active = false} 走
     * {@code widget/button_disabled} 这张变暗纹理），顺带让它不再响应点击。
     *
     * <p>宽度按文字算，和 {@code ButtonGeneric(x, y, -1, 20, label)} 一样自适应。</p>
     */
    private void addNavBar() {
        int x = MARGIN;
        for (Tab value : Tab.values()) {
            Text label = Text.translatable(value.labelKey);
            int width = Math.max(40, this.textRenderer.getWidth(label) + 14);
            ButtonWidget button = new TabButton(x, NAV_Y, width, NAV_HEIGHT, label, b -> {
                if (value != this.tab) {
                    this.pendingTab = value;
                }
            });
            button.active = value != this.tab;
            addDrawableChild(button);
            x += width + NAV_GAP;
        }
    }

    /**
     * 只改一处行为：不可交互时不要「禁止」光标，其余完全照原版按钮。
     *
     * <p>原版 {@code ClickableWidget#setCursor} 对「悬停 + 不可交互」一律设成
     * {@code StandardCursors.NOT_ALLOWED}；选中的页签只是看起来按下，不是不能点。</p>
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
     * @return true 表示这一行落在可视区内，紧跟着的标签/控件应当创建；false 时调用方直接返回
     */
    private boolean beginRow() {
        int index = this.rowCursor++;
        this.currentRowY = this.listTop + (index - this.firstRow) * ROW_HEIGHT;
        boolean visible = index >= this.firstRow && index < this.firstRow + this.visibleRows;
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

    /**
     * 行尾的重置按钮。
     *
     * <p>{@code modified} 为 false 时置灰——与 malilib 的
     * {@code resetButton.setEnabled(config.isModified())} 一致，值没改过就没得复位。
     */
    private ButtonWidget addResetButton(boolean modified, Runnable action) {
        ButtonWidget reset = ButtonWidget.builder(Text.translatable("oneswap.gui.reset"), b -> action.run())
                .dimensions(this.resetX, controlY(), this.resetWidth, CONTROL_HEIGHT)
                .tooltip(net.minecraft.client.gui.tooltip.Tooltip.of(
                        Text.translatable("oneswap.gui.reset.tip")))
                .build();
        reset.active = modified;
        addDrawableChild(reset);
        return reset;
    }

    private void toggleRow(String labelKey, boolean value, boolean defaultValue, Consumer<Boolean> setter) {
        toggleRow(labelKey, null, value, defaultValue, setter);
    }

    /**
     * @param tipKey 悬停在值按钮上的提示，null 表示这条不需要
     */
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
        });
    }

    private void intSliderRow(String labelKey, int value, int defaultValue, int min, int max, int step,
                              IntConsumer setter) {
        intSliderRow(labelKey, null, value, defaultValue, min, max, step, true, setter);
    }

    /**
     * @param tipKey  悬停在滑块上的提示，null 表示这条不需要
     * @param enabled false 时滑块置灰不响应拖动，值仍然保留（对应「被另一项开关接管」的配置）
     */
    private void intSliderRow(String labelKey, String tipKey, int value, int defaultValue,
                              int min, int max, int step, boolean enabled, IntConsumer setter) {
        intSliderRow(labelKey, tipKey, "oneswap.unit.ms", value, defaultValue, min, max, step, enabled, setter);
    }

    /**
     * 带单位的整数滑条。单位是翻译键，画在数字后面（{@code 150 ms} / {@code 90 度}）。
     *
     * <p>毫秒那几条沿用 {@link #intSliderRow} 的九参重载，这里只多一个单位——角度、格数这类
     * 数值不该被硬写成 ms。</p>
     */
    private void intSliderRow(String labelKey, String tipKey, String unitKey, int value, int defaultValue,
                              int min, int max, int step, boolean enabled, IntConsumer setter) {
        if (!beginRow()) {
            return;
        }
        addLabel(labelKey);
        ButtonWidget[] resetRef = new ButtonWidget[1];
        IntSlider slider = new IntSlider(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT,
                unitKey, value, min, max, step, v -> {
            setter.accept(v);
            if (resetRef[0] != null) {
                resetRef[0].active = v != defaultValue;
            }
        });
        slider.active = enabled;
        if (tipKey != null) {
            slider.setTooltip(Tooltip.of(Text.translatable(tipKey)));
        }
        addDrawableChild(slider);
        resetRef[0] = addResetButton(slider.current() != defaultValue, () -> {
            slider.setCurrent(defaultValue);
            setter.accept(defaultValue);
            resetRef[0].active = false;
        });
    }

    private void doubleSliderRow(String labelKey, String unitKey, double value, double defaultValue,
                                 double min, double max, double step, DoubleConsumer setter) {
        doubleSliderRow(labelKey, null, unitKey, value, defaultValue, min, max, step, setter);
    }

    /** @param tipKey 悬停在滑块上的提示，null 表示这条不需要 */
    private void doubleSliderRow(String labelKey, String tipKey, String unitKey, double value,
                                 double defaultValue, double min, double max, double step,
                                 DoubleConsumer setter) {
        if (!beginRow()) {
            return;
        }
        addLabel(labelKey);
        ButtonWidget[] resetRef = new ButtonWidget[1];
        DoubleSlider slider = new DoubleSlider(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT,
                unitKey, value, min, max, step, v -> {
            setter.accept(v);
            if (resetRef[0] != null) {
                resetRef[0].active = Math.abs(v - defaultValue) > 1.0E-6;
            }
        });
        if (tipKey != null) {
            slider.setTooltip(Tooltip.of(Text.translatable(tipKey)));
        }
        addDrawableChild(slider);
        resetRef[0] = addResetButton(Math.abs(slider.current() - defaultValue) > 1.0E-6, () -> {
            slider.setCurrent(defaultValue);
            setter.accept(defaultValue);
            resetRef[0].active = false;
        });
    }

    /** 行内按钮（按钮文字自己定，行标签另给），用于「触发名单」这类枚举/子界面入口。 */
    private ButtonWidget buttonRow(String labelKey, Text buttonText, ButtonWidget.PressAction action) {
        if (!beginRow()) {
            return null;
        }
        addLabel(labelKey);
        ButtonWidget button = ButtonWidget.builder(buttonText, action)
                .dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT).build();
        addDrawableChild(button);
        return button;
    }

    /**
     * 一行「编辑某份名单」：控件显示这份名单的条目数，点进去编辑的就是这份；
     * 重置把这份名单换回该模式的默认条目（不落盘，和别的行一样等关界面时统一保存）。
     *
     * <p>白名单 / 黑名单各占一行，而不是共用一行再按模式跳转——这样两份名单随时都能编辑，
     * 不用先切模式。</p>
     */
    private void filterListRow(OneSwapConfig cfg, SpearFilterMode mode, String labelKey) {
        if (!beginRow()) {
            return;
        }
        addLabel(labelKey);
        List<String> list = mode == SpearFilterMode.WHITELIST ? cfg.spearWhitelist : cfg.spearBlacklist;
        if (list == null) {
            list = new ArrayList<>();
        }
        final List<String> target = list;
        addDrawableChild(ButtonWidget.builder(filterListLabel(target), b -> {
            if (this.client != null) {
                this.client.setScreen(new SpearFilterScreen(this, mode));
            }
        }).dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT)
                .tooltip(Tooltip.of(Text.translatable("oneswap.gui.filter.edit.tip")))
                .build());
        addResetButton(!target.equals(OneSwapConfig.defaultSpearFilter(mode)), () -> {
            target.clear();
            target.addAll(OneSwapConfig.defaultSpearFilter(mode));
            rebuildLater();
        });
    }

    private void addPage(OneSwapConfig cfg) {
        OneSwapConfig defaults = OneSwapConfig.defaults();
        switch (this.tab) {
            case GENERAL -> {
                toggleRow("oneswap.gui.enabled", cfg.enabled, defaults.enabled, v -> cfg.enabled = v);
                toggleRow("oneswap.gui.stopUsingItem", cfg.stopUsingItemOnSwap, defaults.stopUsingItemOnSwap,
                        v -> cfg.stopUsingItemOnSwap = v);
                toggleRow("oneswap.gui.showMessage", cfg.showToggleMessage, defaults.showToggleMessage,
                        v -> cfg.showToggleMessage = v);
            }
            case ELYTRA -> {
                // R：只负责脱下。按键判定与「有没有开着界面」的检查都在 ElytraSwapper 里
                toggleRow("oneswap.gui.elytraSwap", "oneswap.gui.elytraSwap.tip",
                        cfg.elytraSwap, defaults.elytraSwap, v -> cfg.elytraSwap = v);
                // 滑翔 + 剑/斧时右键让给烟花护航，这一项管的就是右键那条路
                toggleRow("oneswap.gui.glideFirework", "oneswap.gui.glideFirework.tip",
                        cfg.glideFirework, defaults.glideFirework, v -> cfg.glideFirework = v);
                // F 起飞：按下先穿鞘翅，长按才起跳。三段流程的开关集中在这里
                toggleRow("oneswap.gui.takeoff", "oneswap.gui.takeoff.tip",
                        cfg.takeoff, defaults.takeoff, v -> {
                            cfg.takeoff = v;
                            // 三个滑条的可用状态跟着总开关走
                            rebuildLater();
                        });
                // 起飞附带的烟花护航：关掉只影响副手，不影响起跳与展翼
                toggleRow("oneswap.gui.glideBoost", "oneswap.gui.glideBoost.tip",
                        cfg.glideBoost, defaults.glideBoost, v -> {
                            cfg.glideBoost = v;
                            // 最短护航滑条的可用状态跟着变
                            rebuildLater();
                        });
                // 滑条按 tick 走（50ms 一格）：判定本来就是整 tick，25ms 的档位会显示成
                // 不同的数字却是同一个手感，反而容易误以为没生效
                intSliderRow("oneswap.gui.takeoffHold", "oneswap.gui.takeoffHold.tip",
                        cfg.takeoffHoldMs, defaults.takeoffHoldMs, 50, 600, 50,
                        cfg.takeoff, v -> cfg.takeoffHoldMs = v);
                intSliderRow("oneswap.gui.takeoffEscort", "oneswap.gui.takeoffEscort.tip",
                        cfg.takeoffMinEscortMs, defaults.takeoffMinEscortMs, 0, 3000, 100,
                        cfg.takeoff && cfg.glideBoost, v -> cfg.takeoffMinEscortMs = v);
                // 展翼时机：默认 300ms 正好是原版跳跃的顶点，再早展翼会吃掉上升速度
                intSliderRow("oneswap.gui.takeoffDeploy", "oneswap.gui.takeoffDeploy.tip",
                        cfg.takeoffDeployMs, defaults.takeoffDeployMs, 100, 800, 50,
                        cfg.takeoff, v -> cfg.takeoffDeployMs = v);
            }
            case MACE -> {
                // 本页的总开关放最上面，关掉后下面各项保持原样但不生效
                toggleRow("oneswap.gui.maceSwap", cfg.maceSwap, defaults.maceSwap, v -> cfg.maceSwap = v);

                // 先两个「切到重锤」，再两个「切回」，与之前的顺序保持一致
                toggleRow("oneswap.gui.swordToMace", cfg.swordToMace, defaults.swordToMace, v -> cfg.swordToMace = v);
                toggleRow("oneswap.gui.axeToMace", cfg.axeToMace, defaults.axeToMace, v -> cfg.axeToMace = v);
                toggleRow("oneswap.gui.maceToSword", cfg.maceToSword, defaults.maceToSword, v -> cfg.maceToSword = v);
                toggleRow("oneswap.gui.maceToAxe", cfg.maceToAxe, defaults.maceToAxe, v -> cfg.maceToAxe = v);
                toggleRow("oneswap.gui.onlyWhenFalling", cfg.onlySwapWhenFalling, defaults.onlySwapWhenFalling,
                        v -> cfg.onlySwapWhenFalling = v);
                toggleRow("oneswap.gui.inventoryMace", cfg.inventoryMaceSwap, defaults.inventoryMaceSwap,
                        v -> cfg.inventoryMaceSwap = v);
                // 紧跟在「支持从背包内切出重锤」下面：它决定快捷栏那把要不要无条件压过背包里更好的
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
                        cfg.crowdThreshold, defaults.crowdThreshold, 1, 8, 1, true,
                        v -> cfg.crowdThreshold = v);
                toggleRow("oneswap.gui.hostilePlayer", "oneswap.gui.hostilePlayer.tip",
                        cfg.hostilePlayerTracking, defaults.hostilePlayerTracking,
                        v -> cfg.hostilePlayerTracking = v);
            }
            case SPEAR -> {
                toggleRow("oneswap.gui.spearSwap", cfg.spearSwap, defaults.spearSwap, v -> cfg.spearSwap = v);
                // 与重锤页的「支持从背包内切出重锤」对齐：快捷栏没有矛时从主背包换上来
                toggleRow("oneswap.gui.inventorySpear", cfg.inventorySpearSwap, defaults.inventorySpearSwap,
                        v -> cfg.inventorySpearSwap = v);
                // 左键单击也走突进之后，右键这条只是多给一个入口
                toggleRow("oneswap.gui.spearRightClick", "oneswap.gui.spearRightClick.tip",
                        cfg.spearRightClick, defaults.spearRightClick,
                        v -> cfg.spearRightClick = v);
                // 开关只管左键：右键这条路的起点必然是剑/斧，原版门禁读到的永远是它们的攻速，
                // 「切空手」也换不来空手快照，所以右键恒定按下面的「突进冷却」走。
                toggleRow("oneswap.gui.spearResetCooldown", "oneswap.gui.spearResetCooldown.tip",
                        cfg.spearResetLungeCooldown, defaults.spearResetLungeCooldown, v -> {
                            cfg.spearResetLungeCooldown = v;
                            // 滑条的可用状态跟着变，要重建这一页
                            rebuildLater();
                        });
                // 只在「突进冷却重置」开启时可调：关闭时走原版蓄力，滑条没有意义
                intSliderRow("oneswap.gui.spearLungeInterval", "oneswap.gui.spearLungeInterval.tip",
                        cfg.spearLungeIntervalMs, defaults.spearLungeIntervalMs, 0, 1000, 10,
                        cfg.spearResetLungeCooldown, v -> cfg.spearLungeIntervalMs = v);

                // 名单模式挂在「配置触发名单」这一行的右端按钮上：点一下就在黑名单 / 白名单之间切换
                if (beginRow()) {
                    addLabel("oneswap.gui.spearFilter");
                    addDrawableChild(ButtonWidget.builder(filterModeLabel(cfg.spearFilterMode), b -> {
                        cfg.spearFilterMode = cfg.spearFilterMode.next();
                        rebuildLater();
                    }).dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT)
                            .tooltip(Tooltip.of(Text.translatable("oneswap.gui.spearFilter.tip")))
                            .build());
                    addResetButton(cfg.spearFilterMode != defaults.spearFilterMode, () -> {
                        cfg.spearFilterMode = defaults.spearFilterMode;
                        rebuildLater();
                    });
                }

                // 两份名单各占一行，点哪一行就编辑哪一份；白名单在上、黑名单在下
                filterListRow(cfg, SpearFilterMode.WHITELIST, "oneswap.gui.spearFilterWhitelist");
                filterListRow(cfg, SpearFilterMode.BLACKLIST, "oneswap.gui.spearFilterBlacklist");

                // 延迟这一列与重锤页字面一致（复用同一组翻译键），只是绑定不同字段
                intSliderRow("oneswap.gui.returnDelay", cfg.spearReturnDelayMs, defaults.spearReturnDelayMs, 0, 500, 5,
                        v -> cfg.spearReturnDelayMs = v);
                toggleRow("oneswap.gui.randomize", cfg.spearRandomizeDelay, defaults.spearRandomizeDelay,
                        v -> cfg.spearRandomizeDelay = v);
                intSliderRow("oneswap.gui.minDelay", cfg.spearMinDelayMs, defaults.spearMinDelayMs, 0, 500, 5,
                        v -> cfg.spearMinDelayMs = v);
                intSliderRow("oneswap.gui.maxDelay", cfg.spearMaxDelayMs, defaults.spearMaxDelayMs, 0, 500, 5,
                        v -> cfg.spearMaxDelayMs = v);
            }
            case WIND_CHARGE -> {
                toggleRow("oneswap.gui.windChargeThrow", "oneswap.gui.windChargeThrow.tip",
                        cfg.windChargeThrow, defaults.windChargeThrow, v -> cfg.windChargeThrow = v);
                // 模式本身是个两态枚举，点一下切换；切换只影响下一次投掷，不用重建整页
                if (beginRow()) {
                    addLabel("oneswap.gui.windChargeMode");
                    addDrawableChild(ButtonWidget.builder(Text.translatable(cfg.windChargeMode.labelKey()), b -> {
                        cfg.windChargeMode = cfg.windChargeMode.next();
                        b.setMessage(Text.translatable(cfg.windChargeMode.labelKey()));
                        // 俯角滑条只对自动模式有意义，切到手动时要把它置灰
                        rebuildLater();
                    }).dimensions(this.controlX, controlY(), this.controlWidth, CONTROL_HEIGHT)
                            .tooltip(Tooltip.of(Text.translatable("oneswap.gui.windChargeMode.tip")))
                            .build());
                    addResetButton(cfg.windChargeMode != defaults.windChargeMode, () -> {
                        cfg.windChargeMode = defaults.windChargeMode;
                        rebuildLater();
                    });
                }
                // 俯角只给自动模式用：手动模式的角度就是玩家的视角，这条滑条整段无效
                intSliderRow("oneswap.gui.windChargeAimPitch", "oneswap.gui.windChargeAimPitch.tip",
                        "oneswap.unit.degrees",
                        cfg.windChargeAimPitch, defaults.windChargeAimPitch, 45, 90, 5,
                        cfg.windChargeMode == WindChargeMode.AUTO,
                        v -> cfg.windChargeAimPitch = v);
                toggleRow("oneswap.gui.windChargeReturnSlot", "oneswap.gui.windChargeReturnSlot.tip",
                        cfg.windChargeReturnSlot, defaults.windChargeReturnSlot,
                        v -> cfg.windChargeReturnSlot = v);
            }
        }
    }

    /**
     * 控件里只放值，标签一律留在左边。
     *
     * <p>与 Tweakermore 一致：值按钮只有「开/否/无限制」这类内容，颜色区分状态
     * （关闭用红色，方便一眼扫到）。</p>
     */
    private static Text valueLabel(boolean value) {
        return Text.translatable(value ? "oneswap.value.on" : "oneswap.value.off")
                .styled(style -> style.withColor(value ? 0xFFFFFFFF : 0xFFFF5555));
    }

    /**
     * 名单模式按钮：点一下就在黑名单 / 白名单之间切换。
     *
     * <p>对应 Tweakermore 的 {@code restriction_type}——那边也是一个循环切换的枚举按钮，
     * 名单本身是另一个配置行，两者分开。</p>
     */
    private static Text filterModeLabel(SpearFilterMode mode) {
        return Text.translatable(mode.labelKey());
    }

    /** 「编辑 (N)」，N 是这一份名单的条目数；从编辑器返回时 init 重跑，数字自动更新。 */
    private static Text filterListLabel(List<String> list) {
        return Text.translatable("oneswap.gui.filter.edit").append(" (" + list.size() + ")");
    }

    // ═══════════════════════════════════════════════════════════════
    // 滚动
    // ═══════════════════════════════════════════════════════════════

    private int maxFirstRow() {
        return Math.max(0, this.tab.rows - this.visibleRows);
    }

    private boolean needsScrollbar() {
        return this.tab.rows > this.visibleRows;
    }

    private int thumbHeight() {
        if (!needsScrollbar()) {
            return this.listBottom - this.listTop;
        }
        int view = this.listBottom - this.listTop;
        int content = this.tab.rows * ROW_HEIGHT;
        return Math.max(16, (int) ((long) view * view / content));
    }

    private int thumbY() {
        int view = this.listBottom - this.listTop;
        int travel = view - thumbHeight();
        int max = maxFirstRow();
        if (!needsScrollbar() || travel <= 0 || max <= 0) {
            return this.listTop;
        }
        return this.listTop + (int) ((long) travel * this.firstRow / max);
    }

    private boolean insideScrollbar(double mouseX, double mouseY) {
        int x = this.width - MARGIN - SCROLL_WIDTH;
        return mouseX >= x && mouseX < x + SCROLL_WIDTH
                && mouseY >= this.listTop && mouseY < this.listBottom;
    }

    private void scrollToMouse(double mouseY) {
        int view = this.listBottom - this.listTop;
        int travel = view - thumbHeight();
        int max = maxFirstRow();
        if (travel <= 0 || max <= 0) {
            return;
        }
        int offset = clamp((int) (mouseY - this.listTop - thumbHeight() / 2.0), 0, travel);
        setFirstRow(Math.round((float) offset / travel * max));
    }

    private void setFirstRow(int value) {
        int next = clamp(value, 0, maxFirstRow());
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
    public boolean mouseClicked(net.minecraft.client.gui.Click click, boolean doubled) {
        if (click.button() == 0 && needsScrollbar() && insideScrollbar(click.x(), click.y())) {
            this.draggingScrollbar = true;
            scrollToMouse(click.y());
            return true;
        }
        return super.mouseClicked(click, doubled);
    }

    @Override
    public boolean mouseDragged(net.minecraft.client.gui.Click click, double offsetX, double offsetY) {
        if (this.draggingScrollbar) {
            scrollToMouse(click.y());
            return true;
        }
        return super.mouseDragged(click, offsetX, offsetY);
    }

    @Override
    public boolean mouseReleased(net.minecraft.client.gui.Click click) {
        if (this.draggingScrollbar) {
            this.draggingScrollbar = false;
            return true;
        }
        return super.mouseReleased(click);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        if (vertical == 0 || !needsScrollbar()) {
            return super.mouseScrolled(mouseX, mouseY, horizontal, vertical);
        }
        setFirstRow(this.firstRow - (int) Math.signum(vertical));
        return true;
    }

    // ═══════════════════════════════════════════════════════════════
    // 渲染
    // ═══════════════════════════════════════════════════════════════

    /**
     * 与 malilib 一致：只铺一层深色，不调 {@code applyBlur}。
     *
     * <p>顺带绕开老坑：{@code GuiRenderState} 每帧只允许模糊一次，之前手动再调一次
     * {@code renderBackground} 会抛 {@code Can only blur once per frame}。</p>
     */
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
        // 悬停行底色（画在控件之下，和 malilib 列表行的悬停高亮一致）
        for (Bounds bounds : this.rowBounds) {
            if (bounds.contains(mouseX, mouseY)) {
                context.fill(bounds.x(), bounds.y(), bounds.x() + bounds.width(),
                        bounds.y() + bounds.height(), 0x20FFFFFF);
            }
        }
        super.render(context, mouseX, mouseY, delta);

        context.drawTextWithShadow(this.textRenderer, this.title, TITLE_X, TITLE_Y, 0xFFFFFFFF);
        for (Row row : this.rows) {
            context.drawTextWithShadow(this.textRenderer, row.label(), row.x(), row.y(), 0xFFFFFFFF);
        }
        drawScrollbar(context);
        drawTopStat(context);
    }

    private void drawScrollbar(DrawContext context) {
        if (!needsScrollbar()) {
            return;
        }
        int x = this.width - MARGIN - SCROLL_WIDTH;
        context.fill(x, this.listTop, x + SCROLL_WIDTH, this.listBottom, 0x40000000);
        int thumbY = thumbY();
        context.fill(x, thumbY, x + SCROLL_WIDTH, thumbY + thumbHeight(), 0xFF8A8A8A);
    }

    /** 右上角一行灰字统计，与标题同一行、贴右边缘。 */
    private void drawTopStat(DrawContext context) {
        OneSwapConfig cfg = OneSwapConfig.get();
        // 与配置项一一对应：开关类共 25 项（枚举与滑条不计）
        boolean[] toggles = {
                cfg.enabled, cfg.elytraSwap, cfg.maceSwap, cfg.stopUsingItemOnSwap, cfg.showToggleMessage,
                cfg.swordToMace, cfg.axeToMace, cfg.maceToSword, cfg.maceToAxe,
                cfg.onlySwapWhenFalling, cfg.inventoryMaceSwap, cfg.preferHotbarMace, cfg.randomizeDelay,
                cfg.crowdAwareness, cfg.hostilePlayerTracking,
                cfg.spearSwap, cfg.inventorySpearSwap, cfg.spearRightClick, cfg.glideFirework,
                cfg.takeoff, cfg.glideBoost, cfg.spearResetLungeCooldown, cfg.spearRandomizeDelay,
                cfg.windChargeThrow, cfg.windChargeReturnSlot};
        int enabled = 0;
        for (boolean value : toggles) {
            if (value) {
                enabled++;
            }
        }
        Text stat = Text.translatable("oneswap.gui.bottomStat", toggles.length, enabled);
        int width = this.textRenderer.getWidth(stat);
        context.drawTextWithShadow(this.textRenderer, stat,
                this.width - MARGIN - width, TITLE_Y, 0xFF9A9A9A);
    }

    @Override
    public void close() {
        OneSwapConfig.get().save();
        if (this.client != null) {
            this.client.setScreen(this.parent);
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    // ═══════════════════════════════════════════════════════════════
    // 控件
    // ═══════════════════════════════════════════════════════════════

    /** 数值滑块：文字只显示值（+ 单位），名字由左边的行标签负责。 */
    private static final class IntSlider extends SliderWidget {
        /** 数值后面的单位（翻译键）。 */
        private final String unitKey;
        private final int min;
        private final int max;
        private final int step;
        private final IntConsumer onChange;

        IntSlider(int x, int y, int width, int height, String unitKey, int value, int min, int max, int step,
                  IntConsumer onChange) {
            super(x, y, width, height, Text.empty(), toProgress(value, min, max));
            this.unitKey = unitKey;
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

        /** 重置用：直接把滑块摆到目标值，不回调 onChange（调用方自己写回配置）。 */
        void setCurrent(int value) {
            this.value = toProgress(value, this.min, this.max);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            MutableText message = Text.literal(String.valueOf(current()));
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

    private static final class DoubleSlider extends SliderWidget {
        /** 数值后面的单位（翻译键），null 表示无单位。 */
        private final String unitKey;
        private final double min;
        private final double max;
        private final double step;
        private final DoubleConsumer onChange;

        DoubleSlider(int x, int y, int width, int height, String unitKey, double value,
                     double min, double max, double step, DoubleConsumer onChange) {
            super(x, y, width, height, Text.empty(), toProgress(value, min, max));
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

        /** 重置用：同 {@link IntSlider#setCurrent(int)}。 */
        void setCurrent(double value) {
            this.value = toProgress(value, this.min, this.max);
            updateMessage();
        }

        @Override
        protected void updateMessage() {
            String shown = String.format(Locale.ROOT, "%.1f", current());
            MutableText value = Text.literal(shown);
            if (this.unitKey != null) {
                value.append(" ").append(Text.translatable(this.unitKey));
            }
            setMessage(value);
        }

        @Override
        protected void applyValue() {
            this.onChange.accept(current());
        }
    }
}
