package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerEntity;

import java.util.UUID;

/** 锁定只指定远程焦点。遮挡时保留身份，不提供轮廓、仇恨或穿墙权限。 */
public final class TargetLock {
    private static final TargetLock INSTANCE = new TargetLock();
    private UUID selected;

    void click(UUID target, EnemyMarks.Change mark) {
        if (mark == EnemyMarks.Change.NONE) {
            selected = target == null || target.equals(selected) ? null : target;
        }
    }

    UUID selected() { return selected; }

    public static void press(MinecraftClient mc) {
        var cfg = OneSwapConfig.get();
        if (!CombatScene.active(mc) || !mc.mouse.isCursorLocked()) return;
        var hit = Targeting.lookAt(mc, 96);
        var target = hit instanceof LivingEntity e && TargetScan.renderable(mc, e) && Targeting.visible(mc, e, 96)
                ? e : null;
        var mark = EnemyMarks.press(mc, cfg.enemyMarks && target instanceof PlayerEntity p
                && mc.player.squaredDistanceTo(p) <= 64 * 64 ? p : null);
        if (cfg.targetLock) INSTANCE.click(target == null ? null : target.getUuid(), mark);
    }

    static UUID current(MinecraftClient mc) {
        UUID id = INSTANCE.selected;
        if (id != null) {
            var entity = mc.world.getEntity(id);
            if (!OneSwapConfig.get().targetLock || !TargetScan.eligible(mc, entity) || mc.player.isTeammate(entity)) {
                reset();
            }
        }
        return INSTANCE.selected;
    }

    public static void reset() {
        INSTANCE.selected = null;
    }
}
