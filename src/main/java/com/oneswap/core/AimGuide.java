package com.oneswap.core;

import com.oneswap.config.LandingMode;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

import java.util.UUID;
import java.util.function.Supplier;

/** 仅发布预测结果，不持有输入权限。V 的手动预览只在本次锁定和随后一颗珍珠内有效。 */
public final class AimGuide {
    public enum Kind { PEARL, CHARGE, COUNTDOWN, ARROW, WATER, WIND, SNOW }

    public record Marker(Kind kind, Vec3d direction, int ticks) {
    }

    public record Area(Box bounds, int ticks, double confidence) {
    }

    /** 主操作提示。来源标识只在同类提示之间比较，不保留世界或实体引用。 */
    public record Snapshot(Marker marker, Area area, ArrowAim shot, AimField heat, long source, boolean snap) {
        public boolean blendsFrom(Snapshot old) {
            if (old == null || snap) {
                return false;
            }
            if (shot != null) {
                return shot.blendsFrom(old.shot);
            }
            if (old.shot != null || old.source != source) {
                return false;
            }
            if (area != null && old.area != null
                    && area.bounds.getCenter().squaredDistanceTo(old.area.bounds.getCenter()) >= 4) {
                return false;
            }
            return marker.kind == old.marker.kind && marker.direction.dotProduct(old.marker.direction) > 0.995;
        }
    }

    private static CombatScene current;
    private static CombatScene previous;
    private static long session;
    private static final RangedIntent intent = new RangedIntent();
    private static HudBudget budget = new HudBudget();
    private static PlayerEntity pinned;
    private static int previewTicks;
    private static int delay;
    private static PearlTracker.Flight tracked;

    private AimGuide() {
    }

    static UUID focused() {
        return intent.focused();
    }

    public static CombatScene current() {
        return current;
    }

    public static CombatScene previous() {
        return previous;
    }

    static void preview(MinecraftClient mc) {
        if (mc.player == null || mc.world == null
                || mc.currentScreen != null || mc.player.isSpectator() || PearlTracker.current() != null) {
            return;
        }
        if (pinned != null) {
            clearPreview();
            return;
        }
        pinned = Targeting.acquire(mc, 60, 18);
        if (pinned == null) {
            Overlay.error(mc, "oneswap.pearl.noTarget");
            return;
        }
        previewTicks = 80;
    }

    public static void tick(MinecraftClient mc) {
        if (!CombatScene.active(mc)) {
            if (current != null || pinned != null) reset();
            if (!OneSwapConfig.get().hudActive()) {
                TargetLock.reset();
                AttackMemory.reset();
            }
            return;
        }
        long start = System.nanoTime();
        var cfg = OneSwapConfig.get();
        int tick = mc.player.age;
        TargetTrack.begin(tick);
        AttackMemory.INSTANCE.prune(tick);
        var locks = TargetLock.current(mc);
        RangedShot shot = cfg.arrowGuide ? RangedShot.equipped(mc.player) : null;
        var mode = AimAssist.mode(mc, cfg);
        var descent = new MaceWindow(mc, cfg);
        boolean freeSmash = AimAssist.freeSmash(mode, cfg);
        var candidates = TargetScan.collect(mc, cfg, current, intent.priority(mc), locks, budget.ordinary(),
                shot != null || mode != null && !freeSmash, freeSmash, descent);
        var pick = AimAssist.acquire(mc, mode, candidates, locks, current, cfg);
        var assist = pick == null ? null : new AimAssist.Focus(mode, pick.id(), pick.entity().getId());
        var bowTarget = mode == AimAssist.Mode.BOW && pick != null ? pick.entity() : null;
        if (bowTarget != null) TargetTrack.motion(mc, bowTarget);
        var mace = descent.evaluate(candidates, current);
        Snapshot pearl = null;
        if (cfg.pearlGuide && !PearlCatch.getInstance().active()) {
            pearl = pearlMarker(mc, cfg);
        } else {
            clearPreview();
        }
        var ranged = intent.update(mc, cfg, candidates, locks, shot, pearl == null, bowTarget, current, budget);
        Snapshot prompt = pearl != null ? pearl : ranged.prompt();
        if (prompt == null) prompt = landing(mc, cfg, mace.cue());
        previous = current;
        current = CombatScene.publish(mc, session, prompt, candidates, mace, ranged, locks, assist, budget.lines());
        budget.record(System.nanoTime() - start);
    }

