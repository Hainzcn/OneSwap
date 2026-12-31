package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ThreatAwareness.Charge;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 一刻内共享的只读显示状态。实体引用仅在采集和渲染时按 ID 与 UUID 共同解析。 */
public record CombatScene(long session, int tick, AimGuide.Snapshot prompt,
                          List<Mark> marks, Map<Integer, Mark> byId, ProjectilePath.Trace trace,
                          UUID visibleHit, Map<UUID, Guide> guides, Set<UUID> locks, AimAssist.Focus assist, boolean lines,
                          Map<UUID, ProjectileForecast.Prediction> projectiles, Map<UUID, IncomingAim> aims,
                          AirLanding landing, List<ThreatAwareness.Cue> threats, List<ThreatAwareness.Flight> flights,
                          List<ThreatAwareness.Impact> impacts) {
    public record Guide(Vec3d point, AimSolution solution, int rank) {}

    public enum Glyph { NONE, ALERT, CROSS, CUTOUT }

    public record Style(int baseRgb, int rgb, boolean solid, int size, Glyph glyph, Charge fill, int tip) {}

    /** 需要真实视线的提示共用同一份资格，穿墙时不保留任何交互信息。 */
    public record Details(boolean fullView, boolean hover, boolean recent, boolean primary,
                          Vec3d predicted, MaceWindow.Timing timing, boolean locked, AimAssist.Mode assist,
                          CombatVitals vitals) {
        static final Details HIDDEN = new Details(false, false, false, false, null, null, false, null, null);

        public Details {
            if (timing != null || assist != null) predicted = null;
        }
    }

    public record Mark(int id, UUID uuid, State state, boolean player, boolean visible, Details details, Style style) {
        public boolean red() { return state.red(); }

        public boolean shown(OneSwapConfig cfg) {
            return MarkerPolicy.displayed(cfg, state, visible);
        }

        public boolean matches(MinecraftClient mc, Entity e) {
            if (!TargetScan.renderable(mc, e) || !uuid.equals(e.getUuid())) return false;
            boolean opponent = red() || state.warned() || details.locked || details.assist != null
                    || details.vitals != null && details.vitals.lethal();
            return !opponent || !mc.player.isTeammate(e);
        }
    }

    static Mark compose(int id, UUID uuid, TargetScan.Kind kind, State state, boolean player, boolean visible,
                        Details details) {
        if (!visible) {
            state = new State(state.red(), state.bowTicks(), null);
            details = Details.HIDDEN;
        }
        int base = identity(kind, state.red(), details.locked);
        int rgb = !state.red() && state.warned() ? 0xFFD65A : base;
        boolean solid = state.red() || details.locked || state.aiming();
        var preparation = state.preparation();
        boolean alert = state.aiming() && (preparation == null || preparation.basis() == ThreatAwareness.Basis.UNKNOWN);
        Charge fill = alert ? null : preparation;
        Glyph glyph;
        if (alert) glyph = Glyph.ALERT;
        else if (details.vitals == null || !details.vitals.lethal()) glyph = Glyph.NONE;
        else glyph = fill != null && fill.to() == 1 ? Glyph.CUTOUT : Glyph.CROSS;

        boolean melee = details.timing != null || details.assist == AimAssist.Mode.SMASH;
        boolean enlarged = details.hover || details.recent || details.locked || details.assist != null
                || state.aiming() || glyph != Glyph.NONE;
        int tip = details.assist != null ? 0xFF60FF87 : details.locked ? 0xFF000000 | base : 0;
        var style = new Style(base, rgb, solid, melee ? 9 : enlarged ? 7 : 5, glyph, fill, tip);
        return new Mark(id, uuid, state, player, visible, details, style);
    }

    static CombatScene publish(MinecraftClient mc, long session, AimGuide.Snapshot prompt,
                               List<TargetScan.Candidate> candidates, Map<UUID, MaceWindow.Timing> windows,
                               RangedIntent.Result ranged, Set<UUID> locks, AimAssist.Focus assist, boolean lines,
                               ProjectileForecast.Observation observation, Map<UUID, CombatVitals> vitals,
                               AirLanding landing) {
        var shot = prompt == null ? null : prompt.shot();
        var trace = ranged.trace();
        var leads = ranged.guides();
        UUID hit = trace.hit() == null ? null : trace.hit().entity();
        var first = hit == null ? null : mc.world.getEntity(hit);
        UUID visibleHit = first instanceof net.minecraft.entity.LivingEntity living
                && TargetScan.renderable(mc, first) && MarkerPolicy.allowed(mc, living, locks.contains(hit))
                && Targeting.unobstructed(mc, first) ? hit : null;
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
            var mode = assist != null && assist.matches(e.getId(), a.id()) ? assist.mode() : null;
            var details = new Details(full, a.hovered(),
                    AttackMemory.INSTANCE.strength(a.id(), mc.player.age) > 0, primary, point, windows.get(a.id()),
                    locks.contains(a.id()), mode, vitals.get(a.id()));
            var mark = compose(e.getId(), a.id(), a.kind(), a.state(), player, a.visible(), details);
            list.add(mark);
            byId.put(e.getId(), mark);
        }
        var paths = new LinkedHashMap<UUID, ProjectileForecast.Prediction>();
        for (var projectile : observation.projectiles()) paths.put(projectile.uuid(), projectile);
        return new CombatScene(session, mc.player.age, prompt, List.copyOf(list),
                Map.copyOf(byId), trace, visibleHit, leads, locks, assist, lines,
                paths.isEmpty() ? Map.of() : Collections.unmodifiableMap(paths), observation.aims(), landing,
                ThreatAwareness.INSTANCE.snapshot(mc.player.age), ThreatAwareness.INSTANCE.flights(mc.player.age),
                ThreatAwareness.INSTANCE.impacts(mc.player.age));
    }

    static int identity(TargetScan.Kind kind, boolean red, boolean locked) {
        if (red) return 0xFF425A;
        if (locked) return kind == TargetScan.Kind.MONSTER ? 0xFF425A : 0xFFD65A;
        return switch (kind) {
            case NEUTRAL -> 0xFFD65A;
            case MONSTER -> 0xBB83FF;
            case FRIEND -> 0xFFFFFF;
        };
    }

    public List<Vec3d> path() {
        return trace.path();
    }

    public AimGuide.Snapshot visiblePrompt(MinecraftClient mc, OneSwapConfig cfg) {
        if (prompt == null || prompt.shot() == null) return prompt;
        var shot = prompt.shot();
        var target = byId.get(shot.entityId());
        return cfg.arrowGuide && target != null && target.visible && target.matches(mc, mc.world.getEntityById(shot.entityId()))
                ? prompt : null;
    }

    public ArrowAim priorTarget(CombatScene old) {
        var prior = old == null || old.prompt == null ? null : old.prompt.shot();
        return prompt != null && prompt.shot() != null && prompt.shot().tracksFrom(prior) ? prior : null;
    }

    public static boolean active(MinecraftClient mc) {
        return OneSwapConfig.get().hudActive() && !mc.options.hudHidden && !mc.isPaused() && mc.currentScreen == null
                && mc.world != null && mc.player != null && mc.player.isAlive() && !mc.player.isSpectator()
                && mc.getCameraEntity() == mc.player;
    }

    static int color(OneSwapConfig cfg, Mark mark, boolean hit, int vanilla) {
        if (hit && cfg.arrowGuide && (mark == null || mark.visible)) return 0xFF60FF87;
        return mark != null && mark.red() && mark.player && (mark.details.fullView || cfg.showHiddenEnemies())
                ? 0xFFFF425A : vanilla;
    }

    public static int outline(Entity e, int vanilla) {
        var scene = AimGuide.current();
        if (scene == null) return vanilla;
        Mark mark = scene.byId.get(e.getId());
        boolean hit = e.getUuid().equals(scene.visibleHit);
        if (!hit && (mark == null || !mark.red() || !mark.player)) return vanilla;
        var mc = MinecraftClient.getInstance();
        if (!active(mc) || !TargetScan.renderable(mc, e)) return vanilla;
        if (mark != null && (!mark.uuid.equals(e.getUuid()) || mc.player.isTeammate(e))) mark = null;
        return color(OneSwapConfig.get(), mark, hit, vanilla);
    }
}
