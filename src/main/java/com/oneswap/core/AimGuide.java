package com.oneswap.core;

import com.oneswap.config.LandingMode;
import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;

/** 仅发布预测结果，不持有输入权限。V 的手动预览只在本次锁定和随后一颗珍珠内有效。 */
public final class AimGuide {
    public enum Kind { PEARL, CHARGE, COUNTDOWN, ARROW, WATER, WIND, SNOW }

    public record Marker(Kind kind, Vec3d direction, int ticks) {
    }

    public record Area(Box bounds, int ticks, double confidence) {
    }

    private static Area area;
    private static AimField windField;
    private static Marker marker;
    private static ArrowAim ranged;
    private static ArrowAim previous;
    private static PlayerEntity pinned;
    private static int previewTicks;
    private static int delay;
    private static PearlTracker.Flight tracked;

    private AimGuide() {
    }

    public static AimField windField() {
        return windField;
    }

    public static Area area() {
        return area;
    }

    public static Marker current(float progress) {
        if (ranged == null || ranged.field() == null) {
            return marker;
        }
        Vec3d aim = ranged.field().recommendation();
        if (previous != null) {
            aim = previous.field().recommendation().lerp(aim, progress).normalize();
        }
        return new Marker(Kind.ARROW, aim, 0);
    }

    public static ArrowAim ranged() {
        return ranged;
    }

    public static ArrowAim previous() {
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
        windField = null;
        area = null;
        marker = null;
        if (!cfg.pearlGuide || PearlCatch.getInstance().active()) {
            clearPreview();
        } else {
            marker = pearlMarker(mc, cfg);
        }
        ArrowAim next = marker == null && cfg.arrowGuide ? ArrowAim.predict(mc, cfg) : null;
        previous = next != null && next.blendsFrom(ranged) ? ranged : null;
        ranged = next;
        if (ranged != null && ranged.field() != null) {
            return;
        }
        if (marker == null && cfg.landingGuide && !cfg.autoLanding() && MaceWindow.current() != MaceWindow.Cue.READY) {
            LandingMode mode = cfg.landingMode == LandingMode.OFF ? LandingMode.WATER_FIRST : cfg.landingMode;
            LandingAssist.Rescue rescue = LandingAssist.predict(mc, mode);
            if (rescue != null) {
                Kind kind = switch (rescue.tool()) {
                    case WATER -> Kind.WATER;
                    case WIND -> Kind.WIND;
                    case SNOW -> Kind.SNOW;
                };
                ranged = null;
                marker = new Marker(kind, rescue.direction(), 0);
                if (cfg.combatForecast) {
                    var feet = rescue.landing().feet();
                    double x = Math.floor(feet.x), z = Math.floor(feet.z);
                    area = new Area(new Box(x, feet.y, z, x + 1, feet.y, z + 1), rescue.landing().tick(), 1);
                }
            }
        }
    }

    private static Marker pearlMarker(MinecraftClient mc, OneSwapConfig cfg) {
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
            if (cfg.combatForecast) {
                area = interceptArea(plan.intercept(), delay, forecast);
            }
            return new Marker(Kind.PEARL, plan.direction(), delay);
        }
        var window = pinned == null ? PearlBallistics.Window.manual() : PearlBallistics.Window.diagonal(delay - flight.elapsed());
        var charge = PearlAim.solve(mc, flight, target, window, true);
        if (charge == null) {
            return null;
        }
        if (cfg.combatForecast) {
            area = interceptArea(charge.intercept(), charge.waitTicks(), forecast);
            if (cfg.aimHeat && cfg.heatOpacity > 0) {
                windField = AimField.wind(charge,
                        (a, b) -> ProjectilePath.clear(mc, a, b, flight.entity()));
            }
        }
        return new Marker(charge.waitTicks() == 0 ? Kind.CHARGE : Kind.COUNTDOWN,
                charge.intercept().direction(), charge.waitTicks());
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
        previous = ranged = null;
        windField = null;
        area = null;
        marker = null;
    }
}
