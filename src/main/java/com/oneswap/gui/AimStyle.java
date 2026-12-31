package com.oneswap.gui;

import com.oneswap.core.AimGuide;
import com.oneswap.core.AimSolution;
import com.oneswap.core.ProjectileForecast;
import com.oneswap.core.CombatScene;

import java.util.UUID;

/** 主次身份决定不透明度，命中把握只改变色相。按实体匹配前后帧，换主目标时保留各自的颜色。 */
final class AimStyle {
    static final int PREPARING = 0xFF7043;

    private AimStyle() {}

    static int color(AimGuide.Snapshot prompt, CombatScene old, float progress) {
        var shot = prompt.shot();
        return switch (prompt.marker().kind()) {
            case PEARL -> 0xFFD6ACFF;
            case COUNTDOWN -> 0xFFFFD478;
            case ARROW -> color(shot.target(), shot.solution(), true, old, progress);
            case CHARGE, WATER -> 0xFF85D5FF;
            case WIND -> 0xFF65E4CF;
            case SNOW -> 0xFFFFFFFF;
        };
    }

    static int area(AimGuide.Area area, int color) {
        return (int) (95 + 150 * area.confidence()) << 24 | color & 0xFFFFFF;
    }

    static int danger(ProjectileForecast.Risk risk) {
        return risk == ProjectileForecast.Risk.BLAST ? 0xEFFFBE48 : 0xEFFF4250;
    }

    static int color(UUID id, AimSolution aim, boolean primary, CombatScene old, float progress) {
        var last = old == null || old.prompt() == null ? null : old.prompt().shot();
        boolean wasPrimary = last != null && id.equals(last.target());
        var guide = old == null ? null : old.guides().get(id);
        var before = wasPrimary ? last.solution() : guide == null ? null : guide.solution();
        double weight = primary ? 1 : 0;
        double chance = aim.confidence();
        if (before != null) {
            double t = Math.clamp(progress, 0, 1);
            weight = (wasPrimary ? 1 - t : 0) + weight * t;
            chance = before.confidence() * (1 - t) + chance * t;
        }
        return tint(chance, weight);
    }

    static int tint(double confidence, double primaryWeight) {
        int alpha = (int) Math.round(89 + 166 * primaryWeight);
        int hue = (int) Math.round(72 * (2 * confidence - 1));
        int red = 116 + Math.max(0, -hue);
        int blue = 116 + Math.max(0, hue);
        return alpha << 24 | red << 16 | 247 << 8 | blue;
    }
}
