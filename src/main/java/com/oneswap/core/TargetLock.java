package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** 多选集合按会话保存，每刻只指定一个可见的主目标。标记本身不授予穿墙权限。 */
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

    private void cancel() {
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
        if (!accepts(mc, cfg) || !cfg.targetLock) return;
        INSTANCE.sample(Targeting.crosshairHits(mc, frames).ids());
    }

    public static void release(MinecraftClient mc) {
        if (INSTANCE.initial == null) return;
        var cfg = OneSwapConfig.get();
        if (!accepts(mc, cfg)) {
            INSTANCE.cancel();
            return;
        }
        var target = !INSTANCE.sweep && cfg.enemyMarks && INSTANCE.player != null
                ? mc.world.getEntity(INSTANCE.player) : null;
        EnemyMarks.press(mc, target instanceof PlayerEntity p ? p : null, INSTANCE.started);
        if (INSTANCE.finish()) EnemyMarks.reset();
    }

    static Set<UUID> current(MinecraftClient mc) {
        if (!OneSwapConfig.get().targetLock) INSTANCE.selected.clear();
        INSTANCE.selected.removeIf(id -> {
            var entity = mc.world.getEntity(id);
            return !TargetScan.eligible(mc, entity) || mc.player.isTeammate(entity);
        });
        return INSTANCE.selected();
    }

    static final Comparator<TargetScan.Candidate> ORDER = Comparator.comparingDouble(TargetScan.Candidate::angle)
            .thenComparing(a -> !a.hovered())
            .thenComparingDouble(TargetScan.Candidate::distance)
            .thenComparing(TargetScan.Candidate::id);

    static UUID primary(List<TargetScan.Candidate> candidates, Set<UUID> locks) {
        if (locks.isEmpty()) return null;
        return candidates.stream().filter(a -> a.visible() && a.enemy() && locks.contains(a.id()))
                .min(ORDER).map(TargetScan.Candidate::id).orElse(null);
    }

    public static void reset() {
        INSTANCE.clear();
    }
}
