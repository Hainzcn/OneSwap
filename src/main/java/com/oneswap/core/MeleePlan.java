package com.oneswap.core;

import com.oneswap.config.OneSwapConfig;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.player.PlayerInventory;

/** 一次 doAttack 内的武器决策。只有原版实际调用 attackEntity 时才执行换槽。 */
public record MeleePlan(Action action, Entity target, int origin, WeaponKind source, int slot, int followUp) {
    public enum Action { VANILLA, CONSUMED, AXE, MACE }

    public static final MeleePlan VANILLA = new MeleePlan(Action.VANILLA, null, -1, WeaponKind.OTHER, -1, -1);
    public static final MeleePlan CONSUMED = new MeleePlan(Action.CONSUMED, null, -1, WeaponKind.OTHER, -1, -1);

    /** null 表示没有近战决策，仍可交给长矛名单。 */
    static MeleePlan choose(ClientPlayerEntity player, Entity target, OneSwapConfig cfg) {
        WeaponKind source = WeaponScanner.kindOf(player.getMainHandStack());
        PlayerInventory inventory = player.getInventory();
        int origin = inventory.getSelectedSlot();
        if (cfg.shieldSlam && target instanceof LivingEntity living && living.isBlocking()
                && (source.isSwordOrAxe() || source == WeaponKind.MACE)) {
            int axe = source == WeaponKind.AXE ? origin : WeaponScanner.findAxe(inventory, origin);
            if (axe < 0) {
                return VANILLA;
            }
            int mace = -1;
            if (cfg.autoSlam() && MaceEvaluator.canSmash(player, cfg)) {
                mace = source == WeaponKind.MACE ? origin : WeaponScanner.findMace(inventory, origin);
            }
            return new MeleePlan(Action.AXE, target, origin, source, axe, mace);
        }
        if (!allowsMace(source, cfg)) {
            return null;
        }
        int slot = MaceEvaluator.findSlot(player, inventory, cfg, target);
        return slot < 0 ? null : new MeleePlan(Action.MACE, target, origin, source, slot, -1);
    }

    boolean returnsToSource(OneSwapConfig cfg) {
        return action == Action.AXE || (source == WeaponKind.SWORD ? cfg.maceToSword : cfg.maceToAxe);
    }

    static boolean allowsMace(WeaponKind source, OneSwapConfig cfg) {
        return cfg.maceSwap && (source == WeaponKind.SWORD && cfg.swordToMace
                || source == WeaponKind.AXE && cfg.axeToMace);
    }
}
