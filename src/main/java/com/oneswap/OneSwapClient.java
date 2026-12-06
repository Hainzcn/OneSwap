package com.oneswap;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ElytraSwapper;
import com.oneswap.core.GlideFirework;
import com.oneswap.core.ReturnScheduler;
import com.oneswap.core.SwapController;
import com.oneswap.core.TakeoffSequence;
import com.oneswap.core.ThreatTracker;
import com.oneswap.core.WindChargeThrow;
import com.oneswap.gui.OneSwapConfigScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OneSwapClient implements ClientModInitializer {
    public static final String MOD_ID = "oneswap";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static KeyBinding toggleKey;
    private static KeyBinding configKey;
    private static KeyBinding takeoffKey;
    private static KeyBinding detachKey;
    private static KeyBinding windChargeKey;

    private record KeyPress(boolean down, boolean edge, boolean released) {
        static KeyPress poll(KeyBinding key, boolean wasHeld) {
            boolean queued = false;
            while (key.wasPressed()) {
                queued = true;
            }
            boolean down = key.isPressed();
            return new KeyPress(down, !wasHeld && (queued || down), wasHeld && !down);
        }
    }

    private static boolean takeoffHeld;
    private static boolean detachHeld;
    private static boolean windChargeHeld;

    /** 未绑定时 {@code getBoundKeyTranslationKey()} 的取值，原版 {@code InputUtil.UNKNOWN_KEY}。 */
    private static final String UNBOUND_KEY = "key.keyboard.unknown";

    private static KeyPress takeoffPress = new KeyPress(false, false, false);
    private static KeyPress detachPress = new KeyPress(false, false, false);
    private static KeyPress windChargePress = new KeyPress(false, false, false);

    /**
     * 这个按键实例是不是已经被本模组接管，不再算「原版换手」。
     *
     * <p>判据不是「模组开着就吞」，而是<b>撞键才吞</b>：原版换手与模组的胸甲键（F 起飞 / R 脱下）
     * 落在同一个物理键上时，模组优先；玩家把起飞改绑到别的键，F 下个 tick 就还给原版。
     * 反过来，玩家把原版换手改绑到 G，G 照常换手——两边都不需要额外设置。</p>
     */
    public static boolean claimsSwapHandsKey(KeyBinding binding) {
        MinecraftClient mc = MinecraftClient.getInstance();
        if (binding == null || mc == null || mc.options == null || binding != mc.options.swapHandsKey) {
            return false;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.enabled || (!cfg.elytraSwap && !cfg.takeoff) || takeoffKey == null || detachKey == null) {
            return false;
        }
        String vanilla = binding.getBoundKeyTranslationKey();
        return !UNBOUND_KEY.equals(vanilla)
                && (vanilla.equals(takeoffKey.getBoundKeyTranslationKey())
                || vanilla.equals(detachKey.getBoundKeyTranslationKey()));
    }

    /** KeyBinding.Category.create(...) 是全局注册，同名重复调用会抛 IllegalArgumentException，只能建一次。 */
    @Override
    public void onInitializeClient() {
        OneSwapConfig.load();

        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of(MOD_ID, "main"));

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.toggle",
                GLFW.GLFW_KEY_P,
                category
        ));

        configKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.config",
                GLFW.GLFW_KEY_O,
                category
        ));

        // F：点按穿鞘翅，长按直接起飞并接着护航。原版「换副手」被整键接管，
        // 见 KeyBindingMixin —— 不是抢在原版前面排空事件，而是这个键不再产生「按下过」
        takeoffKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.takeoff",
                GLFW.GLFW_KEY_F,
                category
        ));

        // R：只负责脱下来（换回胸甲，没胸甲就脱进背包）。和 F 分居食指上下两格，
        // 胸甲槽的两个方向各占一个键，不再靠「按一下来回切」猜当前状态
        detachKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.elytra",
                GLFW.GLFW_KEY_R,
                category
        ));

        // 风弹一键投掷。C 在原版里是空键位
        windChargeKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.windCharge",
                GLFW.GLFW_KEY_C,
                category
        ));

        ClientTickEvents.START_CLIENT_TICK.register(this::onStartTick);
        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        // 回切按毫秒计时，必须在帧级检查；tick 里那次 poll 只是兜底
        WorldRenderEvents.START_MAIN.register(ctx -> ReturnScheduler.poll(MinecraftClient.getInstance()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            SwapController.getInstance().reset();
            GlideFirework.getInstance().reset();
            WindChargeThrow.getInstance().reset();
            TakeoffSequence.getInstance().reset();
            // 换个服务器还留着上个服务器的「敌对玩家」就荒唐了
            ThreatTracker.reset();
        });

        LOGGER.info("[OneSwap] Loaded");
    }

    /**
     * 键位采样放在 tick 头部，而不是末尾。
     *
     * <p>采样本身不依赖 tick 位置（{@code wasPressed()} 只是一个自减计数器），放头部是为了
     * 让「按下边沿」这一 tick 就在本模组里被判掉，不会先被别的系统读走。</p>
     */
    private void onStartTick(MinecraftClient mc) {
        takeoffPress = KeyPress.poll(takeoffKey, takeoffHeld);
        takeoffHeld = takeoffPress.down();

        detachPress = KeyPress.poll(detachKey, detachHeld);
        detachHeld = detachPress.down();

        windChargePress = KeyPress.poll(windChargeKey, windChargeHeld);
        windChargeHeld = windChargePress.down();
    }

    private void onEndTick(MinecraftClient mc) {
        // 松开右键时把原武器换回来（见 SwapController#onClientTick）
        SwapController.getInstance().onClientTick(mc);
        while (toggleKey.wasPressed()) {
            OneSwapConfig cfg = OneSwapConfig.get();
            cfg.enabled = !cfg.enabled;
            cfg.save();
            if (cfg.showToggleMessage && mc.inGameHud != null) {
                Text message = Text.translatable(cfg.enabled ? "oneswap.toggle.on" : "oneswap.toggle.off")
                        .formatted(cfg.enabled ? Formatting.GREEN : Formatting.RED);
                mc.inGameHud.setOverlayMessage(message, false);
            }
        }
        while (configKey.wasPressed()) {
            mc.setScreen(new OneSwapConfigScreen(mc.currentScreen));
        }

        // 先推进起飞流程，再让护航消费这一 tick：起点是硬门槛，收尾才是点按/长按的差别
        TakeoffSequence takeoff = TakeoffSequence.getInstance();
        takeoff.onClientTick(mc, takeoffPress.down());
        if (takeoffPress.edge()) {
            takeoff.onPress(mc);
        } else if (takeoffPress.released()) {
            takeoff.onRelease(mc);
        }

        pollDetachKey(mc);
        pollWindChargeKey(mc);
        // 滑翔烟花护航：续发与收尾都按 tick 走，和秒切互不干涉
        GlideFirework.getInstance().onClientTick(mc);
        ReturnScheduler.poll(mc);
        // 威胁账本：收伤害包、补伤害数值、清过期项。放在 tick 末尾，
        // 这样下一次攻击读到的「身边有没有怪」最多旧一 tick
        ThreatTracker.onClientTick(mc);
    }

    /**
     * 按下边沿触发鞘翅脱下，忽略界面内积压的按键事件。
     *
     * <p><b>起飞流程里也必须生效。</b>空中脱鞘翅不是「误操作」，而是这套模组的核心连招：
     * 滑翔接近后把鞘翅一脱，滑翔立刻结束、人开始下落，正好接重锤的下落伤害。起飞流程
     * 只是被动收尾——不弹失败提示，也不拦这一下。</p>
     */
    private static void pollDetachKey(MinecraftClient mc) {
        if (!detachPress.edge()) {
            return;
        }
        ElytraSwapper.Result result = ElytraSwapper.unequip(mc);
        if (result == ElytraSwapper.Result.SWAPPED) {
            // 胸甲槽已经变空：起飞/展翼等待/护航全部失去立足点，静默结束。
            // 烟花会话和副手由 ElytraSwapper 在动胸甲槽之前就收掉了
            TakeoffSequence.getInstance().onElytraRemoved(mc);
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.showToggleMessage || mc.inGameHud == null || result != ElytraSwapper.Result.NO_SPACE) {
            return;
        }
        MutableText message = Text.translatable("oneswap.elytra.noSpace");
        mc.inGameHud.setOverlayMessage(message.formatted(Formatting.RED), false);
    }

    /** 按下边沿触发风弹投掷，忽略界面内积压的按键事件。 */
    private static void pollWindChargeKey(MinecraftClient mc) {
        if (!windChargePress.edge()) {
            return;
        }
        WindChargeThrow.Result result = WindChargeThrow.getInstance().throwOne(mc);
        if (result != WindChargeThrow.Result.NO_CHARGE) {
            return;
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.showToggleMessage || mc.inGameHud == null) {
            return;
        }
        mc.inGameHud.setOverlayMessage(
                Text.translatable("oneswap.windCharge.noCharge").formatted(Formatting.RED), false);
    }
}
