package com.oneswap.core;

import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ChargedProjectilesComponent;
import net.minecraft.enchantment.EnchantmentHelper;
import net.minecraft.enchantment.Enchantments;
import net.minecraft.item.BowItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.math.Vec3d;

/** 仅计算弓、弩的中心箭和非激流三叉戟。预计松弦时保留当前输入趋势。 */
record RangedShot(Weapon weapon, int ticks, int power, Vec3d origin, Vec3d carry) {
    enum Weapon { BOW, CROSSBOW, TRIDENT }

    static RangedShot equipped(ClientPlayerEntity player) {
        Vec3d origin = player.getEyePos().add(0, -0.1, 0);
        Vec3d carry = Targeting.carry(player);
        if (player.isUsingItem()) {
            ItemStack stack = player.getActiveItem();
            int ticks = player.getItemUseTime();
            if (stack.isOf(Items.BOW) && !player.getProjectileType(stack).isEmpty()) {
                return new RangedShot(Weapon.BOW, ticks, WeaponScanner.level(stack, Enchantments.POWER), origin, carry);
            }
            if (stack.isOf(Items.TRIDENT) && EnchantmentHelper.getTridentSpinAttackStrength(stack, player) == 0) {
                return new RangedShot(Weapon.TRIDENT, ticks, 0, origin, carry);
            }
            return null;
        }
        ItemStack main = player.getMainHandStack();
        ItemStack stack = main.isOf(Items.CROSSBOW) ? main : player.getOffHandStack();
        if (!stack.isOf(Items.CROSSBOW) || player.getItemCooldownManager().isCoolingDown(stack)) {
            return null;
        }
        var ammo = stack.getOrDefault(DataComponentTypes.CHARGED_PROJECTILES, ChargedProjectilesComponent.DEFAULT);
        if (ammo.contains(Items.FIREWORK_ROCKET) || ammo.getProjectiles().stream().noneMatch(s -> s.isIn(ItemTags.ARROWS))) {
            return null;
        }
        return new RangedShot(Weapon.CROSSBOW, 0, 0, origin, carry);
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
