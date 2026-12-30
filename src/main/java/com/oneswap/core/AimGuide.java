package com.oneswap.core;

import com.oneswap.config.LandingMode;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** 仅发布预测结果，不持有输入权限。V 的手动预览只在本次锁定和随后一颗珍珠内有效。 */
public final class AimGuide {
    public enum Kind { PEARL, CHARGE, COUNTDOWN, ARROW, WATER, WIND, SNOW }

    public record Marker(Kind kind, Vec3d direction, int ticks) {
    }

    public record Area(Box bounds, int ticks, double confidence) {
    }

    /** 一刻的完整显示结果。来源标识只在同类提示之间比较，不保留世界或实体引用。 */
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
            if (marker == null || old.marker == null) {
                return marker == null && old.marker == null && area != null && old.area != null;
            }
            return marker.kind == old.marker.kind && marker.direction.dotProduct(old.marker.direction) > 0.995
                    && (heat == null || heat.compatible(old.heat));
        }
    }

    private static Snapshot current;
    private static Snapshot previous;
    private static PlayerEntity pinned;
    private static int previewTicks;
    private static int delay;
    private static PearlTracker.Flight tracked;

    private AimGuide() {
    }

    public static Snapshot current() {
        return current;
    }

    public static Snapshot previous() {
        return previous;
    }

    static void preview(MinecraftClient mc) {
        if (mc.player == null || mc.world == null
                || mc.currentScreen != null || mc.player.isSpectator() || PearlTracker.current() != null) {
            return;
        }
        if (pinned != null) {
            reset();
            return;
        }
        pinned = Targeting.acquire(mc, 60, 18);
        if (pinned == null) {
            Overlay.error(mc, "oneswap.pearl.noTarget");
            return;
        }
        previewTicks = 80;
    }

    public static void beginTick(MinecraftClient mc) {
        if (mc.player != null) {
            TargetTrack.begin(mc.player.age);
        }
    }

    public static void tick(MinecraftClient mc) {
        OneSwapConfig cfg = OneSwapConfig.get();
        if (!cfg.hudActive() || mc.player == null || mc.world == null || mc.currentScreen != null
                || mc.player.isSpectator() || !mc.player.isAlive()) {
            reset();
            return;
        }
        Snapshot next = predict(mc, cfg);
        previous = next != null && next.blendsFrom(current) ? current : null;
        current = next;
    }

    private static Snapshot predict(MinecraftClient mc, OneSwapConfig cfg) {
        if (!cfg.pearlGuide || PearlCatch.getInstance().active()) {
            clearPreview();
        } else {
            Snapshot pearl = pearlMarker(mc, cfg);
            if (pearl != null) {
                return pearl;
            }
        }
        ArrowAim shot = cfg.arrowGuide ? ArrowAim.predict(mc, cfg) : null;
        if (shot != null && shot.field() != null) {
            Marker marker = new Marker(Kind.ARROW, shot.field().recommendation(), 0);
            return new Snapshot(marker, null, shot, shot.field(), shot.targetId(), false);
        }
        if (cfg.landingGuide && !cfg.autoLanding() && MaceWindow.current() != MaceWindow.Cue.READY) {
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
        return shot == null ? MaceWindow.forecast() : new Snapshot(null, null, shot, null, shot.targetId(), false);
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
            if (cfg.aimHeat && cfg.heatOpacity > 0) {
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
        double radius = 0.3 + Math.min(2, target == null ? 0 : target.spread(ticks));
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
        TargetTrack.clear();
        previous = current = null;
    }
}
