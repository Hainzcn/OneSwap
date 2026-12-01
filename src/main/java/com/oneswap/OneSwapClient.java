package com.oneswap;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ElytraSwapper;
import com.oneswap.core.GlideFirework;
import com.oneswap.core.ReturnScheduler;
import com.oneswap.core.SwapController;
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
import net.minecraft.client.util.InputUtil;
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
    private static KeyBinding elytraKey;
    private static KeyBinding windChargeKey;

    /** 上一 tick R 是否已经按着，用来把「长按」压成一次触发。 */
    private static boolean elytraKeyHeld;
    /** 同上，风弹键只认按下的那一个边沿。 */
    private static boolean windChargeKeyHeld;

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

        // 鞘翅 / 胸甲快捷切换。R 在原版里是空键位，不与任何默认操作冲突
        elytraKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.elytra",
                GLFW.GLFW_KEY_R,
                category
        ));

        // 风弹一键投掷。C 在原版里同样是空键位
        windChargeKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.windCharge",
                GLFW.GLFW_KEY_C,
                category
        ));

        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        // 回切按毫秒计时，必须在帧级检查；tick 里那次 poll 只是兜底
        WorldRenderEvents.START_MAIN.register(ctx -> ReturnScheduler.poll(MinecraftClient.getInstance()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            SwapController.getInstance().reset();
            GlideFirework.getInstance().reset();
            WindChargeThrow.getInstance().reset();
            // 换个服务器还留着上个服务器的「敌对玩家」就荒唐了
            ThreatTracker.reset();
        });

        LOGGER.info("[OneSwap] Loaded");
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
        pollElytraKey(mc);
        pollWindChargeKey(mc);
        // 滑翔烟花护航：续发与收尾都按 tick 走，和秒切互不干涉
        GlideFirework.getInstance().onClientTick(mc);
        ReturnScheduler.poll(mc);
        // 威胁账本：收伤害包、补伤害数值、清过期项。放在 tick 末尾，
        // 这样下一次攻击读到的「身边有没有怪」最多旧一 tick
        ThreatTracker.onClientTick(mc);
    }

    /**
     * 鞘翅切换键。
     *
     * <p><b>长按只触发一次</b>：GLFW 会把按住的键当重复事件反复送进来，{@code wasPressed()}
     * 因此会在按住期间一直为真。这里认的是「上一 tick 还没按着」这一个边沿，按住不动就再也没有
     * 边沿了；队列照样抽干，免得在背包/箱子界面里按下的 R 等关掉界面才补触发一次。</p>
     *
     * <p>换失败只在「背包里没有鞘翅」和「穿着鞘翅、又没有胸甲可换、背包还满了」这两种情况
     * 提示一句，换成功不提示——装备栏一眼就能看到。</p>
     */
    private static void pollElytraKey(MinecraftClient mc) {
        boolean queued = false;
        while (elytraKey.wasPressed()) {
            queued = true;
        }
        boolean down = elytraKey.isPressed();
        // 长按助推要知道「按了几 tick」，这个计数必须每 tick 都更新，不能只在边沿那一 tick 做
        GlideFirework.getInstance().setElytraHeld(down);
        boolean edge = !elytraKeyHeld && (queued || down);
        elytraKeyHeld = down;
        if (!edge) {
            return;
        }
        ElytraSwapper.Result result = ElytraSwapper.toggle(mc);
        if (result == ElytraSwapper.Result.SWAPPED) {
            // 换完之后把秒切那边的状态对齐：穿着鞘翅时「右键预备突进」整个不成立，主手要交还给
            // 原来那把剑 / 斧，右键随即归烟花护航（副手下一 tick 换成烟花）。
            // 少了这一步，按住右键换鞘翅的人会一直攥着那边换出去的空手
            SwapController.getInstance().onElytraEquipped(mc);
        }
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.showToggleMessage || mc.inGameHud == null) {
            return;
        }
        MutableText message = switch (result) {
            case NO_ELYTRA -> Text.translatable("oneswap.elytra.noElytra");
            case NO_SPACE -> Text.translatable("oneswap.elytra.noSpace");
            default -> null;
        };
        if (message == null) {
            return;
        }
        mc.inGameHud.setOverlayMessage(message.formatted(Formatting.RED), false);
    }

    /**
     * 风弹投掷键。
     *
     * <p>与鞘翅键同样的处理：GLFW 把按住的键当重复事件反复送进来，所以只认「上一 tick 还没按着」
     * 这一个边沿，按住不放不会再投第二发；队列照样抽干，免得在界面里按下的 C 等关掉界面才补触发
     * 一次（那时人可能已经在别的地方了）。</p>
     *
     * <p>只有「快捷栏里一颗风弹都没有」会提示一句：冷却中、开着界面、正在吃东西这些一律静默——
     * 玩家自己知道刚才在干什么，弹一堆红字反而碍事。</p>
     */
    private static void pollWindChargeKey(MinecraftClient mc) {
        boolean queued = false;
        while (windChargeKey.wasPressed()) {
            queued = true;
        }
        boolean down = windChargeKey.isPressed();
        boolean edge = !windChargeKeyHeld && (queued || down);
        windChargeKeyHeld = down;
        if (!edge) {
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
