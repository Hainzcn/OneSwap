package com.oneswap;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ReturnScheduler;
import com.oneswap.core.SwapController;
import com.oneswap.gui.OneSwapConfigScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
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

        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        // 回切按毫秒计时，必须在帧级检查；tick 里那次 poll 只是兜底
        WorldRenderEvents.START_MAIN.register(ctx -> ReturnScheduler.poll(MinecraftClient.getInstance()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> SwapController.getInstance().reset());

        LOGGER.info("[OneSwap] 已加载");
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
        ReturnScheduler.poll(mc);
    }
}
