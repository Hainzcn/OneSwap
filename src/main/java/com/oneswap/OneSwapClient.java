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

    private record KeyPress(boolean down, boolean edge) {
        static KeyPress poll(KeyBinding key, boolean wasHeld) {
            boolean queued = false;
            while (key.wasPressed()) {
                queued = true;
            }
            boolean down = key.isPressed();
            return new KeyPress(down, !wasHeld && (queued || down));
        }
    }

    private static boolean elytraKeyHeld;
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

    /** 按下边沿触发鞘翅切换，忽略界面内积压的按键事件。 */
    private static void pollElytraKey(MinecraftClient mc) {
        KeyPress press = KeyPress.poll(elytraKey, elytraKeyHeld);
        elytraKeyHeld = press.down();
        GlideFirework.getInstance().setElytraHeld(mc, press.down());
        if (!press.edge()) {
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

    /** 按下边沿触发风弹投掷，忽略界面内积压的按键事件。 */
    private static void pollWindChargeKey(MinecraftClient mc) {
        KeyPress press = KeyPress.poll(windChargeKey, windChargeKeyHeld);
        windChargeKeyHeld = press.down();
        if (!press.edge()) {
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
