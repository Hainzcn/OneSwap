package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 一刻内共享的只读显示状态。实体引用仅在采集和渲染时按 ID 与 UUID 共同解析。 */
public record CombatScene(long session, int tick, AimGuide.Snapshot prompt, MaceWindow.Cue cue,
                          List<Mark> marks, Map<Integer, Mark> byId, ProjectilePath.Trace trace,
                          UUID visibleHit, Map<UUID, Guide> guides, Set<UUID> locks, AimAssist.Focus assist, boolean lines) {
    public record Guide(Vec3d point, AimSolution solution, int rank) {}

    public record Mark(int id, UUID uuid, int rgb, boolean red, boolean player, boolean visible,
                       boolean fullView, boolean hover, boolean recent, boolean primary, Vec3d predicted,
                       MaceWindow.Timing timing) {
        public boolean shown(OneSwapConfig cfg) {
            return visible || red && cfg.showHiddenEnemies();
        }

        public boolean matches(MinecraftClient mc, Entity e) {
            return TargetScan.renderable(mc, e) && uuid.equals(e.getUuid()) && (!red || !mc.player.isTeammate(e));
        }

        int priority(Set<UUID> locks) {
            if (timing != null && timing.actual()) return 0;
            if (visible && locks.contains(uuid)) return 1;
            if (timing != null && Double.isFinite(timing.enter())) return 2;
            if (primary) return 3;
            if (hover) return 4;
            return red ? 5 : 6;
        }
    }

    static CombatScene publish(MinecraftClient mc, long session, AimGuide.Snapshot prompt,
                               List<TargetScan.Candidate> candidates, MaceWindow.Result mace,
                               RangedIntent.Result ranged, Set<UUID> locks, AimAssist.Focus assist, boolean lines) {
        var shot = prompt == null ? null : prompt.shot();
        var trace = ranged.trace();
        var leads = ranged.guides();
        UUID hit = trace.hit() == null ? null : trace.hit().entity();
        var first = hit == null ? null : mc.world.getEntity(hit);
        UUID visibleHit = TargetScan.renderable(mc, first) && Targeting.unobstructed(mc, first) ? hit : null;
        var list = new ArrayList<Mark>();
        var byId = new HashMap<Integer, Mark>();
        for (var a : candidates) {
            var e = a.entity();
            boolean player = e instanceof PlayerEntity;
            boolean primary = shot != null && a.id().equals(shot.target());
            boolean full = a.visible() && player && a.red() && !OneSwapConfig.get().showHiddenEnemies()
                    && (e == first ? visibleHit != null : Targeting.unobstructed(mc, e));
            Guide guide = leads.get(a.id());
            Vec3d point = primary && !shot.targetPath().isEmpty() ? shot.impact() : guide == null ? null : guide.point();
            boolean locked = a.visible() && locks.contains(a.id());
            int rgb = a.red() || locked && a.kind() == TargetScan.Kind.MONSTER ? 0xFF425A
                    : locked ? 0xFFD65A : switch (a.kind()) {
                case NEUTRAL -> 0xFFD65A;
                case MONSTER -> 0xBB83FF;
                case FRIEND -> 0xFFFFFF;
            };
            var mark = new Mark(e.getId(), a.id(), rgb, a.red(), player, a.visible(), full, a.hovered(),
                    a.visible() && AttackMemory.INSTANCE.strength(a.id(), mc.player.age) > 0,
                    primary, point, mace.windows().get(a.id()));
            list.add(mark);
            byId.put(e.getId(), mark);
        }
        list.sort(Comparator.comparingInt((Mark a) -> assist != null && assist.target().equals(a.uuid)
                        ? -1 : a.priority(locks))
                .thenComparingDouble(a -> a.timing == null ? Double.POSITIVE_INFINITY : a.timing.enter())
                .thenComparingInt(a -> a.red ? 0 : 1));
        return new CombatScene(session, mc.player.age, prompt, mace.cue(), List.copyOf(list),
                Map.copyOf(byId), trace, visibleHit, leads, locks, assist, lines);
    }

    public List<Vec3d> path() {
        return trace.path();
    }

    public static boolean active(MinecraftClient mc) {
        return OneSwapConfig.get().hudActive() && !mc.options.hudHidden && mc.currentScreen == null
                && mc.world != null && mc.player != null && mc.player.isAlive() && !mc.player.isSpectator()
                && mc.getCameraEntity() == mc.player;
    }

    static int color(OneSwapConfig cfg, Mark mark, boolean hit, int vanilla) {
        if (hit && cfg.arrowGuide) return 0xFF60FF87;
        return mark != null && mark.red && mark.player && (mark.fullView || cfg.showHiddenEnemies())
                ? 0xFFFF425A : vanilla;
    }

    public static int outline(Entity e, int vanilla) {
        var scene = AimGuide.current();
        if (scene == null) return vanilla;
        Mark mark = scene.byId.get(e.getId());
        boolean hit = e.getUuid().equals(scene.visibleHit);
        if (!hit && (mark == null || !mark.red || !mark.player)) return vanilla;
        var mc = MinecraftClient.getInstance();
        if (!active(mc) || !TargetScan.renderable(mc, e)) return vanilla;
        if (mark != null && (!mark.uuid.equals(e.getUuid()) || mc.player.isTeammate(e))) mark = null;
        return color(OneSwapConfig.get(), mark, hit, vanilla);
    }
}
