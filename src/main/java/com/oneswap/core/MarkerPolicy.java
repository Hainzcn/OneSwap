package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import com.oneswap.core.ThreatAwareness.State;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.Tameable;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.registry.Registries;

/** 限制标注与辅助资格。伤害归因、投珠选人和物理碰撞不读取本策略。 */
final class MarkerPolicy {
    private MarkerPolicy() {}

    record Relation(boolean teammate, boolean ownPet, boolean passive, State state, boolean manual) {
        boolean red() { return state.red(); }

        boolean shown(OneSwapConfig cfg, LivingEntity entity, boolean explicit) {
            return shown(cfg, Registries.ENTITY_TYPE.getId(entity.getType()).toString(), explicit);
        }

        boolean shown(OneSwapConfig cfg, String type, boolean explicit) {
            if (teammate && cfg.hideTeammates) return false;
            if (cfg.markerOnly ? !cfg.markerWhitelist.contains(type) : cfg.markerBlacklist.contains(type)) return false;
            return explicit || red() || !(cfg.ignorePets && ownPet || cfg.ignorePassive && passive);
        }
    }

    static Relation relation(MinecraftClient mc, LivingEntity e, OneSwapConfig cfg) {
        boolean team = mc.player.isTeammate(e);
        boolean manual = !team && e instanceof PlayerEntity p && EnemyMarks.preferred(p);
        boolean ownPet = cfg.ignorePets && e instanceof Tameable pet && pet.getOwner() == mc.player;
        boolean passive = cfg.ignorePassive && !(e instanceof PlayerEntity) && TargetScan.classify(e) == TargetScan.Kind.FRIEND;
        boolean red = !team && (e instanceof PlayerEntity ? manual || cfg.hostilePlayerTracking
                && DamageLedger.INSTANCE.hostile(e.getUuid()) : DamageLedger.INSTANCE.attackedBy(e.getUuid()));
        State threat = team || !cfg.threatAwareness ? State.NONE
                : ThreatAwareness.INSTANCE.state(e.getUuid(), e.getId(), mc.player.age);
        return new Relation(team, ownPet, passive, threat.withRed(red), manual);
    }

    static boolean displayed(OneSwapConfig cfg, State state, boolean visible) {
        return cfg.hudActive() && (visible || state.red() && cfg.showHiddenEnemies()
                || state.bowTicks() > 0 && cfg.threatAwareness);
    }

    static boolean allowed(MinecraftClient mc, LivingEntity e, boolean explicit) {
        var cfg = OneSwapConfig.get();
        return relation(mc, e, cfg).shown(cfg, e, explicit);
    }
}
