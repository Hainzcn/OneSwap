package com.oneswap.core;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ChargedProjectilesComponent;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ArrowItem;
import net.minecraft.item.BowItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Vec3d;

/** 仅计算弓、弩的中心箭和非激流三叉戟。预计松弦时保留当前输入趋势。 */
record RangedShot(Weapon weapon, int ticks, int power, Vec3d origin, Vec3d carry) {
    enum Weapon { BOW, CROSSBOW, TRIDENT }

    record Held(Weapon weapon, Hand hand, int ticks) {
        RangedShot shot(PlayerEntity player) {
            int power = weapon == Weapon.BOW && player instanceof ClientPlayerEntity
                    ? WeaponScanner.level(player.getStackInHand(hand), Enchantments.POWER) : 0;
            return new RangedShot(weapon, ticks, power, player.getEyePos().add(0, -0.1, 0), Targeting.carry(player));
        }

        boolean continues(Held old) {
            return old != null && weapon == old.weapon && hand == old.hand && ticks >= old.ticks && ticks <= old.ticks + 1;
        }
    }

    static RangedShot equipped(ClientPlayerEntity player) {
        var held = held(player);
        return held == null ? null : held.shot(player);
    }

    // 远端只同步使用状态和手持物，无法从本地背包判断其弹药或冷却。
    static Held held(PlayerEntity player) {
        if (player.isUsingItem()) {
            Hand hand = player.getActiveHand();
            ItemStack stack = player.getActiveItem();
            if (stack.isEmpty() || !player.getStackInHand(hand).isOf(stack.getItem())) return null;
            int ticks = player.getItemUseTime();
            if (stack.isOf(Items.BOW)) {
                if (player instanceof ClientPlayerEntity && player.getProjectileType(stack).isEmpty()) return null;
                return new Held(Weapon.BOW, hand, ticks);
            }
            if (stack.isOf(Items.TRIDENT) && EnchantmentHelper.getTridentSpinAttackStrength(stack, player) == 0) {
                return new Held(Weapon.TRIDENT, hand, ticks);
            }
            return null;
        }
        Hand hand = player.getMainHandStack().isOf(Items.CROSSBOW) ? Hand.MAIN_HAND : Hand.OFF_HAND;
        var stack = player.getStackInHand(hand);
        if (!loadedArrow(stack) || player instanceof ClientPlayerEntity && player.getItemCooldownManager().isCoolingDown(stack)) {
            return null;
        }
        return new Held(Weapon.CROSSBOW, hand, 0);
    }

    static boolean loadedArrow(ItemStack stack) {
        if (!stack.isOf(Items.CROSSBOW)) return false;
        var ammo = stack.getOrDefault(DataComponentTypes.CHARGED_PROJECTILES, ChargedProjectilesComponent.DEFAULT);
        return !ammo.contains(Items.FIREWORK_ROCKET)
                && ammo.getProjectiles().stream().anyMatch(s -> s.getItem() instanceof ArrowItem);
    }

    double charge() {
        return switch (weapon) {
            case BOW -> BowItem.getPullProgress(ticks);
            case CROSSBOW -> 1;
            case TRIDENT -> Math.min(1, ticks / 10.0);
        };
    }

    ArrowBallistics projectile() {
        double speed = switch (weapon) {
            case BOW -> charge() < 0.1 ? 0 : charge() * 3;
            case CROSSBOW -> 3.15F;
            case TRIDENT -> ticks < 10 ? 0 : 2.5;
        };
        return new ArrowBallistics(origin, weapon == Weapon.CROSSBOW ? Vec3d.ZERO : carry, speed);
    }

    RangedShot after(int wait, PlayerPath.Frame frame) {
        return new RangedShot(weapon, ticks + wait, power, frame.eye().add(0, -0.1, 0), frame.carry());
    }

    int minimumDamage(double speed) {
        return weapon == Weapon.TRIDENT ? 8 : (int) Math.ceil(speed * (power > 0 ? 2.5 + power * 0.5 : 2));
    }

    double damage(double speed) {
        if (weapon == Weapon.TRIDENT) {
            return 8;
        }
        int base = minimumDamage(speed);
        return charge() == 1 ? base + (base / 2 + 1) * 0.5 : base;
    }
}
