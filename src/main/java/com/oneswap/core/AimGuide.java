package com.oneswap.core;

import com.oneswap.OneSwapClient;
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

    public record Interception(UUID pearl, int age, Vec3d point, double tolerance) {
        boolean follows(Interception old) {
            return old != null && old.pearl.equals(pearl) && Math.abs(age - old.age) <= 1
                    && point.squaredDistanceTo(old.point) < 4;
        }
    }

    public record Marker(Kind kind, Vec3d direction, Interception intercept) {
        public Marker(Kind kind, Vec3d direction) {
            this(kind, direction, null);
        }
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
            if (marker.direction.dotProduct(old.marker.direction) <= 0.995) return false;
            if (marker.intercept != null) return marker.intercept.follows(old.marker.intercept);
            return old.marker.intercept == null && marker.kind == old.marker.kind;
        }
    }

    private static CombatScene current;
    private static CombatScene previous;
    private static long session;
    private static final RangedIntent intent = new RangedIntent();
    private static HudBudget budget = new HudBudget();
    private static long observationNanos;
    private static PlayerEntity pinned;
    private static int previewTicks;
    private static int delay;
    private static PearlTracker.Flight tracked;

    private AimGuide() {
    }

    public static ProjectileForecast.Observation observe(MinecraftClient mc) {
        long start = System.nanoTime();
        if (suspended(mc)) return ProjectileForecast.Observation.EMPTY;
        if (mc.player != null) TargetTrack.begin(mc.player.age);
        ThreatAwareness.begin(mc);
        var paths = ProjectileForecast.observe(mc, budget.fullPaths());
        observationNanos = System.nanoTime() - start;
        return paths;
    }

    public static void recordWorld(long nanos) {
        budget.world(nanos);
    }

    public static void recordFrame(long nanos) {
        budget.frame(nanos);
    }

    static UUID focused() {
        return intent.focused();
    }

    public static CombatScene current() {
        return current;
    }

    public static CombatScene previous() {
        return previous != null && current != null && previous.session() == current.session()
                && previous.tick() + 1 == current.tick() ? previous : null;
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

    private static boolean suspended(MinecraftClient mc) {
        return mc.isPaused() && !mc.options.hudHidden && OneSwapConfig.get().hudActive();
    }

    public static DiveForecast.Window tick(MinecraftClient mc, ProjectileForecast.Observation observation) {
        if (suspended(mc)) return null;
        if (!CombatScene.active(mc)) {
            if (current != null || pinned != null) reset();
            TargetLock.suspend();
            if (!OneSwapConfig.get().hudActive()) AttackMemory.reset();
            return null;
        }
        long start = System.nanoTime();
        var cfg = OneSwapConfig.get();
        int tick = mc.player.age;
        AttackMemory.INSTANCE.prune(tick);
        var locks = TargetLock.current(mc);
        var mode = AimAssist.mode(mc, cfg);
        RangedShot shot = cfg.arrowGuide || cfg.targetHealth
                ? RangedShot.equipped(mc.player) : null;
        var descent = new MaceWindow(mc, cfg, mode == AimAssist.Mode.SMASH
                && cfg.canAssistDetach(OneSwapClient.assistKeyDown()));
        boolean freeSmash = AimAssist.freeSmash(mode, cfg);
        var candidates = TargetScan.collect(mc, cfg, current, intent.priority(mc), locks, budget.ordinary(),
                shot != null || mode != null && !freeSmash, freeSmash, descent);
        var pick = AimAssist.acquire(mc, mode, candidates, locks, current, cfg);
        var assist = pick == null ? null : new AimAssist.Focus(mode, pick.id(), pick.entity().getId());
        var bowTarget = mode == AimAssist.Mode.BOW && pick != null ? pick.entity() : null;
        var mace = descent.evaluate(candidates, current, assist);
        Snapshot pearl = null;
        if (cfg.pearlGuide && !PearlCatch.getInstance().active()) {
            pearl = pearlMarker(mc, cfg);
        } else {
            clearPreview();
        }
        var ranged = intent.update(mc, cfg, candidates, locks, shot,
                pearl == null, bowTarget, current, budget);
        Snapshot prompt = pearl != null ? pearl : ranged.prompt();
        if (prompt == null && !mace.ready()) prompt = landing(mc, cfg);
        var vitals = CombatVitals.sample(mc, cfg, candidates, assist, prompt, shot, ranged.trace());
        previous = current;
        current = CombatScene.publish(mc, session, prompt, candidates, mace.windows(), ranged, locks, assist,
                budget.lines(), observation, vitals, AirLanding.predict(mc, cfg, current));
        budget.record(observationNanos + System.nanoTime() - start);
        return mace.assisted();
    }

    static Snapshot ranged(OneSwapConfig cfg, ArrowAim aim, Supplier<AimField> heat) {
        var marker = new Marker(Kind.ARROW, aim.solution().direction());
        return new Snapshot(marker, null, aim, cfg.showAimHeat() ? heat.get() : null, 0, false);
    }

    private static Snapshot landing(MinecraftClient mc, OneSwapConfig cfg) {
        if (cfg.landingGuide && !cfg.autoLanding()) {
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
                return new Snapshot(new Marker(kind, rescue.direction()), area, null, null,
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
        var target = forecast == null ? null : new PearlBallistics.Target(forecast.feet(), cfg.diagonalHeight);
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
            return new Snapshot(new Marker(Kind.PEARL, plan.direction()), area, null, null,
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
        var hit = charge.intercept();
        var intercept = new Interception(flight.entity().getUuid(), hit.state().age(), hit.destination(), charge.tolerance());
        Marker marker = new Marker(charge.waitTicks() == 0 ? Kind.CHARGE : Kind.COUNTDOWN,
                hit.direction(), intercept);
        return new Snapshot(marker, area, null, windField, flight.entity().getId(), false);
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
        ShotHistory.INSTANCE.clear();
        budget = new HudBudget();
        MaceWindow.reset();
        PlayerPath.clear();
        TargetTrack.clear();
        previous = current = null;
    }
}
