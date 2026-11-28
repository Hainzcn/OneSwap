package com.oneswap;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ReturnScheduler;
import com.oneswap.core.SwapController;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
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

    @Override
    public void onInitializeClient() {
        OneSwapConfig.load();

        toggleKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.oneswap.toggle",
                GLFW.GLFW_KEY_P,
                KeyBinding.Category.create(Identifier.of(MOD_ID, "main"))
        ));

        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> SwapController.getInstance().reset());

        LOGGER.info("[OneSwap] 已加载");
    }

    private void onEndTick(MinecraftClient mc) {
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
        ReturnScheduler.tick(mc);
    }
}
