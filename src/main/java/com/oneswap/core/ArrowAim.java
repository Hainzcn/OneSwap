package com.oneswap.core;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.ChargedProjectilesComponent;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BowItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.tag.ItemTags;
import net.minecraft.util.math.Vec3d;

/** 对应原版弓和弩的中心箭，不包含随机散度。 */
final class ArrowAim {
    private ArrowAim() {
    }

    static Vec3d direction(MinecraftClient mc) {
        ArrowBallistics arrow = equipped(mc.player);
        if (arrow == null) {
            return null;
        }
        PlayerEntity target = Targeting.acquire(mc, 96, 22);
        if (target == null) {
            return null;
        }
        var solution = arrow.solve(target.getBoundingBox().getCenter(), Targeting.lead(target));
        if (solution == null || !arrow.clear(solution, (a, b) -> ProjectilePath.clear(mc, a, b, target))) {
            return null;
        }
        return solution.direction();
    }

    private static ArrowBallistics equipped(ClientPlayerEntity player) {
        Vec3d origin = player.getEyePos().add(0, -0.1, 0);
        if (player.isUsingItem()) {
            ItemStack stack = player.getActiveItem();
            if (!stack.isOf(Items.BOW) || player.getProjectileType(stack).isEmpty()) {
                return null;
            }
            float pull = BowItem.getPullProgress(player.getItemUseTime());
            return pull < 0.1F ? null : new ArrowBallistics(origin, Targeting.carry(player), pull * 3F);
        }
        ItemStack main = player.getMainHandStack();
        ItemStack stack = main.isOf(Items.CROSSBOW) ? main : player.getOffHandStack();
        if (!stack.isOf(Items.CROSSBOW) || player.getItemCooldownManager().isCoolingDown(stack)) {
            return null;
        }
        ChargedProjectilesComponent ammo = stack.getOrDefault(DataComponentTypes.CHARGED_PROJECTILES,
                ChargedProjectilesComponent.DEFAULT);
        if (ammo.contains(Items.FIREWORK_ROCKET) || ammo.getProjectiles().stream().noneMatch(s -> s.isIn(ItemTags.ARROWS))) {
            return null;
        }
        // CrossbowItem.shoot 使用方向向量重载，不叠加射手的本刻位移。
        return new ArrowBallistics(origin, Vec3d.ZERO, 3.15F);
    }
}