    static Snapshot ranged(OneSwapConfig cfg, ArrowAim aim, Supplier<AimField> heat) {
        var marker = new Marker(Kind.ARROW, aim.solution().direction(), 0);
        return new Snapshot(marker, null, aim, cfg.showAimHeat() ? heat.get() : null, 0, false);
    }

    private static Snapshot landing(MinecraftClient mc, OneSwapConfig cfg, MaceWindow.Cue cue) {
        if (cfg.landingGuide && !cfg.autoLanding() && cue != MaceWindow.Cue.READY) {
            LandingMode mode = cfg.landingMode == LandingMode.OFF ? LandingMode.WATER_FIRST : cfg.landingMode;
            LandingAssist.Rescue rescue = LandingAssist.predict(mc, mode);
            if (rescue != null) {
                Kind kind = switch (rescue.tool()) {
                    case WATER -> Kind.WATER;
                    case WIND -> Kind.WIND;
                    case SNOW -> Kind.SNOW;
                };
                var feet = rescue.landing().feet();
                double x = Math.floor(feet.x), z = Math.floor(feet.z);
                Area area = cfg.combatForecast ? new Area(new Box(x, feet.y, z, x + 1, feet.y, z + 1),
                        rescue.landing().tick(), 1) : null;
                return new Snapshot(new Marker(kind, rescue.direction(), 0), area, null, null,
                        BlockPos.ofFloored(feet).asLong(), rescue.landing().tick() <= 1);
            }
        }
        return null;
    }

    private static Snapshot pearlMarker(MinecraftClient mc, OneSwapConfig cfg) {
        PearlTracker.Flight flight = PearlTracker.current();
        if (pinned != null && (cfg.cheatsActive() || !cfg.diagonalPearl || tracked != null && tracked != flight)) {
            clearPreview();
        }
        if (pinned != null) {
            tracked = flight;
            if (!Targeting.visible(mc, pinned, 70)) {
                if (flight == null) {
                    clearPreview();
                }
                return null;
            }
        }
        TargetTrack.Forecast forecast = pinned == null ? null : TargetTrack.get(mc, pinned);
        var target = forecast == null ? null : new PearlBallistics.Target(t -> forecast.feet()[t], cfg.diagonalHeight);
        if (flight == null) {
            if (pinned == null) {
                return null;
            }
            if (--previewTicks < 0) {
                clearPreview();
                return null;
            }
            PearlBallistics.Launch plan = PearlAim.plan(mc, target);
            if (plan == null) {
                clearPreview();
                Overlay.error(mc, "oneswap.pearl.noPath");
                return null;
            }
            delay = plan.delay();
            Area area = cfg.combatForecast ? interceptArea(plan.intercept(), delay, forecast) : null;
            return new Snapshot(new Marker(Kind.PEARL, plan.direction(), delay), area, null, null,
                    pinned.getId(), forecast.estimate().snap());
        }
        var window = pinned == null ? PearlBallistics.Window.manual() : PearlBallistics.Window.diagonal(delay - flight.elapsed());
        var charge = PearlAim.solve(mc, flight, target, window, true);
        if (charge == null) {
            return null;
        }
        Area area = null;
        AimField windField = null;
        if (cfg.combatForecast) {
            area = interceptArea(charge.intercept(), charge.waitTicks(), forecast);
            if (cfg.showAimHeat()) {
                windField = AimField.wind(charge,
                        (a, b) -> ProjectilePath.clear(mc, a, b, flight.entity()));
            }
        }
        Marker marker = new Marker(charge.waitTicks() == 0 ? Kind.CHARGE : Kind.COUNTDOWN,
                charge.intercept().direction(), charge.waitTicks());
        return new Snapshot(marker, area, null, windField, flight.entity().getId(),
                charge.waitTicks() == 0 || forecast != null && forecast.estimate().snap());
    }

    private static Area interceptArea(PearlBallistics.Intercept hit, int wait, TargetTrack.Forecast target) {
        int ticks = wait + hit.flightTicks();
        double radius = 0.3 + Math.min(2, target == null ? 0 : target.estimate().spread(ticks));
        return new Area(Box.of(hit.destination(), 2 * radius, 0, 2 * radius), ticks, hit.hits() / 27.0);
    }

    private static void clearPreview() {
        pinned = null;
        tracked = null;
        previewTicks = 0;
        delay = 0;
    }

    public static void reset() {
        clearPreview();
        session++;
        intent.reset();
        budget = new HudBudget();
        MaceWindow.reset();
        TargetTrack.clear();
        previous = current = null;
    }
}
