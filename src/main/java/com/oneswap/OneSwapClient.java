package com.oneswap;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.AimAssist;
import com.oneswap.core.AimGuide;
import com.oneswap.core.CombatScene;
import com.oneswap.core.AttackMemory;
import com.oneswap.core.DamageLedger;
import com.oneswap.core.ElytraSwapper;
import com.oneswap.core.EnemyMarks;
import com.oneswap.core.HotbarUse;
import com.oneswap.core.JumpInjection;
import com.oneswap.core.OffhandCoordinator;
import com.oneswap.core.Overlay;
import com.oneswap.core.PearlTracker;
import com.oneswap.core.ProjectileForecast;
import com.oneswap.core.ReturnScheduler;
import com.oneswap.core.SwapController;
import com.oneswap.core.TakeoffSequence;
import com.oneswap.core.TargetLock;
import com.oneswap.core.ThreatAwareness;
import com.oneswap.core.ThrowController;
import com.oneswap.gui.CombatHud;
import com.oneswap.gui.OneSwapConfigScreen;
import com.oneswap.gui.WorldOverlay;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class OneSwapClient implements ClientModInitializer {
    public static final String MOD_ID = "oneswap";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /** 未绑定时 {@code getBoundKeyTranslationKey()} 的取值，原版 {@code InputUtil.UNKNOWN_KEY}。 */
    private static final String UNBOUND_KEY = "key.keyboard.unknown";

    /**
     * 一次按键采样：按下边沿与松开边沿各只出现一 tick。
     *
     * <p>{@code wasPressed()} 是自减计数器，界面里积压的按下事件必须排空，否则关界面那一 tick
     * 会一次性补发。</p>
     */
    private static final class Press {
        private final KeyBinding binding;
        private boolean held;
        private boolean down;
        private boolean pressed;
        private boolean released;

        Press(KeyBinding binding) {
            this.binding = binding;
        }

        void poll() {
            boolean queued = false;
            while (binding.wasPressed()) {
                queued = true;
            }
            down = binding.isPressed();
            pressed = !held && (queued || down);
            released = held && !down;
            held = down;
        }

        boolean down() {
            return down;
        }

        boolean pressed() {
            return pressed;
        }

        boolean released() {
            return released;
        }
    }

    private ClientPlayerEntity player;
    private ClientWorld world;
    private static KeyBinding toggleKey;
    private static KeyBinding configKey;
    private static KeyBinding assistKey;
    private static KeyBinding takeoffKey;
    private static KeyBinding detachKey;
    private static Press takeoffPress;
    private static Press detachPress;
    private static Press windChargePress;
    private static Press pearlPress;
    private static Press pearlCatchPress;
    private static Press diagonalPress;
    private static Press totemPress;

    /**
     * 这个按键实例是不是已经被本模组接管，不再算「原版换手」。
     *
     * <p>判据不是「模组开着就吞」，而是撞键才吞：原版换手与 F / R 落在同一个物理键上时模组优先；
     * 玩家把起飞改绑到别的键，原版换手立刻恢复。</p>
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

        // 原版将同键的按下状态分发给所有绑定。使用物理边沿保留双击时间和点击时的目标。
        KeyBindingHelper.registerKeyBinding(new KeyBinding("key.oneswap.targetLock",
                InputUtil.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_MIDDLE, category) {
            @Override
            public void setPressed(boolean pressed) {
                if (pressed == isPressed()) return;
                super.setPressed(pressed);
                var mc = MinecraftClient.getInstance();
                if (pressed) TargetLock.press(mc, CombatHud.frameHits());
                else TargetLock.release(mc);
            }
        });
        assistKey = register("key.oneswap.aimAssist", GLFW.GLFW_KEY_LEFT_ALT, category);
        toggleKey = register("key.oneswap.toggle", GLFW.GLFW_KEY_P, category);
        configKey = register("key.oneswap.config", GLFW.GLFW_KEY_O, category);
        // F：点按穿鞘翅，长按起飞并接护航。原版「换副手」被整键接管，见 KeyBindingMixin
        takeoffKey = register("key.oneswap.takeoff", GLFW.GLFW_KEY_F, category);
        // R：只负责脱下（换回胸甲，没胸甲就脱进背包）
        detachKey = register("key.oneswap.elytra", GLFW.GLFW_KEY_R, category);
        // 风弹一键投掷。C 在原版里是空键位
        KeyBinding windChargeKey = register("key.oneswap.windCharge", GLFW.GLFW_KEY_C, category);
        // 末影珍珠一键投掷。X 在原版里同样是空键位
        KeyBinding pearlKey = register("key.oneswap.pearl", GLFW.GLFW_KEY_X, category);
        // 珍珠风弹：上抛珍珠接风弹。Z 在原版里同样是空键位
        KeyBinding pearlCatchKey = register("key.oneswap.pearlCatch", GLFW.GLFW_KEY_Z, category);

        takeoffPress = new Press(takeoffKey);
        detachPress = new Press(detachKey);
        windChargePress = new Press(windChargeKey);
        pearlPress = new Press(pearlKey);
        pearlCatchPress = new Press(pearlCatchKey);
        diagonalPress = new Press(register("key.oneswap.diagonal", GLFW.GLFW_KEY_V, category));
        totemPress = new Press(register("key.oneswap.totem", GLFW.GLFW_KEY_G, category));
        ClientEntityEvents.ENTITY_LOAD.register(PearlTracker::onLoad);
        ClientEntityEvents.ENTITY_LOAD.register(ProjectileForecast::onLoad);
        ClientEntityEvents.ENTITY_UNLOAD.register(ThreatAwareness::onUnload);

        WorldRenderEvents.END_MAIN.register(WorldOverlay::render);
        HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR,
                Identifier.of(MOD_ID, "combat"), (draw, tick) -> {
                    CombatHud.render(draw);
                    TargetLock.drag(MinecraftClient.getInstance(), CombatHud.frameHits());
                });
        ClientTickEvents.START_CLIENT_TICK.register(this::onStartTick);
        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        // 回切按毫秒计时，必须在帧级检查；tick 里那次 poll 只是兜底
        WorldRenderEvents.START_MAIN.register(ctx -> ReturnScheduler.poll(MinecraftClient.getInstance()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> resetSession());

        LOGGER.info("[OneSwap] Loaded");
    }

    public static boolean assistKeyDown() {
        return assistKey != null && assistKey.isPressed();
    }

    private static KeyBinding register(String translationKey, int code, KeyBinding.Category category) {
        return KeyBindingHelper.registerKeyBinding(new KeyBinding(translationKey, code, category));
    }

    private void resetSession() {
        player = null;
        world = null;
        SwapController.getInstance().reset();
        OffhandCoordinator.reset();
        ThrowController.reset();
        EnemyMarks.reset();
        TargetLock.reset();
        AttackMemory.reset();
        AimAssist.reset();
        AimGuide.reset();
        CombatHud.reset();
        TakeoffSequence.getInstance().reset();
        JumpInjection.clear();
        DamageLedger.reset();
        ThreatAwareness.reset();
    }

    private void syncSession(MinecraftClient mc) {
        if (player != mc.player || world != mc.world || player != null && !player.isAlive()) {
            resetSession();
            player = mc.player;
            world = mc.world;
        }
    }

    private void onStartTick(MinecraftClient mc) {
        syncSession(mc);
        pollToggleKeys(mc);
        takeoffPress.poll();
        detachPress.poll();
        windChargePress.poll();
        pearlPress.poll();
        pearlCatchPress.poll();
        diagonalPress.poll();
        totemPress.poll();
        HotbarUse.beginTick();
        PearlTracker.tick(mc);
        SwapController.getInstance().onStartTick(mc);
    }

    private void onEndTick(MinecraftClient mc) {
        syncSession(mc);
        SwapController.getInstance().onClientTick(mc);
        if (!CombatScene.active(mc)) CombatHud.suspend(mc);
        var observation = AimGuide.observe(mc);
        pollTakeoffKey(mc);
        pollDetachKey(mc);
        ThrowController.tick(mc, windChargePress.pressed(), pearlPress.pressed(),
                diagonalPress.pressed(), pearlCatchPress.pressed());
        ReturnScheduler.poll(mc);
        DamageLedger.onClientTick(mc);
        var offhandUse = OffhandCoordinator.tick(mc, totemPress.pressed(), observation.projectiles());
        var window = AimGuide.tick(mc, observation);
        AimAssist.tick(mc, window, detachPress.pressed() || takeoffPress.pressed() || takeoffPress.released());
        if (offhandUse != null) offhandUse.run();
    }

    private void pollToggleKeys(MinecraftClient mc) {
        while (toggleKey.wasPressed()) {
            OneSwapConfig cfg = OneSwapConfig.get();
            cfg.enabled = !cfg.enabled;
            cfg.save();
            if (cfg.cheatsActive()) {
                Overlay.show(mc, Text.translatable("oneswap.mode.cheats").formatted(Formatting.GOLD));
            } else {
                Overlay.show(mc, Text.translatable(cfg.enabled ? "oneswap.toggle.on" : "oneswap.toggle.off")
                        .formatted(cfg.enabled ? Formatting.GREEN : Formatting.RED));
            }
        }
        while (configKey.wasPressed()) {
            mc.setScreen(new OneSwapConfigScreen(mc.currentScreen));
        }
    }

    /** 先推进起飞流程，再分派这一 tick 的按下/松开边沿：起点是硬门槛，收尾才是点按与长按的差别。 */
    private static void pollTakeoffKey(MinecraftClient mc) {
        TakeoffSequence takeoff = TakeoffSequence.getInstance();
        takeoff.onClientTick(mc, takeoffPress.down());
        if (takeoffPress.pressed()) {
            takeoff.onPress(mc);
        } else if (takeoffPress.released()) {
            takeoff.onRelease(mc);
        }
    }

    private static void pollDetachKey(MinecraftClient mc) {
        if (!detachPress.pressed()) {
            return;
        }
        ElytraSwapper.Result result = ElytraSwapper.unequip(mc);
        if (result == ElytraSwapper.Result.NO_SPACE) {
            Overlay.error(mc, "oneswap.elytra.noSpace");
        }
    }
}
