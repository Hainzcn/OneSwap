package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.LivingEntity;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** 多选集合按会话保存。标记本身不授予穿墙权限。 */
public final class TargetLock {
    private static final TargetLock INSTANCE = new TargetLock();
    private final Set<UUID> selected = new HashSet<>();
    private Long emptyPress;
    private Set<UUID> initial;
    private boolean sweep;
    private boolean removeOnClick;
    private UUID player;
    private long started;

    void begin(Set<UUID> hits, long now, boolean marking) {
        initial = Set.copyOf(hits);
        started = now;
        sweep = false;
        removeOnClick = marking && !hits.isEmpty() && selected.containsAll(hits);
        if (marking) selected.addAll(hits);
    }

    void sample(Set<UUID> hits) {
        if (initial == null) return;
        if (!hits.equals(initial)) sweep = true;
        selected.addAll(hits);
    }

    boolean finish() {
        if (initial == null) return false;
        boolean blank = !sweep && initial.isEmpty();
        if (!sweep && removeOnClick) selected.removeAll(initial);
        initial = null;
        player = null;
        if (blank && emptyPress != null && started - emptyPress <= EnemyMarks.DOUBLE_CLICK) {
            clear();
            return true;
        }
        emptyPress = blank ? started : null;
        return false;
    }

    Set<UUID> selected() {
        return Set.copyOf(selected);
    }

    void cancel() {
        emptyPress = null;
        initial = null;
        player = null;
    }

    private void clear() {
        cancel();
        selected.clear();
    }

    private static boolean accepts(MinecraftClient mc, OneSwapConfig cfg) {
        return (cfg.targetLock || cfg.enemyMarks) && CombatScene.active(mc)
                && mc.mouse.isCursorLocked() && mc.isWindowFocused();
    }

    static void suspend() {
        var cfg = OneSwapConfig.get();
        if (cfg.hudActive() && cfg.targetLock) INSTANCE.cancel();
        else INSTANCE.clear();
        EnemyMarks.cancelPress();
    }

    public static void press(MinecraftClient mc, Set<UUID> frames) {
        var cfg = OneSwapConfig.get();
        if (!accepts(mc, cfg)) return;
        var hits = Targeting.crosshairHits(mc, frames);
        var nearest = hits.nearest();
        INSTANCE.player = cfg.enemyMarks && nearest instanceof PlayerEntity p
                && mc.player.squaredDistanceTo(p) <= 64 * 64 ? p.getUuid() : null;
        INSTANCE.begin(hits.ids(), System.nanoTime(), cfg.targetLock);
    }

    public static void drag(MinecraftClient mc, Set<UUID> frames) {
        if (INSTANCE.initial == null) return;
        var cfg = OneSwapConfig.get();
        if (!accepts(mc, cfg)) {
            suspend();
            return;
        }
        if (cfg.targetLock) INSTANCE.sample(Targeting.crosshairHits(mc, frames).ids());
    }

    public static void release(MinecraftClient mc) {
        if (INSTANCE.initial == null) return;
        var cfg = OneSwapConfig.get();
        if (!accepts(mc, cfg)) {
            suspend();
            return;
        }
        var target = !INSTANCE.sweep && cfg.enemyMarks && INSTANCE.player != null
                ? mc.world.getEntity(INSTANCE.player) : null;
        EnemyMarks.press(mc, target instanceof PlayerEntity p ? p : null, INSTANCE.started);
        if (INSTANCE.finish()) EnemyMarks.reset();
    }

    public static boolean contains(UUID id) {
        return OneSwapConfig.get().targetLock && INSTANCE.selected.contains(id);
    }

    static Set<UUID> current(MinecraftClient mc) {
        if (!OneSwapConfig.get().targetLock) INSTANCE.selected.clear();
        INSTANCE.selected.removeIf(id -> {
            var entity = mc.world.getEntity(id);
            return !(entity instanceof LivingEntity e) || !TargetScan.eligible(mc, e)
                    || mc.player.isTeammate(e) || !MarkerPolicy.allowed(mc, e, true);
        });
        return INSTANCE.selected();
    }

    public static void reset() {
        INSTANCE.clear();
    }
}
